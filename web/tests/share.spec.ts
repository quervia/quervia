import { expect, type Page, type Route, test } from "@playwright/test";
import jsQR from "jsqr";

// Phase 5: a planned route goes to Quervia for Android as https://…/route#…, as a link, a QR code or, on Android,
// an intent link; without the app the same link opens the route on the website.

const DOM = { name: "Kölner Dom", locality: "Altstadt-Nord, Köln", category: "tourism", type: "attraction", lat: 50.9413, lon: 6.9583 };
const ZOO = { name: "Kölner Zoo", locality: "Riehl, Köln", category: "tourism", type: "zoo", lat: 50.9584, lon: 6.9739 };
const NOW = Date.parse("2026-11-26T13:00:00Z");

const json = (route: Route, body: unknown, status = 200) =>
  route.fulfill({ status, contentType: "application/json", body: JSON.stringify(body) });

type Body = Record<string, unknown>;

/** Search answers by query; route and transit requests are kept (transit answers "none", which is enough here). */
async function setUp(page: Page, path = "/") {
  await page.clock.setFixedTime(NOW);
  const bicycle: Body[] = [];
  const transit: Body[] = [];
  await page.route("**/api/search", (route) => {
    const { query } = route.request().postDataJSON();
    return json(route, { places: [/zoo/i.test(query) ? ZOO : DOM] });
  });
  await page.route("**/api/route", (route) => {
    bicycle.push(route.request().postDataJSON());
    return json(route, {
      coordinates: [
        [ZOO.lon, ZOO.lat],
        [DOM.lon, DOM.lat],
      ],
      meters: 3000,
      seconds: 700,
      steps: [],
    });
  });
  await page.route("**/api/transit", (route) => {
    transit.push(route.request().postDataJSON());
    return json(route, { error: "no_connection" }, 422);
  });
  await page.goto(path);
  await expect(page.locator("body")).toHaveAttribute("data-map", "ready");
  return { bicycle, transit };
}

async function choose(page: Page, field: "Wohin?" | "Start", text: string, hit: RegExp) {
  // With both points chosen the header stands in for the fields; it opens them again.
  const header = page.getByRole("button", { name: /Start und Ziel ändern/ });
  if (await header.isVisible()) await header.click();
  await page.getByRole("searchbox", { name: field }).fill(text);
  await page.getByRole("list", { name: "Suchergebnisse" }).getByRole("button", { name: hit }).click();
}

const shareButton = (page: Page) => page.getByRole("button", { name: "An die App senden" });
const card = (page: Page) => page.getByRole("region", { name: "Route an die App senden" });
const linkField = (page: Page) => card(page).getByRole("textbox", { name: "Link zur Route" });

/** What a phone camera reads from the code on screen: its modules redrawn as pixels and decoded. */
async function scan(page: Page): Promise<string | null> {
  const svg = card(page).getByRole("img", { name: "QR-Code mit dem Link zur Route" }).locator("svg");
  const [size] = (await svg.getAttribute("viewBox"))!.split(" ").slice(2).map(Number);
  const d = (await svg.locator("path").getAttribute("d"))!;
  const scale = 4;
  const width = size * scale;
  const pixels = new Uint8ClampedArray(width * width * 4).fill(255);
  for (const [, x, y] of d.matchAll(/M(\d+) (\d+)/g)) {
    for (let dy = 0; dy < scale; dy++) {
      for (let dx = 0; dx < scale; dx++) {
        const at = ((Number(y) * scale + dy) * width + Number(x) * scale + dx) * 4;
        pixels.fill(0, at, at + 3);
      }
    }
  }
  return jsQR(pixels, width, width)?.data ?? null;
}

test.describe("route to the app", () => {
  test.use({ permissions: ["clipboard-read", "clipboard-write"] });

  test("a planned route gives a link and a QR code with it; copying says so", async ({ page, baseURL }) => {
    await setUp(page);
    await expect(shareButton(page)).toBeHidden();
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await shareButton(page).click();
    await expect(shareButton(page)).toHaveAttribute("aria-expanded", "true");

    const link = `${baseURL}/route#from=50.9584%2C6.9739&fromName=K%C3%B6lner+Zoo&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=bicycle`;
    await expect(linkField(page)).toHaveValue(link);
    expect(await scan(page)).toBe(link);
    // Only Android gets the button that hands the route straight to the app.
    await expect(card(page).getByRole("link", { name: "In der App öffnen" })).toBeHidden();
    await expect(card(page)).toContainText("Mit der Handykamera scannen");

    await card(page).getByRole("button", { name: "Link kopieren" }).click();
    await expect(card(page).getByRole("status")).toHaveText("Link kopiert.");
    expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(link);

    // The card follows the route on screen: transit changes the link and the code.
    await page.getByRole("tab", { name: /^Bahn/ }).click();
    await expect(linkField(page)).toHaveValue(link.replace("mode=bicycle", "mode=transit"));
    expect(await scan(page)).toBe(link.replace("mode=bicycle", "mode=transit"));

    await linkField(page).focus();
    await page.keyboard.press("Escape");
    await expect(card(page)).toBeHidden();
    await expect(shareButton(page)).toBeFocused();

    await page.getByRole("button", { name: "Route schließen" }).click();
    await expect(shareButton(page)).toBeHidden();
  });

  test("the link opens the route on the website as if chosen here, and leaves the address", async ({ page }) => {
    const sent = await setUp(
      page,
      "/route#from=50.9429%2C6.9589&fromName=K%C3%B6ln+Hbf&fromStation=1&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=transit",
    );
    await expect(page.locator("#route-from")).toHaveText("von Köln Hbf");
    await expect(page.locator("#route-title")).toHaveText("Kölner Dom");
    await expect(page.getByRole("tab", { name: /^Bahn/ })).toHaveAttribute("aria-selected", "true");
    await expect.poll(() => sent.transit.length).toBeGreaterThan(0);
    // The station mark travels along, so transit starts at the trains.
    expect(sent.transit[0]).toMatchObject({
      start: { lat: 50.9429, lon: 6.9589, station: true },
      destination: { lat: 50.9413, lon: 6.9583 },
    });
    // Every mode is asked at once; the bicycle's answer waits for the switch.
    await expect.poll(() => sent.bicycle.length).toBe(1);
    expect(new URL(page.url()).pathname + new URL(page.url()).hash).toBe("/");
  });

  test("a car route travels as such and opens on the car tab", async ({ page }) => {
    const sent = await setUp(
      page,
      "/route#from=50.9584%2C6.9739&fromName=K%C3%B6lner+Zoo&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=car",
    );
    await expect(page.getByRole("tab", { name: /^Auto/ })).toHaveAttribute("aria-selected", "true");
    await expect.poll(() => sent.bicycle.length).toBeGreaterThan(0);
    expect(sent.bicycle[0]).toMatchObject({ mode: "car" });
    await shareButton(page).click();
    await expect(linkField(page)).toHaveValue(/&mode=car$/);
  });

  test("a link without a start asks for one; a broken link says so", async ({ page }) => {
    const sent = await setUp(page, "/route#to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom");
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toHaveValue("Kölner Dom");
    await expect(page.getByRole("tab", { name: /^Rad/ })).toHaveAttribute("aria-selected", "true");
    await expect(page.getByText("Start suchen oder auf die Karte tippen.")).toBeVisible();
    expect(sent.bicycle).toEqual([]);

    await setUp(page, "/route#to=200%2C6.9583&toName=Nirgends");
    await expect(page.getByText("Der Link enthält keine gültige Route.", { exact: false })).toBeVisible();
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toHaveValue("");
  });
});

test.describe("route to the app from the own position", () => {
  test.use({ geolocation: { latitude: 50.9584, longitude: 6.9739, accuracy: 30 }, permissions: ["geolocation"] });

  test("leaves the own position out, so the phone starts at its own", async ({ page, baseURL }) => {
    await setUp(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await expect(page.locator("#route-from")).toHaveText("von Mein Standort · ± 30 m");
    await shareButton(page).click();
    await expect(linkField(page)).toHaveValue(`${baseURL}/route#to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=bicycle`);
    await expect(card(page)).toContainText("Start ist dort der eigene Standort, sobald er freigegeben ist.");
  });
});

test.describe("route to the app on Android", () => {
  test.use({
    userAgent: "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36",
  });

  test("hands the route to the app, with this website as the fallback", async ({ page, baseURL }) => {
    await setUp(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await shareButton(page).click();
    const open = card(page).getByRole("link", { name: "In der App öffnen" });
    await expect(open).toBeVisible();
    const fragment = "from=50.9584%2C6.9739&fromName=K%C3%B6lner+Zoo&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=bicycle";
    const host = new URL(baseURL!).host;
    await expect(open).toHaveAttribute(
      "href",
      `intent://${host}/route#Intent;scheme=https;package=de.quervia.app;S.route=${encodeURIComponent(fragment)};` +
        `S.browser_fallback_url=${encodeURIComponent(`${baseURL}/route#${fragment}`)};end`,
    );
    await expect(card(page)).toContainText("Öffnet die Route in Quervia für Android");
  });
});
