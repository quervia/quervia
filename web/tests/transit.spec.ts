import { readFileSync } from "node:fs";
import { expect, type Page, type Route, test } from "@playwright/test";

// Phase 3: transit and Bike & Ride on the website, answered by fixtures in the gateway's shape (backend/server.py).

const DOM = { name: "Kölner Dom", locality: "Altstadt-Nord, Köln", category: "tourism", type: "attraction", lat: 50.9413, lon: 6.9583 };
const ZOO = { name: "Kölner Zoo", locality: "Riehl, Köln", category: "tourism", type: "zoo", lat: 50.9584, lon: 6.9739 };
const HBF = { name: "Köln Hauptbahnhof", locality: "Köln", category: "railway", type: "station", lat: 50.9429, lon: 6.9589 };

// 14:00 in Köln.
const NOW = Date.parse("2026-11-26T13:00:00Z");
const at = (minutes: number) => NOW + minutes * 60_000;

type Json = Record<string, unknown>;

function walk(from: number, to: number, meters: number, toStop: Json | null = null): Json {
  return {
    mode: "WALK",
    line: null,
    lineName: null,
    tripName: null,
    headsign: null,
    from: null,
    to: toStop,
    departure: at(from),
    arrival: at(to),
    departureDelay: null,
    arrivalDelay: null,
    cancelled: false,
    meters,
    coordinates: [
      [6.97, 50.955],
      [6.968, 50.953],
    ],
    steps: [],
    stops: [],
  };
}

function ride(mode: string, line: string, headsign: string, from: Json, to: Json, dep: number, arr: number, extra: Json = {}): Json {
  return {
    mode,
    line,
    lineName: null,
    tripName: null,
    headsign,
    from,
    to,
    departure: at(dep),
    arrival: at(arr),
    departureDelay: null,
    arrivalDelay: null,
    cancelled: false,
    meters: 5000,
    coordinates: [
      [6.968, 50.953],
      [6.959, 50.943],
    ],
    steps: [],
    stops: [],
    trip: `trip-${line.replace(/\W/g, "")}-${dep}`,
    serviceDate: "2026-11-26",
    ...extra,
  };
}

const FLORA = { name: "Köln Zoo/Flora", platform: null, id: "de:05315:11111" };
const HBF_TRAM = { name: "Köln Hbf", platform: "2", id: "de:05315:11000:2" };
const HBF_RAIL = { name: "Köln Hbf", platform: "4", id: "de:05315:11000:4" };
const BONN = { name: "Bonn Hbf", platform: "1", id: "de:05314:61000:1" };

/** Walk, tram 18 two minutes late, transfer, RE 5 on time, walk: 14:04 – 14:57. */
const FIRST = {
  departure: at(4),
  arrival: at(57),
  cancelled: false,
  legs: [
    walk(4, 8, 300, FLORA),
    ride("TRAM", "18", "Bonn Hbf", FLORA, HBF_TRAM, 8, 20, { arrivalDelay: 120, departureDelay: 0 }),
    walk(22, 25, 200, HBF_RAIL),
    ride("RAIL", "RE 5", "Koblenz Hbf", HBF_RAIL, BONN, 28, 52, { departureDelay: 0, arrivalDelay: 0 }),
    walk(52, 57, 400),
  ],
};
const CANCELLED = {
  departure: at(14),
  arrival: at(60),
  cancelled: true,
  legs: [walk(14, 18, 300, FLORA), ride("TRAM", "16", "Bonn-Bad Godesberg", FLORA, BONN, 18, 60, { cancelled: true })],
};
const THIRD = {
  departure: at(24),
  arrival: at(70),
  cancelled: false,
  legs: [walk(24, 28, 300, FLORA), ride("RAIL", "S 23", "Euskirchen", FLORA, BONN, 28, 70)],
};
const LATER = {
  departure: at(40),
  arrival: at(85),
  cancelled: false,
  legs: [walk(40, 44, 300, FLORA), ride("RAIL", "RB 26", "Koblenz Hbf", FLORA, BONN, 44, 85)],
};

const answer = (connections: unknown[], schedule = "realtime") => ({ schedule, connections });

const STATUS = {
  maintenance: false,
  realtime: true,
  release: {
    id: "test",
    timetable: { firstDay: "2026-11-25", lastDay: "2027-01-04", feedVersion: "gtfs.de 2026-11-25" },
    transitAttribution: "Fahrplandaten: DELFI/gtfs.de, CC BY 4.0",
    planningAreas: { search: "Deutschland", bicycle: "Deutschland", transit: "Deutschland" },
  },
};

interface TransitBody {
  start: Json;
  destination: Json;
  date: string;
  time: string;
  arriveBy: boolean;
  bicycle?: string;
  regionalOnly?: boolean;
}

function json(route: Route, body: unknown, status = 200, headers: Record<string, string> = {}) {
  return route.fulfill({ status, headers, contentType: "application/json", body: JSON.stringify(body) });
}

type Reply = { status?: number; body: unknown; headers?: Record<string, string> };
let bicycleBodies: TransitBody[] = [];

/** [reply] answers transit on foot; [bicycle] answers the Bike & Ride request asked for beside it, by default with none. */
async function setUp(
  page: Page,
  reply: (body: TransitBody, call: number) => Reply,
  status: unknown = STATUS,
  bicycle: (body: TransitBody) => Reply = () => ({ status: 422, body: { error: "no_connection" } }),
) {
  await page.clock.setFixedTime(NOW);
  await page.route("**/api/status", (route) => json(route, status));
  await page.route("**/api/search", (route) => {
    const { query } = route.request().postDataJSON();
    return json(route, { places: [/zoo/i.test(query) ? ZOO : /hbf|haupt/i.test(query) ? HBF : DOM] });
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
  const bodies: TransitBody[] = [];
  bicycleBodies = [];
  await page.route("**/api/transit", (route) => {
    const body = route.request().postDataJSON() as TransitBody;
    const cycled = body.bicycle !== undefined;
    (cycled ? bicycleBodies : bodies).push(body);
    const result = cycled ? bicycle(body) : reply(body, bodies.length);
    return json(route, result.body, result.status ?? 200, result.headers);
  });
  await page.goto("/");
  await expect(page.locator("body")).toHaveAttribute("data-map", "ready");
  return bodies;
}

async function choose(page: Page, field: "Wohin?" | "Start", text: string, hit: RegExp) {
  // With both points chosen the header stands in for the fields; it opens them again.
  const header = page.getByRole("button", { name: /Start und Ziel ändern/ });
  if (await header.isVisible()) await header.click();
  await page.getByRole("searchbox", { name: field }).fill(text);
  await page.getByRole("list", { name: "Suchergebnisse" }).getByRole("button", { name: hit }).click();
}

async function zooToDom(page: Page) {
  await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
  await choose(page, "Start", "Zoo", /Kölner Zoo/);
  await page.getByRole("tab", { name: /^Bahn/ }).click();
}

const cards = (page: Page) => page.locator("#connection-list > li");
/** Bike & Ride and the rental bicycle, as rows at the end of the list once they are found (as in the app). */
const suggestions = (page: Page) => page.locator("#suggestion-list > li:not(.pending)");
const timeButton = (page: Page) => page.getByRole("button", { name: /Reisezeit ändern$/ });
/** The opened connection in the column. */
const trip = (page: Page) => page.getByRole("region", { name: /^\d+ Min\./ });
const steps = (page: Page) => trip(page).getByRole("list", { name: "Verlauf" }).locator(":scope > li");
const back = (page: Page) => page.getByRole("button", { name: /^Alle Verbindungen nach / });

const rendered = (page: Page, layer: string) =>
  page.evaluate(
    (id) =>
      (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map.queryRenderedFeatures({ layers: [id] }).length,
    layer,
  );

test.describe("transit", () => {
  test("lists up to three connections at the time in Köln, with live state and cancellations", async ({ page }) => {
    const bodies = await setUp(page, () => ({ body: answer([FIRST, CANCELLED, THIRD]) }));
    await zooToDom(page);

    await expect(cards(page)).toHaveCount(3);
    expect(bodies).toEqual([
      {
        start: { lat: ZOO.lat, lon: ZOO.lon },
        destination: { lat: DOM.lat, lon: DOM.lon },
        date: "2026-11-26",
        time: "14:00",
        arriveBy: false,
      },
    ]);
    await expect(page.getByRole("tab", { name: /^Bahn/ })).toHaveAttribute("aria-selected", "true");
    await expect(page.locator("#time-label")).toHaveText("Ab jetzt");
    await expect(timeButton(page)).toHaveAttribute("title", "Abfahrt jetzt");
    await expect(page.getByText("Mit Live-Daten, wo Verkehrsbetriebe sie liefern.", { exact: false })).toBeVisible();
    await expect(page.getByText("Geladener Sollfahrplan: Mi 25.11.2026 bis Mo 04.01.2027")).toBeVisible();
    await expect(page.getByText("Fahrplandaten: DELFI/gtfs.de, CC BY 4.0 · gtfs.de 2026-11-25.")).toBeVisible();

    const first = cards(page).nth(0);
    await expect(first).toContainText("14:04 – 14:57");
    await expect(first).toContainText("53 Min.");
    // The line band: a pill per ride with its number, walking as dots, read out in words.
    await expect(first.locator(".pill")).toHaveText(["18", "RE 5"]);
    await expect(first.locator(".piece")).toHaveCount(5);
    await expect(first.getByRole("img")).toHaveAttribute("aria-label", "1 Umstieg · 900 m Fußweg (12 Min.)");
    // On the right how punctual it runs; read out with which rides the live data cover.
    await expect(first.locator(".punctuality")).toHaveText("+2 Min.");
    await expect(first).toContainText("Live: bis +2 Min.");

    const gone = cards(page).nth(1);
    await expect(gone).toContainText("Fällt aus");
    await expect(gone.locator("s")).toHaveText("14:14 – 15:00");
    await expect(gone.getByRole("button")).toHaveAccessibleName(/^laut Fahrplan 14:14 – 15:00/);
    await expect(gone.locator(".punctuality")).toHaveText("");
    await expect(cards(page).nth(2)).toContainText("14:24 – 15:10");
    await expect(cards(page).nth(2)).toContainText("46 Min. · direkt");
    // The map shows the first that runs, as the app's map strip, with its row on a quiet tint.
    await expect.poll(() => rendered(page, "route")).toBeGreaterThan(0);
    await expect(first).toHaveClass(/\bshown\b/);
    // The help text sits below the connections, next to the sources.
    const list = (await page.locator("#connection-list").boundingBox())!;
    const live = (await page.locator("#live-notice").boundingBox())!;
    const sources = (await page.locator("#footnote").boundingBox())!;
    expect(live.y).toBeGreaterThan(list.y + list.height);
    expect(sources.y).toBeGreaterThan(live.y);
  });

  test("an opened connection becomes the trip: its line band with stops, transfer and delays, drawn on the map", async ({ page }) => {
    await setUp(page, () => ({ body: answer([FIRST, THIRD]) }));
    await zooToDom(page);
    await cards(page).nth(0).getByRole("button").click();
    await expect(trip(page)).toBeVisible();
    // The list gives way, the way back takes the focus.
    await expect(cards(page).first()).toBeHidden();
    await expect(page.getByRole("tablist", { name: "Verkehrsmittel" })).toBeHidden();
    await expect(back(page)).toBeFocused();
    await expect(back(page)).toHaveText("Alle Verbindungen nach Kölner Dom");
    await expect(trip(page).getByRole("heading")).toHaveText("53 Min. 14:04 – 14:57 · +2 Min.");
    await expect(steps(page)).toHaveText([
      /^14:04\s*Kölner Zoo$/,
      "Fußweg 4 Min. · 300 m",
      /^14:08\s*Köln Zoo\/Flora 18 Richtung Bonn Hbf · pünktlich$/,
      "Stadtbahn 18 · 12 Min.",
      /^14:20 laut Fahrplan 14:18\s*Köln Hbf · Gleis 2 · \+2 Min\.$/,
      "Umstieg in Köln Hbf: 8 Min., davon 3 Min. Fußweg · 200 m",
      /^14:28\s*Köln Hbf · Gleis 4 RE 5 Richtung Koblenz Hbf · pünktlich$/,
      "Zug RE 5 · 24 Min.",
      /^14:52\s*Bonn Hbf · Gleis 1 · pünktlich$/,
      "Fußweg 5 Min. · 400 m",
      /^14:57\s*Kölner Dom$/,
    ]);
    // The transfer is a capsule around the stop of arrival and the one of departure.
    await expect(steps(page).nth(4).locator(".cap-start")).toHaveCount(1);
    await expect(steps(page).nth(5).locator(".cap-mid")).toHaveCount(1);
    await expect(steps(page).nth(6).locator(".cap-end")).toHaveCount(1);
    await expect.poll(() => rendered(page, "route")).toBeGreaterThan(0);
    await expect.poll(() => rendered(page, "route-walk")).toBeGreaterThan(0);
    await expect.poll(() => rendered(page, "stops-ridden")).toBe(4);
    await expect.poll(() => rendered(page, "transfer")).toBeGreaterThan(0);

    // Back to the list, the focus on the row that was open; Escape does the same.
    await back(page).click();
    await expect(trip(page)).toBeHidden();
    await expect(cards(page).nth(0).getByRole("button")).toBeFocused();
    await cards(page).nth(1).getByRole("button").click();
    await expect(trip(page).getByRole("heading")).toHaveText("46 Min. 14:24 – 15:10");
    await page.keyboard.press("Escape");
    await expect(cards(page).nth(1).getByRole("button")).toBeFocused();
    await expect(page.getByRole("tablist", { name: "Verkehrsmittel" })).toBeVisible();
  });

  test("a chosen arrival time is asked for in Köln time, and a station is asked for as such", async ({ page }) => {
    const bodies = await setUp(page, () => ({ body: answer([LATER]) }));
    await choose(page, "Wohin?", "Hauptbahnhof", /Köln Hauptbahnhof/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await page.getByRole("tab", { name: /^Bahn/ }).click();
    await expect(cards(page)).toHaveCount(1);

    await timeButton(page).click();
    const form = page.getByRole("form", { name: "Reisezeit für ÖPNV" });
    await form.getByLabel("Ankunft bis").check();
    await form.getByLabel("Datum").fill("2026-11-27");
    await form.getByLabel("Uhrzeit").fill("09:30");
    await form.getByRole("button", { name: "Übernehmen" }).click();
    await expect(form).toBeHidden();
    // Short as in the app, in full on hover.
    await expect(page.locator("#time-label")).toHaveText("An morgen 09:30");
    await expect(timeButton(page)).toHaveAttribute("title", "Ankunft bis Fr 27.11. 09:30");
    await expect.poll(() => bodies.length).toBe(2);
    expect(bodies[1]).toEqual({
      start: { lat: ZOO.lat, lon: ZOO.lon },
      destination: { lat: HBF.lat, lon: HBF.lon, station: true },
      date: "2026-11-27",
      time: "09:30",
      arriveBy: true,
    });
    // Connections the day before the chosen time are marked as such.
    await expect(cards(page).nth(0)).toContainText("14:40 (-1) – 15:25 (-1)");
  });

  test("refuses a time skipped or repeated by the clock change, without asking the service", async ({ page }) => {
    const bodies = await setUp(page, () => ({ body: answer([FIRST]) }));
    await zooToDom(page);
    await expect(cards(page)).toHaveCount(1);
    await timeButton(page).click();
    const form = page.getByRole("form", { name: "Reisezeit für ÖPNV" });
    await form.getByLabel("Abfahrt", { exact: true }).check();
    await form.getByLabel("Datum").fill("2027-03-28");
    await form.getByLabel("Uhrzeit").fill("02:30");
    await form.getByRole("button", { name: "Übernehmen" }).click();
    await expect(form.getByRole("alert")).toHaveText(
      "Am So 28.03.2027 gibt es 02:00 bis 02:59 Uhr wegen der Umstellung auf Sommerzeit nicht. Bitte eine andere Uhrzeit wählen.",
    );
    await form.getByLabel("Datum").fill("2027-10-31");
    await form.getByRole("button", { name: "Übernehmen" }).click();
    await expect(form.getByRole("alert")).toHaveText(
      "Am So 31.10.2027 gibt es 02:00 bis 02:59 Uhr wegen der Umstellung auf Winterzeit zweimal. Bitte eine Uhrzeit davor oder danach wählen, damit die Anfrage eindeutig ist.",
    );
    expect(bodies).toHaveLength(1);
    await form.getByRole("button", { name: "Abbrechen" }).click();
    await expect(page.locator("#time-label")).toHaveText("Ab jetzt");
  });

  test('"now" in the repeated hour asks from its end, never for connections already gone', async ({ page }) => {
    const bodies = await setUp(page, () => ({ body: answer([FIRST]) }));
    // 02:30 winter time, the second time the clocks show 02:30 that night.
    await page.clock.setFixedTime(Date.parse("2027-10-31T01:30:00Z"));
    await zooToDom(page);
    await expect.poll(() => bodies.length).toBe(1);
    expect(bodies[0]).toMatchObject({ date: "2027-10-31", time: "03:00", arriveBy: false });
  });

  test('"Früher" beside the time and "Später" below the list add connections around the shown ones', async ({ page }) => {
    const bodies = await setUp(page, (_, call) => ({
      body: answer(call === 1 ? [FIRST, THIRD] : call === 2 ? [THIRD, LATER] : [FIRST]),
    }));
    await zooToDom(page);
    await expect(cards(page)).toHaveCount(2);
    // "Früher" on the right of the line above the connections, "Später" at the end of them (as in the app).
    const earlier = page.getByRole("button", { name: "Früher" });
    const time = (await timeButton(page).boundingBox())!;
    const earlierBox = (await earlier.boundingBox())!;
    expect(Math.abs(earlierBox.y + earlierBox.height / 2 - (time.y + time.height / 2))).toBeLessThan(4);
    expect(earlierBox.x).toBeGreaterThan(time.x + time.width);

    await page.getByRole("button", { name: "Später" }).click();
    await expect(cards(page)).toHaveCount(3);
    // A minute after the last shown departure (14:24).
    expect(bodies[1]).toMatchObject({ date: "2026-11-26", time: "14:25", arriveBy: false });
    await expect(cards(page).nth(2)).toContainText("14:40 – 15:25");

    await earlier.click();
    // Arriving a minute before the first shown arrival (14:57); only a connection already shown comes back.
    await expect(page.getByText("Keine früheren Verbindungen gefunden.")).toBeVisible();
    expect(bodies[2]).toMatchObject({ date: "2026-11-26", time: "14:56", arriveBy: true });
    await expect(cards(page)).toHaveCount(3);
  });

  test("explains no connection, a time outside the timetable and a slowed-down service", async ({ page }) => {
    await setUp(page, (_, call) =>
      call === 1
        ? { status: 422, body: { error: "no_connection" } }
        : call === 2
          ? { status: 422, body: { error: "outside_schedule", serviceDays: ["2026-11-25", "2027-01-04"] } }
          : call === 3
            ? { status: 429, headers: { "Retry-After": "5" }, body: { error: "rate_limited" } }
            : { body: answer([FIRST]) },
    );
    await zooToDom(page);
    await expect(
      page.getByText("Keine ÖPNV-Verbindung für diese Punkte zur gewählten Zeit gefunden. Andere Zeit wählen oder Start bzw. Ziel ändern."),
    ).toBeVisible();
    await page.getByRole("button", { name: "Andere Zeit wählen" }).click();
    const form = page.getByRole("form", { name: "Reisezeit für ÖPNV" });
    await expect(form).toBeVisible();
    await form.getByLabel("Abfahrt", { exact: true }).check();
    await form.getByLabel("Datum").fill("2027-02-01");
    await form.getByLabel("Uhrzeit").fill("08:00");
    await form.getByRole("button", { name: "Übernehmen" }).click();
    await expect(
      page.getByText(
        "Für diese Zeit liegt kein Sollfahrplan vor. Geladen ist der Fahrplan von Mi 25.11.2026 bis Mo 04.01.2027 – bitte eine Zeit in diesem Zeitraum wählen.",
      ),
    ).toBeVisible();

    // Switching modes only shows the kept answer; a new time asks again.
    await page.getByRole("tab", { name: /^Rad/ }).click();
    await page.getByRole("tab", { name: /^Bahn/ }).click();
    await expect(page.getByText(/kein Sollfahrplan vor/)).toBeVisible();
    await timeButton(page).click();
    await form.getByLabel("Jetzt").check();
    await form.getByRole("button", { name: "Übernehmen" }).click();
    await expect(page.getByText(/bitte in 5 Sekunden erneut versuchen/)).toBeVisible();
    await page.getByRole("button", { name: "Erneut versuchen" }).click();
    await expect(cards(page)).toHaveCount(1);
  });

  test("goes through the proxy to the gateway", async ({ page }) => {
    await page.goto("/");
    await expect(page.locator("body")).toHaveAttribute("data-map", "ready");
    // The stub gateway (tests/edge.Caddyfile) answers /search, /route and /transit; its /status has no live data.
    await choose(page, "Wohin?", "Stub", /Stub-Ort/);
    await page.getByRole("tab", { name: /^Bahn/ }).click();
    await page.mouse.click(900, 400);
    await expect(cards(page)).toHaveCount(1);
    await expect(cards(page).nth(0).locator(".pill")).toHaveText(["Stub 1"]);
    await expect(page.getByText("Gerade keine Live-Daten – nach Sollfahrplan, Verspätungen sind nicht berücksichtigt.")).toBeVisible();
  });
});

/** The open trip asks for its live state once a minute (transitSearch.ts); the page's clock jumps ahead to that minute. */
async function aMinuteLater(page: Page) {
  await page.clock.runFor(60_000);
}

test.describe("live state of the open connection", () => {
  test("asks /trips for its rides and moves the times by the new delays", async ({ page }) => {
    // Timers under the test's control, so the minute until the next live state need not pass; the time itself stays fixed.
    await page.clock.install({ time: NOW });
    await setUp(page, () => ({ body: answer([FIRST]) }));
    const asked: unknown[] = [];
    await page.route("**/api/trips", (route) => {
      asked.push(route.request().postDataJSON());
      return json(route, {
        live: true,
        trips: [
          { cancelled: false, departureDelay: 60, arrivalDelay: 300 },
          { cancelled: false, departureDelay: 240, arrivalDelay: 240 },
        ],
      });
    });
    await zooToDom(page);
    await cards(page).nth(0).getByRole("button").click();
    await aMinuteLater(page);

    await expect
      .poll(() => asked)
      .toEqual([
        {
          trips: [
            { trip: "trip-18-8", serviceDate: "2026-11-26", from: FLORA.id, to: HBF_TRAM.id },
            { trip: "trip-RE5-28", serviceDate: "2026-11-26", from: HBF_RAIL.id, to: BONN.id },
          ],
        },
      ]);
    await expect(steps(page).nth(4)).toContainText("14:23");
    await expect(steps(page).nth(4)).toContainText("Köln Hbf · Gleis 2 · +5 Min.");
    await expect(steps(page).nth(6)).toContainText("14:32");
    await expect(steps(page).nth(6)).toContainText("Köln Hbf · Gleis 4 RE 5 Richtung Koblenz Hbf · +4 Min.");
    // The walk after the last ride starts when it arrives, so the connection arrives four minutes later too.
    await expect(trip(page).getByRole("heading")).toHaveText("57 Min. 14:04 – 15:01 · +5 Min.");
    // Drawn anew, the keyboard stays where it was.
    await expect(back(page)).toBeFocused();
    await back(page).click();
    await expect(cards(page).nth(0)).toContainText("14:04 – 15:01");
    await expect(cards(page).nth(0)).toContainText("Live: bis +5 Min.");
  });
});

test.describe("Nur Nahverkehr", () => {
  const ICE = {
    departure: at(6),
    arrival: at(30),
    cancelled: false,
    legs: [walk(6, 12, 300, HBF_RAIL), ride("RAIL", "ICE 512", "Frankfurt(Main)Hbf", HBF_RAIL, BONN, 14, 30)],
  };
  const regional = { ...STATUS, release: { ...STATUS.release, regionalOnly: true } };
  const option = (page: Page) => page.getByRole("button", { name: "Nur Nahverkehr" });

  test("leaves out long-distance trains also for Bike & Ride and is kept in this browser", async ({ page }) => {
    const bodies = await setUp(page, (body) => ({ body: answer([body.regionalOnly ? FIRST : ICE]) }), regional);
    await zooToDom(page);
    await expect(cards(page).first()).toContainText("ICE 512");
    await expect(option(page)).toHaveAttribute("aria-pressed", "false");
    await expect(page.locator("#regional-only-note")).toBeHidden();
    await expect.poll(() => bicycleBodies.length).toBe(1);

    await option(page).click();
    await expect(option(page)).toHaveAttribute("aria-pressed", "true");
    await expect(page.getByText("Ohne Fernverkehr wie ICE, EC, FlixTrain und Nachtzüge – für das Deutschlandticket.")).toBeVisible();
    await expect(cards(page)).toHaveCount(1);
    await expect(cards(page).first()).toContainText("RE 5");
    expect(bodies.map((body) => body.regionalOnly)).toEqual([undefined, true]);
    await expect.poll(() => bicycleBodies.map((body) => body.regionalOnly)).toEqual([undefined, true]);
    await page.getByRole("button", { name: "Später" }).click();
    await expect.poll(() => bodies.length).toBe(3);
    expect(bodies[2].regionalOnly).toBe(true);

    await page.reload();
    await expect(page.locator("body")).toHaveAttribute("data-map", "ready");
    await zooToDom(page);
    await expect(option(page)).toHaveAttribute("aria-pressed", "true");
    await expect.poll(() => bodies.at(-1)?.regionalOnly).toBe(true);
  });

  test("is offered only where the service plans it, and says so when it cannot or finds nothing", async ({ page }) => {
    await setUp(
      page,
      (body) => (body.regionalOnly ? { status: 422, body: { error: "no_connection" } } : { body: answer([ICE]) }),
      regional,
    );
    await zooToDom(page);
    await option(page).click();
    await expect(
      page.getByText("Nur mit Nahverkehr keine Verbindung für diese Punkte zur gewählten Zeit gefunden.", { exact: false }),
    ).toBeVisible();

    // A service whose data does not mark long-distance trains: not offered, but still shown while it is on, so it can be switched off.
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await setUp(page, (body) => (body.regionalOnly ? { status: 422, body: { error: "regional_unavailable" } } : { body: answer([ICE]) }));
    await zooToDom(page);
    await expect(page.getByText("Der eigene Dienst kann gerade nicht nur mit Nahverkehr planen.", { exact: false })).toBeVisible();
    await option(page).focus();
    await page.keyboard.press("Enter");
    await expect(cards(page).first()).toContainText("ICE 512");
    await expect(option(page)).toBeHidden();
    await expect(timeButton(page)).toBeFocused();
  });
});

test.describe("Bike & Ride", () => {
  // By bicycle straight to Köln Hbf, the bicycle stays there, then RE 5: 14:10 – 14:57, six minutes quicker than FIRST.
  const QUICK = {
    departure: at(10),
    arrival: at(57),
    cancelled: false,
    legs: [{ ...walk(10, 26, 4200, HBF_RAIL), mode: "BICYCLE" }, ...FIRST.legs.slice(3)],
  };

  test("a faster connection with the bicycle to the first stop is a row at the end of the list, asked for after it", async ({ page }) => {
    let answerBicycle: () => void = () => {};
    const held = new Promise<void>((done) => {
      answerBicycle = done;
    });
    const bodies = await setUp(
      page,
      () => ({ body: answer([FIRST]) }),
      STATUS,
      () => ({ body: answer([QUICK]) }),
    );
    await page.route("**/api/transit", async (route) => {
      if (route.request().postDataJSON().bicycle !== "park") return route.fallback();
      await held;
      return route.fallback();
    });
    await zooToDom(page);
    // While it is asked, a quiet stand-in holds its place, so the row that replaces it moves nothing.
    const pending = page.locator("#suggestion-list > li.pending");
    await expect(pending).toHaveText("Rad + Bahn wird gesucht …");
    const before = (await pending.boundingBox())!;
    answerBicycle();
    await expect(suggestions(page)).toHaveCount(1);
    await expect(pending).toHaveCount(0);
    const after = (await suggestions(page).boundingBox())!;
    expect(after.y).toBeCloseTo(before.y, 0);
    expect(Math.abs(after.height - before.height)).toBeLessThan(2);
    // Asked for the same time and direction as the connections on foot, which stay without the bicycle.
    expect(bodies.map((body) => body.bicycle)).toEqual([undefined]);
    expect(bicycleBodies).toEqual([{ ...bodies[0], bicycle: "park" }]);
    await expect(cards(page)).toHaveCount(1);
    const row = suggestions(page).first();
    await expect(row.locator(".pill")).toHaveText(["Rad", "RE 5"]);
    await expect(row).toContainText("14:10 – 14:57");
    await expect(row).toContainText("47 Min. · mit dem Rad");
    await expect(row.getByRole("img")).toHaveAttribute("aria-label", "0 Umstiege · 4,2 km Rad (16 Min.) · 400 m Fußweg (5 Min.)");
    await row.getByRole("button").click();
    await expect(steps(page).nth(0)).toHaveText(/^14:10\s*Kölner Zoo$/);
    await expect(steps(page).nth(1)).toHaveText(/^Rad 16 Min\. · 4,2 km\s*Rad an der Haltestelle abstellen$/);
    // The cycled stretch is ink in the band of the trip, as in the line band of the list.
    await expect(steps(page).nth(1).locator(".rail")).toHaveClass(/above-cycle/);
    await expect.poll(() => rendered(page, "route")).toBeGreaterThan(0);
    await back(page).click();
    await expect(row.getByRole("button")).toBeFocused();
  });

  test("is not suggested when it is not faster, when cycling the whole way is quicker or when the service has none", async ({ page }) => {
    let bicycle: Reply = { body: answer([{ ...FIRST, legs: [{ ...FIRST.legs[0], mode: "BICYCLE" }, ...FIRST.legs.slice(1)] }]) };
    await setUp(
      page,
      () => ({ body: answer([FIRST]) }),
      STATUS,
      () => bicycle,
    );
    await zooToDom(page);
    await expect(cards(page)).toHaveCount(1);
    await expect.poll(() => bicycleBodies.length).toBe(1);
    await expect(page.locator("#suggestion-list > li")).toHaveCount(0);
    for (const refusal of [
      { status: 422, body: { error: "cycling_faster", cycling: { seconds: 420, meters: 2140 } } },
      { status: 429, body: { error: "rate_limited" }, headers: { "Retry-After": "5" } },
      // A gateway from before Bike & Ride answers with walks only.
      { body: answer([FIRST]) },
    ]) {
      bicycle = refusal;
      const asked = bicycleBodies.length;
      await page.getByRole("button", { name: "Verbindungen aktualisieren" }).click();
      await expect.poll(() => bicycleBodies.length).toBe(asked + 1);
      await expect(cards(page)).toHaveCount(1);
      await expect(page.locator("#suggestion-list > li")).toHaveCount(0);
      await expect(page.locator("#plan-message")).toHaveText("");
    }
  });

  test("an open suggestion whose ride turns out cancelled is withdrawn, back to the list", async ({ page }) => {
    await page.clock.install({ time: NOW });
    await setUp(
      page,
      () => ({ body: answer([FIRST]) }),
      STATUS,
      () => ({ body: answer([QUICK]) }),
    );
    await page.route("**/api/trips", (route) =>
      json(route, { live: true, trips: [{ cancelled: true, departureDelay: null, arrivalDelay: null }] }),
    );
    await zooToDom(page);
    await suggestions(page).first().getByRole("button").click();
    await expect(trip(page)).toBeVisible();
    await aMinuteLater(page);
    await expect(trip(page)).toBeHidden();
    await expect(suggestions(page)).toHaveCount(0);
    await expect(cards(page)).toHaveCount(1);
  });
});

test.describe("rental bicycles", () => {
  const RENTAL_STATUS = { ...STATUS, release: { ...STATUS.release, rental: { attribution: "Leihräder: nextbike, CC0 1.0" } } };
  const KVB = {
    system: "KVB Rad",
    pickUp: "Riehler Str.",
    dropOff: "Breslauer Platz",
    electric: false,
    returnTo: "station",
    link: "https://www.kvb.koeln/fahrtinfo/kvb-rad.html",
  };
  // On foot to a KVB-Rad station, by rental bicycle to Breslauer Platz, on foot to Köln Hbf, RE 5: 14:09 – 14:51, eleven minutes
  // quicker than FIRST.
  const rented = (rental: Json): Json => ({
    departure: at(9),
    arrival: at(51),
    cancelled: false,
    legs: [
      walk(9, 11, 150),
      { ...walk(11, 19, 3200), mode: "BICYCLE", rental },
      walk(19, 22, 250, HBF_RAIL),
      ride("RAIL", "RE 5", "Koblenz Hbf", HBF_RAIL, BONN, 24, 48),
      walk(48, 51, 300),
    ],
  });
  const asked = (access: string) => bicycleBodies.filter((body) => body.bicycle === access);

  test("a faster connection with a rental bicycle is a row with its system, and opens with its stations, the operator's page and the source", async ({
    page,
  }) => {
    const bodies = await setUp(
      page,
      () => ({ body: answer([FIRST]) }),
      RENTAL_STATUS,
      (body) => (body.bicycle === "rental" ? { body: answer([rented(KVB)]) } : { status: 422, body: { error: "no_connection" } }),
    );
    await zooToDom(page);
    await expect(suggestions(page)).toHaveCount(1);
    // Asked once beside Bike & Ride, for the same time and direction; the connections on foot stay without it.
    expect(bodies.map((body) => body.bicycle)).toEqual([undefined]);
    expect(asked("rental")).toEqual([{ ...bodies[0], bicycle: "rental" }]);
    expect(asked("park")).toHaveLength(1);
    await expect(cards(page)).toHaveCount(1);
    const row = suggestions(page).first();
    await expect(row.locator(".pill")).toHaveText(["Rad", "RE 5"]);
    await expect(row).toContainText("14:09 – 14:51");
    await expect(row).toContainText("42 Min. · mit Leihrad");
    await expect(row).toContainText("Braucht ein Konto bei KVB Rad.");
    await expect(row.getByRole("img")).toHaveAttribute("aria-label", /3,2 km Leihrad \(8 Min\.\)/);
    await expect(page.locator("#footnote")).toContainText("Leihräder: nextbike, CC0 1.0.");
    await row.getByRole("button").click();
    await expect(steps(page).nth(1)).toHaveText("Fußweg 2 Min. · 150 m zur Leihradstation Riehler Str.");
    await expect(steps(page).nth(2)).toContainText("Leihrad 8 Min. · 3,2 km zur Station Breslauer Platz");
    await expect(steps(page).nth(2)).toContainText("KVB Rad: an Riehler Str. ausleihen, an Breslauer Platz zurückgeben");
    await expect(steps(page).nth(2).getByRole("link", { name: "KVB Rad öffnen" })).toHaveAttribute("href", KVB.link);
    await expect(steps(page).nth(3)).toHaveText("Fußweg 3 Min. · 250 m");
    await expect(steps(page).nth(4)).toContainText("Köln Hbf · Gleis 4 RE 5");
    await expect.poll(() => rendered(page, "route")).toBeGreaterThan(0);
  });

  test("a free-floating bicycle is left where the system allows, and only plain https links of an operator are offered", async ({
    page,
  }) => {
    await setUp(
      page,
      () => ({ body: answer([FIRST]) }),
      RENTAL_STATUS,
      (body) =>
        body.bicycle === "rental"
          ? { body: answer([rented({ ...KVB, pickUp: null, dropOff: null, electric: true, returnTo: null, link: "javascript:alert(1)" })]) }
          : { status: 422, body: { error: "no_connection" } },
    );
    await zooToDom(page);
    await suggestions(page).first().getByRole("button").click();
    await expect(steps(page).nth(1)).toHaveText("Fußweg 2 Min. · 150 m zum Leihrad");
    await expect(steps(page).nth(2)).toContainText("Leih-E-Bike 8 Min. · 3,2 km");
    await expect(steps(page).nth(2)).toContainText("KVB Rad: ausleihen, abstellen, wo es das System erlaubt");
    await expect(trip(page).getByRole("link")).toHaveCount(0);
  });

  test("a bicycle that must go back to a station says so, also where the planner names none", async ({ page }) => {
    await setUp(
      page,
      () => ({ body: answer([FIRST]) }),
      RENTAL_STATUS,
      (body) =>
        body.bicycle === "rental"
          ? {
              body: answer([
                rented({ ...KVB, system: "nextbike Düsseldorf", pickUp: "Suitbertusstraße - Merowingerstraße", dropOff: null }),
              ]),
            }
          : { status: 422, body: { error: "no_connection" } },
    );
    await zooToDom(page);
    await suggestions(page).first().getByRole("button").click();
    await expect(steps(page).nth(2)).toContainText(
      "nextbike Düsseldorf: an Suitbertusstraße - Merowingerstraße ausleihen, an einer Station zurückgeben",
    );
  });

  test("the whole way by rental bicycle is offered as such, with no ride added", async ({ page }) => {
    const welo = { system: "welo", pickUp: null, dropOff: null, electric: false, returnTo: null, link: null };
    // On foot to a free-floating bicycle, by rental bicycle to the destination: 14:04 – 14:23. The service no longer adds a ride
    // that takes as long, so this is the only rental connection.
    const alone = {
      departure: at(4),
      arrival: at(23),
      cancelled: false,
      legs: [walk(4, 5, 57), { ...walk(5, 22, 4400), mode: "BICYCLE", rental: welo }, walk(22, 23, 21)],
    };
    await setUp(
      page,
      () => ({ body: answer([FIRST]) }),
      RENTAL_STATUS,
      (body) => (body.bicycle === "rental" ? { body: answer([alone]) } : { status: 422, body: { error: "no_connection" } }),
    );
    await zooToDom(page);
    await expect(suggestions(page)).toHaveCount(1);
    const row = suggestions(page).first();
    await expect(row.locator(".pill")).toHaveText(["Rad"]);
    await expect(row).toContainText("14:04 – 14:23");
    await expect(row).toContainText("19 Min. · mit Leihrad");
    await expect(row).toContainText("Braucht ein Konto bei welo.");
    await row.getByRole("button").click();
    await expect(steps(page)).toHaveCount(5);
    await expect(steps(page).nth(0)).toHaveText(/^14:04\s*Kölner Zoo$/);
    await expect(steps(page).nth(1)).toHaveText("Fußweg 1 Min. · 57 m zum Leihrad");
    await expect(steps(page).nth(2)).toContainText("Leihrad 17 Min. · 4,4 km");
    await expect(steps(page).nth(2)).toContainText("welo: ausleihen, abstellen, wo es das System erlaubt");
    await expect(steps(page).nth(3)).toHaveText("Fußweg 1 Min. · 21 m");
    await expect(steps(page).nth(4)).toHaveText(/^14:23\s*Kölner Dom/);
    await expect(trip(page).locator(".pill")).toHaveCount(0);
  });

  test("is asked for only where the service plans with rental bicycles, and refusals leave it out", async ({ page }) => {
    let rental: Reply = { status: 422, body: { error: "rental_unavailable" } };
    await setUp(
      page,
      () => ({ body: answer([FIRST]) }),
      STATUS,
      (body) => (body.bicycle === "rental" ? rental : { status: 422, body: { error: "no_connection" } }),
    );
    await zooToDom(page);
    await expect(cards(page)).toHaveCount(1);
    await expect.poll(() => asked("park").length).toBe(1);
    expect(asked("rental")).toHaveLength(0);
    await expect(page.locator("#suggestion-list > li")).toHaveCount(0);

    await page.unrouteAll({ behavior: "ignoreErrors" });
    await setUp(
      page,
      () => ({ body: answer([FIRST]) }),
      RENTAL_STATUS,
      (body) => (body.bicycle === "rental" ? rental : { status: 422, body: { error: "no_connection" } }),
    );
    await zooToDom(page);
    await expect.poll(() => asked("rental").length).toBe(1);
    for (const refusal of [
      { status: 422, body: { error: "rental_unavailable" } },
      { status: 422, body: { error: "no_connection" } },
      { status: 429, body: { error: "rate_limited" }, headers: { "Retry-After": "5" } },
      // Connections on foot only are already in the list.
      {
        body: answer([
          {
            ...rented(KVB),
            legs: (rented(KVB).legs as Json[]).map((leg) => ({
              ...leg,
              mode: leg.mode === "BICYCLE" ? "WALK" : leg.mode,
              rental: undefined,
            })),
          },
        ]),
      },
    ]) {
      rental = refusal;
      const before = asked("rental").length;
      await page.getByRole("button", { name: "Verbindungen aktualisieren" }).click();
      await expect.poll(() => asked("rental").length).toBe(before + 1);
      await expect(cards(page)).toHaveCount(1);
      await expect(page.locator("#suggestion-list > li")).toHaveCount(0);
      await expect(page.locator("#plan-message")).toHaveText("");
    }
  });
});

test.describe("layout on a phone", () => {
  test("the map stays drawn below the panel while the connection list scrolls", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await setUp(page, () => ({ body: answer([FIRST, THIRD]) }));
    await zooToDom(page);
    await cards(page).nth(0).getByRole("button").click();
    await expect(trip(page).getByRole("list", { name: "Verlauf" })).toBeVisible();
    // The page's own background in a colour nothing else has: the ground is the map's own grey, so a hole showing it
    // would not stand out. Set through the CSSOM, which the content security policy allows.
    await page.evaluate(() => document.body.style.setProperty("background", "#ff00ff"));
    const panel = (await page.locator(".panel").boundingBox())!;
    const below = { x: 20, y: Math.ceil(panel.y + panel.height) + 4, width: 340, height: 150 };
    await page.evaluate(() => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done))));
    // The whole window: a clipped screenshot is drawn separately and did not show the hole.
    const shot = (await page.screenshot()).toString("base64");
    // The page's own background must not show through: the map covers the whole window. Without the panel's clip, Chrome
    // left a hole in the canvas there and hid the start point.
    const ground = await page.evaluate(
      async ([png, area]) => {
        const image = new Image();
        image.src = `data:image/png;base64,${png}`;
        await image.decode();
        const canvas = document.createElement("canvas");
        canvas.width = image.width;
        canvas.height = image.height;
        const context = canvas.getContext("2d")!;
        context.drawImage(image, 0, 0);
        const data = context.getImageData(area.x, area.y, area.width, area.height).data;
        let count = 0;
        for (let i = 0; i < data.length; i += 4) if (data[i] === 0xff && data[i + 1] === 0x00 && data[i + 2] === 0xff) count++;
        return count / (data.length / 4);
      },
      [shot, below] as const,
    );
    expect(ground).toBeLessThan(0.05);
  });
});

for (const scheme of ["light", "dark"] as const) {
  test.describe(`line colours (${scheme})`, () => {
    test.use({ colorScheme: scheme });

    // The app's cases (WebLineColorsTest writes them from LineColors.kt): every ride is drawn in the colour the app gives it,
    // with the same text colour and the same fine edge, here in the opened trip where each ride shows its line number.
    test("each line number takes the app's background, text colour and edge", async ({ page }) => {
      type Case = {
        mode: string;
        service: string | null;
        color: string | null;
        textColor: string | null;
        background: string;
        content: string;
        edgedLight: boolean;
        edgedDark: boolean;
      };
      const { cases } = JSON.parse(readFileSync(new URL("../src/generated/line-colors.json", import.meta.url), "utf8")) as {
        cases: Case[];
      };
      const legs = cases.map((c, i) =>
        ride(c.mode, `L${i}`, "Bonn Hbf", FLORA, BONN, 4 + 3 * i, 7 + 3 * i, {
          color: c.color,
          textColor: c.textColor,
          service: c.service,
        }),
      );
      const connection = { departure: at(4), arrival: at(7 + 3 * (cases.length - 1)), cancelled: false, legs };
      await setUp(page, () => ({ body: answer([connection]) }));
      await zooToDom(page);
      await cards(page).first().getByRole("button").first().click();
      const pills = trip(page).locator(".timeline .pill");
      await expect(pills).toHaveCount(cases.length);
      const rgb = (hex: string) => `rgb(${[1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16)).join(", ")})`;
      const drawn = await pills.evaluateAll((elements) =>
        elements.map((e) => ({
          background: getComputedStyle(e).backgroundColor,
          content: getComputedStyle(e).color,
          edged: e.classList.contains("edged"),
        })),
      );
      expect(drawn).toEqual(
        cases.map((c) => ({
          background: rgb(c.background),
          content: rgb(c.content),
          edged: scheme === "dark" ? c.edgedDark : c.edgedLight,
        })),
      );
    });
  });
}
