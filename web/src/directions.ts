import type { Point, RouteStep } from "./api";
import { DOT, durationMinutes, NBSP, spokenMinutes } from "./text";

type Signed = Pick<RouteStep, "turn" | "street" | "exit"> & Partial<Pick<RouteStep, "ref" | "towards" | "towardsRef" | "junction" | "way">>;

/** Where the step leads: the street by name, else the road the signs name ("auf die A 3"), as in the app. */
function onto(step: Signed, before?: Signed): string {
  if (step.way === "stairs") return ontoStairs(step, before);
  if (step.street) return ` auf ${step.street}`;
  const road = step.towardsRef ?? step.ref;
  return road ? ` auf die ${road}` : "";
}

/** Stairs are always named, as in the app: „auf die Kieseltreppe“ where the name says so itself, else „über die Treppe auf …“. */
function ontoStairs({ street, turn }: Signed, before?: Signed): string {
  if (street) return /treppe$/i.test(street) ? ` auf die ${street}` : ` über die Treppe auf ${street}`;
  const goesOn = before?.way === "stairs" && !before.street;
  return !goesOn ? " auf die Treppe" : turn === "CONTINUE" ? " auf der Treppe" : ", weiter auf der Treppe";
}

/** The written instruction, worded as in the app's StepWords.kt; [before] is the step ahead of it, [onFoot] a start is „Losgehen“. */
export function instruction(step: Signed, before?: Signed, onFoot = false): string {
  const on = onto(step, before);
  switch (step.turn) {
    case "KEEP_LEFT":
    case "KEEP_RIGHT":
      return `${step.turn === "KEEP_LEFT" ? "Links" : "Rechts"} halten${on}${signs(step)}`;
    case "DEPART":
      return on ? `Los${on}` : onFoot ? "Losgehen" : "Losfahren";
    case "CONTINUE":
      return on ? `Weiter${on}` : "Geradeaus weiter";
    case "SLIGHT_LEFT":
      return `Leicht links${on}`;
    case "LEFT":
      return `Links abbiegen${on}`;
    case "SHARP_LEFT":
      return `Scharf links${on}`;
    case "SLIGHT_RIGHT":
      return `Leicht rechts${on}`;
    case "RIGHT":
      return `Rechts abbiegen${on}`;
    case "SHARP_RIGHT":
      return `Scharf rechts${on}`;
    case "UTURN":
      return `Wenden${on}`;
    case "ROUNDABOUT":
      return (step.exit ? `Im Kreisverkehr ${step.exit}. Ausfahrt` : "In den Kreisverkehr") + on;
    case "ARRIVE":
      return "Ziel erreicht";
  }
}

/** What the signs at a fork name: up to three destinations, and the junction or exit. */
function signs(step: Signed): string {
  const towards = [
    ...new Set(
      (step.towards ?? "")
        .split(/[,;]/)
        .map((part) => part.trim())
        .filter(Boolean),
    ),
  ].slice(0, 3);
  const junction = step.junction && (/^(Kreuz|Dreieck|Autobahn)/.test(step.junction) ? step.junction : `Ausfahrt ${step.junction}`);
  return `${towards.length ? ` Richtung ${towards.join(", ")}` : ""}${junction ? ` – ${junction}` : ""}`;
}

const oneDecimal = new Intl.NumberFormat("de-DE", { minimumFractionDigits: 1, maximumFractionDigits: 1 });

/** Distances in steps a rider can judge, as in the app: 10 m below 100 m, 50 m below 1 km, then tenths of a kilometre. */
export function distanceLabel(meters: number): string {
  if (meters < 95) return `${Math.max(0, Math.round(meters / 10) * 10)}${NBSP}m`;
  if (meters < 975) return `${Math.round(meters / 50) * 50}${NBSP}m`;
  return `${oneDecimal.format(meters / 1000)}${NBSP}km`;
}

/** The route's length as in the app's summary: always one decimal. */
export function kilometres(meters: number): string {
  return `${oneDecimal.format(meters / 1000)}${NBSP}km`;
}

/** Street routes count started minutes. */
export function duration(seconds: number): string {
  return durationMinutes(Math.ceil(seconds / 60));
}

/**
 * A mode field's duration: as short as four fields side by side need it („48 Min.“, from one hour „2:35 h“, only there), and in full
 * words for a screen reader. Transit rounds like its list, street routes count started minutes.
 */
export function switchDuration(seconds: number, transit: boolean): { time: string; said: string } {
  const minutes = transit ? Math.round(seconds / 60) : Math.ceil(seconds / 60);
  const time = minutes < 60 ? durationMinutes(minutes) : `${Math.floor(minutes / 60)}:${String(minutes % 60).padStart(2, "0")}${NBSP}h`;
  return { time, said: spokenMinutes(minutes) };
}

// Times are those of the planning area, like the app's PlanningZone, whatever zone the browser is in.
const clock = new Intl.DateTimeFormat("de-DE", { hour: "2-digit", minute: "2-digit", timeZone: "Europe/Berlin" });

const day = new Intl.DateTimeFormat("en-CA", { timeZone: "Europe/Berlin" });

/** Long car routes can end the next day; that day is marked like transit times, as in the app. */
export function arrival(now: Date, seconds: number): string {
  const end = new Date(now.getTime() + seconds * 1000);
  const days = Math.round((Date.parse(day.format(end)) - Date.parse(day.format(now))) / 86_400_000);
  return `Ankunft ca. ${clock.format(end)}${days > 0 ? ` (+${days})` : ""}`;
}

/** A point chosen on the map, named like the app's Endpoint.fieldText(). */
export function mapPointLabel(lat: number, lon: number): string {
  return `Kartenpunkt${DOT}${lat.toFixed(4)}, ${lon.toFixed(4)}`;
}

/** The own position as a start, with the radius the browser reports (never a made-up precision), as in the app. */
export function positionLabel(accuracy: number | null): string {
  if (accuracy === null || !Number.isFinite(accuracy) || accuracy <= 0) return "Mein Standort";
  const radius =
    accuracy < 1000
      ? `±${NBSP}${Math.max(10, Math.round(accuracy / 10) * 10)}${NBSP}m`
      : `±${NBSP}${oneDecimal.format(accuracy / 1000)}${NBSP}km`;
  return `Mein Standort${DOT}${radius}`;
}

/** Metres per degree of longitude at the equator, and of latitude. */
const METRES_PER_DEGREE_LON = 111_320;
const METRES_PER_DEGREE_LAT = 110_574;

/** Metres between two points, close enough for a distance label (as the app's metersBetween). */
export function metresBetween(a: Point, b: Point): number {
  const x = (b.lon - a.lon) * METRES_PER_DEGREE_LON * Math.cos(((a.lat + b.lat) / 2) * (Math.PI / 180));
  const y = (b.lat - a.lat) * METRES_PER_DEGREE_LAT;
  return Math.hypot(x, y);
}
