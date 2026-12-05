import { createRequire } from "node:module";
import { expect, type Page, type Route, test } from "@playwright/test";
import { CAFE, tile } from "./tiles";

// The place view on the website (as in the app): a click on a place in the map opens it, search hits and saved
// destinations go straight into the planning, and the planning's line leads to the destination's place.

const AXE = createRequire(import.meta.url).resolve("axe-core/axe.min.js");
// Thursday, 26 November 2026, 14:00 in Köln.
const NOW = Date.parse("2026-11-26T13:00:00Z");
const ZOO = { name: "Kölner Zoo", locality: "Riehl, Köln", category: "tourism", type: "zoo", lat: 50.9584, lon: 6.9739 };
const BAKERY = {
  name: "Backstube",
  locality: "Altstadt-Süd, Köln",
  category: "shop",
  type: "bakery",
  lat: 50.9359,
  lon: 6.9464,
  details: { openingHours: "Mo-Fr 06:00-10:00; Sa 07:00-12:00" },
};
const ADDRESS = { name: "Domstraße 10", locality: "Köln", category: "place", type: "house", lat: 50.944, lon: 6.957 };
const KIOSK = { name: "Büdchen", locality: "Ehrenfeld, Köln", category: "shop", type: "kiosk", lat: 50.95, lon: 6.92 };
/** What the search knows about the café of the test tiles. */
const CAFE_PLACE = {
  name: CAFE.name,
  locality: "Altstadt-Nord, Köln",
  category: "amenity",
  type: "cafe",
  lat: CAFE.lat,
  lon: CAFE.lon,
  details: {
    openingHours: "Mo-Sa 08:00-18:00; Su 10:00-16:00",
    phone: "+49 221 123456",
    website: "https://www.testcafe.de/",
    wheelchair: "limited",
  },
};

const json = (route: Route, body: unknown, status = 200) =>
  route.fulfill({ status, contentType: "application/json", body: JSON.stringify(body) });
type Map = import("maplibre-gl").Map;
const quervia = "quervia";

interface PlaceBody {
  name: string;
  point: { lat: number; lon: number };
}

/**
 * Real tiles with the café, the search and planning answered by fixtures; [place] answers the place lookup once released, so
 * the test sees the view while it loads without guessing at times.
 */
async function setUp(page: Page, place: (body: PlaceBody) => { status?: number; body: unknown } = () => ({ body: { place: CAFE_PLACE } })) {
  await page.clock.setFixedTime(NOW);
  await page.route(/\/api\/tiles\/(\d+)\/(\d+)\/(\d+)$/, (route) => {
    const [, z, x, y] = new URL(route.request().url()).pathname.match(/(\d+)\/(\d+)\/(\d+)$/)!.map(Number);
    return route.fulfill({ status: 200, contentType: "application/x-protobuf", body: tile(z, x, y) });
  });
  await page.route("**/api/search", (route) => {
    const { query } = route.request().postDataJSON();
    const hit = [ZOO, BAKERY, ADDRESS, KIOSK].find((it) => it.name.toLowerCase().includes(query.toLowerCase().slice(0, 4))) ?? ZOO;
    return json(route, { places: [hit] });
  });
  await page.route("**/api/route", (route) =>
    json(route, {
      coordinates: [
        [ZOO.lon, ZOO.lat],
        [CAFE.lon, CAFE.lat],
      ],
      meters: 3000,
      seconds: 700,
      steps: [],
    }),
  );
  await page.route("**/api/transit", (route) => json(route, { error: "no_connection" }, 422));
  const asked: PlaceBody[] = [];
  let release: () => void = () => {};
  const held = new Promise<void>((resolve) => (release = resolve));
  await page.route("**/api/place", async (route) => {
    const body = route.request().postDataJSON() as PlaceBody;
    asked.push(body);
    await held;
    const answer = place(body);
    return json(route, answer.body, answer.status ?? 200);
  });
  await page.goto("/");
  await expect(page.locator("body")).toHaveAttribute("data-map", "ready");
  return { asked, release };
}

/** The map at street level around the café, its symbol drawn. */
async function showCafe(page: Page) {
  await page.evaluate(
    ([key, lon, lat]) => (window as unknown as Record<string, { map: Map }>)[key].map.jumpTo({ center: [lon, lat], zoom: 17 }),
    [quervia, CAFE.lon, CAFE.lat] as const,
  );
  await expect
    .poll(() =>
      page.evaluate(
        (key) =>
          (window as unknown as Record<string, { map: Map }>)[key].map
            .queryRenderedFeatures({ layers: ["poi"] })
            .map((feature) => feature.properties.name),
        quervia,
      ),
    )
    .toContain(CAFE.name);
}

/** Where a point lies on the page, and whether the map shows it (not under the column, the bars or the sheet). */
const onPage = (page: Page, lon: number, lat: number) =>
  page.evaluate(
    ([key, lon, lat]) => {
      const map = (window as unknown as Record<string, { map: Map }>)[key as string].map;
      const box = map.getContainer().getBoundingClientRect();
      const at = map.project([lon as number, lat as number]);
      return { x: box.left + at.x, y: box.top + at.y, inMap: at.x >= 0 && at.y >= 0 && at.x <= box.width && at.y <= box.height };
    },
    [quervia, lon, lat] as const,
  );

async function clickCafe(page: Page) {
  // Symbols are placed a moment after the map moved; the click waits until the café's is drawn where it is.
  await expect
    .poll(() =>
      page.evaluate(
        ([key, lon, lat]) => {
          const map = (window as unknown as Record<string, { map: Map }>)[key as string].map;
          const at = map.project([lon as number, lat as number]);
          return map
            .queryRenderedFeatures(
              [
                [at.x - 4, at.y - 4],
                [at.x + 4, at.y + 4],
              ],
              { layers: ["poi"] },
            )
            .map((feature) => feature.properties.name);
        },
        [quervia, CAFE.lon, CAFE.lat] as const,
      ),
    )
    .toContain(CAFE.name);
  const { x, y } = await onPage(page, CAFE.lon, CAFE.lat);
  await page.mouse.click(x, y);
}

const placeView = (page: Page) => page.getByRole("region", { name: CAFE.name });
const placeLine = (page: Page) => page.getByRole("button", { name: /Ort ansehen$/ });
const renderedPlace = (page: Page) =>
  page.evaluate(
    (key) => (window as unknown as Record<string, { map: Map }>)[key].map.queryRenderedFeatures({ layers: ["place-point"] }).length,
    quervia,
  );
const stored = (page: Page) => page.evaluate(() => JSON.parse(window.localStorage.getItem("quervia.destinations") ?? "null"));

async function chooseFromSearch(page: Page, field: "Wohin?" | "Start", text: string, hit: RegExp) {
  const header = page.getByRole("button", { name: /Start und Ziel ändern/ });
  if (await header.isVisible()) await header.click();
  await page.getByRole("searchbox", { name: field }).fill(text);
  await page.getByRole("list", { name: "Suchergebnisse" }).getByRole("button", { name: hit }).click();
}

test.describe("place view", () => {
  test("a click on a place opens its view with name first, then what the search knows; Route hierhin plans to it", async ({ page }) => {
    const { asked, release } = await setUp(page);
    await showCafe(page);
    await clickCafe(page);

    // At once with the name the map knows, while the search is asked; only the place's own name and position go out.
    const view = placeView(page);
    await expect(view.getByRole("heading", { name: CAFE.name })).toBeVisible();
    await expect(page.getByRole("button", { name: "Ortsansicht schließen" })).toBeFocused();
    await expect(view.getByText("Angaben werden geladen …")).toBeVisible();
    expect(asked).toHaveLength(1);
    expect(asked[0].name).toBe(CAFE.name);
    expect(asked[0].point.lat).toBeCloseTo(CAFE.lat, 4);
    expect(asked[0].point.lon).toBeCloseTo(CAFE.lon, 4);
    // The planning waits behind the place: no search field, no modes.
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toBeHidden();
    await expect(page.getByRole("tablist", { name: "Verkehrsmittel" })).toBeHidden();

    release();
    await expect(view.getByText("Angaben werden geladen …")).toBeHidden();
    await expect(view.getByText("Café · Altstadt-Nord, Köln")).toBeVisible();
    // Thursday 14:00: open until six, the week with today in bold, as the app shows it.
    await expect(view.locator(".open-state")).toHaveText("Geöffnet · bis 18:00");
    await expect(view.locator(".open-state")).toHaveClass(/state-live/);
    const week = view.getByRole("list", { name: "Öffnungszeiten" }).getByRole("listitem");
    await expect(week).toHaveText(["Mo–Sa 08:00–18:00", "So 10:00–16:00"]);
    await expect(week.nth(0)).toHaveAttribute("aria-current", "date");
    await expect(view.getByText("Eingeschränkt rollstuhlgerecht")).toBeVisible();
    await expect(view.getByRole("link", { name: "+49 221 123456" })).toHaveAttribute("href", "tel:+49221123456");
    const website = view.getByRole("link", { name: /^testcafe\.de/ });
    await expect(website).toHaveAttribute("href", "https://www.testcafe.de/");
    await expect(website).toHaveAttribute("target", "_blank");
    await expect(website).toHaveAttribute("rel", "noopener noreferrer");
    await expect(view.getByText("Angaben laut OpenStreetMap, ohne Gewähr.")).toBeVisible();
    // The map marks the place, in sight beside the column.
    await expect.poll(() => renderedPlace(page)).toBe(1);
    expect((await onPage(page, CAFE.lon, CAFE.lat)).inMap).toBe(true);

    await view.getByRole("button", { name: "Route hierhin" }).click();
    await expect(view).toBeHidden();
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toHaveValue(CAFE.name);
    await expect(page.getByRole("searchbox", { name: "Start" })).toBeFocused();
    await expect.poll(() => renderedPlace(page)).toBe(0);
    // Kept with its kind and hours, as the app keeps them.
    expect((await stored(page)).recents[0]).toEqual({
      lat: CAFE.lat,
      lon: CAFE.lon,
      label: CAFE.name,
      detail: "Café · Altstadt-Nord, Köln",
      hours: CAFE_PLACE.details.openingHours,
    });

    // With a start the header shows, and above the answer the line to the place: open now, and the way to its view.
    await chooseFromSearch(page, "Start", "Zoo", /Kölner Zoo/);
    await expect(page.getByRole("button", { name: /Start und Ziel ändern/ })).toBeVisible();
    await expect(placeLine(page)).toHaveText("Geöffnet bis 18:00 Ort ansehen");
    await expect(placeLine(page).locator("strong")).toHaveClass(/state-live/);
    await placeLine(page).click();
    // Everything it was chosen with is there at once, without asking the search again; the button leads back.
    await expect(view.getByText("Eingeschränkt rollstuhlgerecht")).toBeVisible();
    expect(asked).toHaveLength(1);
    await view.getByRole("button", { name: "Zurück zur Route" }).click();
    await expect(view).toBeHidden();
    await expect(placeLine(page)).toBeFocused();
    // Escape and the bar's back arrow lead back as well.
    await page.keyboard.press("Enter");
    await expect(view).toBeVisible();
    await page.keyboard.press("Escape");
    await expect(view).toBeHidden();
    await expect(placeLine(page)).toBeFocused();
    await expect(page.getByRole("tab", { name: /^Rad/ })).toBeVisible();
  });

  test("a click on a free spot of the map still sets the point, without asking the search", async ({ page }) => {
    const { asked } = await setUp(page);
    await showCafe(page);
    const { x, y } = await onPage(page, CAFE.lon + 0.002, CAFE.lat + 0.001);
    await page.mouse.click(x, y);
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toHaveValue(/^Kartenpunkt · 50\.94/);
    await expect(placeView(page)).toBeHidden();
    expect(asked).toEqual([]);
  });

  test("without an answer the view keeps the name; with a destination chosen the place becomes the start", async ({ page }) => {
    const { asked, release } = await setUp(page, () => ({ status: 502, body: { error: "search_unavailable" } }));
    release();
    await chooseFromSearch(page, "Wohin?", "Kölner Zoo", /Kölner Zoo/);
    await showCafe(page);
    await clickCafe(page);
    const view = placeView(page);
    await expect(view.getByText("Keine Öffnungszeiten oder Kontaktdaten bekannt.")).toBeVisible();
    await expect(view.getByText("Angaben werden geladen …")).toBeHidden();
    expect(asked).toHaveLength(1);
    // The next point the planning needs is the start.
    await view.getByRole("button", { name: "Als Start wählen" }).click();
    await expect(page.getByRole("button", { name: /Start und Ziel ändern/ })).toContainText(`von ${CAFE.name}`);
    // A start never gets the line; the zoo as destination is a sight, so it has one, without hours only the way to it.
    await expect(placeLine(page)).toHaveText("Ort ansehen");
  });

  test("the star in the place view keeps the place as a favourite, and the place's bar closes it", async ({ page }) => {
    const { release } = await setUp(page, () => ({ body: { place: null } }));
    release();
    await showCafe(page);
    await clickCafe(page);
    const view = placeView(page);
    const star = view.getByRole("button", { name: "Ort merken" });
    await expect(star).toHaveAttribute("aria-pressed", "false");
    await star.click();
    await expect(star).toHaveAttribute("aria-pressed", "true");
    expect((await stored(page)).favorites).toEqual([
      { lat: expect.closeTo(CAFE.lat, 4), lon: expect.closeTo(CAFE.lon, 4), label: CAFE.name },
    ]);
    await page.getByRole("button", { name: "Ortsansicht schließen" }).click();
    await expect(view).toBeHidden();
    await expect(
      page.getByRole("region", { name: "Gespeicherte Ziele" }).getByRole("button", { name: CAFE.name, exact: true }),
    ).toBeVisible();
  });
});

test.describe("the planning's line to the destination's place", () => {
  test("says closed in warning colour with the next opening; an address gets no line, a kiosk without hours only the way", async ({
    page,
  }) => {
    await setUp(page);
    await chooseFromSearch(page, "Wohin?", "Backstube", /Backstube/);
    await chooseFromSearch(page, "Start", "Kölner Zoo", /Kölner Zoo/);
    await expect(placeLine(page)).toHaveText("Geschlossen · öffnet morgen um 06:00 Ort ansehen");
    await expect(placeLine(page).locator("strong")).toHaveClass(/state-warn/);
    await chooseFromSearch(page, "Wohin?", "Domstraße", /Domstraße 10/);
    await expect(page.getByRole("button", { name: /Start und Ziel ändern/ })).toBeVisible();
    await expect(placeLine(page)).toBeHidden();
    await chooseFromSearch(page, "Wohin?", "Büdchen", /Büdchen/);
    await expect(placeLine(page)).toHaveText("Ort ansehen");
  });

  test("a saved destination shows what was saved at once and asks the search for the rest", async ({ page }) => {
    await page.addInitScript(() =>
      window.localStorage.setItem(
        "quervia.destinations",
        JSON.stringify({
          favorites: [
            {
              lat: 50.9413,
              lon: 6.9583,
              label: "Testcafé",
              detail: "Café · Altstadt-Nord, Köln",
              hours: "Mo-Sa 08:00-18:00; Su 10:00-16:00",
            },
          ],
          recents: [],
        }),
      ),
    );
    const { asked, release } = await setUp(page);
    await page.getByRole("region", { name: "Gespeicherte Ziele" }).getByRole("button", { name: "Testcafé", exact: true }).click();
    await chooseFromSearch(page, "Start", "Kölner Zoo", /Kölner Zoo/);
    await expect(placeLine(page)).toHaveText("Geöffnet bis 18:00 Ort ansehen");
    await placeLine(page).click();
    const view = placeView(page);
    await expect(view.locator(".open-state")).toHaveText("Geöffnet · bis 18:00");
    await expect(view.getByText("Café · Altstadt-Nord, Köln")).toBeVisible();
    await expect(view.getByText("Angaben werden geladen …")).toBeVisible();
    release();
    await expect(view.getByText("Eingeschränkt rollstuhlgerecht")).toBeVisible();
    expect(asked.map((body) => body.name)).toEqual(["Testcafé"]);
  });
});

test.describe("on a phone", () => {
  test.use({ viewport: { width: 390, height: 844 } });

  test("the place view is a sheet of at most 60 % of the height, the place in sight above it", async ({ page }) => {
    const { release } = await setUp(page);
    release();
    await showCafe(page);
    // Low in the map, where the sheet will lie.
    await page.evaluate(
      ([key, lon, lat]) => {
        const map = (window as unknown as Record<string, { map: Map }>)[key as string].map;
        const height = map.getContainer().clientHeight;
        const at = map.project([lon as number, lat as number]);
        map.panBy([0, at.y - (height - 30)], { animate: false });
      },
      [quervia, CAFE.lon, CAFE.lat] as const,
    );
    const before = await onPage(page, CAFE.lon, CAFE.lat);
    expect(before.inMap).toBe(true);
    expect(before.y).toBeGreaterThan(844 * 0.4 + 10);
    await clickCafe(page);
    const view = placeView(page);
    await expect(view.getByText("Café · Altstadt-Nord, Köln")).toBeVisible();
    const sheet = (await page.locator("#content").boundingBox())!;
    expect(sheet.height).toBeLessThanOrEqual(844 * 0.6 + 1);
    expect(sheet.y + sheet.height).toBeCloseTo(844, 0);
    await expect(page.getByRole("button", { name: "Ortsansicht schließen" })).toBeInViewport();
    await expect(view.getByRole("button", { name: "Route hierhin" })).toBeInViewport();
    // The map moved the place into its free part above the sheet.
    await expect
      .poll(async () => {
        const at = await onPage(page, CAFE.lon, CAFE.lat);
        return at.inMap && at.y < sheet.y;
      })
      .toBe(true);
  });
});

for (const scheme of ["light", "dark"] as const) {
  test.describe(`screen reader rules (${scheme})`, () => {
    test.use({ colorScheme: scheme, bypassCSP: true });

    test("hold in the place view and with the line in the planning", async ({ page }) => {
      const { release } = await setUp(page);
      release();
      await showCafe(page);
      await clickCafe(page);
      await expect(placeView(page).getByText("Eingeschränkt rollstuhlgerecht")).toBeVisible();
      expect(await violations(page)).toEqual([]);
      await placeView(page).getByRole("button", { name: "Route hierhin" }).click();
      await chooseFromSearch(page, "Start", "Kölner Zoo", /Kölner Zoo/);
      await expect(placeLine(page)).toBeVisible();
      expect(await violations(page)).toEqual([]);
    });
  });
}

async function violations(page: Page) {
  await page.addScriptTag({ path: AXE });
  return page.evaluate(async () => {
    const axe = (
      window as unknown as {
        axe: { run: (context: unknown, options: unknown) => Promise<{ violations: { id: string; nodes: { target: string[] }[] }[] }> };
      }
    ).axe;
    const result = await axe.run(
      { exclude: [[".maplibregl-canvas"]] },
      { runOnly: { type: "tag", values: ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"] } },
    );
    return result.violations.map((violation) => `${violation.id}: ${violation.nodes.map((node) => node.target.join(" ")).join(", ")}`);
  });
}
