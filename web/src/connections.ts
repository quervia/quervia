import type { Connection, Leg, Rental } from "./api";
import { distanceLabel } from "./directions";
import { el, icon } from "./dom";
import { edged, lineColors } from "./lines";
import { DOT, NBSP } from "./text";
import {
  bandPieces,
  cancelled,
  clock,
  delayLabel,
  endangeredConnection,
  lastKnownNote,
  lineLabel,
  liveSummary,
  modeLabel,
  NO_LIVE,
  notKnown,
  onFoot,
  onStreet,
  punctuality,
  rented,
  rideMinutes,
  rides,
  stopLabel,
  transferAfter,
  transfers,
  wayNote,
} from "./transit";

const hidden = (text: string) => el("span", "visually-hidden", text);

/**
 * A line number on its line colours, as on the signs of a network diagram. The colours are set through the CSSOM,
 * which the content security policy allows; a light colour gets a fine edge on white, a nearly black one in the dark.
 */
export function linePill(leg: Leg, dark: boolean, className = "pill"): HTMLSpanElement {
  const colors = lineColors(leg);
  const pill = el("span", `${className}${edged(colors, dark) ? " edged" : ""}${leg.cancelled ? " gone" : ""}`, lineLabel(leg));
  pill.style.setProperty("background-color", colors.background);
  pill.style.setProperty("color", colors.content);
  return pill;
}

/** What the band shows, in words for screen readers: transfers, cycling and walking. */
function bandSummary(connection: Connection): string {
  const parts: string[] = [];
  const count = transfers(connection);
  if (rides(connection).length > 0) parts.push(count === 1 ? `1${NBSP}Umstieg` : `${count}${NBSP}Umstiege`);
  const bicycle = onFoot(connection, "BICYCLE");
  if (bicycle.meters > 0)
    parts.push(`${distanceLabel(bicycle.meters)} ${rented(connection) ? "Leihrad" : "Rad"} (${rideMinutes(bicycle.seconds)})`);
  const walk = onFoot(connection, "WALK");
  if (walk.meters > 0) parts.push(`${Math.round(walk.meters)}${NBSP}m Fußweg (${rideMinutes(walk.seconds)})`);
  return parts.join(DOT);
}

/**
 * The line band: each ride a pill in its line colours with its number, a cycled stretch an ink pill "Rad", walking a
 * dotted line; each as wide as its share of the time, a pill at least as wide as its number. The flex layout does what the app's
 * bandWidths does: shares by time, and a piece held at its minimum leaves the rest to the others.
 */
function lineBand(connection: Connection, dark: boolean): HTMLSpanElement {
  const band = el("span", "band");
  band.setAttribute("role", "img");
  band.setAttribute("aria-label", bandSummary(connection));
  const pieces = bandPieces(connection);
  const total = pieces.reduce((sum, piece) => sum + piece.seconds, 0);
  for (const { leg, seconds } of pieces) {
    const piece =
      leg === null
        ? el("span", "piece walk")
        : leg.mode === "BICYCLE"
          ? el("span", "piece pill cycle", "Rad")
          : linePill(leg, dark, "piece pill");
    piece.style.setProperty("flex-grow", String(total > 0 ? seconds : 1));
    band.append(piece);
  }
  return band;
}

export interface RowOptions {
  /** The requested time, so a planned date and a change of day stay visible. */
  reference: number | null;
  /** On a quiet tint: the row the map shows. */
  shown: boolean;
  /** Keeps the right column in every row once any row has live data, so all bands end at the same place. */
  liveColumn: boolean;
  /** Any row has live data, so the line below the list does not say for all of them that there are none. */
  live: boolean;
  dark: boolean;
  /** A quiet line below the band, such as the rental system a connection needs. */
  note?: string | null;
  open: () => void;
  /** The pointer or the keyboard is on the row: the map shows it. */
  point: (on: boolean) => void;
}

/** The times, struck through when the connection is cancelled, and the duration. */
function rowTop(connection: Connection, options: RowOptions, gone: boolean): HTMLElement {
  const times = `${clock(connection.departure, options.reference ?? undefined)} – ${clock(connection.arrival, options.reference ?? connection.departure)}`;
  const timeText = gone ? el("span", null, hidden("laut Fahrplan "), el("s", "times", times)) : el("span", "times", times);
  const duration = [rideMinutes((connection.arrival - connection.departure) / 1000), wayNote(connection)].filter(Boolean).join(DOT);
  return el("span", "top", timeText, el("span", "duration", duration));
}

/** The line band and, once any row has live data, how punctual it runs. */
function rowBottom(connection: Connection, options: RowOptions): HTMLElement {
  const bottom = el("span", "bottom", lineBand(connection, options.dark));
  if (options.liveColumn) {
    const state = punctuality(connection);
    const column = el("span", `punctuality${state?.late ? " late" : ""}`, state?.text ?? "");
    column.setAttribute("aria-hidden", "true");
    bottom.append(column);
  }
  return bottom;
}

/** Read out in full: which rides the live data cover, or which are cancelled; an endangered transfer; the caller's note. */
function rowNotes(connection: Connection, options: RowOptions, gone: boolean): HTMLElement[] {
  const notes: HTMLElement[] = [];
  const live = liveSummary(connection, options.reference ?? connection.departure);
  if (live) notes.push(gone ? el("span", "row-note warn", live) : hidden(` ${live}`));
  // Without live data for any connection the line below the list says so; read out it belongs to every row.
  if (notKnown(connection)) notes.push(options.live ? el("span", "row-note muted", NO_LIVE) : hidden(` ${NO_LIVE}`));
  const endangered = endangeredConnection(connection);
  if (endangered) notes.push(el("span", "row-note transfer", `Anschluss an ${lineLabel(endangered)} ist laut Live-Daten gefährdet.`));
  if (options.note) notes.push(el("span", "row-note muted", options.note));
  return notes;
}

/**
 * One connection in the list: the times and the duration, below them its line band and on the right how punctual it
 * runs. Rows are parted by fine lines, not drawn as cards. A click opens the connection as the trip.
 */
export function connectionRow(connection: Connection, options: RowOptions): HTMLLIElement {
  const gone = cancelled(connection);
  const item = el("li", `connection${gone ? " cancelled" : ""}${options.shown ? " shown" : ""}`);
  const button = el("button", "row", rowTop(connection, options, gone), rowBottom(connection, options));
  button.type = "button";
  button.append(...rowNotes(connection, options, gone));
  button.addEventListener("click", options.open);
  // Not "mouseenter": a late departure can push another row under a mouse that stands still, which must not mark it.
  button.addEventListener("mousemove", () => options.point(true));
  button.addEventListener("mouseleave", () => options.point(false));
  button.addEventListener("focus", () => options.point(true));
  button.addEventListener("blur", () => options.point(false));
  item.append(button);
  return item;
}

// --- The trip: the opened connection in the column ----------------------------------------------------------------------

type Rail = { kind: "ride"; color: string } | { kind: "walk" } | { kind: "cycle" } | null;
type Mark = "ring" | "end" | "cap-start" | "cap-mid" | "cap-end" | null;

/** The mark of a stop on the rail; a ring takes the colour of the ride it starts or ends. */
function stopMark(mark: NonNullable<Mark>, above: Rail, below: Rail): HTMLSpanElement {
  const dot = el("span", `stop-mark ${mark}`);
  const ring = mark !== "ring" ? null : below?.kind === "ride" ? below : above?.kind === "ride" ? above : null;
  if (ring) dot.style.setProperty("border-color", ring.color);
  return dot;
}

/** One row of the vertical line band: a time, the rail with its mark, and what happens there. */
function timelineRow(
  className: string,
  above: Rail,
  below: Rail,
  mark: Mark,
  when: Node | null,
  ...what: (Node | string | null)[]
): HTMLLIElement {
  const rail = el("span", "rail");
  for (const [side, piece] of [
    ["above", above],
    ["below", below],
  ] as const) {
    rail.classList.add(`${side}-${piece?.kind ?? "none"}`);
    if (piece?.kind === "ride") rail.style.setProperty(`--${side}`, piece.color);
  }
  if (mark) rail.append(stopMark(mark, above, below));
  rail.setAttribute("aria-hidden", "true");
  return el("li", className, el("span", "when", when), rail, el("span", "what", ...what));
}

/** The live time with the timetable time struck through below it when they differ; a cancelled ride keeps only the timetable time. */
function stopTime(time: number, delay: number | null, leg: Leg, day: number): HTMLElement {
  if (leg.cancelled) return el("span", null, hidden("laut Fahrplan "), el("s", null, clock(time, day)));
  const late = delay !== null ? delayLabel(delay) : null;
  const shown = el("span", null, el("strong", null, clock(time, day)));
  if (late && delay !== null) shown.append(el("s", "planned", hidden(" laut Fahrplan "), clock(time - delay * 1000, day)));
  return shown;
}

/** How a stop is reached in live data: late, on time, without live data, or cancelled. */
function stopState(delay: number | null, leg: Leg, connection: Connection): HTMLElement | null {
  if (leg.cancelled) return el("strong", "late", `${DOT}fällt aus${lastKnownNote([leg], connection.departure)}`);
  const late = delay !== null ? delayLabel(delay) : null;
  if (late) return el("strong", "late", `${DOT}${late}`);
  if (delay !== null) return el("span", "on-time", `${DOT}pünktlich`);
  return connection.live ? el("span", "muted", `${DOT}${NO_LIVE}`) : null;
}

/** A ride with a rental bicycle: where to pick it up and leave it, and the operator's own page. */
function rentalText(leg: Leg, rental: Rental, duration: string): (Node | string)[] {
  const system = rental.system ?? "Leihrad";
  const where = [
    rental.pickUp ? `an ${rental.pickUp} ausleihen` : "ausleihen",
    rental.dropOff
      ? `an ${rental.dropOff} zurückgeben`
      : rental.returnTo === "same_station"
        ? "an der Ausleihstation zurückgeben"
        : rental.returnTo === "station"
          ? "an einer Station zurückgeben"
          : "abstellen, wo es das System erlaubt",
  ].join(", ");
  const parts: (Node | string)[] = [
    el(
      "strong",
      null,
      `${rental.electric ? "Leih-E-Bike" : "Leihrad"} ${duration}${DOT}${distanceLabel(leg.meters)}${rental.dropOff ? ` zur Station ${rental.dropOff}` : ""}`,
    ),
    el("span", "muted small block", `${system}: ${where}`),
  ];
  if (rental.link) {
    const link = el("a", "rental-link", `${system} öffnen`);
    link.href = rental.link;
    link.target = "_blank";
    link.rel = "noopener noreferrer";
    parts.push(link);
  }
  return parts;
}

export interface TripOptions {
  reference: number | null;
  dark: boolean;
  startName: string;
  destinationName: string;
  /** Rides whose passed stops are shown, by their index in the connection's legs; kept across live refreshes. */
  openStops: Set<number>;
  back: () => void;
}

const railOf = (leg: Leg | undefined): Rail =>
  !leg
    ? null
    : leg.mode === "WALK"
      ? { kind: "walk" }
      : leg.mode === "BICYCLE"
        ? { kind: "cycle" }
        : { kind: "ride", color: lineColors(leg).background };

/** First line and direction of a trip, or how a trip without rides is travelled. */
function tripFirstLine(connection: Connection, first: Leg | null): string | null {
  if (!first) return wayNote(connection);
  const vehicle = modeLabel(first.mode);
  const line = lineLabel(first);
  return [line === vehicle ? vehicle : `${vehicle} ${line}`, first.headsign ? `Richtung ${first.headsign}` : null]
    .filter(Boolean)
    .join(DOT);
}

/** How the whole connection runs: cancelled, late or on time, or that it is not known; bold where it is worse than planned. */
function tripState(connection: Connection, day: number): HTMLElement | string | null {
  if (cancelled(connection)) return el("strong", null, liveSummary(connection, day));
  const state = punctuality(connection);
  if (!state) return notKnown(connection) ? NO_LIVE : null;
  const text = `${state.text}${state.partly}`;
  return state.late ? el("strong", null, text) : text;
}

/** Boarding stop, transfer count, bike note and live state joined with non-breaking dots. */
function tripSummary(connection: Connection, first: Leg | null, day: number): HTMLElement | null {
  const count = transfers(connection);
  const transferText = count === 0 ? null : count === 1 ? `1${NBSP}Umstieg` : `${count}${NBSP}Umstiege`;
  const parts = [
    first?.from ? `ab ${stopLabel(first.from, first.mode)}` : null,
    transferText,
    first ? wayNote(connection) : null,
    tripState(connection, day),
  ].filter((part): part is string | HTMLElement => part !== null);
  if (parts.length === 0) return null;
  const summary = el("p", "trip-summary");
  parts.forEach((part, index) => {
    if (index > 0) summary.append(DOT);
    summary.append(part);
  });
  return summary;
}

/**
 * The head in the colour of the first line (or the banner without a ride): times large with the duration at the right,
 * then the first line with its direction, then where it leaves from, transfers and how punctual it runs.
 */
function tripHead(connection: Connection, options: TripOptions): HTMLElement {
  const first = rides(connection)[0] ?? null;
  const head = el("div", "trip-head");
  if (first) {
    const colors = lineColors(first);
    head.style.setProperty("background-color", colors.background);
    head.style.setProperty("color", colors.content);
    if (edged(colors, options.dark)) head.classList.add("edged");
  } else {
    head.classList.add("ink");
  }
  const gone = cancelled(connection);
  const times = `${clock(connection.departure, options.reference ?? undefined)} – ${clock(connection.arrival, options.reference ?? connection.departure)}`;
  const duration = rideMinutes((connection.arrival - connection.departure) / 1000);
  const title = el(
    "h2",
    null,
    el("span", "trip-times", gone ? hidden("laut Fahrplan ") : null, gone ? el("s", null, times) : times),
    " ",
    el("span", "trip-duration", gone ? el("s", null, duration) : duration),
  );
  title.id = "trip-title";
  head.append(title);
  const ride = tripFirstLine(connection, first);
  if (ride) head.append(el("p", "trip-line", ride));
  const summary = tripSummary(connection, first, options.reference ?? connection.departure);
  if (summary) head.append(summary);
  return head;
}

/**
 * Transfers: two rides with only walking between them. Their walks become the middle of a capsule that joins both stops.
 * [after] marks the ride a capsule starts after, [inside] the walks within one, [before] the ride it ends at.
 */
function capsules(legs: Leg[]) {
  const nextRide = (index: number) => legs.findIndex((other, i) => i > index && !onStreet(other));
  const after = legs.map((leg, index) => {
    const next = nextRide(index);
    return !onStreet(leg) && next > 0 && legs.slice(index + 1, next).every((other) => other.mode === "WALK");
  });
  const inside = legs.map((_, index) => after.some((capsule, ride) => capsule && ride < index && index < nextRide(ride)));
  const before = legs.map((_, index) => after.some((capsule, ride) => capsule && nextRide(ride) === index));
  return { nextRide, after, inside, before };
}

/** What the trip's rows need besides the leg itself. */
interface Timeline {
  connection: Connection;
  options: TripOptions;
  /** The day the times are counted from, so a ride after midnight says "(+1)". */
  day: number;
  capsules: ReturnType<typeof capsules>;
  /** The ride whose connection the live data say is endangered. */
  endangered: Leg | null;
}

/** A walk, a ride by bicycle or with a rental bicycle: one row between the stops. */
function streetRow(leg: Leg, index: number, trip: Timeline): HTMLLIElement {
  const after = trip.connection.legs[index + 1];
  const duration = rideMinutes((leg.arrival - leg.departure) / 1000);
  const between = (...what: (Node | string | null)[]) => timelineRow("between", railOf(leg), railOf(leg), null, null, ...what);
  if (leg.rental) return between(...rentalText(leg, leg.rental, duration));
  if (leg.mode === "BICYCLE") {
    return between(
      el("strong", null, `Rad ${duration}${DOT}${distanceLabel(leg.meters)}`),
      // The bicycle stays where the ride after it starts; the planner knows no parkings, so none is named.
      rides(trip.connection).length > 0 && after ? el("span", "muted small block", "Rad an der Haltestelle abstellen") : null,
    );
  }
  const pickUp = after?.rental ?? null;
  const to = pickUp ? (pickUp.pickUp ? ` zur Leihradstation ${pickUp.pickUp}` : " zum Leihrad") : "";
  return between(el("span", "muted", `Fußweg ${duration}${DOT}${Math.round(leg.meters)}${NBSP}m${to}`));
}

/** The stops a ride passes, behind a button that shows or hides them; kept open across live refreshes. */
function passedStops(leg: Leg, index: number, trip: Timeline): (Node | string)[] {
  const { openStops } = trip.options;
  const open = openStops.has(index);
  const list = el(
    "ol",
    "passed",
    ...leg.stops.map((stop) => el("li", null, el("span", "passed-time", clock(stop.arrival, trip.day)), ` ${stop.name ?? "Halt"}`)),
  );
  list.setAttribute("aria-label", "Zwischenhalte");
  list.hidden = !open;
  const toggle = el(
    "button",
    "link stops-toggle",
    leg.stops.length === 1 ? `1${NBSP}Zwischenhalt` : `${leg.stops.length}${NBSP}Zwischenhalte`,
  );
  toggle.type = "button";
  toggle.setAttribute("aria-expanded", String(open));
  toggle.addEventListener("click", () => {
    const now = !openStops.has(index);
    if (now) openStops.add(index);
    else openStops.delete(index);
    list.hidden = !now;
    toggle.setAttribute("aria-expanded", String(now));
  });
  return [DOT, toggle, list];
}

/** The transfer after a ride: its time, the walk within it, and whether the live data endanger it. */
function transferRow(leg: Leg, index: number, trip: Timeline): HTMLLIElement | null {
  const transfer = transferAfter(trip.connection, leg);
  if (!transfer) return null;
  const legs = trip.connection.legs;
  const next = trip.capsules.nextRide(index);
  const walked = legs.slice(index + 1, next).reduce((sum, other) => sum + other.meters, 0);
  const walk = transfer.walkSeconds > 0 ? `, davon ${rideMinutes(transfer.walkSeconds)} Fußweg${DOT}${Math.round(walked)}${NBSP}m` : "";
  const tight = trip.endangered === legs[next];
  return timelineRow(
    `between transfer${tight ? " tight" : ""}`,
    { kind: "walk" },
    { kind: "walk" },
    "cap-mid",
    null,
    el("span", null, `Umstieg${transfer.at ? ` in ${transfer.at.name}` : ""}: ${rideMinutes(transfer.seconds)}${walk}`),
    tight ? el("strong", "block", "Anschluss laut Live-Daten gefährdet") : null,
  );
}

/** A ride: where to board with line and direction, the ride with its passed stops, where to alight, and the transfer after it. */
function rideRows(leg: Leg, index: number, trip: Timeline): HTMLLIElement[] {
  const { connection, options, day } = trip;
  const before = connection.legs[index - 1];
  const after = connection.legs[index + 1];
  const capsuleBefore = trip.capsules.before[index];
  const capsuleAfter = trip.capsules.after[index];
  const rail = railOf(leg);
  const vehicle = modeLabel(leg.mode);
  const duration = rideMinutes((leg.arrival - leg.departure) / 1000);
  const board = timelineRow(
    "stop board",
    capsuleBefore ? { kind: "walk" } : railOf(before),
    rail,
    capsuleBefore ? "cap-end" : "ring",
    stopTime(leg.departure, leg.departureDelay, leg, day),
    el("strong", null, leg.from ? stopLabel(leg.from, leg.mode) : options.startName),
    " ",
    linePill(leg, options.dark),
    leg.headsign ? el("span", "muted", ` Richtung ${leg.headsign}`) : null,
    stopState(leg.departureDelay, leg, connection),
  );
  const ride = timelineRow(
    "between ride",
    rail,
    rail,
    null,
    null,
    el("span", "muted", `${lineLabel(leg) === vehicle ? vehicle : `${vehicle} ${lineLabel(leg)}`}${DOT}${duration}`),
  );
  if (leg.stops.length > 0) ride.querySelector(".what")!.append(...passedStops(leg, index, trip));
  const alight = timelineRow(
    "stop alight",
    rail,
    capsuleAfter ? { kind: "walk" } : railOf(after),
    capsuleAfter ? "cap-start" : after ? "ring" : "end",
    stopTime(leg.arrival, leg.arrivalDelay, leg, day),
    el("strong", null, leg.to ? stopLabel(leg.to, leg.mode) : options.destinationName),
    stopState(leg.arrivalDelay, leg, connection),
  );
  const transfer = capsuleAfter ? transferRow(leg, index, trip) : null;
  return transfer ? [board, ride, alight, transfer] : [board, ride, alight];
}

/**
 * The chosen connection in the column (as in the app): a head in the colour of the first line with the duration and the
 * times, the way back to all connections, and the vertical line band with stops, times, platforms, passed stops and the transfer
 * capsule. Walks are dotted, a cycled stretch is ink.
 */
export function tripView(connection: Connection, options: TripOptions): Node[] {
  const backIcon = icon(["path", { d: "M19 12H5M11 6l-6 6 6 6" }]);
  const back = el("button", "trip-back", backIcon, `Alle Verbindungen nach ${options.destinationName}`);
  back.type = "button";
  back.addEventListener("click", options.back);

  const legs = connection.legs;
  const day = connection.departure;
  const trip: Timeline = { connection, options, day, capsules: capsules(legs), endangered: endangeredConnection(connection) };
  const rows: HTMLLIElement[] = [];
  const first = legs[0];
  if (onStreet(first)) {
    const start = el("strong", null, options.startName);
    rows.push(timelineRow("stop end", null, railOf(first), "end", el("strong", null, clock(connection.departure, day)), start));
  }
  legs.forEach((leg, index) => {
    if (trip.capsules.inside[index]) return;
    if (onStreet(leg)) rows.push(streetRow(leg, index, trip));
    else rows.push(...rideRows(leg, index, trip));
  });
  const last = legs[legs.length - 1];
  if (onStreet(last)) {
    const end = el("strong", null, options.destinationName);
    rows.push(timelineRow("stop end", railOf(last), null, "end", el("strong", null, clock(connection.arrival, day)), end));
  }
  const timeline = el("ol", "timeline", ...rows);
  timeline.setAttribute("aria-label", "Verlauf");
  return [tripHead(connection, options), back, timeline];
}
