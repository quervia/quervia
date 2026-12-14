import { expect, type Page, test } from "@playwright/test";
import { answerSearchAndRoute, at, DOM, json, NOW, openPage, violations, walk, zooToDom } from "./fixtures";

// Phase 4: keyboard, screen reader and a doubled text size, on a phone and a desktop.

// The page's own Content-Security-Policy forbids inline scripts; axe-core is injected as one (CSP itself: page.spec.ts).
test.use({ bypassCSP: true });

const FLORA = { name: "Köln Zoo/Flora", platform: null, id: "a" };
const HBF = { name: "Köln Hbf", platform: "2", id: "b" };
const CONNECTION = {
  departure: at(4),
  arrival: at(30),
  cancelled: false,
  legs: [
    walk(4, 8, { to: FLORA }),
    {
      ...walk(8, 20, { to: HBF }),
      mode: "TRAM",
      line: "18",
      headsign: "Bonn Hbf",
      from: FLORA,
      departureDelay: 0,
      arrivalDelay: 120,
      coordinates: [
        [6.968, 50.953],
        [6.959, 50.943],
      ],
      trip: "t18",
      serviceDate: "2026-11-26",
    },
    walk(20, 30),
  ],
};

async function setUp(page: Page) {
  await page.clock.setFixedTime(NOW);
  await answerSearchAndRoute(page, [{ turn: "LEFT", street: "Domstraße", at: [DOM.lon, DOM.lat], meters: 200 }]);
  await page.route("**/api/transit", (route) => json(route, { schedule: "realtime", connections: [CONNECTION] }));
  await openPage(page);
}

for (const scheme of ["light", "dark"] as const) {
  test.describe(`screen reader rules (${scheme})`, () => {
    test.use({ colorScheme: scheme });

    test("hold at the start, in the search, on a bicycle route, an open connection, sending to the app and the saved list", async ({
      page,
    }) => {
      await setUp(page);
      expect(await violations(page)).toEqual([]);
      await page.getByRole("searchbox", { name: "Wohin?" }).fill("Kölner Dom");
      await expect(page.getByRole("list", { name: "Suchergebnisse" })).toBeVisible();
      expect(await violations(page)).toEqual([]);
      await page.getByRole("list", { name: "Suchergebnisse" }).getByRole("button").first().click();
      await page.getByRole("searchbox", { name: "Start" }).fill("Zoo");
      await page
        .getByRole("list", { name: "Suchergebnisse" })
        .getByRole("button", { name: /Kölner Zoo/ })
        .click();
      await expect(page.getByRole("list", { name: "Abbiegungen" })).toBeVisible();
      expect(await violations(page)).toEqual([]);
      await page.getByRole("tab", { name: /^Öffis/ }).click();
      // The list with its line bands, one trip opened from it, and the travel time form.
      await expect(page.locator(".connection .band").first()).toBeVisible();
      expect(await violations(page)).toEqual([]);
      await page.locator(".connection button.row").first().click();
      await expect(page.getByRole("list", { name: "Verlauf" })).toBeVisible();
      expect(await violations(page)).toEqual([]);
      await page.locator(".trip-back").click();
      await page.getByRole("button", { name: /Reisezeit ändern/ }).click();
      await expect(page.getByRole("form", { name: "Reisezeit für ÖPNV" })).toBeVisible();
      expect(await violations(page)).toEqual([]);
      await page.getByRole("button", { name: "An die App senden" }).click();
      await expect(page.getByRole("region", { name: "Route an die App senden" })).toBeVisible();
      expect(await violations(page)).toEqual([]);
      // The start with its saved destinations.
      await page.getByRole("button", { name: "Route schließen" }).click();
      await expect(page.getByRole("region", { name: "Gespeicherte Ziele" })).toBeVisible();
      expect(await violations(page)).toEqual([]);
    });
  });
}

test("the whole route can be planned with the keyboard alone", async ({ page }) => {
  await setUp(page);
  await page.keyboard.press("Tab");
  await expect(page.getByRole("searchbox", { name: "Wohin?" })).toBeFocused();
  await page.keyboard.type("Kölner Dom");
  await page.keyboard.press("Enter");
  await expect(page.getByRole("list", { name: "Suchergebnisse" })).toBeVisible();
  await page.keyboard.press("ArrowDown");
  await page.keyboard.press("Enter");
  await page.getByRole("searchbox", { name: "Start" }).focus();
  await page.keyboard.type("Zoo");
  await page.keyboard.press("Enter");
  await expect(page.getByRole("list", { name: "Suchergebnisse" }).getByRole("button", { name: /Kölner Zoo/ })).toBeVisible();
  await page.keyboard.press("ArrowDown");
  await page.keyboard.press("Enter");
  await expect(page.getByRole("list", { name: "Abbiegungen" })).toBeVisible();

  // Tab reaches the chosen mode tab (only that one is in the Tab order), the arrows switch the mode.
  const tab = page.getByRole("tab", { name: /^Rad/ });
  await tab.focus();
  await page.keyboard.press("ArrowRight");
  await expect(page.getByRole("tab", { name: /^Öffis/ })).toBeFocused();
  await expect(page.getByRole("tab", { name: /^Öffis/ })).toHaveAttribute("aria-selected", "true");
  await expect(tab).toHaveAttribute("tabindex", "-1");
  const row = page.locator(".connection button.row").first();
  await row.focus();
  // Every focused control shows where the focus is.
  expect(await row.evaluate((element) => getComputedStyle(element).outlineStyle)).not.toBe("none");
  // Enter opens the trip and puts the focus on its way back; Escape returns to the same row.
  await page.keyboard.press("Enter");
  await expect(page.getByRole("list", { name: "Verlauf" })).toBeVisible();
  const back = page.locator(".trip-back");
  await expect(back).toBeFocused();
  expect(await back.evaluate((element) => getComputedStyle(element).outlineStyle)).not.toBe("none");
  await page.keyboard.press("Escape");
  await expect(page.getByRole("list", { name: "Verlauf" })).toBeHidden();
  await expect(row).toBeFocused();
});

/** Nothing sticks out sideways, no control's text is cut off inside it, and the hints cover nothing on the map. */
async function fits(page: Page) {
  return page.evaluate(() => {
    const width = document.documentElement.clientWidth;
    const overflowing = (element: HTMLElement) => {
      const box = element.getBoundingClientRect();
      const over = box.right > width + 1 || box.left < -1;
      const cut = element.scrollWidth > element.clientWidth + 1 && getComputedStyle(element).textOverflow !== "ellipsis";
      return [
        over ? `${element.id || element.className || element.tagName} reicht über den Rand` : null,
        cut && element.tagName !== "INPUT" ? `${element.id || element.textContent?.trim()} ist abgeschnitten` : null,
      ];
    };
    // The app hint and the legal links never cover the attribution or the map buttons.
    const covered = (hint: HTMLElement) => {
      const a = hint.getBoundingClientRect();
      return [...document.querySelectorAll<HTMLElement>(".maplibregl-ctrl-attrib, .maplibregl-ctrl-group, .locate")].map((other) => {
        const b = other.getBoundingClientRect();
        return a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
          ? `${hint.id} verdeckt ${other.className}`
          : null;
      });
    };
    const shown = (selector: string) =>
      [...document.querySelectorAll<HTMLElement>(selector)].filter((element) => element.offsetParent !== null);
    return [
      ...shown(".panel button, .panel input, .panel .message, .app-hint, .legal-links, .locate").flatMap(overflowing),
      ...shown(".app-hint, .legal-links").flatMap(covered),
    ].filter((problem) => problem !== null);
  });
}

for (const viewport of [
  { width: 390, height: 844 },
  { width: 1280, height: 800 },
]) {
  test(`at ${viewport.width} px with doubled text size everything stays readable and usable`, async ({ page }) => {
    await page.setViewportSize(viewport);
    await setUp(page);
    // A browser set to twice the text size: the page follows the browser's own size.
    await page.addStyleTag({ content: "html { font-size: 200% }" });
    expect(await page.evaluate(() => getComputedStyle(document.body).fontSize)).toBe("32px");
    expect(await fits(page)).toEqual([]);
    await zooToDom(page);
    await expect(page.getByRole("list", { name: "Abbiegungen" })).toBeVisible();
    expect(await fits(page)).toEqual([]);
    await page.getByRole("button", { name: "An die App senden" }).click();
    const copy = page.getByRole("button", { name: "Link kopieren" });
    await copy.scrollIntoViewIfNeeded();
    await expect(copy).toBeInViewport();
    expect(await fits(page)).toEqual([]);
    await page.getByRole("button", { name: "An die App senden" }).click();
    await page.getByRole("tab", { name: /^Öffis/ }).click();
    await expect(page.locator(".connection .band").first()).toBeVisible();
    expect(await fits(page)).toEqual([]);
    await page.locator(".connection button.row").first().click();
    await expect(page.getByRole("list", { name: "Verlauf" })).toBeVisible();
    expect(await fits(page)).toEqual([]);
    await page.locator(".trip-back").click();
    // The panel's own scrolling reaches its last control.
    const last = page.getByRole("button", { name: "Verbindungen aktualisieren" });
    await last.scrollIntoViewIfNeeded();
    await expect(last).toBeInViewport();
  });
}

test.describe("on a phone", () => {
  test.use({ viewport: { width: 390, height: 844 } });

  test("the legal links show while nothing is planned, clear of the map buttons and the attribution", async ({ page }) => {
    await setUp(page);
    // The app hint links to the download page, which keeps the tester password, so the public map leaves it out.
    await expect(page.getByText("Unterwegs mit Abbiegeansagen navigieren")).toBeHidden();
    const hint = page.locator("#legal-links");
    await expect(hint).toBeVisible();
    const box = (await hint.boundingBox())!;
    for (const other of [
      page.locator(".maplibregl-ctrl-attrib"),
      page.locator(".maplibregl-ctrl-group").first(),
      page.locator(".locate"),
    ]) {
      const them = (await other.boundingBox())!;
      const overlap =
        box.x < them.x + them.width && them.x < box.x + box.width && box.y < them.y + them.height && them.y < box.y + box.height;
      expect(overlap).toBe(false);
    }
    await zooToDom(page);
    await expect(hint).toBeHidden();
  });
});
