import { parseLineColor } from "./lines";
import { distanceLabel, minutes } from "./directions";
import { dayLabel, type Wall } from "./transit";

/** The gateway is reached on the own origin under /api (backend/Caddyfile), so the browser never talks to anyone else. */
export const API = "/api";

export interface Point {
  lat: number;
  lon: number;
}

/** A start or destination; [station] marks a railway station chosen by name, where transit should start at the trains. */
export interface Endpoint extends Point {
  label: string;
  station?: boolean;
  /** Kind and place of a chosen place ("Café · Altstadt-Nord, Köln"), as the app's Endpoint.detail (#226, #228). */
  detail?: string;
  /** The place's OSM opening_hours, kept with the destination for the line in the planning (#228, #244). */
  hours?: string;
}

/**
 * What OSM knows about a place beyond its name (#170), as far as the own search has it. [wheelchair] is "yes", "limited" or
 * "no"; [website] is always http or https, checked by the gateway and again here (as the app's placeDetails).
 */
export interface PlaceDetails {
  openingHours?: string;
  phone?: string;
  website?: string;
  wheelchair?: "yes" | "limited" | "no";
}

export interface Place extends Point {
  name: string;
  locality: string | null;
  category: string | null;
  type: string | null;
  details?: PlaceDetails;
}

/** What can make the next attempt succeed, as the app's Recovery: ask again, choose another time, start or destination, or nothing. */
export type Recovery = "retry" | "time" | "start" | "destination" | "none";

/** A failure the page explains in words; the same wording as the app's PlanningService. */
export class ServiceError extends Error {
  constructor(message: string, readonly recovery: Recovery = "retry") {
    super(message);
  }
}

export const MAINTENANCE =
  "Der eigene Dienst wird gerade auf neue Karten- und Fahrplandaten umgestellt. Eingaben bleiben erhalten – bitte in ein paar Minuten erneut versuchen.";

export function rateLimited(retryAfter: string | null): string {
  const raw = retryAfter?.trim() ?? "";
  const seconds = /^\d+$/.test(raw) ? Number(raw) : NaN;
  const wait =
    !(seconds >= 1 && seconds <= 3600) ? "gleich"
    : seconds === 1 ? "in einer Sekunde"
    : seconds < 120 ? `in ${seconds} Sekunden`
    : `in ${Math.ceil(seconds / 60)} Minuten`;
  return `Zu viele Anfragen in kurzer Zeit – der eigene Dienst bremst kurz, damit er für alle erreichbar bleibt. Eingaben bleiben erhalten, bitte ${wait} erneut versuchen.`;
}

/** What the page says when the gateway refuses a request with a reason of its own (status and parsed JSON body, if any). */
type Refused = (status: number, answer: Record<string, unknown> | null) => ServiceError | null;

async function post<T>(path: string, body: unknown, service: string, signal?: AbortSignal, refused?: Refused): Promise<T> {
  let response: Response;
  try {
    response = await fetch(API + path, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
      cache: "no-store",
      signal,
    });
  } catch (error) {
    if ((error as Error).name === "AbortError") throw error;
    throw new ServiceError(`Keine Verbindung zum eigenen ${service}. Prüfe die Internetverbindung und versuche es erneut.`);
  }
  if (response.status !== 200) {
    const answer = await response.json().catch(() => null);
    if (signal?.aborted) throw new DOMException("aborted", "AbortError");
    if (response.status === 503 && answer?.error === "maintenance") throw new ServiceError(MAINTENANCE);
    if (response.status === 429) throw new ServiceError(rateLimited(response.headers.get("Retry-After")));
    throw refused?.(response.status, answer) ?? new ServiceError(`Der eigene ${service} ist gerade nicht verfügbar. Bitte erneut versuchen.`);
  }
  return (await response.json()) as T;
}

/** Up to eight places; with [near], places close to it first (the gateway rounds it before passing it on). */
export async function search(query: string, near: Point | null, signal?: AbortSignal): Promise<Place[]> {
  const answer = await post<{ places?: unknown }>("/search", near ? { query, near } : { query }, "Suchdienst", signal, (status) =>
    status === 400 ? new ServiceError("Diesen Suchtext kann die Suche nicht verarbeiten. Bitte kürzer und ohne Sonderzeichen eingeben.", "none") : null,
  );
  if (!Array.isArray(answer.places)) throw new ServiceError("Der eigene Suchdienst hat unverständlich geantwortet. Bitte erneut versuchen.");
  return answer.places.map(placeFrom).filter((place): place is Place => place !== null);
}

/**
 * The search's entry for a place tapped on the map (#170, #244): the same name within about 100 m of its symbol, with kind,
 * address and details; null when the search does not know it. Only the place's own position goes to the service.
 */
export async function placeAt(name: string, point: Point, signal?: AbortSignal): Promise<Place | null> {
  const answer = await post<{ place?: unknown }>("/place", { name, point: { lat: point.lat, lon: point.lon } }, "Suchdienst", signal, (status) =>
    status === 400 ? new ServiceError("Zu diesem Ort kann die Suche nichts nachschlagen.", "none") : null,
  );
  return answer.place ? placeFrom(answer.place) : null;
}

function placeFrom(value: unknown): Place | null {
  const place = value as Record<string, unknown>;
  if (typeof place !== "object" || place === null || typeof place.name !== "string" || place.name.trim() === "") return null;
  if (typeof place.lat !== "number" || typeof place.lon !== "number" || !Number.isFinite(place.lat) || !Number.isFinite(place.lon)) return null;
  const word = (key: string) => (typeof place[key] === "string" && (place[key] as string).trim() !== "" ? (place[key] as string) : null);
  const details = placeDetails(place.details);
  return {
    name: place.name, locality: word("locality"), category: word("category"), type: word("type"), lat: place.lat, lon: place.lon,
    ...(details ? { details } : {}),
  };
}

/** Only what the app would show too: texts within their length without control characters, links only to http and https. */
export function placeDetails(value: unknown): PlaceDetails | undefined {
  if (typeof value !== "object" || value === null) return undefined;
  const json = value as Record<string, unknown>;
  const text = (key: string, limit: number) => {
    const raw = json[key];
    if (typeof raw !== "string") return undefined;
    const trimmed = raw.trim();
    return trimmed !== "" && trimmed.length <= limit && !/[\u0000-\u001f\u007f-\u009f]/.test(trimmed) ? trimmed : undefined;
  };
  const details: PlaceDetails = {};
  const hours = text("openingHours", 255);
  if (hours) details.openingHours = hours;
  const phone = text("phone", 40);
  if (phone && /^\+?[0-9][0-9 ()/.\-]{2,30}$/.test(phone)) details.phone = phone;
  const website = text("website", 255);
  if (website) {
    try {
      const url = new URL(website);
      if ((url.protocol === "https:" || url.protocol === "http:") && url.hostname !== "" && url.username === "" && url.password === "") details.website = website;
    } catch {
      // Not a link: left out.
    }
  }
  const wheelchair = text("wheelchair", 10);
  if (wheelchair === "yes" || wheelchair === "limited" || wheelchair === "no") details.wheelchair = wheelchair;
  return Object.keys(details).length ? details : undefined;
}

export type Turn =
  | "DEPART" | "CONTINUE" | "SLIGHT_LEFT" | "LEFT" | "SHARP_LEFT" | "SLIGHT_RIGHT" | "RIGHT" | "SHARP_RIGHT" | "UTURN" | "ROUNDABOUT"
  | "KEEP_LEFT" | "KEEP_RIGHT" | "ARRIVE";

/**
 * One manoeuvre: what to do at [at] (longitude, latitude), then follow [street] for [meters]. By car also the road number
 * [ref], the destinations on the signs [towards] with their road number [towardsRef], and the motorway [junction].
 */
export interface RouteStep {
  turn: Turn;
  street: string | null;
  at: [number, number];
  meters: number;
  exit?: string;
  ref?: string;
  towards?: string;
  towardsRef?: string;
  junction?: string;
}

export interface BicycleRoute {
  coordinates: [number, number][];
  meters: number;
  seconds: number;
  steps: RouteStep[];
}

const TURNS = new Set<string>(["DEPART", "CONTINUE", "SLIGHT_LEFT", "LEFT", "SHARP_LEFT", "SLIGHT_RIGHT", "RIGHT", "SHARP_RIGHT", "UTURN", "ROUNDABOUT",
  "KEEP_LEFT", "KEEP_RIGHT"]);

export const NO_ROUTE = "Für diese Punkte wurde keine Fahrradroute gefunden. Start oder Ziel an einer anderen Stelle wählen.";
export const NO_CAR_ROUTE = "Für diese Punkte wurde keine Autoroute gefunden. Start oder Ziel an einer anderen Stelle wählen.";
export const NO_CAR_SERVICE = "Der eigene Dienst plant gerade keine Autorouten. Fahrrad oder ÖPNV wählen.";

/**
 * Reasons the gateway proves in a 422 answer, worded as in the app's PlanningService. Anything it does not state stays
 * [nothing], so a generic failure is never presented as missing coverage or as an outdated timetable.
 */
export function notPlannable(answer: Record<string, unknown> | null, nothing: ServiceError, planning: string): ServiceError {
  if (answer?.error === "outside_area") {
    const points = new Set(Array.isArray(answer.points) ? answer.points : []);
    const name = typeof answer.area === "string" && answer.area.trim() !== "" && answer.area.trim().length <= 60 ? answer.area.trim() : null;
    const area = `außerhalb des Gebiets${name ? ` ${name}` : ""}, in dem der eigene Dienst bisher ${planning} kann`;
    if (points.has("start") && points.has("destination")) return new ServiceError(`Start und Ziel liegen ${area}. Beide im Planungsgebiet suchen oder auf der Karte antippen.`, "start");
    if (points.has("start")) return new ServiceError(`Der Start liegt ${area}. Start im Planungsgebiet suchen oder auf der Karte antippen.`, "start");
    if (points.has("destination")) return new ServiceError(`Das Ziel liegt ${area}. Ziel im Planungsgebiet suchen oder auf der Karte antippen.`, "destination");
  }
  if (answer?.error === "outside_schedule") {
    const days = Array.isArray(answer.serviceDays) ? answer.serviceDays : [];
    const valid = days.length === 2 && days.every((day) => typeof day === "string" && /^\d{4}-\d{2}-\d{2}$/.test(day)) && days[0] <= days[1];
    const loaded = valid
      ? ` Geladen ist der Fahrplan von ${dayLabel(days[0], true)} bis ${dayLabel(days[1], true)} – bitte eine Zeit in diesem Zeitraum wählen.`
      : " Bitte eine andere Zeit wählen.";
    return new ServiceError(`Für diese Zeit liegt kein Sollfahrplan vor.${loaded}`, "time");
  }
  return nothing;
}

/** The bicycle route between two points from the own GraphHopper, through the gateway's POST /route. */
export async function bicycleRoute(start: Point, destination: Point, signal?: AbortSignal): Promise<BicycleRoute> {
  return streetRoute(start, destination, false, signal);
}

/** The car route, without live traffic; a gateway from before car routes refuses the mode. */
export async function carRoute(start: Point, destination: Point, signal?: AbortSignal): Promise<BicycleRoute> {
  return streetRoute(start, destination, true, signal);
}

async function streetRoute(start: Point, destination: Point, car: boolean, signal?: AbortSignal): Promise<BicycleRoute> {
  const body = { start: { lat: start.lat, lon: start.lon }, destination: { lat: destination.lat, lon: destination.lon }, ...(car ? { mode: "car" } : {}) };
  const answer = await post<Partial<BicycleRoute>>("/route", body, "Routendienst", signal, (status, refusal) => {
    if (status !== 422) return null;
    if (car && refusal?.error === "no_car") return new ServiceError(NO_CAR_SERVICE, "none");
    return notPlannable(refusal, new ServiceError(car ? NO_CAR_ROUTE : NO_ROUTE, "none"), car ? "Autorouten planen" : "Fahrradrouten planen");
  });
  const coordinates = Array.isArray(answer.coordinates) ? answer.coordinates.filter(isPosition) : [];
  if (coordinates.length < 2 || !isDistance(answer.meters) || !isDistance(answer.seconds)) {
    throw new ServiceError("Der eigene Routendienst hat unverständlich geantwortet. Bitte erneut versuchen.");
  }
  const steps = (Array.isArray(answer.steps) ? answer.steps : []).filter(isStep).map(cleanStep);
  return { coordinates, meters: answer.meters, seconds: answer.seconds, steps };
}

function cleanStep(step: RouteStep): RouteStep {
  return {
    turn: step.turn,
    street: typeof step.street === "string" && step.street.trim() !== "" ? step.street : null,
    at: step.at,
    meters: step.meters,
    ...(typeof step.exit === "string" && /^\d+$/.test(step.exit) ? { exit: step.exit } : {}),
    ...Object.fromEntries((["ref", "towards", "towardsRef", "junction"] as const).flatMap((key) => {
      const value = step[key];
      return typeof value === "string" && value.trim() !== "" && value.trim().length <= 120 ? [[key, value.trim()]] : [];
    })),
  };
}

function isPosition(value: unknown): value is [number, number] {
  return (
    Array.isArray(value) && value.length >= 2 && Number.isFinite(value[0]) && Number.isFinite(value[1]) &&
    Math.abs(value[0]) <= 180 && Math.abs(value[1]) <= 90
  );
}

function isDistance(value: unknown): value is number {
  return typeof value === "number" && Number.isFinite(value) && value >= 0;
}

function isStep(value: unknown): value is RouteStep {
  const step = value as RouteStep;
  return typeof step === "object" && step !== null && TURNS.has(step.turn) && isPosition(step.at) && isDistance(step.meters);
}

// --- Transit (POST /transit, /trips; GET /status) -------------------------------------------------------------------------

export interface Stop {
  name: string;
  platform: string | null;
  id: string | null;
}

export interface Leg {
  mode: string;
  line: string | null;
  lineName: string | null;
  tripName: string | null;
  headsign: string | null;
  from: Stop | null;
  to: Stop | null;
  /** Milliseconds; with live data they already include the delays. */
  departure: number;
  arrival: number;
  /** Seconds; null where the ride has no live data. */
  departureDelay: number | null;
  arrivalDelay: number | null;
  cancelled: boolean;
  meters: number;
  coordinates: [number, number][];
  /** Turns of a walk or bicycle leg; empty for rides. */
  steps: RouteStep[];
  trip: string | null;
  serviceDate: string | null;
  /** A ride with a rental bicycle (#78); null for the own bicycle and everything else. */
  rental: Rental | null;
  /** The line's colour and the colour of text on it from the operator's timetable data, as "#rrggbb"; null where it has none (#233). */
  color: string | null;
  textColor: string | null;
  /** Of a train: LONG_DISTANCE, REGIONAL or SUBURBAN, as the own service tells them apart; null for other vehicles. */
  service: string | null;
  /** Stops a ride passes between [from] and [to]; empty for walking and cycling. */
  stops: PassedStop[];
}

/** A stop passed on a ride: its name where the timetable has one, where it lies, and when the ride gets there (live or planned). */
export interface PassedStop {
  name: string | null;
  at: [number, number];
  arrival: number;
}

/**
 * A rental bicycle: its system, the station to pick it up at and the one to leave it at (null where it stands free or may be
 * left anywhere the system allows), and the operator's own page for it.
 */
export interface Rental {
  system: string | null;
  pickUp: string | null;
  dropOff: string | null;
  electric: boolean;
  link: string | null;
  /** Back to a station ("station") or the one it came from ("same_station") even where the planner names none. */
  returnTo: "station" | "same_station" | null;
}

/** [live]: the gateway had fresh live data when it planned; rides without delays then simply have none. */
export interface Connection {
  departure: number;
  arrival: number;
  legs: Leg[];
  live: boolean;
}

export const NO_CONNECTION = "Keine ÖPNV-Verbindung für diese Punkte zur gewählten Zeit gefunden. Andere Zeit wählen oder Start bzw. Ziel ändern.";
export const NO_REGIONAL_CONNECTION = "Nur mit Nahverkehr keine Verbindung für diese Punkte zur gewählten Zeit gefunden. Andere Zeit wählen oder „Nur Nahverkehr“ ausschalten.";
export const NO_REGIONAL_SERVICE = "Der eigene Dienst kann gerade nicht nur mit Nahverkehr planen. „Nur Nahverkehr“ ausschalten, um alle Verbindungen zu sehen.";
// Bike & Ride is only a suggestion beside transit; these refusals leave it out and are never shown.
export const NO_BIKE_AND_RIDE = "Keine Verbindung mit Rad und ÖPNV für diese Punkte zur gewählten Zeit gefunden.";
export const NO_BIKE_AND_RIDE_SERVICE = "Der eigene Dienst plant Rad + ÖPNV noch nicht.";
// The rental suggestion likewise; worded as the app's NO_RENTAL and NO_RENTAL_SERVICE.
export const NO_RENTAL = "Keine Verbindung mit Leihrad und ÖPNV für diese Punkte zur gewählten Zeit gefunden.";
export const NO_RENTAL_SERVICE = "Der eigene Dienst plant gerade nicht mit Leihrädern.";

export const CYCLING_FASTER = "Mit dem Rad direkt bist du schneller am Ziel";

/** Every connection with the bicycle took longer than cycling the whole way (#137); gateways before it never send this. */
export function cyclingFaster(answer: Record<string, unknown> | null): ServiceError | null {
  if (answer?.error !== "cycling_faster") return null;
  const cycling = answer.cycling as Record<string, unknown> | null | undefined;
  const seconds = cycling?.seconds, meters = cycling?.meters;
  const way = typeof seconds === "number" && seconds >= 1 && seconds <= 86_400 && typeof meters === "number" && Number.isFinite(meters) && meters > 0
    ? ` (${minutes(seconds)}, ${distanceLabel(meters)})` : "";
  return new ServiceError(`${CYCLING_FASTER}${way} als mit jeder Verbindung mit Rad und ÖPNV. Modus Fahrrad wählen.`, "none");
}

function transitPoint(point: Endpoint) {
  return point.station ? { lat: point.lat, lon: point.lon, station: true } : { lat: point.lat, lon: point.lon };
}

/** How the stops are reached: on foot, with the own bicycle left at the first stop ("park"), or also with a rental bicycle. */
export type Access = "walk" | "park" | "rental";

/**
 * Up to three connections around [at], leaving then or (with [arriveBy]) arriving by then; with [access] "park" by bicycle to
 * the first stop, with "rental" also by rental bicycle to the first stop and from the last one. [regionalOnly] leaves out what a
 * Deutschlandticket does not cover.
 */
export async function transit(start: Endpoint, destination: Endpoint, at: Wall, arriveBy: boolean, access: Access, regionalOnly: boolean,
                              signal?: AbortSignal): Promise<Connection[]> {
  const body = {
    start: transitPoint(start), destination: transitPoint(destination), date: at.date, time: at.time, arriveBy,
    ...(access !== "walk" ? { bicycle: access } : {}),
    ...(regionalOnly ? { regionalOnly: true } : {}),
  };
  const answer = await post<Record<string, unknown>>("/transit", body, "ÖPNV-Dienst", signal, (status, refusal) =>
    status !== 422 ? null
    : refusal?.error === "regional_unavailable" ? new ServiceError(NO_REGIONAL_SERVICE, "none")
    : access === "rental" && refusal?.error === "rental_unavailable" ? new ServiceError(NO_RENTAL_SERVICE, "none")
    : access === "rental" ? notPlannable(refusal, new ServiceError(NO_RENTAL, "time"), "mit Leihrad planen")
    : access === "park" ? cyclingFaster(refusal) ?? notPlannable(refusal, new ServiceError(NO_BIKE_AND_RIDE, "time"), "Rad + ÖPNV planen")
    : notPlannable(refusal, new ServiceError(regionalOnly ? NO_REGIONAL_CONNECTION : NO_CONNECTION, "time"), "ÖPNV planen"),
  );
  let connections: Connection[];
  try {
    connections = parseConnections(answer);
  } catch {
    throw new ServiceError("Der eigene ÖPNV-Dienst hat keine gültigen Verbindungen geliefert. Bitte erneut versuchen.");
  }
  // A gateway from before Bike & Ride ignores the bicycle and answers with walks; those are no answer to this mode.
  if (access === "park" && connections.length > 0 && !connections.some((c) => c.legs.some((leg) => leg.mode === "BICYCLE"))) {
    throw new ServiceError(NO_BIKE_AND_RIDE_SERVICE, "none");
  }
  return connections;
}

function fail(): never {
  throw new Error("invalid");
}

const text = (value: unknown) => (typeof value === "string" && value.trim() !== "" ? value.trim() : null);
const millis = (value: unknown) => (typeof value === "number" && Number.isFinite(value) ? value : fail());
const delay = (value: unknown) => (value === null || value === undefined ? null : typeof value === "number" && Math.abs(value) <= 86_400 ? value : fail());

function stop(value: unknown): Stop | null {
  if (value === null || value === undefined) return null;
  const json = value as Record<string, unknown>;
  const name = text(json.name) ?? fail();
  return { name, platform: text(json.platform), id: text(json.id) };
}

/** Like the app's parseConnections: an answer that does not hold together is refused as a whole, never shown in part. */
export function parseConnections(answer: Record<string, unknown>): Connection[] {
  const live = answer.schedule === "realtime";
  const list = Array.isArray(answer.connections) ? answer.connections : fail();
  return list.map((item) => {
    const json = item as Record<string, unknown>;
    const legs = (Array.isArray(json.legs) ? json.legs : fail()).map((value): Leg => {
      const leg = value as Record<string, unknown>;
      const coordinates = (Array.isArray(leg.coordinates) ? leg.coordinates : fail()).map((point) => (isPosition(point) ? point : fail()));
      const meters = isDistance(leg.meters) ? leg.meters : fail();
      const departure = millis(leg.departure);
      const arrival = millis(leg.arrival);
      if (arrival < departure) fail();
      return {
        mode: text(leg.mode) ?? fail(),
        line: text(leg.line), lineName: text(leg.lineName), tripName: text(leg.tripName), headsign: text(leg.headsign),
        from: stop(leg.from), to: stop(leg.to),
        departure, arrival,
        departureDelay: delay(leg.departureDelay), arrivalDelay: delay(leg.arrivalDelay),
        cancelled: leg.cancelled === true,
        meters, coordinates,
        steps: (Array.isArray(leg.steps) ? leg.steps : []).filter(isStep).map(cleanStep),
        trip: text(leg.trip), serviceDate: text(leg.serviceDate),
        rental: rental(leg.rental),
        color: parseLineColor(leg.color), textColor: parseLineColor(leg.textColor), service: text(leg.service),
        stops: (Array.isArray(leg.stops) ? leg.stops : []).flatMap(passedStop),
      };
    });
    if (legs.length === 0) fail();
    const departure = millis(json.departure);
    const arrival = millis(json.arrival);
    if (arrival < departure) fail();
    return { departure, arrival, legs, live };
  });
}

/** A passed stop that does not hold together is left out, as in the app; the ride is still shown. */
function passedStop(value: unknown): PassedStop[] {
  if (typeof value !== "object" || value === null) return [];
  const json = value as Record<string, unknown>;
  if (!isPosition(json.at) || typeof json.arrival !== "number" || !Number.isFinite(json.arrival)) return [];
  return [{ name: text(json.name), at: json.at, arrival: json.arrival }];
}

/** Only plain https links of a rental are kept, as in the app, so the page never opens anything else from an operator's feed. */
function rental(value: unknown): Rental | null {
  if (typeof value !== "object" || value === null) return null;
  const json = value as Record<string, unknown>;
  const name = (field: unknown) => { const t = text(field); return t && t.length <= 120 ? t : null; };
  return { system: name(json.system), pickUp: name(json.pickUp), dropOff: name(json.dropOff), electric: json.electric === true, link: httpsLink(json.link),
    returnTo: json.returnTo === "station" || json.returnTo === "same_station" ? json.returnTo : null };
}

export function httpsLink(value: unknown): string | null {
  if (typeof value !== "string" || value.length > 500) return null;
  try {
    const url = new URL(value);
    return url.protocol === "https:" && url.hostname !== "" && url.username === "" && url.password === "" && url.port === "" ? url.href : null;
  } catch {
    return null;
  }
}

/** What identifies a ride when asking for its live state. */
export interface TripRef {
  trip: string;
  serviceDate: string;
  from: string;
  to: string;
}

export interface TripStatus {
  cancelled: boolean;
  departureDelay: number | null;
  arrivalDelay: number | null;
}

const TRIP_ID = /^[A-Za-z0-9_.:-]{1,80}$/;

/** A ride the gateway's /trips accepts; others are not asked for (the gateway would refuse the whole request). */
export function tripRef(leg: Leg): TripRef | null {
  const ref = { trip: leg.trip, serviceDate: leg.serviceDate, from: leg.from?.id, to: leg.to?.id };
  if (!ref.trip || !ref.serviceDate || !ref.from || !ref.to) return null;
  if (![ref.trip, ref.from, ref.to].every((id) => TRIP_ID.test(id!)) || !/^\d{4}-\d{2}-\d{2}$/.test(ref.serviceDate)) return null;
  return ref as TripRef;
}

/** The live state of up to six rides, in the order asked. */
export async function trips(refs: TripRef[], signal?: AbortSignal): Promise<TripStatus[]> {
  const answer = await post<{ trips?: unknown }>("/trips", { trips: refs }, "ÖPNV-Dienst", signal);
  const list = Array.isArray(answer.trips) && answer.trips.length === refs.length ? answer.trips : null;
  if (!list) throw new ServiceError("Der eigene ÖPNV-Dienst hat unverständlich geantwortet.");
  try {
    return list.map((value) => {
      const json = value as Record<string, unknown>;
      return { cancelled: json.cancelled === true, departureDelay: delay(json.departureDelay), arrivalDelay: delay(json.arrivalDelay) };
    });
  } catch {
    throw new ServiceError("Der eigene ÖPNV-Dienst hat unverständlich geantwortet.");
  }
}

/** What the active data release states; nothing is guessed when it is missing. */
export interface DataStatus {
  maintenance: boolean;
  realtime: boolean;
  firstDay: string | null;
  lastDay: string | null;
  feedVersion: string | null;
  transitAttribution: string | null;
  transitArea: string | null;
  /** Only services with car routes name an area for them; without it the page offers no car. */
  carArea: string | null;
  /** The active data marks long-distance trains, so transit can be planned without them. */
  regionalOnly: boolean;
  /** The active data plans with rental bicycles (#78); [rentalAttribution] names their source. */
  rental: boolean;
  rentalAttribution: string | null;
}

export async function status(signal?: AbortSignal): Promise<DataStatus | null> {
  try {
    const response = await fetch(`${API}/status`, { cache: "no-store", signal });
    if (response.status !== 200) return null;
    const json = (await response.json()) as Record<string, unknown>;
    const release = (json.release ?? {}) as Record<string, unknown>;
    const timetable = (release.timetable ?? {}) as Record<string, unknown>;
    const areas = (release.planningAreas ?? null) as Record<string, unknown> | null;
    const day = (value: unknown) => (typeof value === "string" && /^\d{4}-\d{2}-\d{2}$/.test(value) ? value : null);
    return {
      maintenance: json.maintenance === true,
      realtime: json.realtime === true,
      firstDay: day(timetable.firstDay),
      lastDay: day(timetable.lastDay),
      feedVersion: text(timetable.feedVersion),
      transitAttribution: text(release.transitAttribution),
      transitArea: areas ? text(areas.transit) : text(release.planningArea),
      carArea: areas ? text(areas.car) : null,
      regionalOnly: release.regionalOnly === true,
      rental: typeof release.rental === "object" && release.rental !== null,
      rentalAttribution: text((release.rental as Record<string, unknown> | null | undefined)?.attribution),
    };
  } catch {
    return null;
  }
}

/**
 * The city the own service places this connection in by its IP address (#186), for the first view of the map when the
 * own position is not known; null when it cannot say. The service looks the address up in its own table and keeps nothing.
 */
export async function roughLocation(signal?: AbortSignal): Promise<Point | null> {
  try {
    const response = await fetch(`${API}/locate`, { cache: "no-store", signal });
    if (response.status !== 200) return null;
    const place = ((await response.json()) as { place?: unknown }).place as Record<string, unknown> | null | undefined;
    const lat = place?.lat, lon = place?.lon;
    if (typeof lat !== "number" || typeof lon !== "number" || Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
    return { lat, lon };
  } catch {
    return null;
  }
}
