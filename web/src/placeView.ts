import type { PlaceDetails } from "./api";
import { el, icon } from "./dom";
import { type LocalTime, localTime, OpeningHours, openStateShort, openStateText, openWithoutWarning } from "./hours";
import { DOT, NBSP } from "./text";
import { wallOf } from "./transit";

/**
 * The place view's parts (as the app's PlaceSheet) and the planning's line to the destination's place:
 * opening hours with today's state, wheelchair access, phone and website, as far as OSM has them. Phone and website open only on
 * a click, in the phone or browser; the page itself still talks only to the own service.
 */

const clockIcon = () => icon(["circle", { cx: "12", cy: "12", r: "8.5" }], ["path", { d: "M12 7.5V12l3 2" }]);
const wheelchairIcon = () =>
  icon(
    ["circle", { cx: "11", cy: "4.5", r: "1.6" }],
    ["path", { d: "M11 7.5v6h5l2.5 5M11 10.5h5" }],
    ["path", { d: "M8.4 11.3a5 5 0 1 0 6.8 6.2" }],
  );
const phoneIcon = () =>
  icon([
    "path",
    { d: "M5.5 4h3l1.6 4.2-2 1.3a11 11 0 0 0 5.4 5.4l1.3-2 4.2 1.6v3A1.6 1.6 0 0 1 17.4 19.1 14 14 0 0 1 4.9 6.6 1.6 1.6 0 0 1 5.5 4z" },
  ]);
const websiteIcon = () =>
  icon(
    ["circle", { cx: "12", cy: "12", r: "8.5" }],
    ["path", { d: "M3.5 12h17M12 3.5c2.4 2.4 3.5 5.2 3.5 8.5s-1.1 6.1-3.5 8.5c-2.4-2.4-3.5-5.2-3.5-8.5s1.1-6.1 3.5-8.5z" }],
  );

/** Now in Köln, whatever zone the browser is in. */
export function nowInKoeln(): LocalTime {
  const wall = wallOf(Date.now());
  return localTime(wall.date, wall.time);
}

/** The week's hours, today first and marked. */
function weekList(hours: OpeningHours, now: LocalTime): HTMLUListElement {
  const week = el("ul", "week");
  week.setAttribute("aria-label", "Öffnungszeiten");
  for (const day of hours.week(now.day)) {
    const item = el("li", day.today ? "today" : null, el("span", "days", day.days), " ", el("span", null, day.text));
    if (day.today) item.setAttribute("aria-current", "date");
    week.append(item);
  }
  return week;
}

/**
 * The opening hours: today's state ("Geöffnet · bis 18:00" in `live`, closed or closing soon in `warn`) and the week, today in
 * bold. Hours the app would not read either are shown as they are.
 */
export function hoursBlock(text: string, now: LocalTime): HTMLElement {
  const hours = OpeningHours.parse(text);
  const state = hours?.stateAt(now) ?? null;
  const column = el("div", "hours-text");
  if (state)
    column.append(
      el(
        "p",
        `open-state ${openWithoutWarning(state, now) ? "state-live" : "state-warn"}`,
        openStateText(state, now).replaceAll(" · ", DOT),
      ),
    );
  if (hours) {
    column.append(weekList(hours, now));
    if (hours.mentionsHolidays) column.append(el("p", "holiday-note", "An Feiertagen einzelner Bundesländer kann es abweichen."));
  } else {
    column.append(el("p", "hours-title", "Öffnungszeiten"), el("p", "hours-raw", text));
  }
  return el("div", "hours", clockIcon(), column);
}

/** Wheelchair access, phone and website in one rhythm, each row as high as a link's touch area. */
export function detailRows(details: PlaceDetails | undefined): HTMLLIElement[] {
  const rows: HTMLLIElement[] = [];
  if (details?.wheelchair) {
    const text =
      details.wheelchair === "yes"
        ? "Rollstuhlgerecht"
        : details.wheelchair === "limited"
          ? "Eingeschränkt rollstuhlgerecht"
          : "Nicht rollstuhlgerecht";
    rows.push(el("li", "wheelchair", wheelchairIcon(), el("span", null, text)));
  }
  if (details?.phone) {
    const link = el("a", null, phoneIcon(), el("span", null, details.phone));
    link.href = `tel:${details.phone.replace(/[^0-9+]/g, "")}`;
    rows.push(el("li", "phone", link));
  }
  if (details?.website) {
    let shown = details.website;
    try {
      shown = new URL(details.website).hostname.replace(/^www\./, "") || details.website;
    } catch {
      // Checked when it came in; shown as it is otherwise.
    }
    const link = el(
      "a",
      null,
      websiteIcon(),
      el("span", null, shown),
      el("span", "visually-hidden", " (Website, öffnet in einem neuen Tab)"),
    );
    link.href = details.website;
    link.target = "_blank";
    link.rel = "noopener noreferrer";
    rows.push(el("li", "website", link));
  }
  return rows;
}

/** The planning's line: "Geöffnet" in `live` and "bis 20:00", or "Geschlossen" in `warn` and "· öffnet um 08:00"; nothing without hours. */
export function lineState(hours: string | undefined, now: LocalTime): (Node | string)[] {
  const state = OpeningHours.parse(hours)?.stateAt(now);
  if (!state) return [];
  const [word, time] = openStateShort(state, now);
  return [
    el("strong", openWithoutWarning(state, now) ? "state-live" : "state-warn", word),
    ...(time ? [time.startsWith("· ") ? `${NBSP}${time}` : ` ${time}`] : []),
  ];
}
