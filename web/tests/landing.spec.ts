import { expect, type Page, test } from "@playwright/test";
import { expectNoSidewaysOverflowAtDoubleText, mapReady, violations } from "./fixtures";
import { get, WEB } from "./http";

// The page about Quervia at "/": what it does, the way to the map and to the app test, and what search engines read.

/** Every image of the page, as loaded: the file the browser chose and whether it arrived. */
function shots(page: Page) {
  return page
    .locator("main img")
    .evaluateAll((images) =>
      (images as HTMLImageElement[]).map((image) => ({ src: image.currentSrc, loaded: image.complete && image.naturalWidth > 0 })),
    );
}

async function loadAll(page: Page) {
  // Photos below the first screen load lazily and parts fade in on scrolling; scrolling to each one, as a reader would.
  for (const part of await page.locator("main img, .reveal").all()) await part.scrollIntoViewIfNeeded();
  await expect.poll(async () => (await shots(page)).every((shot) => shot.loaded)).toBe(true);
  // A part fading in is checked once it stands there whole, as a reader sees it.
  await expect
    .poll(() => page.locator(".reveal").evaluateAll((parts) => parts.every((part) => getComputedStyle(part).opacity === "1")))
    .toBe(true);
}

test("says what Quervia is and leads to the map, which keeps working at its own address", async ({ page }) => {
  const blocked: string[] = [];
  page.on("console", (message) => {
    if (/Content Security Policy/i.test(message.text())) blocked.push(message.text());
  });
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Mit Rad, Öffis oder Auto durch ganz Deutschland");
  for (const heading of [
    "Bus und Bahn, überall in Deutschland",
    "Begleitung unterwegs",
    "Mit dem Rad und mit dem Auto",
    "Offen und ohne Tracking",
  ]) {
    await expect(page.getByRole("heading", { level: 2, name: heading })).toBeVisible();
  }
  await expect(page.getByRole("link", { name: "Android-App testen" })).toHaveAttribute("href", "/testen");
  // The map behind the phone names its source in its corner, with the licence one click away.
  await expect(page.locator(".hero-band").getByRole("link", { name: "© OpenStreetMap" })).toHaveAttribute(
    "href",
    "https://www.openstreetmap.org/copyright",
  );
  expect((await get(WEB, "/testen")).status).toBe(200);
  const footer = page.getByRole("contentinfo");
  await expect(footer.getByRole("link", { name: "Impressum" })).toHaveAttribute("href", "/impressum");
  await expect(footer.getByRole("link", { name: "Datenschutz" })).toHaveAttribute("href", "/datenschutz");
  await expect(footer.getByRole("link", { name: "Quellcode" })).toHaveAttribute("href", "https://github.com/quervia/quervia");

  await loadAll(page);
  const origin = new URL(page.url()).origin;
  for (const shot of await shots(page)) expect(new URL(shot.src).origin, shot.src).toBe(origin);
  expect(blocked).toEqual([]);

  // The one filled button of the first screen opens the map.
  await page.getByRole("main").getByRole("link", { name: "Karte öffnen" }).first().click();
  await expect(page).toHaveURL(/\/karte$/);
  await mapReady(page);
  await page.getByRole("link", { name: "Über Quervia" }).click();
  await expect(page).toHaveURL(/\/$/);
});

test("the app's own switch on the photo shows bicycle, transit or car", async ({ page }) => {
  // The page's clock stands still until the test moves it, so the tour through the modes only goes on when asked.
  await page.clock.install({ time: new Date("2026-12-14T12:00:00") });
  await page.clock.pauseAt(new Date("2026-12-14T12:00:01"));
  await page.goto("/");
  const phone = page.locator(".hero-shot");
  const tabs = phone.getByRole("tablist", { name: "Verkehrsmittel im Bild" });
  // One photo at a time is there for a screen reader: the one the switch shows.
  const shown = phone.locator('.screen:not([aria-hidden="true"]) img');
  await expect(tabs.getByRole("tab", { name: "Öffis" })).toHaveAttribute("aria-selected", "true");
  await expect(shown).toHaveAttribute("alt", /^Mit Bus und Bahn/);
  // Left alone, the photo moves on to the next mode by itself.
  await page.clock.runFor(5000);
  await expect(shown).toHaveAttribute("alt", /^Mit dem Rad/);
  // Under the pointer it holds still.
  await phone.hover();
  await page.clock.runFor(10_000);
  await expect(shown).toHaveAttribute("alt", /^Mit dem Rad/);
  await tabs.getByRole("tab", { name: "Auto" }).click();
  await expect(shown).toHaveAttribute("alt", /^Mit dem Auto/);
  await expect(tabs.getByRole("tab", { name: "Auto" })).toHaveAttribute("aria-selected", "true");
  await expect(tabs.getByRole("tab", { name: "Rad" })).toHaveAttribute("aria-selected", "false");
  // The keyboard moves along the switch like any tab list.
  await page.keyboard.press("ArrowLeft");
  await expect(shown).toHaveAttribute("alt", /^Mit dem Rad/);
  await expect(tabs.getByRole("tab", { name: "Rad" })).toBeFocused();
  // Each tab lies on the field of its own name in the photo: the photo of that mode shows that field selected.
  for (const [name, mode] of [
    ["Öffis", "transit"],
    ["Rad", "bicycle"],
    ["Auto", "car"],
  ] as const) {
    const box = await tabs.getByRole("tab", { name }).boundingBox();
    const image = await phone.locator(`.screen[data-mode="${mode}"] img`).boundingBox();
    if (!box || !image) throw new Error(`${name}: tab or photo not laid out`);
    // A finger hits it even where the photo is small.
    expect(box.height, name).toBeGreaterThanOrEqual(44);
    expect(box.y + box.height, name).toBeLessThanOrEqual(image.y + image.height);
    expect(box.y, name).toBeGreaterThan(image.y + image.height * 0.85);
  }
});

test("the map behind the phone never reaches under the text column", async ({ page }) => {
  await page.goto("/");
  for (const width of [768, 820, 1024, 1440, 1920]) {
    await page.setViewportSize({ width, height: 900 });
    const [mapLeft, textRight] = await page.evaluate(() => {
      const screens = document.querySelector(".hero-shot .screens") as HTMLElement;
      const map = getComputedStyle(screens, "::before");
      const text = (document.querySelector(".hero-text") as HTMLElement).getBoundingClientRect();
      return [screens.getBoundingClientRect().left + Number.parseFloat(map.left), text.right];
    });
    expect(mapLeft, `${width} px`).toBeGreaterThan(textRight);
  }
});

test.describe("with reduced motion", () => {
  test.use({ reducedMotion: "reduce" });

  test("everything stands still and is there at once", async ({ page }) => {
    await page.goto("/");
    await expect(page.locator("html")).not.toHaveClass(/reveal-ready/);
    await page.locator("footer").scrollIntoViewIfNeeded();
    for (const part of await page.locator(".reveal").all()) await expect(part).toHaveCSS("opacity", "1");
  });
});

test("parts below the first screen fade in once they scroll into view", async ({ page }) => {
  await page.goto("/");
  await expect(page.locator("html")).toHaveClass(/reveal-ready/);
  const later = page.locator(".facts .reveal");
  await expect(later).not.toHaveClass(/shown/);
  await later.scrollIntoViewIfNeeded();
  await expect(later).toHaveClass(/shown/);
  await expect(later).toHaveCSS("opacity", "1");
});

test("tells search engines what the page is about", async ({ page }) => {
  await page.goto("/");
  await expect(page).toHaveTitle("Quervia – mit Rad, Öffis oder Auto durch ganz Deutschland");
  const description = await page.locator('meta[name="description"]').getAttribute("content");
  expect(description).toMatch(/Fahrrad.*Bus und Bahn.*ganz Deutschland/);
  await expect(page.locator('link[rel="canonical"]')).toHaveAttribute("href", "https://quervia.de/");

  // The preview image of a shared link is served from where the page says, as a PNG.
  const image = await page.locator('meta[property="og:image"]').getAttribute("content");
  const preview = await get(WEB, new URL(image ?? "").pathname);
  expect(preview.status).toBe(200);
  expect(preview.headers["content-type"]).toBe("image/png");

  const data = JSON.parse((await page.locator('script[type="application/ld+json"]').textContent()) ?? "") as {
    "@graph": { "@type": string; name: string; operatingSystem?: string; url: string; offers?: { price: string } }[];
  };
  const app = data["@graph"].find((item) => item["@type"] === "MobileApplication");
  expect(app).toMatchObject({ name: "Quervia", operatingSystem: "Android", offers: { price: "0" } });
  const web = data["@graph"].find((item) => item["@type"] === "WebApplication");
  expect(web?.url).toBe("https://quervia.de/karte");

  const sitemap = await get(WEB, "/sitemap.xml");
  expect(sitemap.status).toBe(200);
  const listed = [...sitemap.body.matchAll(/<loc>([^<]+)<\/loc>/g)].map((match) => match[1]);
  expect(listed).toEqual([
    "https://quervia.de/",
    "https://quervia.de/karte",
    "https://quervia.de/datenschutz",
    "https://quervia.de/impressum",
  ]);
  // Every listed page is there (on its own host here).
  for (const url of listed) {
    const answer = await get(WEB, new URL(url).pathname);
    expect(answer.status, url).toBe(200);
  }
});

test("credits the publishers of the traffic reports, the states with their offer, licence and note of changes", async ({ page }) => {
  await page.goto("/");
  const sources = page.getByRole("region", { name: "Woher die Daten kommen" }).getByRole("listitem");
  await expect(sources.filter({ hasText: "Verkehr für das Auto" })).toContainText("Verkehrsmanagementzentrale Bremen");
  await expect(sources.filter({ hasText: "abseits der Autobahnen in Nordrhein-Westfalen" })).toContainText(
    "Landesbetrieb Straßenbau Nordrhein-Westfalen, „LVZ.NRW Arbeitsstellen im nachgeordneten Netz in Nordrhein-Westfalen“",
  );
  const geoNutzV = ["GeoNutzV", "https://www.gesetze-im-internet.de/geonutzv/"] as const;
  for (const [state, publisher, offer, [licence, text]] of [
    ["Bayern", "Bayerische Straßenbauverwaltung, Zentralstelle für Verkehrsmanagement", "110000000002507001", geoNutzV],
    [
      "Sachsen",
      "Landesamt für Straßenbau und Verkehr des Freistaates Sachsen, „Arbeitsstellen längerer Dauer auf Bundes-, Staats-, Kreis- und Gemeindestraßen in Sachsen“",
      "608439575154401280",
      ["CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/deed.de"],
    ],
    [
      "Mecklenburg-Vorpommern",
      "Landesamt für Straßenbau und Verkehr Mecklenburg-Vorpommern, „Arbeitsstellen auf klassifizierten Straßen in Mecklenburg-Vorpommern“",
      "110000000002802000",
      geoNutzV,
    ],
  ] as const) {
    const credit = sources.filter({ hasText: `Sperrungen in ${state}:` });
    await expect(credit).toContainText(publisher);
    await expect(credit).toContainText("Daten verändert");
    await expect(credit.getByRole("link", { name: "Angebot in der Mobilithek" })).toHaveAttribute(
      "href",
      `https://mobilithek.info/offers/${offer}`,
    );
    await expect(credit.getByRole("link", { name: licence })).toHaveAttribute("href", text);
  }
});

for (const scheme of ["light", "dark"] as const) {
  test.describe(`page about Quervia (${scheme})`, () => {
    test.use({ colorScheme: scheme });

    test("shows the app's photos in the same scheme", async ({ page }) => {
      await page.goto("/");
      await loadAll(page);
      const word = scheme === "light" ? "-hell" : "-dunkel";
      const sources = (await shots(page)).map((shot) => shot.src);
      expect(sources.length).toBeGreaterThan(0);
      for (const source of sources) expect(source, source).toContain(word);
    });

    test.describe("accessibility", () => {
      // axe-core is injected as an inline script, which the page's own Content-Security-Policy forbids (fixtures.ts).
      test.use({ bypassCSP: true });

      test("passes axe-core and survives a doubled text size on a phone", async ({ page }) => {
        await page.goto("/");
        await loadAll(page);
        expect(await violations(page)).toEqual([]);
        await expectNoSidewaysOverflowAtDoubleText(page);
      });
    });
  });
}
