import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { join } from "node:path";
import { devices, expect, type Page, test } from "@playwright/test";
import jsQR from "jsqr";
import { get } from "./http";

// The Android download page (quervia.de/app): the tester APK that scripts/publish-apk.sh uploaded into the proxy's
// /downloads folder, here the one web/tests/e2e.sh prepared.

const WEB = "web.localhost";
const DOWNLOADS = process.env.E2E_DOWNLOADS ?? "";
const release = () => JSON.parse(readFileSync(join(DOWNLOADS, "latest.json"), "utf8")) as { file: string; sha256: string; bytes: number };
const AXE = createRequire(import.meta.url).resolve("axe-core/axe.min.js");

test.describe("download files", () => {
  test("keep the tester password while the rest of the website is public, and stay out of search engines", async () => {
    // Niels, 04.12.2026: the tester APK is not for everyone yet.
    for (const path of [
      "/app",
      "/app/",
      "/app.html",
      "/App",
      "/APP.HTML",
      "/%61pp.html",
      "/downloads",
      "/downloads/latest.json",
      "/downloads/quervia-9.8.7.apk",
      "/Downloads/latest.json",
    ]) {
      const answer = await get(WEB, path);
      expect(answer.status, path).toBe(401);
      expect(answer.body, path).not.toContain("9.8.7");
      expect(answer.body, path).not.toContain("Quervia für Android");
    }
    const page = await get(WEB, "/app", { auth: true });
    expect(page.status).toBe(200);
    expect(page.headers["x-robots-tag"]).toBe("noindex, nofollow");
    expect(page.body).toContain('<meta name="robots" content="noindex" />');
  });

  test("the APK is the uploaded file, as an Android package to save, checked again on every visit", async () => {
    const { file, sha256 } = release();
    const apk = await get(WEB, `/downloads/${file}`, { auth: true });
    expect(apk.status).toBe(200);
    expect(apk.headers["content-type"]).toBe("application/vnd.android.package-archive");
    expect(apk.headers["content-disposition"]).toBe("attachment");
    expect(apk.headers["cache-control"]).toBe("no-cache");
    expect(apk.headers["x-robots-tag"]).toBe("noindex, nofollow");
    expect(
      createHash("sha256")
        .update(readFileSync(join(DOWNLOADS, file)))
        .digest("hex"),
    ).toBe(sha256);
    expect(apk.body).toBe(readFileSync(join(DOWNLOADS, file), "utf8"));
    const latest = await get(WEB, "/downloads/latest.json", { auth: true });
    expect(latest.headers["cache-control"]).toBe("no-cache");
    expect(JSON.parse(latest.body)).toEqual(release());
  });

  test("no folder listing and no unfinished upload", async () => {
    for (const path of ["/downloads/", "/downloads/.upload-e2e/quervia-9.8.8.apk", "/downloads/.upload-e2e/"]) {
      const answer = await get(WEB, path, { auth: true });
      expect(answer.status, path).toBe(404);
      expect(answer.body).not.toContain("unfinished");
    }
  });
});

async function open(page: Page) {
  await page.goto("/app");
  await expect(page.getByRole("heading", { level: 1, name: "Quervia für Android" })).toBeVisible();
}

test.describe("download page on a phone", () => {
  // A phone's screen and Android user agent, in the same Chromium as every other test.
  const { defaultBrowserType: _, ...pixel } = devices["Pixel 7"];
  test.use(pixel);

  test("offers the current version with its size, date, changes and checksum", async ({ page }) => {
    const { file, sha256, bytes } = release();
    await open(page);
    const link = page.getByRole("link", { name: /APK herunterladen/ });
    await expect(link).toHaveAttribute("href", `/downloads/${file}`);
    await expect(link).toHaveText(`APK herunterladen (${(bytes / 1_000_000).toFixed(1).replace(".", ",")} MB)`);
    await expect(page.getByText("Version 9.8.7")).toBeVisible();
    await expect(page.getByText("vom 28.11.2026")).toBeVisible();
    // The changes are text, never markup from the file.
    await expect(page.locator("#release-changes")).toHaveText('E2E-Neuerungen: "Zitat" & <b>kein HTML</b>');
    await expect(page.locator("#release-changes b")).toHaveCount(0);
    await page.getByText("Prüfsumme (SHA-256)").click();
    await expect(page.locator("#release-sha256")).toHaveText(sha256);
    // A phone needs no QR code to itself.
    await expect(page.getByRole("img", { name: /QR-Code/ })).toBeHidden();

    const download = page.waitForEvent("download");
    await link.click();
    const saved = await (await download).path();
    expect(createHash("sha256").update(readFileSync(saved)).digest("hex")).toBe(sha256);
    expect((await download).suggestedFilename()).toBe(file);
  });

  test("says so when no version is published, and when it cannot be loaded", async ({ page }) => {
    await page.route("**/downloads/latest.json", (route) => route.fulfill({ status: 404, body: "" }));
    await open(page);
    await expect(page.getByRole("status")).toHaveText(/keine Testversion/);
    await expect(page.getByRole("link", { name: /APK herunterladen/ })).toBeHidden();

    await page.unroute("**/downloads/latest.json");
    await page.route("**/downloads/latest.json", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: '{"version": "1", "file": "https://example.org/x.apk"}' }),
    );
    await page.reload();
    await expect(page.getByRole("status")).toHaveText(/lässt sich gerade nicht laden/);
    await expect(page.getByRole("link", { name: /APK herunterladen/ })).toBeHidden();
  });

  test("the public map does not point here while the page is private; this page leads back to the map", async ({ page }) => {
    await page.goto("/");
    await expect(page.locator("body")).toHaveAttribute("data-map", "ready");
    await expect(page.locator('a[href="/app"]')).toBeHidden();
    await open(page);
    await expect(page.getByRole("link", { name: /APK herunterladen/ })).toBeVisible();
    await page.getByRole("link", { name: "Zur Karte" }).click();
    await expect(page).toHaveURL(/\/$/);
  });
});

test.describe("download page on a computer", () => {
  test("shows a QR code that opens this page on the phone", async ({ page }) => {
    await open(page);
    const qr = page.getByRole("img", { name: /QR-Code/ });
    await expect(qr).toBeVisible();
    const shot = await qr.screenshot();
    const decoded = await page.evaluate(async (png) => {
      const image = new Image();
      image.src = `data:image/png;base64,${png}`;
      await image.decode();
      const canvas = document.createElement("canvas");
      canvas.width = image.width;
      canvas.height = image.height;
      const context = canvas.getContext("2d")!;
      context.drawImage(image, 0, 0);
      return { data: Array.from(context.getImageData(0, 0, image.width, image.height).data), width: image.width, height: image.height };
    }, shot.toString("base64"));
    const code = jsQR(Uint8ClampedArray.from(decoded.data), decoded.width, decoded.height);
    expect(code?.data).toBe(new URL("/app", page.url()).href);
  });

  test("/app/ leads to /app", async () => {
    const answer = await get(WEB, "/app/", { auth: true });
    expect(answer.status).toBe(302);
    expect(answer.headers.location).toBe("/app");
  });
});

for (const scheme of ["light", "dark"] as const) {
  test.describe(`download page screen reader rules (${scheme})`, () => {
    test.use({ colorScheme: scheme, bypassCSP: true });

    test("hold with the version shown and the checksum open, at double text size on a phone", async ({ page }) => {
      await page.setViewportSize({ width: 360, height: 740 });
      await open(page);
      await expect(page.getByRole("link", { name: /APK herunterladen/ })).toBeVisible();
      await page.getByText("Prüfsumme (SHA-256)").click();
      await page.addScriptTag({ path: AXE });
      const found = await page.evaluate(async () => {
        const axe = (
          window as unknown as {
            axe: { run: (context: unknown, options: unknown) => Promise<{ violations: { id: string; nodes: { target: string[] }[] }[] }> };
          }
        ).axe;
        const result = await axe.run(document, { runOnly: { type: "tag", values: ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"] } });
        return result.violations.map((violation) => `${violation.id}: ${violation.nodes.map((node) => node.target.join(" ")).join(", ")}`);
      });
      expect(found).toEqual([]);
      await page.evaluate(() => (document.documentElement.style.fontSize = "200%"));
      // Fonts differ between machines (CI had wider ones than a Mac), so a narrower phone too.
      for (const width of [360, 280]) {
        await page.setViewportSize({ width, height: 740 });
        const widths = await page.evaluate(() => [document.documentElement.scrollWidth, document.documentElement.clientWidth]);
        expect(widths[0], `seitlich übersteht bei ${width} px`).toBeLessThanOrEqual(widths[1]);
      }
    });
  });
}
