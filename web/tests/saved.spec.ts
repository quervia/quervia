import { expect, type Page, type Route, test } from "@playwright/test";

// Phase 4: favourites and recent destinations, only in this browser, as the app's SavedDestinations.kt.

const DOM = { name: "Kölner Dom", locality: "Altstadt-Nord, Köln", category: "tourism", type: "attraction", lat: 50.9413, lon: 6.9583 };
const ZOO = { name: "Kölner Zoo", locality: "Riehl, Köln", category: "tourism", type: "zoo", lat: 50.9584, lon: 6.9739 };
const HBF = { name: "Köln Hauptbahnhof", locality: "Köln", category: "railway", type: "station", lat: 50.9429, lon: 6.9589 };
const KEY = "quervia.destinations";

const json = (route: Route, body: unknown) => route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(body) });

/** Search answers by query and a short bicycle route; every body that reaches /api is kept. */
async function setUp(page: Page) {
  const sent: string[] = [];
  page.on("request", (request) => {
    if (request.url().includes("/api/") && request.postData()) sent.push(request.postData()!);
  });
  await page.route("**/api/search", (route) => {
    const { query } = route.request().postDataJSON();
    return json(route, { places: [/zoo/i.test(query) ? ZOO : /haupt/i.test(query) ? HBF : DOM] });
  });
  await page.route("**/api/route", (route) =>
    json(route, {
      coordinates: [
        [ZOO.lon, ZOO.lat],
        [DOM.lon, DOM.lat],
      ],
      meters: 3000,
      seconds: 700,
      steps: [],
    }),
  );
  await open(page);
  return sent;
}

async function open(page: Page) {
  await page.goto("/");
  await expect(page.locator("body")).toHaveAttribute("data-map", "ready");
}

async function choose(page: Page, field: "Wohin?" | "Start", text: string, hit: RegExp) {
  // With both points chosen the header stands in for the fields; it opens them again.
  const header = page.getByRole("button", { name: /Start und Ziel ändern/ });
  if (await header.isVisible()) await header.click();
  await page.getByRole("searchbox", { name: field }).fill(text);
  await page.getByRole("list", { name: "Suchergebnisse" }).getByRole("button", { name: hit }).click();
}

const stored = (page: Page) => page.evaluate((key) => JSON.parse(window.localStorage.getItem(key) ?? "null"), KEY);
const star = (page: Page) => page.getByRole("button", { name: "Ziel merken" });
/** Favourites and recent destinations stand right on the start, no button opens them any more. */
const savedList = (page: Page) => page.getByRole("region", { name: "Gespeicherte Ziele" });

test.describe("favourites and recent destinations", () => {
  test("a chosen destination becomes a recent one, offered again on the start after a reload", async ({ page }) => {
    await setUp(page);
    await expect(savedList(page).getByText("Keine letzten Ziele.")).toBeVisible();
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    // While planning the lists give way to the route.
    await expect(savedList(page)).toBeHidden();
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    // With kind and place, as the app keeps them, so "Ort ansehen" also works for a saved destination.
    expect(await stored(page)).toEqual({
      favorites: [],
      recents: [{ lat: DOM.lat, lon: DOM.lon, label: DOM.name, detail: "Sehenswürdigkeit · Altstadt-Nord, Köln" }],
    });

    await open(page);
    const recent = savedList(page).getByRole("list", { name: "Letzte Ziele" }).getByRole("button", { name: "Kölner Dom", exact: true });
    await expect(recent).toBeVisible();
    await recent.click();
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toHaveValue("Kölner Dom");
    // As after a search hit: the start is still missing.
    await expect(page.getByText("Start suchen oder auf die Karte tippen.")).toBeVisible();
    await expect(savedList(page)).toBeHidden();
  });

  test("the star in the header keeps the destination as a favourite, only in this browser", async ({ page }) => {
    const sent = await setUp(page);
    await choose(page, "Wohin?", "Hauptbahnhof", /Köln Hauptbahnhof/);
    // The star belongs to the header, which shows once start and destination are chosen (as the app's RouteHeader).
    await expect(star(page)).toBeHidden();
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await expect(star(page)).toHaveAttribute("aria-pressed", "false");
    await star(page).click();
    await expect(star(page)).toHaveAttribute("aria-pressed", "true");
    // The station mark is kept, so transit later starts at the trains as from a search hit.
    expect((await stored(page)).favorites).toEqual([
      { lat: HBF.lat, lon: HBF.lon, label: HBF.name, station: true, detail: "Bahnhof · Köln" },
    ]);

    await page.getByRole("button", { name: "Route schließen" }).click();
    const list = savedList(page);
    await expect(list).toBeVisible();
    await expect(list.getByText("Nur in diesem Browser gespeichert, nicht auf dem Server.")).toBeVisible();
    await expect(
      list.getByRole("list", { name: "Favoriten" }).getByRole("button", { name: "Köln Hauptbahnhof", exact: true }),
    ).toBeVisible();
    await expect(
      list.getByRole("list", { name: "Letzte Ziele" }).getByRole("button", { name: "Köln Hauptbahnhof", exact: true }),
    ).toBeVisible();

    // Nothing of the lists ever reaches the service; only searches and routes went out.
    expect(sent.every((body) => !body.includes("favorites") && !body.includes("recents"))).toBe(true);

    await list.getByRole("button", { name: "Köln Hauptbahnhof aus Favoriten entfernen" }).click();
    await expect(list.getByText("Noch keine Favoriten.", { exact: false })).toBeVisible();
    await list.getByRole("button", { name: "Letzte Ziele löschen" }).click();
    await expect(list.getByText("Keine letzten Ziele.")).toBeVisible();
    expect(await stored(page)).toEqual({ favorites: [], recents: [] });
  });

  test("a favourite chosen from the list is planned like a search hit; the star shows it is one", async ({ page }) => {
    await page.addInitScript(([key, value]) => window.localStorage.setItem(key, value), [
      KEY,
      JSON.stringify({ favorites: [{ lat: ZOO.lat, lon: ZOO.lon, label: "Zoo" }], recents: [] }),
    ] as const);
    await setUp(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await page.getByRole("button", { name: "Route schließen" }).click();
    await savedList(page).getByRole("button", { name: "Zoo", exact: true }).click();
    await expect(savedList(page)).toBeHidden();
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toHaveValue("Zoo");
    await choose(page, "Start", "Kölner Dom", /Kölner Dom/);
    await expect(page.locator("#route-title")).toHaveText("Zoo");
    await expect(star(page)).toHaveAttribute("aria-pressed", "true");
    // Recents are newest first, without doubles; a start never becomes one.
    expect((await stored(page)).recents.map((it: { label: string }) => it.label)).toEqual(["Zoo", "Kölner Dom"]);
  });

  test("broken stored entries are left out, the rest stays usable", async ({ page }) => {
    await page.addInitScript(
      (key) =>
        window.localStorage.setItem(
          key,
          JSON.stringify({
            favorites: [
              { lat: "x", lon: 1, label: "Kaputt" },
              { lat: 50.9584, lon: 6.9739, label: "Zoo" },
              null,
              { lat: 95, lon: 7, label: "Zu weit" },
            ],
            recents: "kein Array",
          }),
        ),
      KEY,
    );
    await setUp(page);
    await expect(savedList(page).getByRole("list", { name: "Favoriten" }).getByRole("listitem")).toHaveCount(1);
    await expect(savedList(page).getByText("Keine letzten Ziele.")).toBeVisible();
  });

  test("says so when the browser keeps nothing, and the page works on", async ({ page }) => {
    await page.addInitScript(() => {
      Storage.prototype.setItem = () => {
        throw new DOMException("blocked", "SecurityError");
      };
    });
    await setUp(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await star(page).click();
    await expect(star(page)).toHaveAttribute("aria-pressed", "true");
    await page.getByRole("button", { name: "Route schließen" }).click();
    await expect(savedList(page).getByText(/Dieser Browser speichert gerade nichts/)).toBeVisible();
  });

  test("works with the keyboard: the list follows the search, a chosen entry moves on to the start", async ({ page }) => {
    await page.addInitScript(
      (key) => window.localStorage.setItem(key, JSON.stringify({ favorites: [{ lat: 50.9413, lon: 6.9583, label: "Dom" }], recents: [] })),
      KEY,
    );
    await setUp(page);
    await page.keyboard.press("Tab");
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toBeFocused();
    await page.keyboard.press("Tab");
    await expect(savedList(page).getByRole("button", { name: "Dom", exact: true })).toBeFocused();
    await page.keyboard.press("Enter");
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toHaveValue("Dom");
    await expect(page.getByRole("searchbox", { name: "Start" })).toBeFocused();
  });
});
