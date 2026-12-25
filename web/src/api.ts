import { type Failure, type Planning, type Service, ServiceError } from "./failures";
import { parseLineColor } from "./lines";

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
  /** Kind and place of a chosen place ("Café · Altstadt-Nord, Köln"), as the app's Endpoint.detail. */
  detail?: string;
  /** The place's OSM opening_hours, kept with the destination for the line in the planning. */
  hours?: string;
}

/**
 * What OSM knows about a place beyond its name, as far as the own search has it. [wheelchair] is "yes", "limited" or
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

/** A wall-clock time in Europe/Berlin, "YYYY-MM-DD" and "HH:MM" (transit.ts's Wall). */
interface WallTime {
  date: string;
  time: string;
}

/**
 * The reason of its own the gateway gives when it refuses a request (status and parsed JSON body, if any); null for a refusal
 * without one. The page explains every failure through failures.ts; this adapter only reads what the gateway says.
 */
type Refused = (status: number, answer: Record<string, unknown> | null) => Failure | null;

/** How long an answer may take, its body included: planning as long as the app waits for it, everything else shorter. */
const PLANNING_LIMIT_MS = 25_000;
const ANSWER_LIMIT_MS = 15_000;
const STATUS_LIMIT_MS = 10_000;
const LOCATE_LIMIT_MS = 5_000;

/** The service took longer than the page waits. */
class TimedOut extends Error {}

/**
 * [ask] with a signal that ends it when [signal] does or after [ms]. The first rejects with an AbortError, as a cancelled fetch
 * does, the second with [TimedOut]: what the page gave up on is never told as a failure of the service.
 */
async function within<T>(ms: number, signal: AbortSignal | undefined, ask: (signal: AbortSignal) => Promise<T>): Promise<T> {
  const controller = new AbortController();
  let cancel = () => {};
  let timer: ReturnType<typeof setTimeout> | undefined;
  const ended = new Promise<never>((_, reject) => {
    const end = (reason: Error) => {
      reject(reason);
      controller.abort(reason);
    };
    cancel = () => end(new DOMException("aborted", "AbortError"));
    timer = setTimeout(() => end(new TimedOut()), ms);
  });
  signal?.addEventListener("abort", cancel, { once: true });
  if (signal?.aborted) cancel();
  try {
    return await Promise.race([ended, ask(controller.signal)]);
  } finally {
    clearTimeout(timer);
    signal?.removeEventListener("abort", cancel);
  }
}

const isObject = (value: unknown): value is Record<string, unknown> => typeof value === "object" && value !== null && !Array.isArray(value);

/** The JSON object in [text], or null when it holds none. */
function jsonObject(text: string): Record<string, unknown> | null {
  try {
    const value: unknown = JSON.parse(text);
    return isObject(value) ? value : null;
  } catch {
    return null;
  }
}

async function post<T>(path: string, body: unknown, service: Service, signal?: AbortSignal, refused?: Refused): Promise<T> {
  const limit = path === "/route" || path === "/transit" ? PLANNING_LIMIT_MS : ANSWER_LIMIT_MS;
  const { response, text } = await within(limit, signal, async (ending) => {
    const response = await fetch(API + path, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
      cache: "no-store",
      signal: ending,
    });
    // A refusal says enough by its status, also when its body breaks off.
    const text = await response.text().catch((error: unknown) => {
      if (response.status === 200) throw error;
      return "";
    });
    return { response, text };
  }).catch((error: Error) => {
    if (error.name === "AbortError") throw error;
    throw new ServiceError({ kind: error instanceof TimedOut ? "timed_out" : "unreachable", service });
  });
  const answer = jsonObject(text);
  if (response.status !== 200) {
    if (response.status === 503 && answer?.error === "maintenance") throw new ServiceError({ kind: "maintenance" });
    if (response.status === 429) throw new ServiceError({ kind: "rate_limited", retryAfter: response.headers.get("Retry-After") });
    throw new ServiceError(refused?.(response.status, answer) ?? { kind: "unavailable", service });
  }
  if (!answer) throw new ServiceError({ kind: "invalid_answer", service });
  return answer as T;
}

/** The JSON object of a GET, or null for any other answer or none in time. */
async function read(path: string, limit: number, signal?: AbortSignal): Promise<Record<string, unknown> | null> {
  try {
    return await within(limit, signal, async (ending) => {
      const response = await fetch(API + path, { cache: "no-store", signal: ending });
      return response.status === 200 ? jsonObject(await response.text()) : null;
    });
  } catch {
    return null;
  }
}

/** Up to eight places; with [near], places close to it first (the gateway rounds it before passing it on). */
export async function search(query: string, near: Point | null, signal?: AbortSignal): Promise<Place[]> {
  const answer = await post<{ places?: unknown }>("/search", near ? { query, near } : { query }, "search", signal, (status) =>
    status === 400 ? { kind: "query_refused" } : null,
  );
  if (!Array.isArray(answer.places)) throw new ServiceError({ kind: "invalid_answer", service: "search" });
  return answer.places.map(placeFrom).filter((place): place is Place => place !== null);
}

/**
 * The search's entry for a place tapped on the map: the same name within about 100 m of its symbol, with kind,
 * address and details; null when the search does not know it. Only the place's own position goes to the service.
 */
export async function placeAt(name: string, point: Point, signal?: AbortSignal): Promise<Place | null> {
  const answer = await post<{ place?: unknown }>(
    "/place",
    { name, point: { lat: point.lat, lon: point.lon } },
    "search",
    signal,
    (status) => (status === 400 ? { kind: "place_refused" } : null),
  );
  return answer.place ? placeFrom(answer.place) : null;
}

function placeFrom(value: unknown): Place | null {
  const place = value as Record<string, unknown>;
  if (typeof place !== "object" || place === null || typeof place.name !== "string" || place.name.trim() === "") return null;
  if (typeof place.lat !== "number" || typeof place.lon !== "number" || !Number.isFinite(place.lat) || !Number.isFinite(place.lon))
    return null;
  const word = (key: string) => (typeof place[key] === "string" && (place[key] as string).trim() !== "" ? (place[key] as string) : null);
  const details = placeDetails(place.details);
  return {
    name: place.name,
    locality: word("locality"),
    category: word("category"),
    type: word("type"),
    lat: place.lat,
    lon: place.lon,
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
    // biome-ignore lint/suspicious/noControlCharactersInRegex: control characters are exactly what this refuses.
    return trimmed !== "" && trimmed.length <= limit && !/[\u0000-\u001f\u007f-\u009f]/.test(trimmed) ? trimmed : undefined;
  };
  const details: PlaceDetails = {};
  const hours = text("openingHours", 255);
  if (hours) details.openingHours = hours;
  const phone = text("phone", 40);
  if (phone && /^\+?[0-9][0-9 ()/.-]{2,30}$/.test(phone)) details.phone = phone;
  const website = text("website", 255);
  if (website) {
    try {
      const url = new URL(website);
      if ((url.protocol === "https:" || url.protocol === "http:") && url.hostname !== "" && url.username === "" && url.password === "")
        details.website = website;
    } catch {
      // Not a link: left out.
    }
  }
  const wheelchair = text("wheelchair", 10);
  if (wheelchair === "yes" || wheelchair === "limited" || wheelchair === "no") details.wheelchair = wheelchair;
  return Object.keys(details).length ? details : undefined;
}

export type Turn =
  | "DEPART"
  | "CONTINUE"
  | "SLIGHT_LEFT"
  | "LEFT"
  | "SHARP_LEFT"
  | "SLIGHT_RIGHT"
  | "RIGHT"
  | "SHARP_RIGHT"
  | "UTURN"
  | "ROUNDABOUT"
  | "KEEP_LEFT"
  | "KEEP_RIGHT"
  | "ARRIVE";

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
  /** On foot: the step leads over stairs, with their name in [street] where they have one. */
  way?: "stairs";
}

/** A street route: by bicycle, by car or on foot. */
export interface BicycleRoute {
  coordinates: [number, number][];
  meters: number;
  seconds: number;
  steps: RouteStep[];
}

const TURNS = new Set<string>([
  "DEPART",
  "CONTINUE",
  "SLIGHT_LEFT",
  "LEFT",
  "SHARP_LEFT",
  "SLIGHT_RIGHT",
  "RIGHT",
  "SHARP_RIGHT",
  "UTURN",
  "ROUNDABOUT",
  "KEEP_LEFT",
  "KEEP_RIGHT",
]);

/**
 * Reasons the gateway proves in a 422 answer when it could not plan [planning]. Anything it does not state stays [nothing], so a
 * generic failure is never presented as missing coverage or as an outdated timetable.
 */
export function notPlannable(answer: Record<string, unknown> | null, planning: Planning, nothing: Failure): Failure {
  if (answer?.error === "outside_area") return outsideArea(answer, planning) ?? nothing;
  if (answer?.error === "outside_schedule") return outsideSchedule(answer);
  return nothing;
}

/** Which of the points lie outside the area, and the area's name if the gateway gives a short one; null if it names no point. */
function outsideArea(answer: Record<string, unknown>, planning: Planning): Failure | null {
  const points = new Set(Array.isArray(answer.points) ? answer.points : []);
  const start = points.has("start");
  const destination = points.has("destination");
  if (!start && !destination) return null;
  const area = typeof answer.area === "string" ? answer.area.trim() : "";
  return {
    kind: "outside_area",
    planning,
    points: start && destination ? "both" : start ? "start" : "destination",
    area: area !== "" && area.length <= 60 ? area : null,
  };
}

/** The first and last service day, when the gateway gives both in order. */
function outsideSchedule(answer: Record<string, unknown>): Failure {
  const days = Array.isArray(answer.serviceDays) ? answer.serviceDays : [];
  const valid = days.length === 2 && days.every((day) => typeof day === "string" && /^\d{4}-\d{2}-\d{2}$/.test(day)) && days[0] <= days[1];
  return { kind: "outside_schedule", days: valid ? [days[0], days[1]] : null };
}

/** The bicycle route between two points from the own GraphHopper, through the gateway's POST /route. */
export async function bicycleRoute(start: Point, destination: Point, signal?: AbortSignal): Promise<BicycleRoute> {
  return streetRoute(start, destination, "bicycle", signal);
}

/** The car route, without live traffic; a gateway from before car routes refuses the mode. */
export async function carRoute(start: Point, destination: Point, signal?: AbortSignal): Promise<BicycleRoute> {
  return streetRoute(start, destination, "car", signal);
}

/** The whole way on foot; a gateway from before walking routes answers 400 to the mode. */
export async function walkRoute(start: Point, destination: Point, signal?: AbortSignal): Promise<BicycleRoute> {
  return streetRoute(start, destination, "walk", signal);
}

async function streetRoute(
  start: Point,
  destination: Point,
  planning: "bicycle" | "car" | "walk",
  signal?: AbortSignal,
): Promise<BicycleRoute> {
  const body = {
    start: { lat: start.lat, lon: start.lon },
    destination: { lat: destination.lat, lon: destination.lon },
    ...(planning === "bicycle" ? {} : { mode: planning }),
  };
  const answer = await post<Partial<BicycleRoute>>("/route", body, "route", signal, (status, refusal) => {
    if (status === 400 && planning === "walk") return { kind: "not_offered", what: "walk" };
    if (status !== 422) return null;
    if (planning === "car" && refusal?.error === "no_car") return { kind: "not_offered", what: "car" };
    if (planning === "walk" && refusal?.error === "too_far") return { kind: "too_far" };
    return notPlannable(refusal, planning, { kind: "nothing_found", planning, regionalOnly: false });
  });
  const coordinates = Array.isArray(answer.coordinates) ? answer.coordinates.filter(isPosition) : [];
  if (coordinates.length < 2 || !isDistance(answer.meters) || !isDistance(answer.seconds)) {
    throw new ServiceError({ kind: "invalid_answer", service: "route" });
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
    ...(step.way === "stairs" ? { way: step.way } : {}),
    ...Object.fromEntries(
      (["ref", "towards", "towardsRef", "junction"] as const).flatMap((key) => {
        const value = step[key];
        return typeof value === "string" && value.trim() !== "" && value.trim().length <= 120 ? [[key, value.trim()]] : [];
      }),
    ),
  };
}

function isPosition(value: unknown): value is [number, number] {
  return (
    Array.isArray(value) &&
    value.length >= 2 &&
    Number.isFinite(value[0]) &&
    Number.isFinite(value[1]) &&
    Math.abs(value[0]) <= 180 &&
    Math.abs(value[1]) <= 90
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
  /** Of a cancelled ride without fresh live data since: when the service last told the cancellation (transitSearch.ts). */
  lastKnown?: number;
  meters: number;
  coordinates: [number, number][];
  /** Turns of a walk or bicycle leg; empty for rides. */
  steps: RouteStep[];
  trip: string | null;
  serviceDate: string | null;
  /** A ride with a rental bicycle; null for the own bicycle and everything else. */
  rental: Rental | null;
  /** The line's colour and the colour of text on it from the operator's timetable data, as "#rrggbb"; null where it has none. */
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

/**
 * [live]: the gateway had fresh live data the last time it was heard for this connection, at most five minutes ago
 * (transitSearch.ts); rides without delays then simply have none.
 */
export interface Connection {
  departure: number;
  arrival: number;
  legs: Leg[];
  live: boolean;
}

/** Every connection with the bicycle took longer than cycling the whole way; gateways before it never send this. */
export function cyclingFaster(answer: Record<string, unknown> | null): Failure | null {
  if (answer?.error !== "cycling_faster") return null;
  const cycling = answer.cycling as Record<string, unknown> | null | undefined;
  const seconds = cycling?.seconds,
    meters = cycling?.meters;
  const known =
    typeof seconds === "number" && seconds >= 1 && seconds <= 86_400 && typeof meters === "number" && Number.isFinite(meters) && meters > 0;
  return { kind: "cycling_faster", seconds: known ? seconds : null, meters: known ? meters : null };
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
export async function transit(
  start: Endpoint,
  destination: Endpoint,
  at: WallTime,
  arriveBy: boolean,
  access: Access,
  regionalOnly: boolean,
  signal?: AbortSignal,
): Promise<Connection[]> {
  const body = {
    start: transitPoint(start),
    destination: transitPoint(destination),
    date: at.date,
    time: at.time,
    arriveBy,
    ...(access !== "walk" ? { bicycle: access } : {}),
    ...(regionalOnly ? { regionalOnly: true } : {}),
  };
  const answer = await post<Record<string, unknown>>("/transit", body, "transit", signal, (status, refusal) =>
    status === 422 ? transitRefusal(refusal, access, regionalOnly) : null,
  );
  let connections: Connection[];
  try {
    connections = parseConnections(answer);
  } catch {
    throw new ServiceError({ kind: "invalid_answer", service: "transit" });
  }
  // A gateway from before Bike & Ride ignores the bicycle and answers with walks; those are no answer to this mode.
  if (access === "park" && connections.length > 0 && !connections.some((c) => c.legs.some((leg) => leg.mode === "BICYCLE"))) {
    throw new ServiceError({ kind: "not_offered", what: "bike_and_ride" });
  }
  return connections;
}

/** Why the gateway could not plan transit with [access], as far as its 422 answer says. */
function transitRefusal(refusal: Record<string, unknown> | null, access: Access, regionalOnly: boolean): Failure {
  if (refusal?.error === "regional_unavailable") return { kind: "not_offered", what: "regional_only" };
  if (access === "rental" && refusal?.error === "rental_unavailable") return { kind: "not_offered", what: "rental" };
  const faster = access === "park" ? cyclingFaster(refusal) : null;
  const planning: Planning = access === "walk" ? "transit" : access;
  return faster ?? notPlannable(refusal, planning, { kind: "nothing_found", planning, regionalOnly });
}

function fail(): never {
  throw new Error("invalid");
}

const text = (value: unknown) => (typeof value === "string" && value.trim() !== "" ? value.trim() : null);
const millis = (value: unknown) => (typeof value === "number" && Number.isFinite(value) ? value : fail());
const delay = (value: unknown) =>
  value === null || value === undefined ? null : typeof value === "number" && Math.abs(value) <= 86_400 ? value : fail();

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
    const legs = (Array.isArray(json.legs) ? json.legs : fail()).map(parseLeg);
    if (legs.length === 0) fail();
    const departure = millis(json.departure);
    const arrival = millis(json.arrival);
    if (arrival < departure) fail();
    return { departure, arrival, legs, live };
  });
}

function parseLeg(value: unknown): Leg {
  const leg = value as Record<string, unknown>;
  const coordinates = (Array.isArray(leg.coordinates) ? leg.coordinates : fail()).map((point) => (isPosition(point) ? point : fail()));
  const meters = isDistance(leg.meters) ? leg.meters : fail();
  const departure = millis(leg.departure);
  const arrival = millis(leg.arrival);
  if (arrival < departure) fail();
  return {
    mode: text(leg.mode) ?? fail(),
    line: text(leg.line),
    lineName: text(leg.lineName),
    tripName: text(leg.tripName),
    headsign: text(leg.headsign),
    from: stop(leg.from),
    to: stop(leg.to),
    departure,
    arrival,
    departureDelay: delay(leg.departureDelay),
    arrivalDelay: delay(leg.arrivalDelay),
    cancelled: leg.cancelled === true,
    meters,
    coordinates,
    steps: (Array.isArray(leg.steps) ? leg.steps : []).filter(isStep).map(cleanStep),
    trip: text(leg.trip),
    serviceDate: text(leg.serviceDate),
    rental: rental(leg.rental),
    color: parseLineColor(leg.color),
    textColor: parseLineColor(leg.textColor),
    service: text(leg.service),
    stops: (Array.isArray(leg.stops) ? leg.stops : []).flatMap(passedStop),
  };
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
  const name = (field: unknown) => {
    const t = text(field);
    return t && t.length <= 120 ? t : null;
  };
  return {
    system: name(json.system),
    pickUp: name(json.pickUp),
    dropOff: name(json.dropOff),
    electric: json.electric === true,
    link: httpsLink(json.link),
    returnTo: json.returnTo === "station" || json.returnTo === "same_station" ? json.returnTo : null,
  };
}

export function httpsLink(value: unknown): string | null {
  if (typeof value !== "string" || value.length > 500) return null;
  try {
    const url = new URL(value);
    return url.protocol === "https:" && url.hostname !== "" && url.username === "" && url.password === "" && url.port === ""
      ? url.href
      : null;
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
// GTFS ids may be any text; DELFI's stop ids hold spaces, "#" or umlauts ("de:09162:113:3:BMN 1").
// biome-ignore lint/suspicious/noControlCharactersInRegex: control characters are exactly what this refuses.
const STOP_ID = /^[^\x00-\x1f\x7f,]{1,80}$/u;

/** A ride the gateway's /trips accepts; others are not asked for (the gateway would refuse the whole request). */
export function tripRef(leg: Leg): TripRef | null {
  const ref = { trip: leg.trip, serviceDate: leg.serviceDate, from: leg.from?.id, to: leg.to?.id };
  if (!ref.trip || !ref.serviceDate || !ref.from || !ref.to) return null;
  if (!TRIP_ID.test(ref.trip) || ![ref.from, ref.to].every((id) => STOP_ID.test(id!)) || !/^\d{4}-\d{2}-\d{2}$/.test(ref.serviceDate))
    return null;
  return ref as TripRef;
}

/**
 * The live state of up to six rides, in the order asked; null for a ride whose lookup took too long, and instead of them all where
 * the service's live data are not fresh. Neither says anything about a ride, unlike a state without delays.
 */
export async function trips(refs: TripRef[], signal?: AbortSignal): Promise<(TripStatus | null)[] | null> {
  const answer = await post<{ live?: unknown; trips?: unknown }>("/trips", { trips: refs }, "transit", signal);
  const list = Array.isArray(answer.trips) && answer.trips.every(isObject) ? answer.trips : null;
  if (list?.length !== refs.length) throw new ServiceError({ kind: "invalid_answer", service: "transit" });
  if (answer.live === false) return null;
  try {
    return list.map((json) =>
      json.timedOut === true
        ? null
        : { cancelled: json.cancelled === true, departureDelay: delay(json.departureDelay), arrivalDelay: delay(json.arrivalDelay) },
    );
  } catch {
    throw new ServiceError({ kind: "invalid_answer", service: "transit" });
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
  /** The service plans whole ways on foot; without it the page offers no walking. */
  walk: boolean;
  /** The active data marks long-distance trains, so transit can be planned without them. */
  regionalOnly: boolean;
  /** The active data plans with rental bicycles; [rentalAttribution] names their source. */
  rental: boolean;
  rentalAttribution: string | null;
}

export async function status(signal?: AbortSignal): Promise<DataStatus | null> {
  const json = await read("/status", STATUS_LIMIT_MS, signal);
  if (!json) return null;
  try {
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
      walk: release.walk === true,
      regionalOnly: release.regionalOnly === true,
      rental: typeof release.rental === "object" && release.rental !== null,
      rentalAttribution: text((release.rental as Record<string, unknown> | null | undefined)?.attribution),
    };
  } catch {
    return null;
  }
}

/**
 * The city the own service places this connection in by its IP address, for the first view of the map when the
 * own position is not known; null when it cannot say. The service looks the address up in its own table and keeps nothing.
 */
export async function roughLocation(signal?: AbortSignal): Promise<Point | null> {
  const place = (await read("/locate", LOCATE_LIMIT_MS, signal))?.place as Record<string, unknown> | null | undefined;
  const lat = place?.lat,
    lon = place?.lon;
  if (typeof lat !== "number" || typeof lon !== "number" || !Number.isFinite(lat) || !Number.isFinite(lon)) return null;
  return Math.abs(lat) > 90 || Math.abs(lon) > 180 ? null : { lat, lon };
}
