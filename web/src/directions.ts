import type { Point, RouteStep } from "./api";
import { DOT, NBSP } from "./text";

type Signed = Pick<RouteStep, "turn" | "street" | "exit"> & Partial<Pick<RouteStep, "ref" | "towards" | "towardsRef" | "junction">>;

/** Where the step leads: the street by name, else the road the signs name ("auf die A 3"), as in the app. */
function onto(step: Signed): string {
  if (step.street) return ` auf ${step.street}`;
  const road = step.towardsRef ?? step.ref;
  return road ? ` auf die ${road}` : "";
}

/** The written instruction, worded as in the app's Navigation.kt. */
export function instruction(step: Signed): string {
  const on = onto(step);
  switch (step.turn) {
    case "KEEP_LEFT":
    case "KEEP_RIGHT":
      return `${step.turn === "KEEP_LEFT" ? "Links" : "Rechts"} halten${on}${signs(step)}`;
    case "DEPART":
      return on ? `Los${on}` : "Losfahren";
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

export function minutes(seconds: number): string {
  return `${Math.ceil(seconds / 60)}${NBSP}Min.`;
}

/** Started minutes; from an hour on as hours and minutes, as in the app. */
export function duration(seconds: number): string {
  const total = Math.ceil(seconds / 60);
  if (total < 60) return `${total}${NBSP}Min.`;
  return total % 60 === 0 ? `${total / 60}${NBSP}Std.` : `${Math.floor(total / 60)}${NBSP}Std. ${total % 60}${NBSP}Min.`;
}

/**
 * A duration in the mode switch, as the app's switchDuration: "34 Min.", "1 Std. 32" (the minutes without their unit), "2 Std.";
 * transit rounds, the street modes start minutes.
 */
export function switchDuration(seconds: number, transit: boolean): string {
  const total = transit ? Math.round(seconds / 60) : Math.ceil(seconds / 60);
  if (total < 60) return `${total}${NBSP}Min.`;
  const rest = total % 60;
  return `${Math.floor(total / 60)}${NBSP}Std.${rest > 0 ? `${NBSP}${rest}` : ""}`;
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
