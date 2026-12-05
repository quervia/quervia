import { expect, type Page, type Route, test } from "@playwright/test";

// A fixed column on a computer, built like the app on a phone; the header with destination, star and swap; three modes
// asked at once, each with its duration.

const DOM = { name: "Kölner Dom", locality: "Altstadt-Nord, Köln", category: "tourism", type: "attraction", lat: 50.9413, lon: 6.9583 };
const ZOO = { name: "Kölner Zoo", locality: "Riehl, Köln", category: "tourism", type: "zoo", lat: 50.9584, lon: 6.9739 };
const NOW = Date.parse("2026-11-26T13:00:00Z");
const at = (minutes: number) => NOW + minutes * 60_000;
const STATUS = {
  maintenance: false,
  realtime: false,
  release: { id: "r", planningAreas: { search: "Deutschland", bicycle: "Deutschland", car: "Deutschland", transit: "Deutschland" } },
};
const walk = (from: number, to: number) => ({
  mode: "WALK",
  line: null,
  lineName: null,
  tripName: null,
  headsign: null,
  from: null,
  to: null,
  departure: at(from),
  arrival: at(to),
  departureDelay: null,
  arrivalDelay: null,
  cancelled: false,
  meters: 300,
  coordinates: [
    [6.97, 50.955],
    [6.968, 50.953],
  ],
  steps: [],
  stops: [],
});
const STOP = { name: "Köln Zoo/Flora", platform: null, id: "a" };
/** 14:04 – 14:38 and 14:10 – 14:31: the quicker one (21 minutes) is what the Bahn field shows. */
const CONNECTIONS = [
  {
    departure: at(4),
    arrival: at(38),
    cancelled: false,
    legs: [{ ...walk(4, 38), mode: "TRAM", line: "18", headsign: "Bonn", from: STOP, to: STOP, trip: "t1", serviceDate: "2026-11-26" }],
  },
  {
    departure: at(10),
    arrival: at(31),
    cancelled: false,
    legs: [{ ...walk(10, 31), mode: "TRAM", line: "16", headsign: "Bonn", from: STOP, to: STOP, trip: "t2", serviceDate: "2026-11-26" }],
  },
];

const json = (route: Route, body: unknown, status = 200) =>
  route.fulfill({ status, contentType: "application/json", body: JSON.stringify(body) });

interface Asked {
  bicycle: unknown[];
  car: unknown[];
  transit: unknown[];
}
type Mode = keyof Asked;

/**
 * Every request is kept by mode. A held mode answers only once the test releases it, so each state in between is seen
 * for sure; car: null answers "no route".
 */
async function setUp(page: Page, options: { hold?: boolean; car?: null } = {}) {
  await page.clock.setFixedTime(NOW);
  const asked: Asked = { bicycle: [], car: [], transit: [] };
  const opened: Record<Mode, () => void> = { bicycle: () => {}, car: () => {}, transit: () => {} };
  const gates = Object.fromEntries(
    (["bicycle", "car", "transit"] as Mode[]).map((mode) => [
      mode,
      options.hold
        ? new Promise<void>((open) => {
            opened[mode] = open;
          })
        : Promise.resolve(),
    ]),
  ) as Record<Mode, Promise<void>>;
  await page.route("**/api/status", (route) => json(route, STATUS));
  await page.route("**/api/search", (route) => {
    const { query } = route.request().postDataJSON();
    return json(route, { places: [/zoo/i.test(query) ? ZOO : DOM] });
  });
  await page.route("**/api/route", (route) => {
    const body = route.request().postDataJSON();
    const car = body.mode === "car";
    asked[car ? "car" : "bicycle"].push(body);
    if (car && options.car === null) return json(route, { error: "no_route" }, 422);
    return gates[car ? "car" : "bicycle"].then(() =>
      json(route, {
        coordinates: [
          [ZOO.lon, ZOO.lat],
          [DOM.lon, DOM.lat],
        ],
        meters: car ? 4200 : 3000,
        seconds: car ? 5520 : 700,
        steps: [],
      }),
    );
  });
  await page.route("**/api/transit", (route) => {
    const body = route.request().postDataJSON();
    if (body.bicycle !== undefined) return json(route, { error: "no_connection" }, 422);
    asked.transit.push(body);
    return gates.transit.then(() => json(route, { schedule: "static", connections: CONNECTIONS }));
  });
  await page.goto("/");
  await expect(page.locator("body")).toHaveAttribute("data-map", "ready");
  return { asked, release: (mode: Mode) => opened[mode]() };
}

async function choose(page: Page, field: "Wohin?" | "Start", text: string, hit: RegExp) {
  await page.getByRole("searchbox", { name: field }).fill(text);
  await page.getByRole("list", { name: "Suchergebnisse" }).getByRole("button", { name: hit }).click();
}

async function zooToDom(page: Page) {
  await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
  await choose(page, "Start", "Zoo", /Kölner Zoo/);
}

const field = (page: Page, name: "Bahn" | "Rad" | "Auto") => page.getByRole("tab", { name: new RegExp(`^${name}`) });
const durations = (page: Page) => page.locator("[role=tab]:not([hidden]) .time");

test.describe("on a computer", () => {
  test.use({ viewport: { width: 1280, height: 800 } });

  test("the column stands at the left edge, the map fills the rest; the start lists saved destinations and the app at its foot", async ({
    page,
  }) => {
    await page.addInitScript(() =>
      window.localStorage.setItem(
        "quervia.destinations",
        JSON.stringify({
          favorites: [{ lat: 50.9584, lon: 6.9739, label: "Zoo" }],
          recents: [{ lat: 50.9413, lon: 6.9583, label: "Dom" }],
        }),
      ),
    );
    await setUp(page);
    const column = (await page.getByRole("region", { name: "Routenplanung" }).boundingBox())!;
    const map = (await page.locator("#map").boundingBox())!;
    expect(column).toMatchObject({ x: 0, y: 0, height: 800 });
    expect(column.width).toBeGreaterThanOrEqual(360);
    expect(column.width).toBeLessThanOrEqual(400);
    expect(map).toEqual({ x: column.width, y: 0, width: 1280 - column.width, height: 800 });

    const saved = page.getByRole("region", { name: "Gespeicherte Ziele" });
    await expect(saved.getByRole("list", { name: "Favoriten" })).toHaveText(["Zoo"]);
    await expect(saved.getByRole("list", { name: "Letzte Ziele" })).toHaveText(["Dom"]);
    await expect(saved.getByText("Nur in diesem Browser gespeichert, nicht auf dem Server.")).toBeVisible();
    await expect(page.getByRole("button", { name: "Gespeichert" })).toHaveCount(0);
    // The foot of the column (the legal links; the app hint waits for a public download page), not over the map.
    const hint = (await page.locator("#legal-links").boundingBox())!;
    expect(hint.x + hint.width).toBeLessThanOrEqual(column.width);
    expect(hint.y + hint.height).toBeGreaterThan(700);
  });

  test("with both points chosen the header names them, the modes stand right below it, and the foot sends to the app", async ({ page }) => {
    await setUp(page);
    await zooToDom(page);
    await expect(page.locator("#route-title")).toHaveText("Kölner Dom");
    await expect(page.locator("#route-from")).toHaveText("von Kölner Zoo");
    const header = (await page.locator("#route-bar").boundingBox())!;
    const modes = (await page.getByRole("tablist", { name: "Verkehrsmittel" }).boundingBox())!;
    expect(header.y).toBe(0);
    expect(modes.y).toBeCloseTo(header.y + header.height, 0);
    await expect(page.locator("[role=tab]:not([hidden]) .name")).toHaveText(["Bahn", "Rad", "Auto"]);
    const send = (await page.getByRole("button", { name: "An die App senden" }).boundingBox())!;
    expect(send.y + send.height).toBeGreaterThan(740);
    expect(send.y + send.height).toBeLessThanOrEqual(800);
  });
});

test("all three modes are asked at once; each field shows … until its answer and then its duration, or – without a route", async ({
  page,
}) => {
  const { asked, release } = await setUp(page, { hold: true });
  await zooToDom(page);
  await expect(durations(page)).toHaveText(["…", "…", "…"]);
  await expect(field(page, "Rad")).toHaveAccessibleName("Rad wird berechnet");
  await expect.poll(() => [asked.bicycle.length, asked.car.length, asked.transit.length]).toEqual([1, 1, 1]);
  release("bicycle");
  await expect(durations(page)).toHaveText(["…", "12 Min.", "…"]);
  release("transit");
  await expect(durations(page)).toHaveText(["21 Min.", "12 Min.", "…"]);
  release("car");
  await expect(durations(page)).toHaveText(["21 Min.", "12 Min.", "1:32 Std."]);
  await expect(field(page, "Auto")).toHaveAccessibleName("Auto 1:32 Std.");

  // Switching only shows the kept answer; nothing is asked again.
  await field(page, "Bahn").click();
  await expect(page.locator(".connection")).toHaveCount(2);
  await field(page, "Auto").click();
  await expect(page.getByRole("region", { name: "Autoroute" })).toContainText("1 Std. 32 Min.");
  await field(page, "Rad").click();
  await expect(page.getByRole("region", { name: "Fahrradroute" })).toContainText("12 Min.");
  expect([asked.bicycle.length, asked.car.length, asked.transit.length]).toEqual([1, 1, 1]);
});

test("a mode without a route shows – and says why when it is chosen", async ({ page }) => {
  await setUp(page, { car: null });
  await zooToDom(page);
  await expect(durations(page)).toHaveText(["21 Min.", "12 Min.", "–"]);
  await expect(field(page, "Auto")).toHaveAccessibleName("Auto keine Route");
  await field(page, "Auto").click();
  await expect(page.getByText("Für diese Punkte wurde keine Autoroute gefunden.", { exact: false })).toBeVisible();
  await expect(page.getByRole("region", { name: "Autoroute" })).toBeHidden();
});

test("the header opens the fields to change a point, back returns unchanged, and the swap asks every mode again", async ({ page }) => {
  const { asked } = await setUp(page);
  await zooToDom(page);
  await expect(durations(page)).toHaveText(["21 Min.", "12 Min.", "1:32 Std."]);

  await page.getByRole("button", { name: /Start und Ziel ändern/ }).click();
  await expect(page.getByRole("searchbox", { name: "Wohin?" })).toBeFocused();
  await expect(page.getByRole("searchbox", { name: "Start" })).toHaveValue("Kölner Zoo");
  await page.getByRole("button", { name: "Zurück zur Route" }).click();
  await expect(page.locator("#route-title")).toHaveText("Kölner Dom");
  expect(asked.bicycle).toHaveLength(1);

  await page.getByRole("button", { name: "Start und Ziel tauschen" }).click();
  await expect(page.locator("#route-title")).toHaveText("Kölner Zoo");
  await expect(page.locator("#route-from")).toHaveText("von Kölner Dom");
  await expect.poll(() => [asked.bicycle.length, asked.car.length, asked.transit.length]).toEqual([2, 2, 2]);
  expect(asked.bicycle[1]).toEqual({ start: { lat: DOM.lat, lon: DOM.lon }, destination: { lat: ZOO.lat, lon: ZOO.lon } });
  // A swapped start never becomes a recent destination.
  expect(
    await page.evaluate(() =>
      JSON.parse(window.localStorage.getItem("quervia.destinations")!).recents.map((it: { label: string }) => it.label),
    ),
  ).toEqual(["Kölner Dom"]);
});

test.describe("on a phone", () => {
  test.use({ viewport: { width: 390, height: 844 } });

  test("the header is on top, the modes at the thumb, and bus and train leave a strip of map above the list", async ({ page }) => {
    await setUp(page);
    await zooToDom(page);
    const header = (await page.locator("#route-bar").boundingBox())!;
    const modes = (await page.getByRole("tablist", { name: "Verkehrsmittel" }).boundingBox())!;
    expect(header.y).toBe(0);
    expect(modes.y + modes.height).toBeCloseTo(844, 0);
    // Bicycle: the map keeps most of the screen.
    let map = (await page.locator("#map").boundingBox())!;
    expect(map.y).toBeCloseTo(header.height, 0);
    expect(map.height).toBeGreaterThan(844 / 2);

    await field(page, "Bahn").click();
    await expect(page.locator(".connection")).toHaveCount(2);
    await expect.poll(async () => (await page.locator("#map").boundingBox())!.height).toBeCloseTo(160, 0);
    map = (await page.locator("#map").boundingBox())!;
    const content = (await page.locator("#content").boundingBox())!;
    expect(content.y).toBeCloseTo(map.y + map.height, 0);
    expect(content.y + content.height).toBeCloseTo(modes.y, 0);
  });

  test("the start has the search on top and the saved destinations with the legal links at the bottom", async ({ page }) => {
    await setUp(page);
    const search = (await page.getByRole("searchbox", { name: "Wohin?" }).boundingBox())!;
    expect(search.y).toBeLessThan(20);
    await expect(page.getByRole("tablist", { name: "Verkehrsmittel" })).toBeHidden();
    const content = (await page.locator("#content").boundingBox())!;
    expect(content.y + content.height).toBeCloseTo(844, 0);
    const hint = (await page.locator("#legal-links").boundingBox())!;
    expect(hint.y).toBeGreaterThan(content.y);
    const map = (await page.locator("#map").boundingBox())!;
    expect(map.y + map.height).toBeCloseTo(content.y, 0);
  });
});
