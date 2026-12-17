import { expect, type Page, test } from "@playwright/test";
import { answerSearchAndRoute, choose, DOM, HBF, openPage, ZOO } from "./fixtures";

// Phase 4: favourites and recent destinations, only in this browser, as the app's SavedDestinations.kt.

const KEY = "quervia.destinations";

/** Search answers by query and a short bicycle route; every body that reaches /api is kept. */
async function setUp(page: Page) {
  const sent: string[] = [];
  page.on("request", (request) => {
    if (request.url().includes("/api/") && request.postData()) sent.push(request.postData()!);
  });
  await answerSearchAndRoute(page);
  await openPage(page);
  return sent;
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
      recents: [{ lat: DOM.lat, lon: DOM.lon, label: DOM.name, detail: "Sehenswürdigkeit\u00A0· Altstadt-Nord, Köln" }],
    });

    await openPage(page);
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
      { lat: HBF.lat, lon: HBF.lon, label: HBF.name, station: true, detail: "Bahnhof\u00A0· Köln" },
    ]);

    await page.getByRole("button", { name: "Route schließen" }).click();
    const list = savedList(page);
    await expect(list).toBeVisible();
    await expect(list.getByText("Nur in diesem Browser gespeichert, nicht auf dem Server.")).toBeVisible();
    await expect(
      list.getByRole("list", { name: "Favoriten" }).getByRole("button", { name: "Köln Hauptbahnhof", exact: true }),
    ).toBeVisible();
    await expect(list.locator("button.place.favorite svg")).toHaveCount(1);
    await expect(list.locator("button.place.recent svg")).toHaveCount(1);
    const favSvg = (await list.locator("button.place.favorite svg").boundingBox())!;
    const favText = (await list.locator("button.place.favorite span").boundingBox())!;
    expect(favSvg.x + favSvg.width).toBeLessThanOrEqual(favText.x);
    const headingStyle = await list
      .locator("h2")
      .first()
      .evaluate((node) => {
        const style = getComputedStyle(node);
        return { transform: style.textTransform, size: style.fontSize, weight: style.fontWeight };
      });
    expect(headingStyle).toEqual({ transform: "none", size: "13px", weight: "600" });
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
