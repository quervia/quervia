import { expect, type Page, type Request, type Route, test } from "@playwright/test";
import { loadOperator } from "../operator";
import { answerSearchAndRoute, choose, DOM, mapReady, openPage, ZOO } from "./fixtures";
import { CAFE, tile } from "./tiles";

const literal = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

/** Real vector tiles for every request, so the app's style draws labels and place symbols. */
async function serveTiles(page: Page) {
  await page.route(/\/api\/tiles\/(\d+)\/(\d+)\/(\d+)$/, (route) => {
    const [, z, x, y] = new URL(route.request().url()).pathname.match(/(\d+)\/(\d+)\/(\d+)$/)!.map(Number);
    return route.fulfill({ status: 200, contentType: "application/x-protobuf", body: tile(z, x, y) });
  });
}

/** Answers with [list], held back until [until] settles: a late answer comes when the test says so, not after a real wait. */
async function places(route: Route, list: unknown[], until?: Promise<unknown>) {
  await until;
  await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ places: list }) });
}

/** An answer held back until the test opens the gate. */
function gate() {
  let open!: () => void;
  const opened = new Promise<void>((resolve) => (open = resolve));
  return { opened, open };
}

/**
 * Lets a held answer go and waits until it is through: either the page dropped the request (it can never arrive), or the
 * answer arrived and two frames have been drawn since, so whatever the page made of it is on screen.
 */
async function letLateAnswerIn(page: Page, request: Request, open: () => void) {
  open();
  const response = await request.response();
  if (!response) return;
  await response.finished();
  await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}

const mapState = (page: Page) =>
  page.evaluate(() => {
    const map = (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map;
    const center = map.getCenter();
    return { lat: center.lat, lon: center.lng, zoom: map.getZoom(), moving: map.isMoving() };
  });

/** Start and destination as the map draws them; which ones the state calls for, scene.test.ts checks without a browser. */
const renderedEndpoints = (page: Page) =>
  page.evaluate(() => {
    const map = (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map;
    return map
      .queryRenderedFeatures({ layers: ["endpoints"] })
      .map((feature) => feature.properties.kind as string)
      .sort();
  });

async function settled(page: Page) {
  await expect.poll(async () => (await mapState(page)).moving).toBe(false);
  return mapState(page);
}

test("the map draws the app's style from the own origin only", async ({ page, baseURL }) => {
  const origin = new URL(baseURL!).origin;
  const foreign: string[] = [];
  const violations: string[] = [];
  const tiles: string[] = [];
  const glyphs: string[] = [];
  page.on("request", (request) => {
    const url = request.url();
    if (url.startsWith("blob:") || url.startsWith("data:")) return;
    if (!url.startsWith(`${origin}/`)) foreign.push(url);
    if (url.includes("/api/tiles/")) tiles.push(url);
    if (url.includes("/glyphs/")) glyphs.push(url);
  });
  page.on("console", (message) => {
    if (/Content.Security.Policy|Refused to/i.test(message.text())) violations.push(message.text());
  });
  await serveTiles(page);
  await openPage(page);
  await page.evaluate(() =>
    (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map.jumpTo({ center: [6.9583, 50.9413], zoom: 16 }),
  );

  // The café from the tile appears with its name and the app's drawn symbol, labels use the bundled glyphs.
  await expect
    .poll(() =>
      page.evaluate(() => {
        const map = (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map;
        return map.queryRenderedFeatures({ layers: ["poi"] }).map((feature) => feature.properties.name);
      }),
    )
    .toContain(CAFE.name);
  expect(
    await page.evaluate(() => (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map.hasImage("poi-drink")),
  ).toBe(true);
  expect(tiles.length).toBeGreaterThan(0);
  expect(glyphs.length).toBeGreaterThan(0);
  await expect(page.getByText("© OpenMapTiles © OpenStreetMap contributors · ODbL")).toBeVisible();
  await expect(page.locator("#legal-links")).toBeVisible();
  // No way to the download page while it keeps the tester password.
  await expect(page.locator('a[href="/app"]')).toBeHidden();
  expect(foreign).toEqual([]);
  expect(violations).toEqual([]);
});

for (const viewport of [
  { width: 1280, height: 800 },
  { width: 390, height: 844 },
]) {
  test(`at ${viewport.width} px every map button stays visible and usable`, async ({ page }) => {
    await page.setViewportSize(viewport);
    await serveTiles(page);
    await openPage(page);
    const buttons = ["Mein Standort", "Zoom in", "Zoom out"].map((name) => page.getByRole("button", { name, exact: true }));
    const boxes = await Promise.all(buttons.map(async (button) => (await button.boundingBox())!));
    for (const [i, a] of boxes.entries()) {
      expect(a.x + a.width).toBeLessThanOrEqual(viewport.width);
      expect(a.y + a.height).toBeLessThanOrEqual(viewport.height);
      for (const b of boxes.slice(i + 1)) {
        const apart = a.x + a.width <= b.x || b.x + b.width <= a.x || a.y + a.height <= b.y || b.y + b.height <= a.y;
        expect(apart).toBe(true);
      }
    }
    // A real click lands on "Zoom in", not on something lying over it.
    const before = (await settled(page)).zoom;
    await buttons[1].click();
    await expect.poll(async () => (await settled(page)).zoom).toBeGreaterThan(before + 0.5);
  });
}

/** What the page is drawn with: the app's colours (Theme.kt), Barlow, and edges instead of shadows. */
async function look(page: Page) {
  // Every cut the page uses, loaded as the page would when it first draws it.
  const loaded = await page.evaluate(() =>
    Promise.all(
      ["400 16px Barlow", "500 16px Barlow", "600 16px Barlow", "700 16px Barlow", "700 16px 'Barlow Semi Condensed'"].map(
        async (font) => (await document.fonts.load(font)).length === 1 && document.fonts.check(font),
      ),
    ),
  );
  return page.evaluate((loaded) => {
    // As the browser resolves it, so a shortened #fff reads the same as #ffffff.
    const probe = document.body.appendChild(document.createElement("span"));
    const token = (name: string) => {
      probe.style.setProperty("color", `var(${name})`);
      return getComputedStyle(probe).color;
    };
    const panel = document.querySelector(".panel")!;
    const shadows = [...document.querySelectorAll("body *")]
      .filter((element) => getComputedStyle(element).boxShadow !== "none")
      .map((element) => element.id || element.className.toString());
    return {
      ground: token("--ground"),
      surface: token("--surface"),
      text: token("--text"),
      accent: token("--accent"),
      edge: token("--edge"),
      font: getComputedStyle(document.body).fontFamily,
      figures: getComputedStyle(document.body).fontVariantNumeric,
      fonts: loaded,
      panelEdge: getComputedStyle(panel).borderRightColor,
      focus: (() => {
        const search = document.querySelector<HTMLElement>("#locate")!;
        search.focus();
        const style = getComputedStyle(search);
        return { width: style.outlineWidth, offset: style.outlineOffset, colour: style.outlineColor };
      })(),
      shadows,
    };
  }, loaded);
}

test("imprint, privacy page and source code are one click away from the start view and the download page", async ({ page }) => {
  await openPage(page);
  const start = page.locator("#legal-links");
  await expect(start.getByRole("link", { name: "Quellcode" })).toHaveAttribute("href", "https://github.com/quervia/quervia");
  await expect(start.getByRole("link", { name: "Impressum" })).toBeVisible();
  await start.getByRole("link", { name: "Impressum" }).click();
  await expect(page).toHaveURL(/\/impressum$/);
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Impressum");
  const operator = loadOperator();
  await expect(page.locator("address")).toHaveText(
    new RegExp(`^${[operator.name, operator.street, operator.city, `E-Mail: ${operator.email}`].map(literal).join("\\s*")}$`),
  );
  await page.getByRole("link", { name: "Datenschutzerklärung" }).click();
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Datenschutzerklärung");
  await expect(page.getByRole("link", { name: "Impressum" })).toHaveAttribute("href", "/impressum");

  await openPage(page);
  await start.getByRole("link", { name: "Datenschutz" }).click();
  await expect(page).toHaveURL(/\/datenschutz$/);

  await page.goto("/app");
  await expect(page.getByRole("contentinfo").getByRole("link", { name: "Quellcode" })).toHaveAttribute(
    "href",
    "https://github.com/quervia/quervia",
  );
  await page.getByRole("contentinfo").getByRole("link", { name: "Impressum" }).click();
  await expect(page).toHaveURL(/\/impressum$/);
});

test("the page wears the app's colours, Barlow from the own origin and edges instead of shadows", async ({ page }) => {
  await serveTiles(page);
  await openPage(page);
  await page.keyboard.press("Tab");
  const seen = await look(page);
  expect(seen).toMatchObject({
    ground: "rgb(239, 239, 235)",
    surface: "rgb(255, 255, 255)",
    text: "rgb(17, 20, 24)",
    accent: "rgb(17, 20, 24)",
    edge: "rgb(195, 198, 193)",
    figures: "tabular-nums",
    fonts: [true, true, true, true, true],
    panelEdge: "rgb(195, 198, 193)",
    shadows: [],
  });
  expect(seen.font).toMatch(/^Barlow,/);
  expect(seen.focus).toEqual({ width: "2px", offset: "2px", colour: "rgb(17, 20, 24)" });
});

test.describe("in dark mode", () => {
  test.use({ colorScheme: "dark" });
  test("the page wears the app's night colours, still without shadows", async ({ page }) => {
    await serveTiles(page);
    await openPage(page);
    await page.keyboard.press("Tab");
    expect(await look(page)).toMatchObject({
      ground: "rgb(16, 19, 22)",
      surface: "rgb(32, 37, 43)",
      text: "rgb(241, 242, 243)",
      accent: "rgb(241, 242, 243)",
      edge: "rgb(74, 81, 91)",
      panelEdge: "rgb(74, 81, 91)",
      focus: { width: "2px", offset: "2px", colour: "rgb(241, 242, 243)" },
      shadows: [],
    });
  });

  test("the map uses the app's night colours", async ({ page }) => {
    await serveTiles(page);
    await openPage(page);
    const background = await page.evaluate(() =>
      (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map.getPaintProperty("background", "background-color"),
    );
    expect(background).toBe("#101316");
  });
});

test.describe("search", () => {
  test("suggests from three letters near the map centre and sets the chosen place as destination", async ({ page }) => {
    const bodies: { query: string; near?: { lat: number; lon: number } }[] = [];
    await page.route("**/api/search", (route) => {
      bodies.push(route.request().postDataJSON());
      return places(route, [DOM, ZOO]);
    });
    await serveTiles(page);
    // The page's own clock: the pause after typing passes at once, not by waiting.
    await page.clock.install();
    await openPage(page);
    const search = page.getByRole("searchbox", { name: "Wohin?" });

    await search.fill("Kö");
    await page.clock.runFor(1_000);
    // A search would have set its status at once; it stays empty instead.
    await expect(page.locator("#search-message")).toHaveText("");
    expect(bodies).toEqual([]);

    await search.fill("Kölner");
    const results = page.getByRole("list", { name: "Suchergebnisse" });
    await expect(results.getByRole("button")).toHaveCount(2);
    await expect(results.getByRole("button").first()).toContainText("Kölner Dom");
    await expect(results.getByRole("button").first()).toContainText("Sehenswürdigkeit · Altstadt-Nord, Köln");
    expect(bodies).toHaveLength(1);
    expect(bodies[0].query).toBe("Kölner");
    expect(bodies[0].near!.lat).toBeCloseTo(50.94, 1);
    expect(bodies[0].near!.lon).toBeCloseTo(6.96, 1);

    await results.getByRole("button", { name: /Kölner Zoo/ }).click();
    await expect(results).toBeHidden();
    await expect(search).toHaveValue("Kölner Zoo");
    // Without a start yet the next choice is the start; the destination is shown on the map.
    await expect(page.getByRole("searchbox", { name: "Start" })).toBeVisible();
    await expect(page.getByRole("searchbox", { name: "Start" })).toHaveValue("");
    const view = await settled(page);
    expect(view.lat).toBeCloseTo(ZOO.lat, 3);
    expect(view.lon).toBeCloseTo(ZOO.lon, 3);
    expect(view.zoom).toBeGreaterThanOrEqual(15);
    await expect.poll(() => renderedEndpoints(page)).toEqual(["destination"]);

    await page.getByRole("button", { name: "Route schließen" }).click();
    await expect(page.getByRole("searchbox", { name: "Start" })).toBeHidden();
    await expect(search).toHaveValue("");
    await expect(search).toBeFocused();
    await expect.poll(() => renderedEndpoints(page)).toEqual([]);
  });

  test("Enter searches two letters at once and keyboard reaches the hits", async ({ page }) => {
    await page.route("**/api/search", (route) => places(route, [DOM]));
    await openPage(page);
    const search = page.getByRole("searchbox", { name: "Wohin?" });
    await search.fill("Do");
    await search.press("Enter");
    await expect(page.getByRole("button", { name: /Kölner Dom/ })).toBeVisible();
    await search.press("ArrowDown");
    await expect(page.getByRole("button", { name: /Kölner Dom/ })).toBeFocused();
    await page.keyboard.press("Enter");
    await expect(search).toHaveValue("Kölner Dom");
  });

  test("a late answer to an older query never replaces the newer one", async ({ page }) => {
    const late = gate();
    let older: Request | undefined;
    await page.route("**/api/search", (route) => {
      const { query } = route.request().postDataJSON();
      if (query !== "Kölner D") return places(route, [ZOO]);
      older = route.request();
      return places(route, [DOM], late.opened);
    });
    await openPage(page);
    const search = page.getByRole("searchbox", { name: "Wohin?" });
    await search.fill("Kölner D");
    await expect(page.getByText("Suche …")).toBeVisible();
    await search.fill("Kölner Z");
    await expect(page.getByRole("button", { name: /Kölner Zoo/ })).toBeVisible();
    await letLateAnswerIn(page, older!, late.open);
    await expect(page.getByRole("button", { name: /Kölner Dom/ })).toHaveCount(0);
    await expect(page.getByRole("button", { name: /Kölner Zoo/ })).toBeVisible();
  });

  test("says when nothing was found", async ({ page }) => {
    await page.route("**/api/search", (route) => places(route, []));
    await openPage(page);
    await page.getByRole("searchbox", { name: "Wohin?" }).fill("Xyzzy");
    await expect(page.getByText("Nichts gefunden zu „Xyzzy“.", { exact: false })).toBeVisible();
  });

  test("a slowed-down service names the wait, keeps the text, and the retry finds the place", async ({ page }) => {
    let calls = 0;
    await page.route("**/api/search", (route) => {
      calls++;
      if (calls === 1)
        return route.fulfill({
          status: 429,
          headers: { "Retry-After": "7" },
          contentType: "application/json",
          body: '{"error":"rate_limited"}',
        });
      return places(route, [DOM]);
    });
    await openPage(page);
    const search = page.getByRole("searchbox", { name: "Wohin?" });
    await search.fill("Kölner Dom");
    await expect(page.getByText(/bitte in 7 Sekunden erneut versuchen/)).toBeVisible();
    await expect(search).toHaveValue("Kölner Dom");
    await page.getByRole("button", { name: "Erneut versuchen" }).click();
    await expect(page.getByRole("button", { name: /Kölner Dom/ })).toBeVisible();
  });

  test("maintenance and a broken connection are explained, not shown as no hits", async ({ page }) => {
    await page.route("**/api/search", (route) =>
      route.fulfill({ status: 503, contentType: "application/json", body: '{"error":"maintenance"}' }),
    );
    await openPage(page);
    const search = page.getByRole("searchbox", { name: "Wohin?" });
    await search.fill("Kölner Dom");
    await expect(page.getByText(/auf neue Karten- und Fahrplandaten umgestellt/)).toBeVisible();

    await page.unroute("**/api/search");
    await page.route("**/api/search", (route) => route.abort("internetdisconnected"));
    await search.fill("Kölner Zoo");
    await expect(page.getByText(/Keine Verbindung zum eigenen Suchdienst/)).toBeVisible();
    await expect(page.getByText(/Nichts gefunden/)).toHaveCount(0);
  });

  test("goes through the proxy to the gateway", async ({ page }) => {
    await openPage(page);
    // The stub gateway (tests/edge.Caddyfile) answers /search with one place.
    await page.getByRole("searchbox", { name: "Wohin?" }).fill("Stub");
    await expect(page.getByRole("button", { name: /Stub-Ort/ })).toBeVisible();
  });
});

test.describe("own position", () => {
  test.use({ geolocation: { latitude: 50.7374, longitude: 7.0982, accuracy: 30 }, permissions: ["geolocation"] });

  test("is only asked for after the click, then centres the map and ranks search near it", async ({ page }) => {
    await page.addInitScript(() => {
      const original = navigator.geolocation.watchPosition.bind(navigator.geolocation);
      (window as unknown as { watches: number }).watches = 0;
      navigator.geolocation.watchPosition = (...args: Parameters<Geolocation["watchPosition"]>) => {
        (window as unknown as { watches: number }).watches++;
        return original(...args);
      };
    });
    const bodies: { near?: { lat: number; lon: number } }[] = [];
    await page.route("**/api/search", (route) => {
      bodies.push(route.request().postDataJSON());
      return places(route, [DOM]);
    });
    await openPage(page);
    expect(await page.evaluate(() => (window as unknown as { watches: number }).watches)).toBe(0);

    await page.getByRole("button", { name: "Mein Standort" }).click();
    await expect
      .poll(async () => {
        const view = await mapState(page);
        return !view.moving && Math.abs(view.lat - 50.7374) < 0.001 && Math.abs(view.lon - 7.0982) < 0.001;
      })
      .toBe(true);
    expect((await mapState(page)).zoom).toBeGreaterThanOrEqual(15);

    await page.getByRole("searchbox", { name: "Wohin?" }).fill("Kölner");
    await expect(page.getByRole("button", { name: /Kölner Dom/ })).toBeVisible();
    expect(bodies[0].near).toEqual({ lat: 50.7374, lon: 7.0982 });
  });
});

// --- First view -------------------------------------------------------------------------------------------------
// Public places only: Berlin's centre stands in for the city of the connection, Bonn's main station for a position.

const near = (view: { lat: number; lon: number }, lat: number, lon: number) =>
  Math.abs(view.lat - lat) < 0.001 && Math.abs(view.lon - lon) < 0.001;

test.describe("first view without the own position", () => {
  test.use({ permissions: [] });

  test("opens on the city the own service finds for the connection and names DB-IP", async ({ page }) => {
    await page.route("**/api/locate", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ place: { lat: 52.52, lon: 13.4 } }) }),
    );
    await openPage(page);
    await expect
      .poll(async () => {
        const view = await mapState(page);
        return near(view, 52.52, 13.4) && Math.abs(view.zoom - 11) < 0.01;
      })
      .toBe(true);
    await expect(page.locator(".maplibregl-ctrl-attrib")).toContainText("IP Geolocation by DB-IP");
  });

  test("stays where it starts when the service cannot say, and where the person moved it when the answer comes late", async ({ page }) => {
    let answer: (() => void) | null = null;
    const asked = new Promise<void>((resolve) => {
      void page.route("**/api/locate", (route) => {
        resolve();
        answer = () =>
          void route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ place: { lat: 52.52, lon: 13.4 } }) });
      });
    });
    await openPage(page);
    await asked;
    const before = await settled(page);
    await page.mouse.move(900, 400);
    await page.mouse.down();
    await page.mouse.move(700, 350, { steps: 8 });
    await page.mouse.up();
    const moved = await settled(page);
    expect(near(moved, before.lat, before.lon)).toBe(false);
    const answered = page.waitForResponse("**/api/locate");
    answer!();
    await answered;
    // The page reads the answer right after it came; two frames later it has been handled.
    await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
    const after = await settled(page);
    expect(near(after, moved.lat, moved.lon)).toBe(true);
    await expect(page.locator(".maplibregl-ctrl-attrib")).not.toContainText("DB-IP");
  });

  test("keeps the default view when the service has no place", async ({ page }) => {
    await page.route("**/api/locate", (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ place: null }) }),
    );
    const answered = page.waitForResponse("**/api/locate");
    await openPage(page);
    await answered;
    const view = await settled(page);
    expect(near(view, 50.94, 6.96) && Math.abs(view.zoom - 12.4) < 0.01).toBe(true);
  });
});

test.describe("first view with the own position allowed before", () => {
  test.use({ geolocation: { latitude: 50.7323, longitude: 7.0982, accuracy: 30 }, permissions: ["geolocation"] });

  test("opens at the position at street level without asking the service", async ({ page }) => {
    const locates: string[] = [];
    page.on("request", (request) => {
      if (request.url().endsWith("/api/locate")) locates.push(request.url());
    });
    await openPage(page);
    await expect
      .poll(async () => {
        const view = await mapState(page);
        return near(view, 50.7323, 7.0982) && view.zoom >= 15;
      })
      .toBe(true);
    expect(locates).toEqual([]);
  });
});

test.describe("own position refused", () => {
  test.use({ permissions: [] });

  test("explains how to continue without it", async ({ page }) => {
    await openPage(page);
    await page.getByRole("button", { name: "Mein Standort" }).click();
    await expect(page.getByRole("alert")).toContainText("nicht freigegeben");
  });
});

// --- Bicycle route ----------------------------------------------------------------------------------------------

const ROUTE = {
  coordinates: [
    [6.9739, 50.9584],
    [6.965, 50.95],
    [6.96, 50.945],
    [6.9583, 50.9413],
  ],
  meters: 3412,
  seconds: 721,
  steps: [
    { turn: "DEPART", street: "Riehler Straße", at: [6.9739, 50.9584], meters: 1250 },
    { turn: "LEFT", street: "Turiner Straße", at: [6.965, 50.95], meters: 980 },
    { turn: "ROUNDABOUT", street: "Domkloster", exit: "2", at: [6.96, 50.945], meters: 60 },
  ],
};

interface RouteBody {
  start: { lat: number; lon: number };
  destination: { lat: number; lon: number };
}

/** Answers POST /api/route with [answer] for each request and keeps what the page sent; an answer with [until] waits for it. */
async function routes(
  page: Page,
  answer: (
    body: RouteBody,
    call: number,
    request: Request,
  ) => { status?: number; body: unknown; headers?: Record<string, string>; until?: Promise<unknown> },
) {
  const bodies: RouteBody[] = [];
  await page.route("**/api/route", async (route) => {
    const body = route.request().postDataJSON() as RouteBody;
    bodies.push(body);
    const reply = answer(body, bodies.length, route.request());
    await reply.until;
    await route.fulfill({
      status: reply.status ?? 200,
      headers: reply.headers,
      contentType: "application/json",
      body: JSON.stringify(reply.body),
    });
  });
  return bodies;
}

async function searchPlaces(page: Page) {
  await page.route("**/api/search", (route) => {
    const { query } = route.request().postDataJSON();
    return places(route, /zoo/i.test(query) ? [ZOO] : [DOM]);
  });
}

/** The map's layers from bottom to top, with their type and source. */
const layerOrder = (page: Page) =>
  page.evaluate(() => {
    const map = (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map;
    return map
      .getStyle()
      .layers.map((layer) => ({ id: layer.id, type: layer.type, source: "source" in layer ? String(layer.source) : "" }));
  });

const routeDrawn = (page: Page) =>
  page.evaluate(() => {
    const map = (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map;
    return map.queryRenderedFeatures({ layers: ["route"] }).length > 0;
  });

/** Where start and destination are on the map, its size, and whatever part of the planning column lies over it. */
const layout = (page: Page, start: [number, number], destination: [number, number]) =>
  page.evaluate(
    ([a, b]) => {
      const map = (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map;
      const box = map.getContainer().getBoundingClientRect();
      const covering = [...document.querySelectorAll<HTMLElement>(".panel, .bar, .modes, .content")]
        .filter((element) => element.offsetParent !== null || getComputedStyle(element).position === "fixed")
        .map((element) => element.getBoundingClientRect())
        .filter(
          (r) =>
            r.width > 0 &&
            r.height > 0 &&
            r.left < box.right - 1 &&
            box.left < r.right - 1 &&
            r.top < box.bottom - 1 &&
            box.top < r.bottom - 1,
        )
        .map((r) => `${r.left},${r.top},${r.right},${r.bottom}`);
      return { points: [map.project(a), map.project(b)].map(({ x, y }) => ({ x, y })), width: box.width, height: box.height, covering };
    },
    [start, destination] as const,
  );

function inFreeView(view: Awaited<ReturnType<typeof layout>>) {
  // The map lies beside the column or between the bars, never under them, so a point on the map is a point in sight.
  expect(view.covering).toEqual([]);
  for (const point of view.points) {
    expect(point.x).toBeGreaterThan(0);
    expect(point.y).toBeGreaterThan(0);
    expect(point.x).toBeLessThan(view.width);
    expect(point.y).toBeLessThan(view.height);
  }
}

test.describe("bicycle route", () => {
  test("plans from a searched start to the destination, draws it and lists every turn", async ({ page }) => {
    await page.clock.setFixedTime(new Date("2026-11-26T13:00:00Z"));
    await searchPlaces(page);
    const bodies = await routes(page, () => ({ body: ROUTE }));
    await serveTiles(page);
    await openPage(page);

    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    expect(bodies).toEqual([]);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);

    // Both chosen: the fields give way to the header with the destination and "von …".
    await expect(page.locator("#route-title")).toHaveText("Kölner Dom");
    await expect(page.locator("#route-from")).toHaveText("von Kölner Zoo");
    await expect(page.getByRole("searchbox")).toHaveCount(0);
    const card = page.getByRole("region", { name: "Fahrradroute" });
    await expect(card).toContainText("13 Min.");
    // 14:00 in Köln plus 12 minutes.
    await expect(card).toContainText("3,4 km · Ankunft ca. 14:12");
    await expect(card.getByRole("list", { name: "Abbiegungen" }).getByRole("listitem")).toHaveText([
      /^Los auf Riehler Straße\s*1,3\u00A0km$/,
      /^Links abbiegen auf Turiner Straße\s*1,0\u00A0km$/,
      /^Im Kreisverkehr 2\. Ausfahrt auf Domkloster\s*60\u00A0m$/,
      /^Ziel erreicht$/,
    ]);
    expect(bodies).toEqual([{ start: { lat: ZOO.lat, lon: ZOO.lon }, destination: { lat: DOM.lat, lon: DOM.lon } }]);

    await expect.poll(() => routeDrawn(page)).toBe(true);
    await settled(page);
    await expect.poll(() => renderedEndpoints(page)).toEqual(["destination", "start"]);
    inFreeView(await layout(page, [ZOO.lon, ZOO.lat], [DOM.lon, DOM.lat]));
    // The route lies below the map's names, so it cuts no letters out of them; start and destination lie above them, and the
    // names keep out of their way.
    const order = await layerOrder(page);
    const firstName = order.findIndex((layer) => layer.type === "symbol" && layer.source === "world");
    for (const id of ["route-casing", "route", "route-walk", "transfer-edge", "transfer", "stops-ridden"]) {
      expect(
        order.findIndex((layer) => layer.id === id),
        id,
      ).toBeLessThan(firstName);
    }
    const lastOfTheMap = order.map((layer) => layer.source).lastIndexOf("world");
    for (const id of ["endpoints", "endpoints-room", "position", "position-room"]) {
      expect(
        order.findIndex((layer) => layer.id === id),
        id,
      ).toBeGreaterThan(lastOfTheMap);
    }

    // A turn in the list shows its place on the map.
    await card.getByRole("button", { name: /Links abbiegen/ }).click();
    const view = await settled(page);
    expect(view.lat).toBeCloseTo(50.95, 3);
    expect(view.lon).toBeCloseTo(6.965, 3);
    expect(view.zoom).toBeGreaterThanOrEqual(17);
  });

  test("with reduced motion a turn in the list moves the map at once, without a flight", async ({ page }) => {
    await page.emulateMedia({ reducedMotion: "reduce" });
    await searchPlaces(page);
    await routes(page, () => ({ body: ROUTE }));
    await serveTiles(page);
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    const card = page.getByRole("region", { name: "Fahrradroute" });
    await expect(card.getByRole("button", { name: /Links abbiegen/ })).toBeVisible();
    await settled(page);

    // MapLibre turns every move not marked essential into a jump here; the page marks none, so the turn is there at once.
    await card.getByRole("button", { name: /Links abbiegen/ }).click();
    const view = await mapState(page);
    expect(view.moving).toBe(false);
    expect(view.lat).toBeCloseTo(50.95, 3);
    expect(view.lon).toBeCloseTo(6.965, 3);
  });

  test("by car the tab appears where the service plans cars, and the turns name the motorway signs", async ({ page }) => {
    await page.clock.setFixedTime(new Date("2026-11-26T21:00:00Z"));
    await page.route("**/api/status", (route) =>
      route.fulfill({
        contentType: "application/json",
        body: JSON.stringify({
          maintenance: false,
          realtime: false,
          release: {
            id: "r",
            planningAreas: { search: "Deutschland", bicycle: "Deutschland", car: "Deutschland", transit: "Deutschland" },
          },
        }),
      }),
    );
    await searchPlaces(page);
    const bodies = await routes(page, (body) => ({
      body:
        (body as RouteBody & { mode?: string }).mode === "car"
          ? {
              coordinates: ROUTE.coordinates,
              meters: 553400,
              seconds: 18834,
              steps: [
                { turn: "DEPART", street: null, ref: "A 59", at: [6.9739, 50.9584], meters: 9000 },
                {
                  turn: "KEEP_RIGHT",
                  street: null,
                  at: [6.965, 50.95],
                  meters: 540000,
                  ref: "A 560",
                  towards: "Köln, Frankfurt am Main, Siegburg, Sankt Augustin",
                  towardsRef: "A 3",
                  junction: "Kreuz Bonn/Siegburg",
                },
                { turn: "KEEP_LEFT", street: null, at: [6.96, 50.945], meters: 4000, towards: "Wörnitz; Weltringen", junction: "Wörnitz" },
              ],
            }
          : ROUTE,
    }));
    await serveTiles(page);
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toContainText("13 Min.");

    await page.getByRole("tab", { name: /^Auto/ }).click();
    await expect(page.getByRole("tab", { name: /^Auto/ })).toHaveAttribute("aria-selected", "true");
    const card = page.getByRole("region", { name: "Autoroute" });
    await expect(card).toContainText("5 Std. 14 Min.");
    // 22:00 in Köln plus 5 hours 14 minutes ends the next day.
    await expect(card).toContainText("553,4 km · Ankunft ca. 03:13 (+1)");
    await expect(card.getByRole("list", { name: "Abbiegungen" }).getByRole("listitem")).toHaveText([
      /^Los auf die A 59\s*9,0\u00A0km$/,
      /^Rechts halten auf die A 3 Richtung Köln, Frankfurt am Main, Siegburg – Kreuz Bonn\/Siegburg\s*540,0\u00A0km$/,
      /^Links halten Richtung Wörnitz, Weltringen – Ausfahrt Wörnitz\s*4,0\u00A0km$/,
      /^Ziel erreicht$/,
    ]);
    await expect(page.locator("#footnote")).toHaveText(
      "Entfernung und Fahrzeit sind Schätzungen, ohne aktuelle Verkehrslage, Staus und Baustellen.",
    );
    expect(bodies.map((body) => (body as RouteBody & { mode?: string }).mode ?? "bicycle")).toEqual(["bicycle", "car"]);
    await expect.poll(() => routeDrawn(page)).toBe(true);

    // The arrows move on in the order Öffis, Rad, Auto and wrap around.
    await page.getByRole("tab", { name: /^Auto/ }).press("ArrowRight");
    await expect(page.getByRole("tab", { name: /^Öffis/ })).toHaveAttribute("aria-selected", "true");
  });

  test("without a car area the service plans no cars and the page offers none", async ({ page }) => {
    await searchPlaces(page);
    await routes(page, () => ({ body: ROUTE }));
    await serveTiles(page);
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toContainText("13 Min.");
    await expect(page.locator("[role=tab] .name").filter({ visible: true })).toHaveText(["Öffis", "Rad"]);
  });

  test("a click on the map sets the start, the next one a new destination", async ({ page }) => {
    await searchPlaces(page);
    const bodies = await routes(page, () => ({ body: ROUTE }));
    await serveTiles(page);
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await settled(page);

    // A point of the page on the map, which begins beside the column.
    const at = async (x: number, y: number) =>
      page.evaluate(
        ([px, py]) => {
          const map = (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map;
          const box = map.getContainer().getBoundingClientRect();
          return map.unproject([px - box.left, py - box.top]);
        },
        [x, y] as const,
      );
    const first = await at(900, 300);
    await page.mouse.click(900, 300);
    await expect.poll(() => bodies.length).toBe(1);
    expect(bodies[0].start.lat).toBeCloseTo(first.lat, 5);
    expect(bodies[0].start.lon).toBeCloseTo(first.lng, 5);
    expect(bodies[0].destination).toEqual({ lat: DOM.lat, lon: DOM.lon });
    await expect(page.locator("#route-from")).toHaveText(/^von Kartenpunkt\u00A0· 50\.\d{4}, 6\.\d{4}$/);
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toBeVisible();

    await settled(page);
    const second = await at(1000, 600);
    await page.mouse.click(1000, 600);
    await expect.poll(() => bodies.length).toBe(2);
    expect(bodies[1].start).toEqual(bodies[0].start);
    expect(bodies[1].destination.lat).toBeCloseTo(second.lat, 5);
    expect(bodies[1].destination.lon).toBeCloseTo(second.lng, 5);
    await expect(page.locator("#route-title")).toHaveText(/^Kartenpunkt\u00A0· /);
  });

  test("frames both chosen points even where the route begins away from them", async ({ page }) => {
    // GraphHopper starts and ends on the nearest way; here that lies a few hundred metres from both chosen places.
    const beside = {
      ...ROUTE,
      coordinates: [
        [6.968, 50.955],
        [6.965, 50.95],
        [6.961, 50.944],
      ],
    };
    await searchPlaces(page);
    await routes(page, () => ({ body: beside }));
    await serveTiles(page);
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await expect.poll(() => routeDrawn(page)).toBe(true);
    await settled(page);
    const view = await layout(page, [ZOO.lon, ZOO.lat], [DOM.lon, DOM.lat]);
    inFreeView(view);
    // Not squeezed against the edge either.
    for (const point of view.points) {
      expect(point.y).toBeGreaterThanOrEqual(30);
      expect(point.y).toBeLessThanOrEqual(view.height - 40);
    }
  });

  test("only the newest start counts when an older answer arrives late", async ({ page }) => {
    await searchPlaces(page);
    const late = gate();
    let older: Request | undefined;
    await routes(page, (_, call, request) => {
      if (call !== 1) return { body: ROUTE };
      older = request;
      return { body: { ...ROUTE, seconds: 60 }, until: late.opened };
    });
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await page.mouse.click(900, 300);
    await expect(page.getByText("Route wird berechnet …")).toBeVisible();
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    const card = page.getByRole("region", { name: "Fahrradroute" });
    await expect(card).toContainText("13 Min.");
    await letLateAnswerIn(page, older!, late.open);
    await expect(card).toContainText("13 Min.");
    await expect(card).not.toContainText("1 Min.");
  });

  test("closing the route clears line, points and fields", async ({ page }) => {
    await searchPlaces(page);
    await routes(page, () => ({ body: ROUTE }));
    await serveTiles(page);
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await expect.poll(() => routeDrawn(page)).toBe(true);

    await page.getByRole("button", { name: "Route schließen" }).click();
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toBeHidden();
    await expect(page.getByRole("searchbox", { name: "Start" })).toBeHidden();
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toHaveValue("");
    await expect.poll(() => routeDrawn(page)).toBe(false);
    await expect.poll(() => renderedEndpoints(page)).toEqual([]);
  });

  test("after closing the route the modes show no durations of the old one", async ({ page }) => {
    await searchPlaces(page);
    await routes(page, () => ({ body: ROUTE }));
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    const bicycle = page.getByRole("tab", { name: /^Rad/ });
    await expect(bicycle).toHaveText("Rad13 Min. 13 Minuten");

    await page.getByRole("button", { name: "Route schließen" }).click();
    // Only a destination: the modes are shown again, but without a start nothing is planned yet.
    await choose(page, "Wohin?", "Kölner Zoo", /Kölner Zoo/);
    await expect(page.getByRole("searchbox", { name: "Start" })).toBeVisible();
    await expect(bicycle).toBeVisible();
    for (const name of ["Öffis", "Rad"]) await expect(page.getByRole("tab", { name: new RegExp(`^${name}`) })).toHaveText(name);
    await expect(page.getByRole("tab", { name: /^Öffis/ })).toHaveAccessibleDescription("Bus und Bahn");
  });

  test("explains a destination outside the area and lets the next click replace it", async ({ page }) => {
    await searchPlaces(page);
    const bodies = await routes(page, (_, call) =>
      call === 1 ? { status: 422, body: { error: "outside_area", points: ["destination"], area: "Deutschland" } } : { body: ROUTE },
    );
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await expect(
      page.getByText(
        "Das Ziel liegt außerhalb des Gebiets Deutschland, in dem der eigene Dienst bisher Fahrradrouten planen kann. Ziel im Planungsgebiet suchen oder auf der Karte antippen.",
      ),
    ).toBeVisible();
    // Asking again unchanged cannot help.
    await expect(page.getByRole("button", { name: "Erneut versuchen" })).toHaveCount(0);

    await settled(page);
    await page.mouse.click(900, 400);
    await expect.poll(() => bodies.length).toBe(2);
    expect(bodies[1].start).toEqual({ lat: ZOO.lat, lon: ZOO.lon });
    expect(bodies[1].destination).not.toEqual({ lat: DOM.lat, lon: DOM.lon });
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toContainText("13 Min.");
  });

  test("says when there is no route, and that a start outside the area is the start's problem", async ({ page }) => {
    await searchPlaces(page);
    await routes(page, (_, call) =>
      call === 1 ? { status: 422, body: { error: "no_route" } } : { status: 422, body: { error: "outside_area", points: ["start"] } },
    );
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await expect(
      page.getByText("Für diese Punkte wurde keine Fahrradroute gefunden. Start oder Ziel an einer anderen Stelle wählen."),
    ).toBeVisible();
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await expect(
      page.getByText(/^Der Start liegt außerhalb des Gebiets, in dem der eigene Dienst bisher Fahrradrouten planen kann\./),
    ).toBeVisible();
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toBeHidden();
  });

  test("a slowed-down, switching or broken service is explained and the retry plans the route", async ({ page }) => {
    await searchPlaces(page);
    await routes(page, (_, call) =>
      call === 1
        ? { status: 429, headers: { "Retry-After": "3" }, body: { error: "rate_limited" } }
        : call === 2
          ? { status: 503, body: { error: "maintenance" } }
          : call === 3
            ? { status: 502, body: { error: "upstream" } }
            : { body: ROUTE },
    );
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    const retry = page.getByRole("button", { name: "Erneut versuchen" });
    await expect(page.getByText(/bitte in 3 Sekunden erneut versuchen/)).toBeVisible();
    await retry.click();
    await expect(page.getByText(/auf neue Karten- und Fahrplandaten umgestellt/)).toBeVisible();
    await retry.click();
    await expect(page.getByText("Der eigene Routendienst ist gerade nicht verfügbar. Bitte erneut versuchen.")).toBeVisible();
    await retry.click();
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toContainText("13 Min.");
    await expect(retry).toHaveCount(0);
  });

  test("goes through the proxy to the gateway", async ({ page }) => {
    await openPage(page);
    // The stub gateway (tests/edge.Caddyfile) answers /search with one place and /route with a short route.
    await choose(page, "Wohin?", "Stub", /Stub-Ort/);
    await settled(page);
    await page.mouse.click(900, 400);
    const card = page.getByRole("region", { name: "Fahrradroute" });
    await expect(card).toContainText("10 Min.");
    await expect(card).toContainText("1,5 km");
    await expect(card.getByRole("listitem")).toHaveText([/^Los auf Stub-Weg/, /^Rechts abbiegen auf Stub-Straße/, /^Ziel erreicht$/]);
  });

  test("on a phone the route stays visible between the bars and the map buttons stay free", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await searchPlaces(page);
    await routes(page, () => ({ body: ROUTE }));
    await serveTiles(page);
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await choose(page, "Start", "Zoo", /Kölner Zoo/);
    await expect.poll(() => routeDrawn(page)).toBe(true);
    await settled(page);
    const view = await layout(page, [ZOO.lon, ZOO.lat], [DOM.lon, DOM.lat]);
    // As in the app: header on top, the route and the modes at the thumb, and at least half the screen for the map.
    expect(view.height).toBeGreaterThanOrEqual(844 * 0.45);
    inFreeView(view);
    const map = (await page.locator("#map").boundingBox())!;
    const zoomIn = (await page.getByRole("button", { name: "Zoom in", exact: true }).boundingBox())!;
    expect(zoomIn.y).toBeGreaterThan(map.y);
    expect(zoomIn.y + zoomIn.height).toBeLessThanOrEqual(map.y + map.height);
    const modes = (await page.getByRole("tablist", { name: "Verkehrsmittel" }).boundingBox())!;
    expect(modes.y + modes.height).toBeCloseTo(844, 0);
    // The last turn is reachable by scrolling the list.
    await page.getByRole("listitem").filter({ hasText: "Ziel erreicht" }).scrollIntoViewIfNeeded();
    await expect(page.getByRole("listitem").filter({ hasText: "Ziel erreicht" })).toBeInViewport();
  });
});

test.describe("bicycle route from the own position", () => {
  test.use({ geolocation: { latitude: 50.9584, longitude: 6.9739, accuracy: 30 }, permissions: ["geolocation"] });

  test("starts at the own position once it is allowed", async ({ page }) => {
    await searchPlaces(page);
    const bodies = await routes(page, () => ({ body: ROUTE }));
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    await expect(page.locator("#route-from")).toHaveText("von Mein Standort · ± 30 m");
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toContainText("13 Min.");
    expect(bodies).toEqual([{ start: { lat: 50.9584, lon: 6.9739 }, destination: { lat: DOM.lat, lon: DOM.lon } }]);
  });
});

test.describe("bicycle route without the own position", () => {
  test.use({ permissions: [] });

  test("explains a refused position and the map click still sets the start", async ({ page }) => {
    await searchPlaces(page);
    const bodies = await routes(page, () => ({ body: ROUTE }));
    await openPage(page);
    await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
    expect(bodies).toEqual([]);
    await page.getByRole("button", { name: "Mein Standort als Start" }).click();
    await expect(page.getByText(/^Standort nicht freigegeben\. Start suchen oder auf der Karte antippen/)).toBeVisible();
    await expect(page.getByRole("button", { name: "Mein Standort als Start" })).toBeEnabled();
    await settled(page);
    await page.mouse.click(900, 400);
    await expect.poll(() => bodies.length).toBe(1);
    await expect(page.locator("#route-from")).toHaveText(/^von Kartenpunkt/);
  });
});

test.describe("map data", () => {
  test("tiles that do not load are explained, and the notice goes once they load again", async ({ page }) => {
    let failing = true;
    await page.route(/\/api\/tiles\/(\d+)\/(\d+)\/(\d+)$/, (route) => {
      if (failing) return route.fulfill({ status: 503, body: "" });
      const [, z, x, y] = new URL(route.request().url()).pathname.match(/(\d+)\/(\d+)\/(\d+)$/)!.map(Number);
      return route.fulfill({ status: 200, contentType: "application/x-protobuf", body: tile(z, x, y) });
    });
    await openPage(page);
    const notice = page.getByText("Teile der Karte konnten nicht geladen werden.", { exact: false });
    await expect(notice).toBeVisible();
    // Search stays usable meanwhile.
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toBeEditable();

    failing = false;
    await page.evaluate(() =>
      (window as unknown as { quervia: { map: import("maplibre-gl").Map } }).quervia.map.jumpTo({ center: [6.9583, 50.9413], zoom: 12 }),
    );
    await expect(notice).toBeHidden();
  });

  // One change of the network while the script is on its way is enough: the browser drops the request, and never asks again.
  test("a map whose worker script did not load says so, tries again until it does, and then opens the link's route", async ({ page }) => {
    await serveTiles(page);
    await answerSearchAndRoute(page);
    let failing = true;
    let asked = 0;
    await page.route(/\/assets\/maplibre-gl-worker[^/]*$/, (route) => {
      asked++;
      return failing ? route.abort("connectionreset") : route.continue();
    });
    await page.goto("/route#from=50.9584%2C6.9739&fromName=K%C3%B6lner+Zoo&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=bicycle");
    const notice = page.getByText("Die Karte konnte nicht geladen werden", { exact: false });
    await expect(notice).toBeVisible();
    await expect(page.getByRole("searchbox", { name: "Wohin?" })).toBeEditable();
    // The first new attempt fails as well.
    await expect.poll(() => asked).toBeGreaterThan(1);

    failing = false;
    await mapReady(page);
    await expect(notice).toBeHidden();
    await expect(page.locator("#route-title")).toHaveText("Kölner Dom");
    await expect(page.getByRole("region", { name: "Fahrradroute" })).toContainText("12 Min.");
  });
});
