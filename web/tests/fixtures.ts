import { createRequire } from "node:module";
import { expect, type Page, type Request, type Route } from "@playwright/test";
import type { Map as MapLibreMap } from "maplibre-gl";

export { at, leg, NOW, walk } from "./legs";

// What the browser tests share: places in the gateway's shape (backend/server.py), answers to the page's
// requests, and the steps a person takes on the page.

export const DOM = {
  name: "Kölner Dom",
  locality: "Altstadt-Nord, Köln",
  category: "tourism",
  type: "attraction",
  lat: 50.9413,
  lon: 6.9583,
};
export const ZOO = { name: "Kölner Zoo", locality: "Riehl, Köln", category: "tourism", type: "zoo", lat: 50.9584, lon: 6.9739 };
export const HBF = { name: "Köln Hauptbahnhof", locality: "Köln", category: "railway", type: "station", lat: 50.9429, lon: 6.9589 };

export function json(route: Route, body: unknown, status = 200, headers: Record<string, string> = {}) {
  return route.fulfill({ status, headers, contentType: "application/json", body: JSON.stringify(body) });
}

/**
 * Search finds the zoo, the main station or else the cathedral by the query's words; every bicycle route runs from the zoo
 * to the cathedral.
 */
export async function answerSearchAndRoute(page: Page, steps: unknown[] = []) {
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
      steps,
    }),
  );
}

/** The map's mark comes after MapLibre's workers, first tiles and first frame: page-load work, which takes longer than
 *  expect's 5 s on a busy machine. */
const MAP_READY_MS = 20_000;

export async function mapReady(page: Page) {
  const start = Date.now();
  try {
    await expect(page.locator("body")).toHaveAttribute("data-map", "ready", { timeout: MAP_READY_MS });
  } catch (error) {
    if (error instanceof Error) error.message += `\n\n${await mapEvidence(page)}`;
    throw error;
  }
  // In the run's output, so a first load that keeps getting slower shows before it reaches the budget.
  const took = Date.now() - start;
  if (took > 5_000) console.log(`map ready ${took} ms after the page opened (budget ${MAP_READY_MS} ms)`);
}

/** A page that hangs must not take the evidence with it: each part gets this long, within the rest of the test's own time. */
const EVIDENCE_MS = 2_000;

/** What explains a map that never became ready. Playwright and MapLibre keep all of it anyway, so a passing run pays nothing. */
async function mapEvidence(page: Page): Promise<string> {
  const within = <T>(part: Promise<T>) =>
    Promise.race([
      part.catch((error: Error) => `not available: ${error.message}`),
      new Promise<string>((resolve) => setTimeout(resolve, EVIDENCE_MS, `no answer within ${EVIDENCE_MS} ms`)),
    ]);
  const parts: [string, Promise<string[] | string>][] = [
    ["map", within(page.evaluate(mapState).then((state) => Object.entries(state).map(([name, value]) => `${name}: ${value}`)))],
    ["workers", within(Promise.resolve(page.workers().map((worker) => worker.url())))],
    ["page errors", within(page.pageErrors().then((errors) => errors.map((error) => error.stack ?? error.message)))],
    ["console", within(page.consoleMessages().then((messages) => messages.map((message) => `${message.type()}: ${message.text()}`)))],
    ["failed or pending requests", within(page.requests().then((requests) => requests.flatMap(unanswered)))],
  ];
  const told = await Promise.all(parts.map(async ([name, part]) => [name, await part] as const));
  return told
    .map(
      ([name, found]) =>
        `${name}:${
          [found]
            .flat()
            .map((line) => `\n  ${line}`)
            .join("") || " none"
        }`,
    )
    .join("\n");
}

function unanswered(request: Request): string[] {
  const response = request.existingResponse();
  const outcome = request.failure()?.errorText ?? (response ? (response.ok() ? null : response.status()) : "pending");
  return outcome === null ? [] : [`${outcome} ${request.method()} ${request.url()}`];
}

/** Runs in the page. */
async function mapState() {
  const { map } = (window as unknown as { quervia?: { map?: MapLibreMap } }).quervia ?? {};
  // Without frames MapLibre never draws, and never loads.
  const frame = await Promise.race([
    new Promise<string>((resolve) => requestAnimationFrame(() => resolve("drawn"))),
    new Promise<string>((resolve) => setTimeout(resolve, 1_000, "none within 1 s")),
  ]);
  const page = { document: document.readyState, visibility: document.visibilityState, online: navigator.onLine, frame };
  if (!map) return { ...page, map: "not created" };
  const canvas = map.getCanvas();
  return {
    ...page,
    canvas: `${canvas.width} x ${canvas.height}`,
    "WebGL context lost": canvas.getContext("webgl2")?.isContextLost() ?? "no context",
    loaded: map.loaded(),
    "style loaded": map.isStyleLoaded() ?? false,
    "sources still loading":
      Object.keys(map.getStyle()?.sources ?? {})
        .filter((id) => !map.isSourceLoaded(id))
        .join(", ") || "none",
    moving: map.isMoving(),
    message: document.getElementById("map-message")?.textContent || "none",
  };
}

export async function openPage(page: Page) {
  await page.goto("/karte");
  await mapReady(page);
}

export async function choose(page: Page, field: "Wohin?" | "Start", text: string, hit: RegExp) {
  // With both points chosen the header stands in for the fields; it opens them again.
  const header = page.getByRole("button", { name: /Start und Ziel ändern/ });
  if (await header.isVisible()) await header.click();
  await page.getByRole("searchbox", { name: field }).fill(text);
  await page.getByRole("list", { name: "Suchergebnisse" }).getByRole("button", { name: hit }).click();
}

/** Plans from the zoo to the cathedral: the destination first, then the start. */
export async function zooToDom(page: Page) {
  await choose(page, "Wohin?", "Kölner Dom", /Kölner Dom/);
  await choose(page, "Start", "Zoo", /Kölner Zoo/);
}

const AXE = createRequire(import.meta.url).resolve("axe-core/axe.min.js");

/**
 * axe-core's WCAG 2.1 A/AA rules on the page as it is; the map's own canvas is left to MapLibre. The page's
 * Content-Security-Policy forbids inline scripts and axe-core is injected as one: the test needs `bypassCSP`.
 */
export async function violations(page: Page) {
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

/** Doubles the text size and checks that nothing sticks out sideways on a phone. Fonts differ between machines (CI had
 *  wider ones than a Mac), so a narrower phone too. */
export async function expectNoSidewaysOverflowAtDoubleText(page: Page) {
  await page.evaluate(() => (document.documentElement.style.fontSize = "200%"));
  for (const width of [360, 280]) {
    await page.setViewportSize({ width, height: 740 });
    const widths = await page.evaluate(() => [document.documentElement.scrollWidth, document.documentElement.clientWidth]);
    expect(widths[0], `seitlich übersteht bei ${width} px`).toBeLessThanOrEqual(widths[1]);
  }
}
