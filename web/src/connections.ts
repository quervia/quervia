import type { Connection, Leg, Rental } from "./api";
import { distanceLabel } from "./directions";
import { el } from "./dom";
import { edged, lineColors } from "./lines";
import {
  bandPieces,
  cancelled,
  clock,
  delayLabel,
  endangeredConnection,
  lineLabel,
  liveSummary,
  modeLabel,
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
  if (rides(connection).length > 0) parts.push(count === 1 ? "1 Umstieg" : `${count} Umstiege`);
  const bicycle = onFoot(connection, "BICYCLE");
  if (bicycle.meters > 0)
    parts.push(`${distanceLabel(bicycle.meters)} ${rented(connection) ? "Leihrad" : "Rad"} (${rideMinutes(bicycle.seconds)})`);
  const walk = onFoot(connection, "WALK");
  if (walk.meters > 0) parts.push(`${Math.round(walk.meters)} m Fußweg (${rideMinutes(walk.seconds)})`);
  return parts.join(" · ");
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
  dark: boolean;
  /** A quiet line below the band, such as the rental system a connection needs. */
  note?: string | null;
  open: () => void;
  /** The pointer or the keyboard is on the row: the map shows it. */
  point: (on: boolean) => void;
}

/**
 * One connection in the list: the times and the duration, below them its line band and on the right how punctual it
 * runs. Rows are parted by fine lines, not drawn as cards. A click opens the connection as the trip.
 */
export function connectionRow(connection: Connection, options: RowOptions): HTMLLIElement {
  const gone = cancelled(connection);
  const item = el("li", `connection${gone ? " cancelled" : ""}${options.shown ? " shown" : ""}`);
  const times = `${clock(connection.departure, options.reference ?? undefined)} – ${clock(connection.arrival, options.reference ?? connection.departure)}`;
  const timeText = gone ? el("span", null, hidden("laut Fahrplan "), el("s", "times", times)) : el("span", "times", times);
  const note = wayNote(connection);
  const duration = el(
    "span",
    "duration",
    [rideMinutes((connection.arrival - connection.departure) / 1000), note].filter(Boolean).join(" · "),
  );
  const bottom = el("span", "bottom", lineBand(connection, options.dark));
  if (options.liveColumn) {
    const state = punctuality(connection);
    const column = el("span", `punctuality${state?.late ? " late" : ""}`, state?.text ?? "");
    column.setAttribute("aria-hidden", "true");
    bottom.append(column);
  }
  const button = el("button", "row", el("span", "top", timeText, duration), bottom);
  button.type = "button";
  // Read out in full: which rides the live data cover, or which are cancelled.
  const live = liveSummary(connection);
  if (live && !gone) button.append(hidden(` ${live}`));
  if (gone && live) button.append(el("span", "row-note warn", live));
  const endangered = gone ? null : endangeredConnection(connection);
  if (endangered) button.append(el("span", "row-note transfer", `Anschluss an ${lineLabel(endangered)} ist laut Live-Daten gefährdet.`));
  if (options.note) button.append(el("span", "row-note muted", options.note));
  button.addEventListener("click", options.open);
  button.addEventListener("mouseenter", () => options.point(true));
  button.addEventListener("mouseleave", () => options.point(false));
  button.addEventListener("focus", () => options.point(true));
  button.addEventListener("blur", () => options.point(false));
  item.append(button);
  return item;
}

/**
 * The quiet stand-in while Bike & Ride or the rental bicycle is still asked for: as high as a connection row, so the row that
 * replaces it moves nothing, and when no suggestion comes its place simply closes below everything else.
 */
export function pendingRow(text: string): HTMLLIElement {
  const item = el(
    "li",
    "connection pending",
    el(
      "span",
      "row",
      el("span", "top", el("span", "times muted", text)),
      el("span", "bottom", el("span", "band", el("span", "piece pill waiting"))),
    ),
  );
  item.setAttribute("aria-busy", "true");
  return item;
}

// --- The trip: the opened connection in the column ----------------------------------------------------------------------

type Rail = { kind: "ride"; color: string } | { kind: "walk" } | { kind: "cycle" } | null;
type Mark = "ring" | "end" | "cap-start" | "cap-mid" | "cap-end" | null;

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
  if (mark) {
    const dot = el("span", `stop-mark ${mark}`);
    const ring = mark === "ring" ? (below?.kind === "ride" ? below : above?.kind === "ride" ? above : null) : null;
    if (ring) dot.style.setProperty("border-color", ring.color);
    rail.append(dot);
  }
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
  if (leg.cancelled) return el("strong", "late", " · fällt aus");
  const late = delay !== null ? delayLabel(delay) : null;
  if (late) return el("strong", "late", ` · ${late}`);
  if (delay !== null) return el("span", "on-time", " · pünktlich");
  return connection.live ? el("span", "muted", " · ohne Live-Daten") : null;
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
      `${rental.electric ? "Leih-E-Bike" : "Leihrad"} ${duration} · ${distanceLabel(leg.meters)}${rental.dropOff ? ` zur Station ${rental.dropOff}` : ""}`,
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

/**
 * The chosen connection in the column (as in the app): a head in the colour of the first line with the duration and the
 * times, the way back to all connections, and the vertical line band with stops, times, platforms, passed stops and the transfer
 * capsule. Walks are dotted, a cycled stretch is ink.
 */
export function tripView(connection: Connection, options: TripOptions): Node[] {
  const day = connection.departure;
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
  const state = gone ? liveSummary(connection) : (punctuality(connection)?.text ?? null);
  const times = `${clock(connection.departure, options.reference ?? undefined)} – ${clock(connection.arrival, options.reference ?? connection.departure)}`;
  const title = el(
    "h2",
    null,
    el("span", "trip-duration", rideMinutes((connection.arrival - connection.departure) / 1000)),
    " ",
    el("span", "trip-times", gone ? el("s", null, times) : times, state ? el("strong", null, ` · ${state}`) : null),
  );
  title.id = "trip-title";
  head.append(title);

  const back = el("button", "trip-back", `Alle Verbindungen nach ${options.destinationName}`);
  back.type = "button";
  back.addEventListener("click", options.back);

  const legs = connection.legs;
  const rows: HTMLLIElement[] = [];
  const railOf = (leg: Leg | undefined): Rail =>
    !leg
      ? null
      : leg.mode === "WALK"
        ? { kind: "walk" }
        : leg.mode === "BICYCLE"
          ? { kind: "cycle" }
          : { kind: "ride", color: lineColors(leg).background };
  const endangered = endangeredConnection(connection);

  if (onStreet(legs[0])) {
    rows.push(
      timelineRow(
        "stop end",
        null,
        railOf(legs[0]),
        "end",
        el("strong", null, clock(connection.departure, day)),
        el("strong", null, options.startName),
      ),
    );
  }
  // A transfer: two rides with only walking between them. Its walks become the middle of the capsule that joins both stops.
  const nextRideAfter = (index: number) => legs.findIndex((other, i) => i > index && !onStreet(other));
  const capsuleAfter = legs.map((leg, index) => {
    const next = nextRideAfter(index);
    return !onStreet(leg) && next > 0 && legs.slice(index + 1, next).every((other) => other.mode === "WALK");
  });
  const inCapsule = legs.map((_, index) => capsuleAfter.some((capsule, ride) => capsule && ride < index && index < nextRideAfter(ride)));
  const capsuleBefore = legs.map((_, index) => capsuleAfter.some((capsule, ride) => capsule && nextRideAfter(ride) === index));

  legs.forEach((leg, index) => {
    const duration = rideMinutes((leg.arrival - leg.departure) / 1000);
    const before = legs[index - 1];
    const after = legs[index + 1];
    if (inCapsule[index]) return;
    if (onStreet(leg)) {
      if (leg.rental) {
        rows.push(timelineRow("between", railOf(leg), railOf(leg), null, null, ...rentalText(leg, leg.rental, duration)));
      } else if (leg.mode === "BICYCLE") {
        rows.push(
          timelineRow(
            "between",
            railOf(leg),
            railOf(leg),
            null,
            null,
            el("strong", null, `Rad ${duration} · ${distanceLabel(leg.meters)}`),
            // The bicycle stays where the ride after it starts; the planner knows no parkings, so none is named.
            rides(connection).length > 0 && after ? el("span", "muted small block", "Rad an der Haltestelle abstellen") : null,
          ),
        );
      } else {
        const pickUp = after?.rental ?? null;
        const to = pickUp ? (pickUp.pickUp ? ` zur Leihradstation ${pickUp.pickUp}` : " zum Leihrad") : "";
        rows.push(
          timelineRow(
            "between",
            railOf(leg),
            railOf(leg),
            null,
            null,
            el("span", "muted", `Fußweg ${duration} · ${Math.round(leg.meters)} m${to}`),
          ),
        );
      }
      return;
    }
    const rail = railOf(leg);
    const vehicle = modeLabel(leg.mode);
    rows.push(
      timelineRow(
        "stop board",
        capsuleBefore[index] ? { kind: "walk" } : railOf(before),
        rail,
        capsuleBefore[index] ? "cap-end" : "ring",
        stopTime(leg.departure, leg.departureDelay, leg, day),
        el("strong", null, leg.from ? stopLabel(leg.from, leg.mode) : options.startName),
        " ",
        linePill(leg, options.dark),
        leg.headsign ? el("span", "muted", ` Richtung ${leg.headsign}`) : null,
        stopState(leg.departureDelay, leg, connection),
      ),
    );

    const middle = timelineRow(
      "between ride",
      rail,
      rail,
      null,
      null,
      el("span", "muted", `${lineLabel(leg) === vehicle ? vehicle : `${vehicle} ${lineLabel(leg)}`} · ${duration}`),
    );
    if (leg.stops.length > 0) {
      const open = options.openStops.has(index);
      const list = el(
        "ol",
        "passed",
        ...leg.stops.map((stop) => el("li", null, el("span", "passed-time", clock(stop.arrival, day)), ` ${stop.name ?? "Halt"}`)),
      );
      list.setAttribute("aria-label", "Zwischenhalte");
      list.hidden = !open;
      const toggle = el("button", "link stops-toggle", leg.stops.length === 1 ? "1 Zwischenhalt" : `${leg.stops.length} Zwischenhalte`);
      toggle.type = "button";
      toggle.setAttribute("aria-expanded", String(open));
      toggle.addEventListener("click", () => {
        const now = !options.openStops.has(index);
        if (now) options.openStops.add(index);
        else options.openStops.delete(index);
        list.hidden = !now;
        toggle.setAttribute("aria-expanded", String(now));
      });
      middle.querySelector(".what")!.append(" · ", toggle, list);
    }
    rows.push(middle);

    const capsule = capsuleAfter[index];
    rows.push(
      timelineRow(
        "stop alight",
        rail,
        capsule ? { kind: "walk" } : railOf(after),
        capsule ? "cap-start" : after ? "ring" : "end",
        stopTime(leg.arrival, leg.arrivalDelay, leg, day),
        el("strong", null, leg.to ? stopLabel(leg.to, leg.mode) : options.destinationName),
        stopState(leg.arrivalDelay, leg, connection),
      ),
    );
    const transfer = capsule ? transferAfter(connection, leg) : null;
    if (transfer) {
      const next = nextRideAfter(index);
      const walked = legs.slice(index + 1, next).reduce((sum, other) => sum + other.meters, 0);
      const walk = transfer.walkSeconds > 0 ? `, davon ${rideMinutes(transfer.walkSeconds)} Fußweg · ${Math.round(walked)} m` : "";
      const tight = endangered === legs[next];
      rows.push(
        timelineRow(
          `between transfer${tight ? " tight" : ""}`,
          { kind: "walk" },
          { kind: "walk" },
          "cap-mid",
          null,
          el("span", null, `Umstieg${transfer.at ? ` in ${transfer.at.name}` : ""}: ${rideMinutes(transfer.seconds)}${walk}`),
          tight ? el("strong", "block", "Anschluss laut Live-Daten gefährdet") : null,
        ),
      );
    }
  });
  const last = legs[legs.length - 1];
  if (onStreet(last)) {
    rows.push(
      timelineRow(
        "stop end",
        railOf(last),
        null,
        "end",
        el("strong", null, clock(connection.arrival, day)),
        el("strong", null, options.destinationName),
      ),
    );
  }
  const timeline = el("ol", "timeline", ...rows);
  timeline.setAttribute("aria-label", "Verlauf");
  return [head, back, timeline];
}
