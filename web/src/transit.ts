import type { Connection, DataStatus, Leg, Stop } from "./api";
import { DOT, durationMinutes, NBSP } from "./text";

/**
 * Times of the planning area, as in the app's Transit.kt (PlanningZone): requests and shown times are wall-clock times in
 * Europe/Berlin, whatever zone the browser is in.
 */
export const ZONE = "Europe/Berlin";

/** A wall-clock time in [ZONE]: "YYYY-MM-DD" and "HH:MM". */
export interface Wall {
  date: string;
  time: string;
}

const wallFormat = new Intl.DateTimeFormat("en-CA", {
  timeZone: ZONE,
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
});

export function wallOf(ms: number): Wall {
  const parts = Object.fromEntries(wallFormat.formatToParts(new Date(ms)).map((part) => [part.type, part.value]));
  return { date: `${parts.year}-${parts.month}-${parts.day}`, time: `${parts.hour}:${parts.minute}` };
}

/** The instants at which the clocks in [ZONE] show [wall], earliest first: none in the spring gap, two in the autumn overlap. */
export function instantsOf(wall: Wall): number[] {
  const [year, month, day] = wall.date.split("-").map(Number);
  const [hour, minute] = wall.time.split(":").map(Number);
  const asUtc = Date.UTC(year, month - 1, day, hour, minute);
  // Germany is one or two hours ahead of UTC.
  return [2, 1]
    .map((hours) => asUtc - hours * 3_600_000)
    .filter((ms) => {
      const shown = wallOf(ms);
      return shown.date === wall.date && shown.time === wall.time;
    });
}

const WEEKDAYS = ["So", "Mo", "Di", "Mi", "Do", "Fr", "Sa"];

/** Short German date such as "Mi 18.11."; the year only where asked for, as in the app's dayLabel. */
export function dayLabel(date: string, year = false): string {
  const [y, m, d] = date.split("-").map(Number);
  const weekday = WEEKDAYS[new Date(Date.UTC(y, m - 1, d)).getUTCDay()];
  return `${weekday} ${String(d).padStart(2, "0")}.${String(m).padStart(2, "0")}.${year ? y : ""}`;
}

/**
 * A chosen wall-clock time as one instant. A time skipped by the switch to summer time, or repeated by the switch to winter
 * time, is refused with an explanation instead of being shifted or guessed (the app's planningTime). In Germany the clocks
 * change at 02:00, so the hour concerned is always 02:00 to 02:59.
 */
export function planningInstant(wall: Wall): number {
  const at = instantsOf(wall);
  if (at.length === 1) return at[0];
  const day = dayLabel(wall.date, true);
  if (at.length === 0)
    throw new Error(`Am ${day} gibt es 02:00 bis 02:59 Uhr wegen der Umstellung auf Sommerzeit nicht. Bitte eine andere Uhrzeit wählen.`);
  throw new Error(
    `Am ${day} gibt es 02:00 bis 02:59 Uhr wegen der Umstellung auf Winterzeit zweimal. Bitte eine Uhrzeit davor oder danach wählen, damit die Anfrage eindeutig ist.`,
  );
}

/**
 * The wall-clock time sent to the gateway, which reads an ambiguous one with the earlier (summer time) offset. "Now" can lie
 * in the repeated hour: a departure is then sent as the end of the overlap (never earlier than asked), an arrival keeps its
 * clock time, which reads one hour earlier (never later than asked). As the app's requestLocalTime.
 */
export function requestWall(ms: number, arriveBy: boolean): Wall {
  const wall = wallOf(ms);
  const at = instantsOf(wall);
  if (at.length < 2 || ms < at[1] || arriveBy) return wall;
  return { date: wall.date, time: "03:00" };
}

/** Clock time; another day than the reference's is marked instead of silently looking like the same day. */
export function clock(ms: number, reference?: number): string {
  const wall = wallOf(ms);
  if (reference === undefined) return wall.time;
  const days = Math.round((Date.parse(wall.date) - Date.parse(wallOf(reference).date)) / 86_400_000);
  return wall.time + (days > 0 ? ` (+${days})` : days < 0 ? ` (${days})` : "");
}

/** Durations of connections and legs, rounded like the app's Transit.minutes. */
export function rideMinutes(seconds: number): string {
  return durationMinutes(Math.round(seconds / 60));
}

/** Delay as shown, e.g. "+4 Min." or "−1 Min."; null when it rounds to on time. */
export function delayLabel(seconds: number): string | null {
  const rounded = Math.round(seconds / 60);
  return rounded > 0 ? `+${durationMinutes(rounded)}` : rounded < 0 ? `−${durationMinutes(-rounded)}` : null;
}

export function modeLabel(mode: string): string {
  switch (mode) {
    case "WALK":
      return "Fußweg";
    case "BICYCLE":
      return "Rad";
    case "RAIL":
      return "Zug";
    case "SUBWAY":
      return "U-Bahn";
    case "TRAM":
      return "Stadtbahn";
    case "BUS":
    case "COACH":
      return "Bus";
    case "FERRY":
      return "Fähre";
    case "FUNICULAR":
    case "GONDOLA":
    case "CABLE_CAR":
      return "Seilbahn";
    default:
      return "ÖV";
  }
}

export const onStreet = (leg: Leg) => leg.mode === "WALK" || leg.mode === "BICYCLE";

/** Short line name, else other real trip or route data, else only the vehicle type. Nothing is invented. */
export function lineLabel(leg: Leg): string {
  return leg.line ?? leg.tripName ?? leg.lineName ?? modeLabel(leg.mode);
}

/** Stop with its platform, unless the feed already put the platform into the stop name. */
export function stopLabel(stop: Stop, mode: string): string {
  const platform = stop.platform;
  if (!platform) return stop.name;
  if (stop.name.includes(`(${platform})`) || stop.name.includes(`Gleis ${platform}`) || stop.name.includes(`Steig ${platform}`))
    return stop.name;
  return `${stop.name}${DOT}${mode === "BUS" || mode === "COACH" ? "Steig" : "Gleis"}${NBSP}${platform}`;
}

export const rides = (connection: Connection) => connection.legs.filter((leg) => !onStreet(leg));
export const cancelled = (connection: Connection) => connection.legs.some((leg) => leg.cancelled);
export const transfers = (connection: Connection) => Math.max(0, rides(connection).length - 1);
const seconds = (leg: Leg) => (leg.arrival - leg.departure) / 1000;

export function onFoot(connection: Connection, mode: "WALK" | "BICYCLE") {
  const legs = connection.legs.filter((leg) => leg.mode === mode);
  return { meters: legs.reduce((sum, leg) => sum + leg.meters, 0), seconds: legs.reduce((sum, leg) => sum + seconds(leg), 0) };
}

/** The words for a ride or connection whose live state is not known; "pünktlich" is said only where it is. */
export const NO_LIVE = "ohne Live-Daten";
const PARTLY = " (nicht für alle Fahrten)";

const known = (leg: Leg) => leg.departureDelay !== null || leg.arrivalDelay !== null;

/** Nothing is known about how the rides run today, neither on time nor late nor cancelled. */
export function notKnown(connection: Connection): boolean {
  const all = rides(connection);
  return all.length > 0 && !cancelled(connection) && !all.some(known);
}

/** " (Stand 14:05)" after a cancellation that is only the last known state; [day] as for the times beside it. */
export function lastKnownNote(legs: Leg[], day: number): string {
  const told = legs.flatMap((leg) => leg.lastKnown ?? []);
  return told.length === 0 ? "" : ` (Stand${NBSP}${clock(Math.min(...told), day)})`;
}

/** The largest live delay of [connection]'s rides in words, null for on time, and whether a ride is not known; null without live data. */
function worstDelay(connection: Connection): { label: string | null; partly: string } | null {
  const all = rides(connection);
  const delays = all.flatMap((leg) => [leg.departureDelay, leg.arrivalDelay].filter((delay): delay is number => delay !== null));
  if (delays.length === 0) return null;
  const worst = delays.reduce((a, b) => (Math.abs(b) > Math.abs(a) ? b : a));
  return { label: delayLabel(worst), partly: all.every(known) ? "" : PARTLY };
}

/** One line on the collapsed card: a cancellation first, else the largest live delay of its rides, or null without live data; [day] as for the times beside it. */
export function liveSummary(connection: Connection, day: number): string | null {
  const all = rides(connection);
  if (cancelled(connection)) {
    const gone = all.filter((leg) => leg.cancelled);
    const which = gone.length === all.length ? "" : `: ${gone.map(lineLabel).join(", ")}`;
    return `Fällt aus${which}${lastKnownNote(gone, day)}`;
  }
  const live = worstDelay(connection);
  if (!live) return null;
  return `Live: ${live.label ? `bis ${live.label}` : "pünktlich"}${live.partly}`;
}

/** Up to three running connections; cancelled ones between them stay listed, so a cancellation never hides a running one. */
export function atMostThreeRunning(connections: Connection[]): Connection[] {
  let running = 0;
  return connections.filter((connection) => cancelled(connection) || ++running <= 3);
}

export type PageDirection = "earlier" | "later";

/**
 * What "Früher" and "Später" ask for: later connections leave from a minute after the last shown departure; earlier ones
 * arrive by a minute before the first shown arrival (a search backwards), so each page reaches past everything shown.
 */
export function pageTime(connections: Connection[], direction: PageDirection): { at: number; arriveBy: boolean } | null {
  if (connections.length === 0) return null;
  return direction === "later"
    ? { at: Math.max(...connections.map((c) => c.departure)) + 60_000, arriveBy: false }
    : { at: Math.min(...connections.map((c) => c.arrival)) - 60_000, arriveBy: true };
}

/** The same rides make the same connection, even when its live times moved between two requests; a walk is a walk. */
function identity(connection: Connection): string {
  const all = rides(connection);
  if (all.length === 0) return "walk";
  return JSON.stringify(all.map((leg) => (leg.trip ? [leg.trip, leg.serviceDate] : [lineLabel(leg), leg.departure, leg.arrival])));
}

/** Shown connections plus those of a further page that are not shown yet, in the order they leave. */
export function withPage(shown: Connection[], page: Connection[]): Connection[] {
  const known = new Set(shown.map(identity));
  const added = page.filter((connection) => {
    const key = identity(connection);
    if (known.has(key)) return false;
    known.add(key);
    return true;
  });
  return [...shown, ...added].sort((a, b) => a.departure - b.departure || a.arrival - b.arrival);
}

/** Time between arriving with one ride and departing with the next, plus walking inside that window. */
export function transferAfter(connection: Connection, ride: Leg): { at: Stop | null; seconds: number; walkSeconds: number } | null {
  const index = connection.legs.indexOf(ride);
  if (index < 0) return null;
  let next = -1;
  for (let i = index + 1; i < connection.legs.length; i++) {
    if (!onStreet(connection.legs[i])) {
      next = i;
      break;
    }
  }
  if (next < 0) return null;
  const walk = connection.legs.slice(index + 1, next).reduce((sum, leg) => sum + seconds(leg), 0);
  return { at: ride.to, seconds: (connection.legs[next].departure - ride.arrival) / 1000, walkSeconds: walk };
}

/** What the loaded timetable covers, relative to today; an expired or not yet valid timetable is said plainly. */
export function timetableNotice(status: DataStatus | null, today: string): { text: string; warning: boolean } | null {
  const first = status?.firstDay;
  const last = status?.lastDay;
  if (!first || !last) return null;
  if (last < today)
    return {
      text: `Der geladene Sollfahrplan ist am ${dayLabel(last, true)} abgelaufen. ÖPNV-Verbindungen gibt es erst nach dem nächsten Datenwechsel.`,
      warning: true,
    };
  if (first > today) return { text: `Der geladene Sollfahrplan gilt erst ab ${dayLabel(first, true)}.`, warning: true };
  return { text: `Geladener Sollfahrplan: ${dayLabel(first, true)} bis ${dayLabel(last, true)}`, warning: false };
}

/** A suggestion saves at least this much, so it never reads "0 Min. schneller". */
const SUGGEST_FROM_SECONDS = 60;

const duration = (connection: Connection) => (connection.arrival - connection.departure) / 1000;

/** A connection with a rental bicycle on the way. */
export const rented = (connection: Connection) => connection.legs.some((leg) => leg.rental !== null);

const quickest = (connections: Connection[]) =>
  connections.reduce<Connection | null>((best, c) => (best === null || duration(c) < duration(best) ? c : best), null);

export function quickestBikeAndRide(connections: Connection[]): Connection | null {
  return quickest(
    connections.filter((c) => !cancelled(c) && rides(c).length > 0 && !rented(c) && c.legs.some((leg) => leg.mode === "BICYCLE")),
  );
}

/**
 * The quickest running connection with a rental bicycle; those on foot only are already in the list. The whole way by rental
 * bicycle is one of them: the service leaves out what takes as long as that with a ride added.
 */
export function quickestRental(connections: Connection[]): Connection | null {
  return quickest(connections.filter((c) => !cancelled(c) && rented(c)));
}

/** [bikeAndRide] when it takes at least a minute less than every running connection in [shown], else null. */
export function fasterBikeAndRide(shown: Connection[], bikeAndRide: Connection | null): Connection | null {
  const running = shown.filter((c) => !cancelled(c)).map(duration);
  if (running.length === 0 || bikeAndRide === null || cancelled(bikeAndRide)) return null;
  return duration(bikeAndRide) <= Math.min(...running) - SUGGEST_FROM_SECONDS ? bikeAndRide : null;
}

/** The right column of a connection row: "pünktlich" or the largest live delay such as "+2 Min."; [partly] where a ride is not known. */
export function punctuality(connection: Connection): { text: string; late: boolean; partly: string } | null {
  if (cancelled(connection)) return null;
  const live = worstDelay(connection);
  return live && { text: live.label ?? "pünktlich", late: live.label !== null, partly: live.partly };
}

/**
 * The first ride the live times leave too little time to reach: the ride before it arrives, plus the walk between them, after it
 * leaves. As the app's endangeredConnection; with planned times it never holds, and
 * where a ride is cancelled the transfer no longer matters.
 */
export function endangeredConnection(connection: Connection): Leg | null {
  if (cancelled(connection)) return null;
  const legs = connection.legs;
  const indices = legs.map((leg, index) => (onStreet(leg) ? -1 : index)).filter((index) => index >= 0);
  for (let i = 0; i + 1 < indices.length; i++) {
    const [a, b] = [indices[i], indices[i + 1]];
    const walk = legs.slice(a + 1, b).reduce((sum, leg) => sum + (leg.arrival - leg.departure), 0);
    if (legs[a].arrival + walk > legs[b].departure) return legs[b];
  }
  return null;
}

/** What follows the duration in a connection row: how it is travelled when that is not plain bus and train with a transfer. */
export function wayNote(connection: Connection): string | null {
  if (rented(connection)) return "mit Leihrad";
  if (connection.legs.some((leg) => leg.mode === "BICYCLE")) return "mit dem Rad";
  const count = rides(connection).length;
  return count === 0 ? "zu Fuß" : count === 1 ? "direkt" : null;
}

/**
 * One piece of the line band: a ride or a cycled stretch ([leg] set), or the walking between them ([leg] null). [seconds] is what its
 * width follows; a walk also takes the waiting around it, a wait at the same stop is left out. As the app's bandPieces.
 */
export function bandPieces(connection: Connection): { leg: Leg | null; seconds: number }[] {
  const pieces: { leg: Leg | null; seconds: number }[] = [];
  let from = connection.departure;
  let walked = false;
  for (const leg of connection.legs) {
    if (leg.mode === "WALK") {
      walked = true;
      continue;
    }
    if (walked) pieces.push({ leg: null, seconds: Math.max(0, (leg.departure - from) / 1000) });
    pieces.push({ leg, seconds: Math.max(0, (leg.arrival - leg.departure) / 1000) });
    from = leg.arrival;
    walked = false;
  }
  if (walked) pieces.push({ leg: null, seconds: Math.max(0, (connection.arrival - from) / 1000) });
  return pieces;
}

/**
 * The short label on the button above the connections: "Ab jetzt", "Ab 16:40", "An 18:00"; tomorrow is "morgen", any other
 * day than [today] is named with its date. Kept short so "Früher" still fits beside it.
 */
export function shortTimeLabel(time: { kind: "now" } | { kind: "depart" | "arrive"; wall: Wall }, today: string): string {
  if (time.kind === "now") return "Ab jetzt";
  const tomorrow = wallOf(Date.parse(`${today}T12:00:00Z`) + 86_400_000).date;
  const day = time.wall.date === today ? "" : time.wall.date === tomorrow ? "morgen " : `${dayLabel(time.wall.date)} `;
  return `${time.kind === "depart" ? "Ab" : "An"} ${day}${time.wall.time}`;
}

/** The time choice for transit, as the app's TransitTime; a planned time keeps the wall-clock time chosen and its instant. */
export type TransitTime = { kind: "now" } | { kind: "depart" | "arrive"; wall: Wall; at: number };

/** The time choice in full, as the button's title. */
export function timeLabel(time: TransitTime): string {
  if (time.kind === "now") return "Abfahrt jetzt";
  return `${time.kind === "depart" ? "Abfahrt" : "Ankunft bis"} ${dayLabel(time.wall.date)} ${time.wall.time}`;
}

/** The time form's fields as a time choice, or why they are none. */
export function timeChoice(kind: TransitTime["kind"], wall: Wall): TransitTime | { error: string } {
  if (kind === "now") return { kind };
  if (!/^\d{4}-\d{2}-\d{2}$/.test(wall.date) || !/^\d{2}:\d{2}$/.test(wall.time)) return { error: "Bitte Datum und Uhrzeit angeben." };
  try {
    return { kind, wall, at: planningInstant(wall) };
  } catch (error) {
    return { error: (error as Error).message };
  }
}

/** "Abfahrt jetzt" takes the time when the request is made. */
export function requestedTime(time: TransitTime, now: number): { at: number; arriveBy: boolean } {
  return time.kind === "now" ? { at: now, arriveBy: false } : { at: time.at, arriveBy: time.kind === "arrive" };
}

/** The duration of the transit field: the quickest of [connections] that runs. */
export function quickestSeconds(connections: Connection[]): number | null {
  const running = connections.filter((connection) => !cancelled(connection));
  return running.length > 0 ? Math.min(...running.map((connection) => (connection.arrival - connection.departure) / 1000)) : null;
}
