import { expect, type Page, type Route, test } from "@playwright/test";
import { answerSearchAndRoute, at, choose, DOM, json, leg, mapReady, NOW, openPage, violations, walk } from "./fixtures";
import { KOELN } from "./walks";

// Walking on the map page: with a service that offers it and with one that does not, which is every service whose status
// says nothing about it. The walk is a recorded answer of the gateway, from the cathedral to the Neumarkt.

const NEUMARKT = { name: "Neumarkt", locality: "Altstadt-Süd, Köln", category: "place", type: "square", lat: 50.9364, lon: 6.9469 };
const LINK = "/route#from=50.9413%2C6.9583&fromName=K%C3%B6lner+Dom&to=50.9364%2C6.9469&toName=Neumarkt&mode=walk";
const LINK_WITHOUT_START = "/route#to=50.9364%2C6.9469&toName=Neumarkt&mode=walk";

const STOP = { name: "Köln Dom/Hbf", platform: null, id: "a" };
const TRAM = {
  departure: at(4),
  arrival: at(69),
  cancelled: false,
  legs: [leg("TRAM", 4, 69, { line: "18", headsign: "Bonn", from: STOP, to: STOP, trip: "t1", serviceDate: "2026-11-26" })],
};

/** What the service says it plans; without [walk] it is the one from before walking. */
const status = (walk?: boolean) => ({
  maintenance: false,
  realtime: false,
  release: {
    id: "r",
    planningAreas: { search: "Deutschland", bicycle: "Deutschland", car: "Deutschland", transit: "Deutschland" },
    ...(walk === undefined ? {} : { walk }),
  },
});

interface Service {
  walk?: boolean;
  /** Answers a walking route; the recorded one unless the test says otherwise. */
  route?: (route: Route) => Promise<void>;
  /** Seconds of a mode's route where they matter; short by bicycle and long by car otherwise. */
  seconds?: { bicycle: number; car: number };
  /** The error every bicycle and car route is refused with. */
  ridesDown?: string;
  /** The connections POST /transit answers with; one tram unless the test says otherwise. */
  connections?: unknown[];
  /** The status arrives once this settles. */
  statusAfter?: Promise<void>;
  /** The status cannot be read. */
  statusDown?: boolean;
}

/** The own service as [service] describes it; gives the modes POST /route was asked for, in order. */
async function serve(page: Page, service: Service): Promise<string[]> {
  const asked: string[] = [];
  await page.clock.setFixedTime(NOW);
  await answerSearchAndRoute(page);
  await page.route("**/api/status", async (route) => {
    await service.statusAfter;
    await (service.statusDown ? json(route, {}, 502) : json(route, status(service.walk)));
  });
  await page.route("**/api/search", (route) =>
    json(route, { places: [/neumarkt/i.test(route.request().postDataJSON().query) ? NEUMARKT : DOM] }),
  );
  await page.route("**/api/route", (route) => {
    const { mode = "bicycle" } = route.request().postDataJSON();
    asked.push(mode);
    if (mode === "walk") return service.route?.(route) ?? json(route, KOELN);
    if (service.ridesDown) return json(route, { error: service.ridesDown }, 503);
    const seconds = service.seconds ?? { bicycle: 360, car: 18_840 };
    return json(route, { ...KOELN, seconds: mode === "car" ? seconds.car : seconds.bicycle, steps: [] });
  });
  await page.route("**/api/transit", (route) =>
    route.request().postDataJSON().bicycle === undefined
      ? json(route, { schedule: "static", connections: service.connections ?? [TRAM] })
      : json(route, { error: "no_connection" }, 422),
  );
  return asked;
}

async function domToNeumarkt(page: Page) {
  await choose(page, "Wohin?", "Neumarkt", /Neumarkt/);
  await choose(page, "Start", "Kölner Dom", /Kölner Dom/);
}

const names = (page: Page) => page.locator("[role=tab]:not([hidden]) .name");
const durations = (page: Page) => page.locator("[role=tab]:not([hidden]) .time");
const field = (page: Page, name: string) => page.getByRole("tab", { name: new RegExp(`^${name}`) });
const walkCard = (page: Page) => page.getByRole("region", { name: "Fußweg" });

/** Which of the route's layers the map really draws: the dotted one of walks, the solid one of rides. */
const drawn = (page: Page) =>
  page.evaluate(() => {
    const { map } = (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia;
    return ["route", "route-walk"].filter((layer) => map.queryRenderedFeatures({ layers: [layer] }).length > 0);
  });

/** The fields of the switch as they are laid out: all as wide and as high, each line whole, on one line and inside its field. */
async function expectWholeFields(page: Page) {
  const fields = await page.locator("[role=tab]:not([hidden])").evaluateAll((tabs) =>
    tabs.map((tab) => {
      const box = tab.getBoundingClientRect();
      const lines = [...tab.querySelectorAll<HTMLElement>(".name, .time")].map((line) => {
        const range = document.createRange();
        range.selectNodeContents(line);
        const text = range.getBoundingClientRect();
        return {
          text: line.textContent,
          inside: text.left >= box.left && text.right <= box.right && text.top >= box.top && text.bottom <= box.bottom,
          lines: new Set([...range.getClientRects()].map((rect) => Math.round(rect.top))).size,
          size: Number.parseFloat(getComputedStyle(line).fontSize),
        };
      });
      return { width: box.width, height: box.height, right: box.right, lines };
    }),
  );
  const viewport = page.viewportSize()!.width;
  for (const { width, height, right, lines } of fields) {
    expect(width).toBeCloseTo(fields[0].width, 0);
    expect(height).toBeCloseTo(fields[0].height, 0);
    expect(height).toBeGreaterThanOrEqual(48);
    expect(right).toBeLessThanOrEqual(viewport);
    for (const line of lines) expect(line, String(line.text)).toMatchObject({ inside: true, lines: 1 });
    for (const line of lines) expect(line.size, String(line.text)).toBeGreaterThanOrEqual(12);
  }
}

test.describe("a service that plans ways on foot", () => {
  test("has the fourth field, and its walk is dotted on the map with duration, distance, arrival and every step", async ({ page }) => {
    const asked = await serve(page, { walk: true });
    await openPage(page);
    await domToNeumarkt(page);
    await expect(names(page)).toHaveText(["Öffis", "Rad", "Zu Fuß", "Auto"]);
    await expect(durations(page)).toHaveText(["1:05 h", "6 Min.", "19 Min.", "5:14 h"]);
    expect([...asked].sort()).toEqual(["bicycle", "car", "walk"]);
    await expect.poll(() => drawn(page)).toEqual(["route"]);

    await field(page, "Zu Fuß").click();
    await expect(walkCard(page)).toContainText("19 Min.");
    // 14:00 in Köln plus 18 minutes 34 seconds.
    await expect(walkCard(page)).toContainText("1,3 km · Ankunft ca. 14:18");
    await expect(walkCard(page).getByText("Zeit ohne Steigungen")).toBeVisible();
    await expect(page.locator("#footnote")).toHaveText("Entfernung und Gehzeit sind Schätzungen.");
    const steps = walkCard(page).getByRole("list", { name: "Abbiegungen" }).getByRole("listitem");
    await expect(steps).toHaveCount(KOELN.steps.length + 1);
    await expect(steps.first()).toHaveText(/^Losgehen\s*20\u00A0m$/);
    // Two metres of stairs: named, but not as "0 m".
    await expect(steps.nth(4)).toHaveText("Weiter auf die Treppe");
    await expect(steps.nth(6)).toHaveText(/^Weiter auf die Treppe\s*10\u00A0m$/);
    await expect(steps.last()).toHaveText("Ziel erreicht");
    await expect.poll(() => drawn(page)).toEqual(["route-walk"]);
    // Every mode was asked at once; switching asks nothing again.
    expect(asked).toHaveLength(3);

    // By bicycle nothing speaks of climbs that are left out.
    await field(page, "Rad").click();
    await expect(page.getByText("Zeit ohne Steigungen")).toBeHidden();
    await expect.poll(() => drawn(page)).toEqual(["route"]);
  });

  test("the arrow keys go through all four fields, and a screen reader hears full words", async ({ page }) => {
    await serve(page, { walk: true });
    await openPage(page);
    await domToNeumarkt(page);
    await expect(durations(page)).toHaveText(["1:05 h", "6 Min.", "19 Min.", "5:14 h"]);
    await expect(field(page, "Öffis")).toHaveAccessibleName("Öffis 1 Stunde 5 Minuten");
    await expect(field(page, "Zu Fuß")).toHaveAccessibleName("Zu Fuß 19 Minuten");
    await expect(field(page, "Auto")).toHaveAccessibleName("Auto 5 Stunden 14 Minuten");

    await field(page, "Rad").focus();
    for (const name of ["Zu Fuß", "Auto", "Öffis", "Rad", "Zu Fuß"]) {
      await page.keyboard.press("ArrowRight");
      await expect(field(page, name)).toBeFocused();
      await expect(field(page, name)).toHaveAttribute("aria-selected", "true");
    }
    await expect(page.locator("[role=tab][tabindex='0']")).toHaveCount(1);
    await expect(walkCard(page)).toBeVisible();
  });

  for (const colorScheme of ["light", "dark"] as const) {
    test.describe(`checked by axe-core (${colorScheme})`, () => {
      // axe-core is injected as an inline script, which the page's own Content-Security-Policy forbids.
      test.use({ colorScheme, bypassCSP: true });
      test("a planned walk holds the screen reader rules", async ({ page }) => {
        await serve(page, { walk: true });
        await openPage(page);
        await domToNeumarkt(page);
        await field(page, "Zu Fuß").click();
        await expect(walkCard(page)).toBeVisible();
        expect(await violations(page)).toEqual([]);
      });
    });
  }

  test("too far to walk says so in the field and in a sentence, and leads on to bus and train", async ({ page }) => {
    await serve(page, { walk: true, route: (route) => json(route, { error: "too_far" }, 422) });
    await openPage(page);
    await domToNeumarkt(page);
    await expect(field(page, "Zu Fuß")).toHaveAccessibleName("Zu Fuß zu weit");
    await field(page, "Zu Fuß").click();
    await expect(page.getByText("Zu Fuß ist das zu weit: Fußwege gibt es bis 6 Stunden, das sind etwa 25 km.")).toBeVisible();
    await expect(walkCard(page)).toBeHidden();
    await expect.poll(() => drawn(page)).toEqual([]);
    await page.getByRole("button", { name: "Mit Bus und Bahn" }).press("Enter");
    await expect(field(page, "Öffis")).toBeFocused();
    await expect(page.locator(".connection")).toHaveCount(1);
  });

  test("a link with mode=walk opens the walk and shares it in the same form", async ({ page, baseURL }) => {
    await serve(page, { walk: true });
    await page.goto(LINK);
    await mapReady(page);
    await expect(field(page, "Zu Fuß")).toHaveAttribute("aria-selected", "true");
    await expect(walkCard(page)).toContainText("19 Min.");
    await page.getByRole("button", { name: "An die App senden" }).click();
    await expect(page.getByRole("textbox", { name: "Link zur Route" })).toHaveValue(baseURL + LINK);
  });

  test("a link opened before the status is known turns to the walk once it is, unless another mode was chosen by then", async ({
    page,
  }) => {
    test.slow();
    for (const switched of [false, true]) {
      let known = () => {};
      await page.unrouteAll();
      const asked = await serve(page, { walk: true, statusAfter: new Promise<void>((resolve) => (known = resolve)) });
      await page.goto("about:blank");
      await page.goto(LINK);
      await mapReady(page);
      await expect(page.getByRole("region", { name: "Fahrradroute" })).toBeVisible();
      await expect(names(page)).toHaveText(["Öffis", "Rad"]);
      expect(asked).toEqual(["bicycle"]);
      if (switched) await field(page, "Öffis").click();
      known();
      await expect(names(page)).toHaveText(["Öffis", "Rad", "Zu Fuß", "Auto"]);
      await expect(field(page, "Zu Fuß")).toHaveAccessibleName("Zu Fuß 19 Minuten");
      await expect(field(page, switched ? "Öffis" : "Zu Fuß")).toHaveAttribute("aria-selected", "true");
    }
  });

  for (const [change, act] of [
    ["swapped", (page: Page) => page.getByRole("button", { name: "Start und Ziel tauschen" }).click()],
    ["given another destination", (page: Page) => choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/)],
    ["given another start", (page: Page) => choose(page, "Start", "Neumarkt", /Neumarkt/)],
  ] as const) {
    test(`a walking link whose route was ${change} before the status is known stays with the bicycle`, async ({ page }) => {
      let known = () => {};
      await serve(page, { walk: true, statusAfter: new Promise<void>((resolve) => (known = resolve)) });
      await page.goto(LINK);
      await mapReady(page);
      await expect(page.getByRole("region", { name: "Fahrradroute" })).toBeVisible();
      await act(page);
      known();
      await expect(field(page, "Zu Fuß")).toHaveAccessibleName("Zu Fuß 19 Minuten");
      await expect(field(page, "Rad")).toHaveAttribute("aria-selected", "true");
      await expect(page.getByRole("region", { name: "Fahrradroute" })).toBeVisible();
    });
  }

  test("a walking link without a start still turns to the walk when the start is chosen before the status is known", async ({ page }) => {
    let known = () => {};
    await serve(page, { walk: true, statusAfter: new Promise<void>((resolve) => (known = resolve)) });
    await page.goto(LINK_WITHOUT_START);
    await mapReady(page);
    await choose(page, "Start", "Kölner Dom", /Kölner Dom/);
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toBeVisible();
    known();
    await expect(field(page, "Zu Fuß")).toHaveAttribute("aria-selected", "true");
    await expect(walkCard(page)).toContainText("19 Min.");
  });

  test("a walking link opened without a readable status stays with the bicycle when a later status offers walks", async ({ page }) => {
    const service: Service = { walk: true, statusDown: true, ridesDown: "routing_unavailable" };
    await serve(page, service);
    await page.goto(LINK);
    await mapReady(page);
    const retry = page.getByRole("button", { name: "Erneut versuchen" });
    await expect(retry).toBeVisible();
    await expect(names(page)).toHaveText(["Öffis", "Rad"]);
    // Maintenance makes the page read the status again, which now arrives.
    service.statusDown = false;
    service.ridesDown = "maintenance";
    await retry.click();
    await expect(field(page, "Zu Fuß")).toHaveAccessibleName("Zu Fuß 19 Minuten");
    await expect(field(page, "Rad")).toHaveAttribute("aria-selected", "true");
    await expect(walkCard(page)).toBeHidden();
  });

  test("a service that stops planning walks takes the field away and leaves the bicycle", async ({ page }) => {
    const service: Service = { walk: true, route: (route) => json(route, KOELN) };
    await serve(page, service);
    await openPage(page);
    await domToNeumarkt(page);
    await field(page, "Zu Fuß").click();
    await expect(walkCard(page)).toBeVisible();
    // The next walk meets the service from before walking: it does not know the mode, and its status says nothing about it.
    service.walk = undefined;
    service.route = (route) => json(route, { error: "invalid_request" }, 400);
    await page.getByRole("button", { name: "Start und Ziel tauschen" }).click();
    await expect(names(page)).toHaveText(["Öffis", "Rad", "Auto"]);
    await expect(field(page, "Rad")).toHaveAttribute("aria-selected", "true");
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toBeVisible();
  });
});

for (const [offer, planned] of [
  ["says nothing about walking", undefined],
  ["says it plans none", false],
] as const) {
  test(`a service that ${offer} gets no field, no request and no word about it`, async ({ page }) => {
    const asked = await serve(page, { walk: planned });
    await openPage(page);
    await domToNeumarkt(page);
    await expect(names(page)).toHaveText(["Öffis", "Rad", "Auto"]);
    await expect(durations(page)).toHaveText(["1:05 h", "6 Min.", "5:14 h"]);
    await expectWholeFields(page);
    await field(page, "Rad").focus();
    await page.keyboard.press("ArrowRight");
    await expect(field(page, "Auto")).toBeFocused();
    await expect(page.getByRole("region", { name: "Autoroute" })).toBeVisible();
    await expect(page.getByText(/zu Fuß/i).filter({ visible: true })).toHaveCount(0);
    expect([...asked].sort()).toEqual(["bicycle", "car"]);
  });
}

test("a walking link on a service without walks opens the route by bicycle and asks for no walk", async ({ page }) => {
  const asked = await serve(page, {});
  await page.goto(LINK);
  await mapReady(page);
  await expect(page.getByRole("region", { name: "Fahrradroute" })).toBeVisible();
  await expect(names(page)).toHaveText(["Öffis", "Rad", "Auto"]);
  await expect(field(page, "Rad")).toHaveAttribute("aria-selected", "true");
  await expect(durations(page)).toHaveText(["1:05 h", "6 Min.", "5:14 h"]);
  expect([...asked].sort()).toEqual(["bicycle", "car"]);
});

test("a connection's walk of a few metres keeps a dot on a map that shows the whole trip", async ({ page }) => {
  // From the cathedral to Bonn by tram, then 90 m on foot: less than two pixels long where both cities are in view.
  const [stop, end] = [
    [7.0982, 50.7323],
    [7.0987, 50.7331],
  ] as [number, number][];
  const ride = { ...TRAM.legs[0], coordinates: [[DOM.lon, DOM.lat] as [number, number], stop] };
  await serve(page, { connections: [{ ...TRAM, arrival: at(71), legs: [ride, walk(69, 71, { coordinates: [stop, end] })] }] });
  await openPage(page);
  await domToNeumarkt(page);
  await field(page, "Öffis").click();
  await expect(page.locator(".connection")).toHaveCount(1);
  await expect.poll(() => drawn(page)).toEqual(["route", "route-walk"]);
});

for (const width of [320, 360, 700, 1280]) {
  for (const text of ["100%", "200%"]) {
    test(`at ${width} px and ${text} text every field keeps name and duration whole, whatever it says`, async ({ page }) => {
      await page.setViewportSize({ width, height: 740 });
      const service: Service = { walk: true, route: (route) => json(route, { ...KOELN, seconds: 21_540 }) };
      await serve(page, service);
      await openPage(page);
      await page.evaluate((size) => (document.documentElement.style.fontSize = size), text);
      await domToNeumarkt(page);
      await expect(durations(page)).toHaveText(["1:05 h", "6 Min.", "5:59 h", "5:14 h"]);
      await expectWholeFields(page);
      await field(page, "Zu Fuß").click();
      await expectWholeFields(page);

      for (const [refusal, reason] of [
        [{ error: "no_route" }, "keine Route"],
        [{ error: "outside_area", points: ["start"], area: "Deutschland" }, "außerhalb"],
        [{ error: "too_far" }, "zu weit"],
      ] as const) {
        service.route = (route) => json(route, refusal, 422);
        await page.getByRole("button", { name: "Start und Ziel tauschen" }).click();
        await expect(durations(page).nth(2)).toHaveText(reason);
        await expectWholeFields(page);
      }
      service.seconds = { bicycle: 3_540, car: 45_300 };
      service.connections = [];
      await page.getByRole("button", { name: "Start und Ziel tauschen" }).click();
      await expect(durations(page)).toHaveText(["keine Fahrt", "59 Min.", "zu weit", "12:35 h"]);
      await expectWholeFields(page);
      const widths = await page.evaluate(() => [document.documentElement.scrollWidth, document.documentElement.clientWidth]);
      expect(widths[0]).toBeLessThanOrEqual(widths[1]);
    });
  }
}
