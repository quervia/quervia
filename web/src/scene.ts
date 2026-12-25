import type { Feature, FeatureCollection, Geometry } from "geojson";
import type { BicycleRoute, Connection, Point } from "./api";
import { lineColors } from "./lines";
import { onStreet, rides, transferAfter } from "./transit";

/**
 * What the map draws above its own layers: start and destination, the open place, the route or the shown connection with
 * the stops where its rides begin and end and its transfers, and the own position with its accuracy. Built from the state by
 * [sceneOf], a pure function; the map adapter (mapScene.ts) only shows it.
 */
export interface Scene {
  endpoints: { kind: "start" | "destination"; at: Position }[];
  place: Position | null;
  /** Rides in their line colours, the bicycle and car route in the accent ([color] null), walks and the route on foot dotted. */
  lines: { coordinates: Position[]; walk: boolean; color: string | null }[];
  /** Getting on and off, in the colour of the ride. */
  stops: { at: Position; color: string }[];
  /**
   * A transfer from the stop of arrival to the one of departure: a capsule where both read as one place at the map's zoom
   * ([drawnAsCapsule]); farther apart only the two stops' own dots and the dotted walk.
   */
  transfers: [Position, Position][];
  position: { at: Position; accuracy: number } | null;
}

/** Longitude, latitude, as GeoJSON has them. */
export type Position = [number, number];

/** What the scene is made from. */
export interface Shown {
  start: Point | null;
  destination: Point | null;
  place: Point | null;
  /** The street route while its mode is the shown one. */
  route: BicycleRoute | null;
  /** [route] is a way on foot. */
  onFoot: boolean;
  /** The connection the map shows while transit is the shown mode: the open trip, the row pointed at, or the first that runs. */
  connection: Connection | null;
  /** The own position and its accuracy in metres. */
  position: (Point & { accuracy: number }) | null;
}

const at = (point: Point): Position => [point.lon, point.lat];

export function sceneOf(shown: Shown): Scene {
  const endpoints = (["start", "destination"] as const).flatMap((kind) => {
    const point = shown[kind];
    return point ? [{ kind, at: at(point) }] : [];
  });
  return {
    endpoints,
    place: shown.place ? at(shown.place) : null,
    lines: shown.route ? [{ coordinates: shown.route.coordinates, walk: shown.onFoot, color: null }] : connectionLines(shown.connection),
    ...rideStops(shown.connection),
    position: shown.position ? { at: at(shown.position), accuracy: shown.position.accuracy } : null,
  };
}

function connectionLines(connection: Connection | null): Scene["lines"] {
  return (connection?.legs ?? [])
    .filter((leg) => leg.coordinates.length >= 2)
    .map((leg) => ({
      coordinates: leg.coordinates,
      walk: leg.mode === "WALK",
      color: onStreet(leg) ? null : lineColors(leg).background,
    }));
}

/** Where the connection's rides start and end, in their colours, and its transfers as capsules from one stop to the next. */
function rideStops(connection: Connection | null): Pick<Scene, "stops" | "transfers"> {
  if (!connection) return { stops: [], transfers: [] };
  const ridden = rides(connection).filter((leg) => leg.coordinates.length >= 2);
  const first = (leg: (typeof ridden)[number]) => leg.coordinates[0];
  const last = (leg: (typeof ridden)[number]) => leg.coordinates[leg.coordinates.length - 1];
  const stops = ridden.flatMap((leg) => [
    { at: first(leg), color: lineColors(leg).background },
    { at: last(leg), color: lineColors(leg).background },
  ]);
  const transfers = ridden.flatMap((leg, index): [Position, Position][] => {
    const next = ridden[index + 1];
    if (!next || !transferAfter(connection, leg)) return [];
    // Only a change on foot is drawn as a transfer.
    const between = connection.legs.slice(connection.legs.indexOf(leg) + 1, connection.legs.indexOf(next));
    if (!between.every((other) => other.mode === "WALK")) return [];
    return [[last(leg), first(next)]];
  });
  return { stops, transfers };
}

/** Everything a frame of the map should hold: the lines and both chosen points. */
export function framed(scene: Scene): Position[] {
  return [...scene.lines.flatMap((line) => line.coordinates), ...scene.endpoints.map((point) => point.at)];
}

/** Metres in a degree of latitude, and of longitude at the equator. */
const METRES_PER_DEGREE = 111_320;
/** Two stops this close on the screen, in CSS pixels, read as one place, as in the app (dp). */
export const CAPSULE_MAX_PX = 16;
/** MapLibre's world is 512 px wide at zoom 0. */
const WORLD_PX_AT_ZOOM_0 = 512;
const EARTH_CIRCUMFERENCE_METRES = 40_075_016.686;

/**
 * Whether a transfer is drawn as a capsule at [zoom]: while its two stops lie at most [CAPSULE_MAX_PX] apart on the screen.
 * Farther apart the capsule would become a broad white bar across the streets.
 */
export function drawnAsCapsule([from, to]: [Position, Position], zoom: number): boolean {
  const latitude = (((from[1] + to[1]) / 2) * Math.PI) / 180;
  const metres = Math.hypot((to[0] - from[0]) * METRES_PER_DEGREE * Math.cos(latitude), (to[1] - from[1]) * METRES_PER_DEGREE);
  const pixelsPerMetre = (WORLD_PX_AT_ZOOM_0 * 2 ** zoom) / (EARTH_CIRCUMFERENCE_METRES * Math.cos(latitude));
  return metres * pixelsPerMetre <= CAPSULE_MAX_PX;
}
/** Corners of the polygon that stands in for the accuracy circle. */
const CIRCLE_SEGMENTS = 64;

/** The accuracy of a position as a closed ring of [CIRCLE_SEGMENTS] segments around it, [metres] in each direction. */
export function accuracyCircle(center: Position, metres: number): Position[] {
  const [lon, lat] = center;
  return Array.from({ length: CIRCLE_SEGMENTS + 1 }, (_, i) => {
    const angle = (i / CIRCLE_SEGMENTS) * 2 * Math.PI;
    return [
      lon + (metres * Math.cos(angle)) / (METRES_PER_DEGREE * Math.cos((lat * Math.PI) / 180)),
      lat + (metres * Math.sin(angle)) / METRES_PER_DEGREE,
    ];
  });
}

export type SceneSource = "endpoints" | "place" | "route" | "stops" | "transfers" | "position" | "accuracy";

/** The map's own sources for a scene seen at [zoom], which decides which transfers are capsules. */
export function sceneSources(scene: Scene, zoom: number): Record<SceneSource, FeatureCollection> {
  const collection = (features: Feature[]): FeatureCollection => ({ type: "FeatureCollection", features });
  const feature = (geometry: Geometry, properties: Record<string, unknown> = {}): Feature => ({ type: "Feature", properties, geometry });
  const point = (coordinates: Position, properties: Record<string, unknown> = {}) => feature({ type: "Point", coordinates }, properties);
  return {
    endpoints: collection(scene.endpoints.map(({ kind, at }) => point(at, { kind }))),
    place: collection(scene.place ? [point(scene.place)] : []),
    route: collection(scene.lines.map(({ coordinates, walk, color }) => feature({ type: "LineString", coordinates }, { walk, color }))),
    stops: collection(scene.stops.map(({ at, color }) => point(at, { color }))),
    transfers: collection(
      scene.transfers.filter((line) => drawnAsCapsule(line, zoom)).map((line) => feature({ type: "LineString", coordinates: line })),
    ),
    position: collection(scene.position ? [point(scene.position.at)] : []),
    accuracy: collection(
      scene.position ? [feature({ type: "Polygon", coordinates: [accuracyCircle(scene.position.at, scene.position.accuracy)] })] : [],
    ),
  };
}
