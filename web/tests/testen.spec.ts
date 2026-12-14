import { createRequire } from "node:module";
import { devices, expect, test } from "@playwright/test";
import { get } from "./http";

// The Play test page (quervia.de/testen): where the maintainer sends testers to join the Google Group, then opt in to the
// closed test, then install from Play. Public, unlike /app: Google lets only group members in, whoever opens the links.

const WEB = "web.localhost";
const GROUP = "https://groups.google.com/g/quervia";
const OPT_IN = "https://play.google.com/apps/testing/de.quervia.app";
const STORE = "https://play.google.com/store/apps/details?id=de.quervia.app";
const AXE = createRequire(import.meta.url).resolve("axe-core/axe.min.js");

test("opens without the tester password, stays out of search engines and runs no script", async () => {
  for (const path of ["/testen", "/testen.html"]) {
    const page = await get(WEB, path);
    expect(page.status, path).toBe(200);
    expect(page.headers["www-authenticate"], path).toBeUndefined();
    expect(page.headers["content-security-policy"], path).toContain("default-src 'self'");
    expect(page.body, path).toContain("<title>Quervia testen</title>");
    expect(page.body, path).toContain('<meta name="robots" content="noindex" />');
    expect(page.body, path).not.toMatch(/<script/);
  }
  const slash = await get(WEB, "/testen/");
  expect(slash.status).toBe(302);
  expect(slash.headers.location).toBe("/testen");
});

test.describe("on a phone", () => {
  const { defaultBrowserType: _, ...pixel } = devices["Pixel 7"];
  // Wrong credentials: the browser would see a 401 if the page were behind the tester password.
  test.use({ ...pixel, httpCredentials: { username: "not-a-tester", password: "wrong" } });

  test("leads through group, opt-in and install in that order, each link beside its step", async ({ page }) => {
    await page.goto("/testen");
    const steps = page.locator("ol.steps > li");
    await expect(steps).toHaveCount(3);
    const expected = [
      { heading: "Der Testgruppe beitreten", link: "Testgruppe öffnen", href: GROUP },
      { heading: "Beim Test mitmachen", link: "Test bei Google Play öffnen", href: OPT_IN },
      { heading: "Installieren", link: "Quervia im Play Store", href: STORE },
    ];
    for (const [index, step] of expected.entries()) {
      const item = steps.nth(index);
      await expect(item.getByRole("heading", { level: 3 })).toHaveText(step.heading);
      const link = item.getByRole("link", { name: step.link });
      await expect(link).toBeVisible();
      await expect(link).toHaveAttribute("href", step.href);
    }
    // The one thing that most often goes wrong: a different Google account in Play than in the group.
    await expect(page.getByText("dasselbe Google-Konto")).toBeVisible();
    await expect(page.getByText(/14 Tage am Stück/)).toBeVisible();
    // Feedback goes to the group, where the testers read along; not everyone has the maintainer's number.
    const feedback = page.getByRole("region", { name: "Rückmeldung" });
    await expect(feedback.getByRole("link", { name: "Testgruppe" })).toHaveAttribute("href", GROUP);
    await page.getByRole("link", { name: "Zur Karte" }).click();
    await expect(page).toHaveURL(/\/karte$/);
  });
});

for (const scheme of ["light", "dark"] as const) {
  test.describe(`screen reader rules (${scheme})`, () => {
    test.use({ colorScheme: scheme, bypassCSP: true, httpCredentials: { username: "not-a-tester", password: "wrong" } });

    test("hold on a phone, and nothing sticks out sideways at double text size", async ({ page }) => {
      await page.setViewportSize({ width: 360, height: 740 });
      await page.goto("/testen");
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
      for (const width of [360, 280]) {
        await page.setViewportSize({ width, height: 740 });
        const widths = await page.evaluate(() => [document.documentElement.scrollWidth, document.documentElement.clientWidth]);
        expect(widths[0], `seitlich übersteht bei ${width} px`).toBeLessThanOrEqual(widths[1]);
      }
    });
  });
}
