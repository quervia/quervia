import { AttributionControl, LngLatBounds, Map as MapLibreMap, NavigationControl, setWorkerUrl, type ExpressionSpecification, type GeoJSONSource } from "maplibre-gl";
// Bundled under its own hashed name; MapLibre would otherwise look for it next to the main bundle.
import workerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?url";
import type { Feature, FeatureCollection } from "geojson";
import "./style.css";
import {
  MAINTENANCE, NO_CAR_SERVICE, NO_CONNECTION, NO_REGIONAL_CONNECTION, ServiceError, bicycleRoute, carRoute, placeAt, roughLocation, search, status, transit,
  tripRef, trips, type BicycleRoute, type Connection, type DataStatus, type Endpoint, type Place, type PlaceDetails, type Point, type RouteStep,
} from "./api";
import { connectionRow, pendingRow, tripView } from "./connections";
import { lineColors } from "./lines";
import { arrival, distanceLabel, duration, instruction, kilometres, mapPointLabel, positionLabel, switchDuration } from "./directions";
import { POI_KINDS, STOP_IMAGE, poiSymbol, stopSymbol, worldStyle } from "./mapStyle";
import { isStation, placeKind, placeLike } from "./places";
import { detailRows, hoursBlock, lineState, nowInKoeln } from "./placeView";
import { loadRegionalOnly, storeRegionalOnly } from "./preferences";
import { qrSvg } from "./qr";
import { androidIntent, parseRoute, ROUTE_PATH, routeLink, type SharedRoute } from "./share";
import { isFavorite, loadSaved, storeSaved, withFavorite, withoutFavorite, withoutRecents, withRecent, type SavedDestinations } from "./saved";
import {
  atMostThreeRunning, cancelled, dayLabel, fasterBikeAndRide, onStreet, pageTime, planningInstant, punctuality, quickestBikeAndRide, quickestRental,
  requestWall, rides, shortTimeLabel, timetableNotice, transferAfter, wallOf, withPage,
  type PageDirection, type Wall,
} from "./transit";

// Same thresholds as the app's PlannerViewModel.
const SUGGEST_FROM = 3;
const SEARCH_FROM = 2;
const SUGGEST_PAUSE_MS = 300;
const LOCATE_ZOOM = 15;
const STEP_ZOOM = 17;
// The open connection's live state is asked for about once a minute, like the app does while guiding.
const LIVE_REFRESH_MS = 60_000;

type Target = "start" | "destination";
type Mode = "bicycle" | "transit" | "car";
type Street = Exclude<Mode, "transit">;
/** One street mode's answer: asking, the route, or why there is none. */
interface RouteAnswer {
  loading: boolean;
  route: BicycleRoute | null;
  failure: ServiceError | null;
  request: AbortController | null;
}
const answer = (): RouteAnswer => ({ loading: false, route: null, failure: null, request: null });
/** The time choice for transit, as the app's TransitTime; a planned time is kept as the wall-clock time chosen and its instant. */
type TransitTime = { kind: "now" } | { kind: "depart" | "arrive"; wall: Wall; at: number };

const element = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const inputs: Record<Target, HTMLInputElement> = { start: element("start-query"), destination: element("query") };
const searchForm = element<HTMLFormElement>("search-form");
const searchMessage = element<HTMLDivElement>("search-message");
const results = element<HTMLUListElement>("results");
const startField = element<HTMLDivElement>("start-field");
const destinationMark = element<HTMLSpanElement>("destination-mark");
const closeButton = element<HTMLButtonElement>("close-route");
const usePositionButton = element<HTMLButtonElement>("use-position");
const routeBar = element<HTMLDivElement>("route-bar");
const routeTitle = element<HTMLElement>("route-title");
const routeFrom = element<HTMLSpanElement>("route-from");
const swapButton = element<HTMLButtonElement>("swap");
const modesBar = element<HTMLDivElement>("modes");
const content = element<HTMLDivElement>("content");
const appHint = element<HTMLParagraphElement>("app-hint");
/** The hint links to the Android download page, which keeps the tester password for now (#127); true once it is public. */
const APP_PAGE_PUBLIC = false;
const legalLinks = element<HTMLParagraphElement>("legal-links");
const savedCard = element<HTMLElement>("saved");
const savedNote = element<HTMLParagraphElement>("saved-note");
const favoritesList = element<HTMLUListElement>("favorites");
const recentsList = element<HTMLUListElement>("recents");
const noFavorites = element<HTMLParagraphElement>("no-favorites");
const noRecents = element<HTMLParagraphElement>("no-recents");
const clearRecentsButton = element<HTMLButtonElement>("clear-recents");
const favoriteButton = element<HTMLButtonElement>("favorite");
const shareButton = element<HTMLButtonElement>("share-button");
const shareCard = element<HTMLElement>("share");
const openAppLink = element<HTMLAnchorElement>("open-app");
const shareHint = element<HTMLParagraphElement>("share-hint");
const shareQr = element<HTMLDivElement>("share-qr");
const shareLink = element<HTMLInputElement>("share-link");
const copyButton = element<HTMLButtonElement>("copy-link");
const copyStatus = element<HTMLSpanElement>("copy-status");
const sheet = element<HTMLDivElement>("sheet");
const modeTabs = [...document.querySelectorAll<HTMLButtonElement>("[role=tab][data-mode]")];
const transitHeader = element<HTMLDivElement>("transit-header");
const timeButton = element<HTMLButtonElement>("time-button");
const regionalOnlyButton = element<HTMLButtonElement>("regional-only");
const regionalOnlyNote = element<HTMLElement>("regional-only-note");
const timeForm = element<HTMLFormElement>("time-form");
const timeFields = element<HTMLDivElement>("time-fields");
const timeDate = element<HTMLInputElement>("time-date");
const timeTime = element<HTMLInputElement>("time-time");
const timeError = element<HTMLDivElement>("time-error");
const timetableWarning = element<HTMLSpanElement>("timetable-warning");
const transitNotes = element<HTMLDivElement>("transit-notes");
const liveNotice = element<HTMLSpanElement>("live-notice");
const timetableLine = element<HTMLSpanElement>("timetable-notice");
const suggestionList = element<HTMLOListElement>("suggestion-list");
const tripSection = element<HTMLElement>("trip");
const timeLabelText = element<HTMLSpanElement>("time-label");
const planMessage = element<HTMLDivElement>("plan-message");
const routeCard = element<HTMLElement>("route");
const stepsList = element<HTMLOListElement>("steps");
const connectionsCard = element<HTMLElement>("connections");
const connectionList = element<HTMLOListElement>("connection-list");
const pageButtons: Record<PageDirection, HTMLButtonElement> = { earlier: element("earlier"), later: element("later") };
const pageNotices: Record<PageDirection, HTMLSpanElement> = { earlier: element("earlier-notice"), later: element("later-notice") };
const refreshButton = element<HTMLButtonElement>("refresh");
const footnote = element<HTMLSpanElement>("footnote");
const locateButton = element<HTMLButtonElement>("locate");
const positionMessage = element<HTMLDivElement>("position-message");
const mapMessage = element<HTMLDivElement>("map-message");
const placeBar = element<HTMLDivElement>("place-bar");
const placeBarName = element<HTMLSpanElement>("place-bar-name");
const placeLine = element<HTMLButtonElement>("place-line");
const placeLineState = element<HTMLSpanElement>("place-line-state");
const placeSection = element<HTMLElement>("place");
const placeName = element<HTMLHeadingElement>("place-name");
const placeKindLine = element<HTMLParagraphElement>("place-kind");
const placeLoading = element<HTMLDivElement>("place-loading");
const placeHours = element<HTMLDivElement>("place-hours");
const placeRows = element<HTMLUListElement>("place-rows");
const placeSource = element<HTMLParagraphElement>("place-source");
const placeRoute = element<HTMLButtonElement>("place-route");
const placeFavorite = element<HTMLButtonElement>("place-favorite");

setWorkerUrl(workerUrl);

const darkScheme = window.matchMedia("(prefers-color-scheme: dark)");
const origin = window.location.origin;

const map = new MapLibreMap({
  container: "map",
  style: worldStyle(origin, darkScheme.matches),
  // Where the app starts too: Köln.
  center: [6.96, 50.94],
  zoom: 12.4,
  attributionControl: false,
  maxPitch: 0,
});
map.addControl(new AttributionControl({ compact: false }), "bottom-right");
map.addControl(new NavigationControl({ showCompass: false }), "bottom-right");
// The own-position button joins MapLibre's control stack above the zoom buttons, so it can never cover them.
map.addControl(
  {
    onAdd: () => {
      const box = document.createElement("div");
      box.className = "maplibregl-ctrl locate-control";
      box.append(locateButton);
      return box;
    },
    onRemove: () => {},
  },
  "bottom-right",
);

// Place symbols are drawn here instead of loaded as a sprite; MapLibre asks for each one the style uses.
const kinds = new Map(POI_KINDS.map((kind) => [kind.image, kind]));
map.setMissingStyleImageResolver((id) => {
  const kind = kinds.get(id);
  const pixelRatio = window.devicePixelRatio || 1;
  const image = id === STOP_IMAGE ? stopSymbol(pixelRatio, darkScheme.matches) : kind && poiSymbol(kind, pixelRatio, darkScheme.matches);
  if (image && !map.hasImage(id)) map.addImage(id, image, { pixelRatio });
});

// --- What is planned -------------------------------------------------------------------------------------------------
const plan = {
  start: null as Endpoint | null,
  destination: null as Endpoint | null,
  /** Where the next search hit or map click goes, as in the app. */
  selection: "destination" as Target,
  mode: "bicycle" as Mode,
  /** Kept across mode switches and new points, as in the app. */
  time: { kind: "now" } as TransitTime,
  /** "Nur Nahverkehr": transit and the Bike & Ride suggestion without long-distance trains; kept in this browser. */
  regionalOnly: loadRegionalOnly(),
  /** Start and destination are open as fields although both are chosen (from the header, #232). */
  editing: false,
  /** All three modes are asked for together (#232, as the app's #209); switching only shows another answer. */
  routes: { bicycle: answer(), car: answer() } as Record<Street, RouteAnswer>,
  transitLoading: false,
  transitFailure: null as ServiceError | null,
  connections: null as Connection[] | null,
  /** Whether Bike & Ride and the rental bicycle were asked for the shown connections: only once the list is shown. */
  suggestionsAsked: false,
  /** What the shown connections were asked for, so the suggestions ask the same. */
  transitAsked: null as { wall: Wall; arriveBy: boolean; regionalOnly: boolean } | null,
  /** The quickest Bike & Ride connection for the same request; shown only while it is faster than all [connections]. */
  bikeAndRide: null as Connection | null,
  /** Likewise the quickest connection with a rental bicycle (#78), asked for only where the service plans with them. */
  rental: null as Connection | null,
  /** The instant the connections were asked for: the reference day for "(+1)" marks. */
  requestedAt: 0,
  /** The connection opened as the trip (#233); the list stays a click away. */
  open: null as Connection | null,
  /** The row under the pointer or the keyboard: the map shows it while the list is shown. */
  pointed: null as Connection | null,
  /** Rides of the open trip whose passed stops are shown. */
  openStops: new Set<number>(),
  /** Where the list was scrolled when the trip opened, so going back lands at the same place. */
  listScroll: 0,
  paging: null as PageDirection | null,
};
/** The row of each listed connection, so pointing at one marks it without drawing the list anew (which would lose the focus). */
const rows = new Map<Connection, HTMLLIElement>();

/** A place as the place view shows it (#244): name, "kind · place", the station mark and what OSM knows about it. */
interface ShownPlace extends Point {
  name: string;
  detail: string | null;
  station: boolean;
  details?: PlaceDetails;
}

/**
 * The open place view (#244, as the app's PlaceView): for a place tapped on the map, it becomes the start or destination it was
 * opened for ([target]); opened from the planning ([planned]) it leads back there. [loading] while the search is asked for more.
 */
let placeView: { place: ShownPlace; target: Target; loading: boolean; planned: boolean; request: AbortController | null } | null = null;
/** The place last chosen as destination from a hit or the place view, with its details, for "Ort ansehen" (#228). */
let chosenPlace: ShownPlace | null = null;

const shownPlace = (place: Place): ShownPlace => ({
  name: place.name, lat: place.lat, lon: place.lon, station: isStation(place.category, place.type),
  detail: [place.category ? placeKind(place.category, place.type) : null, place.locality].filter(Boolean).join(" · ") || null,
  ...(place.details ? { details: place.details } : {}),
});

/** The place as a start or destination, keeping its kind and opening hours for the planning's line and the saved lists. */
const placeEndpoint = (place: ShownPlace): Endpoint => ({
  lat: place.lat, lon: place.lon, label: place.name, ...(place.station ? { station: true } : {}), ...(place.detail ? { detail: place.detail } : {}),
  ...(place.details?.openingHours ? { hours: place.details.openingHours } : {}),
});

let position: GeolocationCoordinates | null = null;
let dataStatus: DataStatus | null = null;

// --- Own overlays: route, start and destination, own position; re-added whenever the style changes (light/dark) ----
const empty = { type: "FeatureCollection", features: [] } as FeatureCollection;

function colour(name: string, fallback: string): string {
  return getComputedStyle(document.documentElement).getPropertyValue(name).trim() || fallback;
}

function addOverlays() {
  const accent = colour("--accent", "#1f6b4a");
  const surface = colour("--surface", "#ffffff");
  const ink = colour("--text", "#111418");
  for (const id of ["route", "stops", "transfers", "endpoints", "place", "position", "accuracy"]) {
    if (!map.getSource(id)) map.addSource(id, { type: "geojson", data: empty });
  }
  if (!map.getLayer("accuracy")) {
    map.addLayer({ id: "accuracy", type: "fill", source: "accuracy", paint: { "fill-color": accent, "fill-opacity": 0.12, "fill-outline-color": accent } });
    // As in the app's RouteMap: rides in their line colours (#233) and the bicycle route in ink, solid with a light casing; walks
    // dotted in ink. Each line carries its colour. The route with its stops lies below the map's names (#284), so a name keeps
    // its letters over it; start, destination, place and own position stay on top.
    const names = map.getStyle().layers.find((layer) => layer.type === "symbol")?.id;
    const line = { "line-cap": "round", "line-join": "round" } as const;
    const ridden: ExpressionSpecification = ["==", ["get", "walk"], false];
    const own: ExpressionSpecification = ["coalesce", ["get", "color"], accent];
    map.addLayer({ id: "route-casing", type: "line", source: "route", filter: ridden, layout: line, paint: { "line-color": surface, "line-width": 10 } }, names);
    map.addLayer({ id: "route", type: "line", source: "route", filter: ridden, layout: line, paint: { "line-color": own, "line-width": 6 } }, names);
    map.addLayer({
      id: "route-walk", type: "line", source: "route", filter: ["==", ["get", "walk"], true], layout: { "line-cap": "round" },
      paint: { "line-color": ink, "line-width": 4, "line-dasharray": [0, 2] },
    }, names);
    // A transfer as the app draws it: a white capsule with an ink edge around the stop of arrival and the one of departure.
    map.addLayer({ id: "transfer-edge", type: "line", source: "transfers", layout: line, paint: { "line-color": ink, "line-width": 18 } }, names);
    map.addLayer({ id: "transfer", type: "line", source: "transfers", layout: line, paint: { "line-color": surface, "line-width": 14 } }, names);
    // Getting on and off: white points with a ring in the line's colour.
    map.addLayer({
      id: "stops-ridden", type: "circle", source: "stops",
      paint: { "circle-radius": 5, "circle-color": surface, "circle-stroke-color": ["get", "color"], "circle-stroke-width": 3 },
    }, names);
    // Same symbols as the app: the start a hollow ring, the destination a filled dot.
    const start: ExpressionSpecification = ["==", ["get", "kind"], "start"];
    map.addLayer({
      id: "endpoints", type: "circle", source: "endpoints",
      paint: {
        "circle-radius": 7,
        "circle-color": ["case", start, surface, accent],
        "circle-stroke-color": ["case", start, accent, surface],
        "circle-stroke-width": ["case", start, 3, 2],
      },
    });
    // The open place (#244, as the app's #227): a point in ink with a halo.
    map.addLayer({ id: "place-halo", type: "circle", source: "place", paint: { "circle-radius": 15, "circle-color": ink, "circle-opacity": 0.16 } });
    map.addLayer({
      id: "place-point", type: "circle", source: "place",
      paint: { "circle-radius": 7, "circle-color": ink, "circle-stroke-color": surface, "circle-stroke-width": 2 },
    });
    map.addLayer({ id: "position-halo", type: "circle", source: "position", paint: { "circle-radius": 14, "circle-color": accent, "circle-opacity": 0.2 } });
    map.addLayer({
      id: "position", type: "circle", source: "position",
      paint: { "circle-radius": 7, "circle-color": accent, "circle-stroke-color": surface, "circle-stroke-width": 2 },
    });
    // Room for start, destination and the own position among the names (#280, as in the app): an empty symbol of the dot's size,
    // placed before the names below it, so a town's name moves beside the dot or yields instead of being cut by it.
    if (!map.hasImage("dot-room")) map.addImage("dot-room", { width: 24, height: 24, data: new Uint8Array(24 * 24 * 4) });
    for (const source of ["endpoints", "position"]) {
      map.addLayer({ id: `${source}-room`, type: "symbol", source, layout: { "icon-image": "dot-room", "icon-allow-overlap": true } });
    }
  }
  // DB-IP's licence (CC BY 4.0) asks for its name where its data is used: the attribution shows it with the map's own,
  // through an empty source that only carries it, once the map opened on the city it found (#186).
  if (roughStart && !map.getSource("geoip")) {
    map.addSource("geoip", { type: "geojson", data: empty, attribution: GEOIP_ATTRIBUTION });
    map.addLayer({ id: "geoip", type: "circle", source: "geoip" });
  }
  drawOverlays();
}

/**
 * The connection the map shows (#233): the open trip; else, while the list is shown, the row under the pointer or the keyboard,
 * else the first that runs (as the app's map strip).
 */
function shownConnection(): Connection | null {
  if (plan.mode !== "transit" || !plan.connections) return null;
  return plan.open ?? plan.pointed ?? plan.connections.find((connection) => !cancelled(connection)) ?? null;
}

/** The lines shown: the bicycle or car route, or the legs of the shown connection in their line colours. */
function routeLines(): { coordinates: [number, number][]; walk: boolean; color: string | null }[] {
  if (plan.mode !== "transit") {
    const route = plan.routes[plan.mode].route;
    return route ? [{ coordinates: route.coordinates, walk: false, color: null }] : [];
  }
  return (shownConnection()?.legs ?? []).filter((leg) => leg.coordinates.length >= 2).map((leg) => ({
    coordinates: leg.coordinates, walk: leg.mode === "WALK", color: onStreet(leg) ? null : lineColors(leg).background,
  }));
}

/** Where the shown connection's rides start and end, in their colours, and its transfers as capsules from one stop to the next. */
function rideStops(): { stops: Feature[]; transfers: Feature[] } {
  const connection = shownConnection();
  if (!connection) return { stops: [], transfers: [] };
  const ridden = rides(connection).filter((leg) => leg.coordinates.length >= 2);
  const point = (coordinates: [number, number], color: string): Feature => ({ type: "Feature", properties: { color }, geometry: { type: "Point", coordinates } });
  const stops = ridden.flatMap((leg) => [point(leg.coordinates[0], lineColors(leg).background), point(leg.coordinates[leg.coordinates.length - 1], lineColors(leg).background)]);
  const transfers = ridden.flatMap((leg, index): Feature[] => {
    const next = ridden[index + 1];
    if (!next || !transferAfter(connection, leg)) return [];
    const between = connection.legs.slice(connection.legs.indexOf(leg) + 1, connection.legs.indexOf(next));
    if (!between.every((other) => other.mode === "WALK")) return [];
    return [{ type: "Feature", properties: {}, geometry: { type: "LineString", coordinates: [leg.coordinates[leg.coordinates.length - 1], next.coordinates[0]] } }];
  });
  return { stops, transfers };
}

function drawOverlays() {
  const source = (id: string) => map.getSource(id) as GeoJSONSource | undefined;
  const points: Feature[] = [];
  for (const kind of ["start", "destination"] as const) {
    const point = plan[kind];
    if (point) points.push({ type: "Feature", properties: { kind }, geometry: { type: "Point", coordinates: [point.lon, point.lat] } });
  }
  source("endpoints")?.setData({ type: "FeatureCollection", features: points });
  source("place")?.setData(placeView
    ? { type: "FeatureCollection", features: [{ type: "Feature", properties: {}, geometry: { type: "Point", coordinates: [placeView.place.lon, placeView.place.lat] } }] }
    : empty);
  source("route")?.setData({
    type: "FeatureCollection",
    features: routeLines().map(({ coordinates, walk, color }) => ({ type: "Feature", properties: { walk, color }, geometry: { type: "LineString", coordinates } })),
  });
  const { stops, transfers } = rideStops();
  source("stops")?.setData({ type: "FeatureCollection", features: stops });
  source("transfers")?.setData({ type: "FeatureCollection", features: transfers });
  source("position")?.setData(
    position ? { type: "FeatureCollection", features: [{ type: "Feature", properties: {}, geometry: { type: "Point", coordinates: [position.longitude, position.latitude] } }] } : empty,
  );
  source("accuracy")?.setData(position ? accuracyCircle(position) : empty);
}

function accuracyCircle(fix: GeolocationCoordinates): FeatureCollection {
  const metresPerDegree = 111_320;
  const ring: [number, number][] = [];
  for (let i = 0; i <= 64; i++) {
    const angle = (i / 64) * 2 * Math.PI;
    ring.push([
      fix.longitude + (fix.accuracy * Math.cos(angle)) / (metresPerDegree * Math.cos((fix.latitude * Math.PI) / 180)),
      fix.latitude + (fix.accuracy * Math.sin(angle)) / metresPerDegree,
    ]);
  }
  return { type: "FeatureCollection", features: [{ type: "Feature", properties: {}, geometry: { type: "Polygon", coordinates: [ring] } }] };
}

map.on("style.load", addOverlays);
darkScheme.addEventListener("change", () => {
  map.setStyle(worldStyle(origin, darkScheme.matches));
  // Light line colours get their edge in another case at night (#233).
  if (plan.connections && plan.mode === "transit") showConnections();
  // Place symbols that outlive the style change are redrawn for the new scheme; any other is asked for again.
  for (const [id, kind] of kinds) {
    const image = map.hasImage(id) && poiSymbol(kind, window.devicePixelRatio || 1, darkScheme.matches);
    if (image) map.updateImage(id, image);
  }
  const stop = map.hasImage(STOP_IMAGE) && stopSymbol(window.devicePixelRatio || 1, darkScheme.matches);
  if (stop) map.updateImage(STOP_IMAGE, stop);
});

/**
 * Shows the lines and both chosen points on the map, which lies beside the column or between the bars and never under them
 * (#232); a route begins and ends on the nearest way, which can lie well beside a point chosen on the map or a place's centre.
 */
function frame() {
  const points = routeLines().flatMap((line) => line.coordinates);
  for (const point of [plan.start, plan.destination]) if (point) points.push([point.lon, point.lat]);
  if (points.length === 0) return;
  const bounds = points.reduce((box, point) => box.extend(point), new LngLatBounds(points[0], points[0]));
  measureBars();
  map.resize();
  const width = map.getContainer().clientWidth;
  const height = map.getContainer().clientHeight;
  // Room for the zoom and position buttons on the right, the attribution below; a small map strip (a phone's transit list) less.
  const room = (size: number, wanted: number) => Math.max(8, Math.min(wanted, size / 6));
  const padding = { top: room(height, 40), bottom: room(height, 50), left: room(width, 40), right: room(width, 80) };
  map.fitBounds(bounds, { padding, maxZoom: 17 });
}

/**
 * The bars of a phone's layout as CSS variables, so the map fills exactly the room between them (style.css); on a computer the
 * column lies beside the map and they are 0.
 */
const phone = window.matchMedia("(max-width: 699px)");
function measureBars() {
  const height = (box: HTMLElement) => (phone.matches && !box.hidden ? `${box.getBoundingClientRect().height}px` : "0px");
  const shownBar = [placeBar, routeBar, searchForm].find((bar) => !bar.hidden) ?? searchForm;
  const root = document.documentElement.style;
  root.setProperty("--bar-h", height(shownBar));
  root.setProperty("--content-h", height(content));
  root.setProperty("--modes-h", height(modesBar));
}
new ResizeObserver(measureBars).observe(document.querySelector(".panel")!);
for (const box of [searchForm, routeBar, placeBar, modesBar, content]) new ResizeObserver(measureBars).observe(box);
phone.addEventListener("change", measureBars);

// --- Messages ----------------------------------------------------------------------------------------------------------
interface Action {
  label: string;
  run: () => void;
}

function say(box: HTMLElement, text: string, error = false, action?: Action) {
  box.textContent = text;
  box.classList.toggle("error", error);
  if (action) {
    const button = document.createElement("button");
    button.type = "button";
    button.textContent = action.label;
    button.addEventListener("click", action.run);
    box.append(button);
  }
}

const retryWith = (run: () => void): Action => ({ label: "Erneut versuchen", run });

// --- Search, for whichever field is being typed in ----------------------------------------------------------------------
let pause: number | undefined;
let pending: AbortController | null = null;
let searchTarget: Target = "destination";
let shown = { target: "destination" as Target, text: "" };

function near(): Point {
  if (position) return { lat: position.latitude, lon: position.longitude };
  const center = map.getCenter();
  return { lat: center.lat, lon: center.lng };
}

function closeResults() {
  results.hidden = true;
  results.replaceChildren();
  showView();
}

function cancelSearch() {
  window.clearTimeout(pause);
  pending?.abort();
  pending = null;
}

/** Every new search drops the answer of the one before, so a late answer never replaces a newer one. */
async function find(target: Target, text: string) {
  cancelSearch();
  const controller = new AbortController();
  pending = controller;
  searchTarget = target;
  say(searchMessage, "Suche …");
  try {
    const places = await search(text, near(), controller.signal);
    if (pending !== controller) return;
    pending = null;
    shown = { target, text };
    showResults(target, text, places);
  } catch (error) {
    if (pending !== controller || (error as Error).name === "AbortError") return;
    pending = null;
    shown = { target, text: "" };
    closeResults();
    const failure = error instanceof ServiceError ? error : new ServiceError("Die Suche konnte nicht geladen werden. Bitte erneut versuchen.");
    say(searchMessage, failure.message, true, failure.recovery === "retry" ? retryWith(() => find(target, text)) : undefined);
  }
}

function showResults(target: Target, text: string, places: Place[]) {
  results.replaceChildren();
  if (places.length === 0) {
    closeResults();
    say(searchMessage, `Nichts gefunden zu „${text}“. Anders schreiben oder einen Ort in der Nähe dazunehmen.`);
    return;
  }
  say(searchMessage, places.length === 1 ? "1 Treffer" : `${places.length} Treffer`);
  for (const place of places) {
    const item = document.createElement("li");
    const button = document.createElement("button");
    button.type = "button";
    const name = document.createElement("span");
    name.textContent = place.name;
    const details = document.createElement("span");
    details.className = "muted";
    details.textContent = [placeKind(place.category, place.type), place.locality].filter(Boolean).join(" · ");
    button.append(name, document.createElement("br"), details);
    button.addEventListener("click", (event) => {
      // Straight into the planning (#228); the place stays a click away through the line above the answer.
      const chosen = shownPlace(place);
      if (target === "destination") chosenPlace = chosen;
      setEndpoint(target, placeEndpoint(chosen));
      // From the keyboard the focus goes on, since the hit itself goes away.
      if (event.detail === 0) focusNext();
    });
    item.append(button);
    results.append(item);
  }
  // A search field may not say "expanded" (axe: aria-allowed-attr); the hits are announced through the status line instead.
  results.hidden = false;
  showView();
}

for (const target of ["start", "destination"] as const) {
  const input = inputs[target];
  input.addEventListener("focus", () => (plan.selection = target));
  input.addEventListener("input", () => {
    const text = input.value.trim();
    window.clearTimeout(pause);
    if (text.length < SUGGEST_FROM) {
      cancelSearch();
      closeResults();
      say(searchMessage, "");
      shown = { target, text: "" };
      return;
    }
    pause = window.setTimeout(() => find(target, text), SUGGEST_PAUSE_MS);
  });
  input.addEventListener("keydown", (event) => {
    if (event.key === "Enter" && !event.isComposing) {
      event.preventDefault();
      searchNow(target);
    }
    if (event.key === "Escape") closeResults();
    if (event.key === "ArrowDown" && !results.hidden && searchTarget === target) {
      event.preventDefault();
      results.querySelector("button")?.focus();
    }
  });
}

/** Enter searches at once; hits already shown for exactly this text stay. */
function searchNow(target: Target) {
  const text = inputs[target].value.trim();
  if (text.length < SEARCH_FROM || (shown.target === target && text === shown.text && !results.hidden)) return;
  find(target, text);
}

// With two fields a form no longer submits on Enter by itself, so each field handles Enter (see the keydown handler).
searchForm.addEventListener("submit", (event) => event.preventDefault());

results.addEventListener("keydown", (event) => {
  const buttons = [...results.querySelectorAll("button")];
  const index = buttons.indexOf(document.activeElement as HTMLButtonElement);
  if (event.key === "ArrowDown") buttons[Math.min(index + 1, buttons.length - 1)]?.focus();
  else if (event.key === "ArrowUp") (index <= 0 ? inputs[searchTarget] : buttons[index - 1]).focus();
  else if (event.key === "Escape") { closeResults(); inputs[searchTarget].focus(); }
  else return;
  event.preventDefault();
});

// --- Start and destination ----------------------------------------------------------------------------------------------
let request: AbortController | null = null;
let suggestionRequest: AbortController | null = null;
let rentalRequest: AbortController | null = null;
let locatingStart = false;

/**
 * What the column shows (#232): on the start the search with favourites and recent destinations; with a point missing (or opened
 * from the header) the two fields; with both chosen the header. The modes and the answer as soon as anything is chosen.
 */
function showView() {
  const planning = plan.start !== null || plan.destination !== null;
  const header = plan.start !== null && plan.destination !== null && !plan.editing;
  // A place view takes the whole column, or the sheet at the bottom on a phone (#244); the rest waits behind it.
  const placing = placeView !== null;
  const searching = !results.hidden && !placing;
  // The trip has its own head in the colour of its first line, with the way back to the list (#233).
  const trip = plan.open !== null && plan.mode === "transit" && !placing;
  searchForm.hidden = header || placing;
  routeBar.hidden = !header || trip || placing;
  placeBar.hidden = !placing;
  placeSection.hidden = !placing;
  placeLine.hidden = !header || trip || placing || !placeLike(plan.destination);
  if (!placeLine.hidden) showPlaceLine();
  startField.hidden = !planning;
  destinationMark.hidden = !planning;
  closeButton.hidden = !planning;
  const editing = plan.editing && plan.start !== null && plan.destination !== null;
  closeButton.setAttribute("aria-label", editing ? "Zurück zur Route" : "Route schließen");
  closeButton.title = editing ? "Zurück zur Route" : "Route schließen";
  usePositionButton.hidden = !planning || header || placing;
  modesBar.hidden = !planning || trip || placing;
  sheet.hidden = !planning || placing;
  savedCard.hidden = planning || searching || placing;
  appHint.hidden = !APP_PAGE_PUBLIC || planning || placing;
  legalLinks.hidden = planning || placing;
  if (placing) shareButton.hidden = true;
  if (header) {
    routeTitle.textContent = plan.destination!.label;
    routeFrom.textContent = `von ${plan.start!.label}`;
  }
  document.body.classList.toggle("planning", planning);
  document.body.classList.toggle("transit", planning && plan.mode === "transit" && !searching && !placing);
  document.body.classList.toggle("searching", searching);
  document.body.classList.toggle("trip", trip);
  document.body.classList.toggle("place", placing);
  measureBars();
}

function showLocating(on: boolean) {
  locatingStart = on;
  usePositionButton.disabled = on;
  usePositionButton.textContent = on ? "Standort wird ermittelt …" : "Mein Standort als Start";
}

/** Drops every mode's answer and any request still running for them, as the app's clearedResults. */
function clearResults() {
  for (const mode of ["bicycle", "car"] as const) {
    plan.routes[mode].request?.abort();
    plan.routes[mode] = answer();
  }
  clearTransit();
}

/** Drops the connections, their suggestions and requests: a new time or "Nur Nahverkehr" asks only transit again. */
function clearTransit() {
  request?.abort();
  request = null;
  suggestionRequest?.abort();
  suggestionRequest = null;
  rentalRequest?.abort();
  rentalRequest = null;
  plan.connections = null;
  plan.transitLoading = false;
  plan.transitFailure = null;
  plan.suggestionsAsked = false;
  plan.bikeAndRide = null;
  plan.rental = null;
  plan.open = null;
  plan.pointed = null;
  plan.paging = null;
  stopLiveRefresh();
  rows.clear();
  connectionList.replaceChildren();
  suggestionList.replaceChildren();
  tripSection.replaceChildren();
  tripSection.hidden = true;
  for (const notice of Object.values(pageNotices)) notice.hidden = true;
}

/** A new start or destination: like the app's setEndpoint, the next choice goes to the field still missing, then it plans. */
function setEndpoint(target: Target, endpoint: Endpoint) {
  cancelSearch();
  closeResults();
  say(searchMessage, "");
  clearResults();
  if (target === "start") showLocating(false);
  plan[target] = endpoint;
  plan.editing = false;
  if (target === "destination") updateSaved((current) => withRecent(current, endpoint));
  showFavorite();
  plan.selection = target === "destination" && !plan.start ? "start" : "destination";
  for (const kind of ["start", "destination"] as const) inputs[kind].value = plan[kind]?.label ?? "";
  shown = { target, text: "" };
  showView();
  drawOverlays();
  showShare();
  if (plan.start && plan.destination) {
    planAll();
    return;
  }
  // The answers were just dropped: the fields lose their old durations (#337).
  showMode();
  showAnswer();
  say(planMessage, `${plan.selection === "start" ? "Start" : "Ziel"} suchen oder auf die Karte tippen.`);
  if (target === "destination") {
    map.flyTo({ center: [endpoint.lon, endpoint.lat], zoom: Math.max(map.getZoom(), LOCATE_ZOOM) });
    // As in the app: the route starts at the own position, but only once the person has allowed it before.
    navigator.permissions?.query({ name: "geolocation" }).then(
      (permission) => { if (permission.state === "granted" && !plan.start && plan.destination === endpoint) usePositionAsStart(); },
      () => {},
    );
  }
}

function reset() {
  cancelSearch();
  clearResults();
  showLocating(false);
  closeResults();
  plan.start = null;
  plan.destination = null;
  plan.editing = false;
  plan.selection = "destination";
  for (const input of Object.values(inputs)) input.value = "";
  shown = { target: "destination", text: "" };
  say(searchMessage, "");
  say(planMessage, "");
  showView();
  // The modes show again with the next point; without this they would still carry the closed route's durations (#337).
  showMode();
  showAnswer();
  showFavorite();
  showShare();
  drawOverlays();
  inputs.destination.focus();
}

/** Where the keyboard goes once both points are chosen and the fields give way to the header: the chosen mode. */
function focusNext() {
  if (plan.start && plan.destination) modeTabs.find((tab) => tab.tabIndex === 0)!.focus();
  else inputs[plan.selection].focus();
}

/** The fields again, from the header; back returns to the header with nothing changed. */
function editRoute(open: boolean) {
  if (!plan.start || !plan.destination) return;
  plan.editing = open;
  cancelSearch();
  closeResults();
  say(searchMessage, "");
  for (const kind of ["start", "destination"] as const) inputs[kind].value = plan[kind]?.label ?? "";
  showView();
  (open ? inputs.destination : element<HTMLButtonElement>("route-edit")).focus();
}

closeButton.addEventListener("click", () => (plan.editing && plan.start && plan.destination ? editRoute(false) : reset()));
element("route-back").addEventListener("click", reset);
element("route-edit").addEventListener("click", () => editRoute(true));
searchForm.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && results.hidden && plan.editing) editRoute(false);
});

/** Start and destination swap places and every mode is asked again; neither becomes a recent destination (as the app). */
swapButton.addEventListener("click", () => {
  const { start, destination } = plan;
  if (!start || !destination) return;
  clearResults();
  plan.start = destination;
  plan.destination = start;
  showFavorite();
  showView();
  drawOverlays();
  showShare();
  planAll();
});

// A click on a named place opens its place view (#244, as the app's #170); anywhere else the point is taken, as a tap in the app.
map.on("click", (event) => {
  const tapped = tappedPlace(event.point);
  if (tapped) {
    showMapPlace(tapped.name, tapped.point);
    return;
  }
  if (placeView) closePlace(false);
  const { lat, lng } = event.lngLat.wrap();
  setEndpoint(plan.selection, { lat, lon: lng, label: mapPointLabel(lat, lng) });
});
// The pointer says where a click opens a place.
map.on("mousemove", (event) => {
  map.getCanvas().style.cursor = tappedPlace(event.point) ? "pointer" : "";
});

/** The place symbols and stops the click may mean, as the app's PLACE_LAYERS. */
const PLACE_LAYERS = ["stops-near", "stops", "stops-dot", "poi-major", "poi", "poi-shop", "poi-other"];

/**
 * The name and position of a place symbol within a finger's width of [point], or null. The OSM name goes to the search, which
 * knows the place by it; a symbol without one is ignored, as the map shows no label for it either (the app's tappedPlace).
 */
function tappedPlace(point: { x: number; y: number }): { name: string; point: Point } | null {
  const layers = PLACE_LAYERS.filter((id) => map.getLayer(id));
  if (!layers.length) return null;
  const reach = 16;
  const features = map.queryRenderedFeatures([[point.x - reach, point.y - reach], [point.x + reach, point.y + reach]], { layers });
  for (const feature of features) {
    const properties = feature.properties ?? {};
    const name = ["name", "name:de", "name:latin"].map((key) => properties[key]).find((value) => typeof value === "string" && value.trim() !== "") as string | undefined;
    if (!name) continue;
    const at = feature.geometry.type === "Point" ? feature.geometry.coordinates : null;
    return { name: name.trim(), point: at ? { lat: at[1], lon: at[0] } : (({ lat, lng }) => ({ lat, lon: lng }))(map.unproject([point.x, point.y]).wrap()) };
  }
  return null;
}

// --- The place view (#244, as the app's PlaceSheet after #227 and #228) ----------------------------------------------------

/**
 * A named place clicked on the map opens the place view at once with what the map knows, its name; the own search is then asked
 * for its kind, address, opening hours and contact. Without an answer the view stays with the name.
 */
function showMapPlace(name: string, point: Point) {
  openPlace({ name, lat: point.lat, lon: point.lon, detail: null, station: false }, plan.selection, false, true);
}

/** "Ort ansehen" in the planning (#228): the destination's place view, with what it was chosen with; the search adds the rest. */
function showDestinationPlace() {
  const destination = plan.destination;
  if (!destination || !placeLike(destination)) return;
  const known = chosenPlace && chosenPlace.lat === destination.lat && chosenPlace.lon === destination.lon && chosenPlace.name === destination.label
    ? chosenPlace : null;
  const place: ShownPlace = known ?? {
    name: destination.label, lat: destination.lat, lon: destination.lon, detail: destination.detail ?? null, station: destination.station === true,
    ...(destination.hours ? { details: { openingHours: destination.hours } } : {}),
  };
  openPlace(place, "destination", true, known === null);
}

function openPlace(place: ShownPlace, target: Target, planned: boolean, ask: boolean) {
  cancelSearch();
  placeView?.request?.abort();
  closeResults();
  say(searchMessage, "");
  openShare(false);
  const loading = ask && place.name.trim().length >= 2 && place.name.trim().length <= 200;
  const request = loading ? new AbortController() : null;
  const view = { place, target, loading, planned, request };
  placeView = view;
  showPlace();
  showView();
  drawOverlays();
  placeInSight(place);
  element<HTMLButtonElement>("close-place").focus({ preventScroll: true });
  if (!request) return;
  placeAt(place.name.trim(), place, request.signal).then(
    (found) => {
      if (placeView !== view) return;
      view.loading = false;
      if (found) {
        // The search's own position and name: the same place as the symbol, within about 100 m.
        view.place = shownPlace(found);
        if (planned) chosenPlace = view.place;
      }
      showPlace();
      drawOverlays();
      // The sheet grew with what the search knows; the place stays above it.
      placeInSight(view.place);
    },
    () => {
      if (placeView !== view) return;
      view.loading = false;
      showPlace();
      placeInSight(view.place);
    },
  );
}

/** The map moves the place into its free part only where the column or the sheet would hide it (#227: never under the sheet). */
function placeInSight(place: Point) {
  measureBars();
  map.resize();
  const box = map.getContainer();
  const at = map.project([place.lon, place.lat]);
  const margin = 40;
  if (at.x < margin || at.y < margin || at.x > box.clientWidth - margin || at.y > box.clientHeight - margin) {
    map.easeTo({ center: [place.lon, place.lat], duration: matchMedia("(prefers-reduced-motion: reduce)").matches ? 0 : 400 });
  }
}

function showPlace() {
  const view = placeView;
  if (!view) return;
  const { place } = view;
  const now = nowInKoeln();
  placeBarName.textContent = place.name;
  placeName.textContent = place.name;
  const here = position ? distanceLabel(metresBetween({ lat: position.latitude, lon: position.longitude }, place)) : null;
  const kind = [place.detail, here].filter(Boolean).join(" · ");
  placeKindLine.textContent = kind;
  placeKindLine.hidden = kind === "";
  placeLoading.hidden = !view.loading;
  const hours = place.details?.openingHours;
  placeHours.replaceChildren(...(hours ? [hoursBlock(hours, now)] : []));
  placeHours.hidden = !hours;
  const detailList = detailRows(place.details);
  placeRows.replaceChildren(...detailList);
  placeRows.hidden = detailList.length === 0;
  placeSource.textContent = place.details ? "Angaben laut OpenStreetMap, ohne Gewähr." : "Keine Öffnungszeiten oder Kontaktdaten bekannt.";
  placeSource.hidden = view.loading;
  // Opened from the planning (#228): the place is the destination already, the button leads back to it.
  placeRoute.textContent = view.planned ? "Zurück zur Route" : view.target === "start" ? "Als Start wählen" : "Route hierhin";
  showPlaceFavorite();
}

function showPlaceFavorite() {
  if (!placeView) return;
  const pressed = isFavorite(saved, placeEndpoint(placeView.place));
  placeFavorite.setAttribute("aria-pressed", String(pressed));
  placeFavorite.title = pressed ? "Favorit entfernen" : "Ort merken";
}

function showPlaceLine() {
  placeLineState.replaceChildren(...lineState(plan.destination?.hours, nowInKoeln()));
}

/** Back to the map or the planning it was opened from; [focus] puts the keyboard where the view was opened. */
function closePlace(focus: boolean) {
  const view = placeView;
  if (!view) return;
  view.request?.abort();
  placeView = null;
  showView();
  showShare();
  drawOverlays();
  if (!focus) return;
  if (view.planned && !placeLine.hidden) placeLine.focus();
  else if (!searchForm.hidden) inputs[plan.selection].focus();
  else element<HTMLButtonElement>("route-edit").focus();
}

/** The place view's main button: the place becomes the start or destination it was opened for, or the planning returns. */
function usePlace() {
  const view = placeView;
  if (!view) return;
  if (view.planned) {
    closePlace(true);
    return;
  }
  if (view.target === "destination") chosenPlace = view.place;
  closePlace(false);
  setEndpoint(view.target, placeEndpoint(view.place));
  if (plan.start && plan.destination) focusNext();
  else inputs[plan.selection].focus();
}

element("close-place").addEventListener("click", () => closePlace(true));
placeRoute.addEventListener("click", usePlace);
placeLine.addEventListener("click", showDestinationPlace);
placeFavorite.addEventListener("click", () => {
  if (!placeView) return;
  const endpoint = placeEndpoint(placeView.place);
  updateSaved((current) => (isFavorite(current, endpoint) ? withoutFavorite(current, endpoint) : withFavorite(current, endpoint)));
  showFavorite();
  showPlaceFavorite();
});
for (const box of [placeBar, placeSection]) {
  box.addEventListener("keydown", (event) => {
    if (event.key === "Escape") closePlace(true);
  });
}
// The state of today's hours moves on with the clock.
window.setInterval(() => {
  if (placeView) showPlace();
  if (!placeLine.hidden) showPlaceLine();
}, 30_000);

/** Metres between two points, close enough for a distance label (as the app's metersBetween). */
function metresBetween(a: Point, b: Point): number {
  const x = (b.lon - a.lon) * 111_320 * Math.cos(((a.lat + b.lat) / 2) * (Math.PI / 180));
  const y = (b.lat - a.lat) * 110_574;
  return Math.hypot(x, y);
}

// --- Favourites and recent destinations, only in this browser (as the app's SavedDestinations) --------------------------
let saved: SavedDestinations = loadSaved();
let storing = true;

function updateSaved(change: (current: SavedDestinations) => SavedDestinations) {
  saved = change(saved);
  storing = storeSaved(saved);
  showSaved();
}

function placeButton(endpoint: Endpoint, kind: "favorite" | "recent"): HTMLButtonElement {
  const button = document.createElement("button");
  button.type = "button";
  button.className = `place ${kind}`;
  button.textContent = endpoint.label;
  // From the keyboard (no pointer, detail 0) the focus goes on to the field still to fill, since the button itself goes away.
  button.addEventListener("click", (event) => chooseSaved(endpoint, event.detail === 0));
  return button;
}

/** A saved destination is planned through the same path as a search hit, as the app's chooseSaved. */
function chooseSaved(endpoint: Endpoint, keyboard: boolean) {
  setEndpoint("destination", endpoint);
  if (keyboard) focusNext();
}

function showSaved() {
  favoritesList.replaceChildren(...saved.favorites.map((favorite) => {
    const item = document.createElement("li");
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "remove";
    remove.setAttribute("aria-label", `${favorite.label} aus Favoriten entfernen`);
    remove.title = "Aus Favoriten entfernen";
    remove.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6 6l12 12M18 6L6 18" /></svg>';
    remove.addEventListener("click", () => {
      const index = saved.favorites.indexOf(favorite);
      updateSaved((current) => withoutFavorite(current, favorite));
      // The focus moves on to the next entry instead of falling back to the page.
      const buttons = favoritesList.querySelectorAll<HTMLButtonElement>("button.remove");
      (buttons[Math.min(index, buttons.length - 1)] ?? inputs.destination).focus();
    });
    item.append(placeButton(favorite, "favorite"), remove);
    return item;
  }));
  recentsList.replaceChildren(...saved.recents.map((recent) => {
    const item = document.createElement("li");
    item.append(placeButton(recent, "recent"));
    return item;
  }));
  noFavorites.hidden = saved.favorites.length > 0;
  favoritesList.hidden = saved.favorites.length === 0;
  noRecents.hidden = saved.recents.length > 0;
  recentsList.hidden = saved.recents.length === 0;
  clearRecentsButton.hidden = saved.recents.length === 0;
  savedNote.textContent = storing
    ? "Nur in diesem Browser gespeichert, nicht auf dem Server."
    : "Dieser Browser speichert gerade nichts (etwa im privaten Fenster): Favoriten und letzte Ziele gehen beim Schließen verloren.";
  savedNote.classList.toggle("warning", !storing);
  showFavorite();
}

function showFavorite() {
  const destination = plan.destination;
  const pressed = destination !== null && isFavorite(saved, destination);
  favoriteButton.hidden = destination === null;
  favoriteButton.setAttribute("aria-pressed", String(pressed));
  favoriteButton.title = pressed ? "Favorit entfernen" : "Ziel merken";
}

clearRecentsButton.addEventListener("click", () => {
  updateSaved(withoutRecents);
  inputs.destination.focus();
});
favoriteButton.addEventListener("click", () => {
  const destination = plan.destination;
  if (!destination) return;
  updateSaved((current) => (isFavorite(current, destination) ? withoutFavorite(current, destination) : withFavorite(current, destination)));
});
showSaved();

function usePositionAsStart() {
  if (!("geolocation" in navigator)) {
    say(planMessage, "Dieser Browser kann keinen Standort bestimmen. Start suchen oder auf der Karte antippen.", true);
    return;
  }
  if (position) {
    setEndpoint("start", ownPosition(position));
    return;
  }
  if (plan.start === null) plan.selection = "start";
  showLocating(true);
  say(planMessage, "");
  wanted = true;
  startWatching();
}

usePositionButton.addEventListener("click", usePositionAsStart);

function startUnavailable(text: string) {
  showLocating(false);
  // Point the next map click at the start only when there is none yet; never redirect a pending destination choice.
  if (!plan.start) plan.selection = "start";
  say(planMessage, text, true);
}

// --- Mode and time -------------------------------------------------------------------------------------------------------
function showMode() {
  const complete = plan.start !== null && plan.destination !== null;
  for (const tab of modeTabs) {
    const mode = tab.dataset.mode as Mode;
    const selected = mode === plan.mode;
    // The car only where the own service plans car routes; a chosen car field stays until the user switches.
    if (mode === "car") tab.hidden = !dataStatus?.carArea && !selected;
    tab.setAttribute("aria-selected", String(selected));
    // Only the chosen field is in the Tab order; the arrow keys move between them.
    tab.tabIndex = selected ? 0 : -1;
    // Each field's duration once its answer is there, "…" until then and "–" without one (as the app, #209).
    const seconds = modeSeconds(mode);
    const loading = complete && (mode === "transit" ? plan.transitLoading : plan.routes[mode].loading);
    const time = !complete ? "" : loading ? "…" : seconds !== null ? switchDuration(seconds, mode === "transit") : "–";
    tab.querySelector(".time")!.textContent = time;
    tab.querySelector(".time-said")!.textContent = !complete ? "" : loading ? " wird berechnet" : seconds !== null ? ` ${time}` : " keine Route";
  }
  transitHeader.hidden = plan.mode !== "transit";
  showNotices();
}

/** The duration a field shows: the route's, or the quickest shown connection that runs. */
function modeSeconds(mode: Mode): number | null {
  if (mode !== "transit") return plan.routes[mode].route?.seconds ?? null;
  const running = (plan.connections ?? []).filter((connection) => !cancelled(connection));
  return running.length > 0 ? Math.min(...running.map((connection) => (connection.arrival - connection.departure) / 1000)) : null;
}

/** Switching only shows another answer: all modes were asked together. Bike & Ride is asked once the transit list is shown. */
function selectMode(mode: Mode) {
  if (mode === plan.mode) return;
  plan.mode = mode;
  if (plan.open) {
    plan.open = null;
    stopLiveRefresh();
  }
  showMode();
  showView();
  showShare();
  if (plan.start && plan.destination) {
    // A car field shown before the service named its area was never asked.
    if (mode !== "transit" && !plan.routes[mode].loading && !plan.routes[mode].route && !plan.routes[mode].failure) askRoute(mode);
    showAnswer();
    suggestAlternatives();
  }
  drawOverlays();
  frame();
}

for (const tab of modeTabs) tab.addEventListener("click", () => selectMode(tab.dataset.mode as Mode));
// Arrow keys move between the tabs, as in any tab list.
modeTabs[0].parentElement!.addEventListener("keydown", (event) => {
  const shown = modeTabs.filter((tab) => !tab.hidden);
  const index = shown.indexOf(document.activeElement as HTMLButtonElement);
  if (index < 0 || (event.key !== "ArrowRight" && event.key !== "ArrowLeft")) return;
  const next = shown[(index + (event.key === "ArrowRight" ? 1 : shown.length - 1)) % shown.length];
  next.focus();
  next.click();
  event.preventDefault();
});

function timeLabel(time: TransitTime): string {
  if (time.kind === "now") return "Abfahrt jetzt";
  return `${time.kind === "depart" ? "Abfahrt" : "Ankunft bis"} ${dayLabel(time.wall.date)} ${time.wall.time}`;
}

/** The live and timetable lines below the connections, next to the sources; only a timetable warning stays above them. */
function showNotices() {
  // Short as in the app ("Ab jetzt", "An morgen 09:30"), so "Früher" still fits beside it; in full on hover.
  timeLabelText.textContent = shortTimeLabel(plan.time, wallOf(Date.now()).date);
  timeButton.title = timeLabel(plan.time);
  // Offered where the service can plan it, and always while it is on, so it can be switched off again.
  regionalOnlyButton.hidden = !plan.regionalOnly && dataStatus?.regionalOnly !== true;
  regionalOnlyButton.setAttribute("aria-pressed", String(plan.regionalOnly));
  regionalOnlyNote.hidden = !plan.regionalOnly;
  const live = plan.connections ? plan.connections.some((connection) => connection.live) : dataStatus?.realtime === true;
  liveNotice.textContent = live
    ? "Mit Live-Daten, wo Verkehrsbetriebe sie liefern. Ausgefallene Fahrten sind als solche markiert."
    : "Gerade keine Live-Daten – nach Sollfahrplan, Verspätungen sind nicht berücksichtigt.";
  liveNotice.classList.toggle("live", live);
  const timetable = timetableNotice(dataStatus, wallOf(Date.now()).date);
  timetableWarning.hidden = timetable?.warning !== true;
  timetableWarning.textContent = timetable?.warning ? timetable.text : "";
  timetableLine.hidden = !timetable || timetable.warning;
  timetableLine.textContent = timetable && !timetable.warning ? timetable.text : "";
  transitNotes.hidden = plan.mode !== "transit";
  footnote.textContent = plan.mode === "bicycle"
    ? "Entfernung und Fahrzeit sind Schätzungen."
    : plan.mode === "car" ? "Entfernung und Fahrzeit sind Schätzungen, ohne aktuelle Verkehrslage, Staus und Baustellen."
    : [dataStatus?.transitAttribution ? `${dataStatus.transitAttribution}${dataStatus.feedVersion ? ` · ${dataStatus.feedVersion}` : ""}.` : null,
      // The source of the rental bicycles, while one is offered.
      plan.rental && shownSuggestions().includes(plan.rental) && dataStatus?.rentalAttribution ? `${dataStatus.rentalAttribution}.` : null,
    ].filter(Boolean).join(" ");
}

function selectedKind(): TransitTime["kind"] {
  return (timeForm.querySelector<HTMLInputElement>("input[name=time-kind]:checked")?.value ?? "now") as TransitTime["kind"];
}

function showTimeFields() {
  timeFields.hidden = selectedKind() === "now";
}

function openTimeForm(open: boolean) {
  timeForm.hidden = !open;
  timeButton.setAttribute("aria-expanded", String(open));
  if (!open) return;
  const time = plan.time;
  const wall = time.kind === "now" ? wallOf(Date.now()) : time.wall;
  timeForm.querySelector<HTMLInputElement>(`input[name=time-kind][value=${time.kind}]`)!.checked = true;
  timeDate.value = wall.date;
  timeTime.value = wall.time;
  timeError.hidden = true;
  showTimeFields();
  timeForm.querySelector<HTMLInputElement>("input[name=time-kind]:checked")!.focus();
}

timeButton.addEventListener("click", () => openTimeForm(timeForm.hidden !== false));
element("time-cancel").addEventListener("click", () => {
  openTimeForm(false);
  timeButton.focus();
});
timeForm.addEventListener("change", showTimeFields);
timeForm.addEventListener("submit", (event) => {
  event.preventDefault();
  const kind = selectedKind();
  let time: TransitTime = { kind: "now" };
  if (kind !== "now") {
    const wall = { date: timeDate.value, time: timeTime.value };
    if (!/^\d{4}-\d{2}-\d{2}$/.test(wall.date) || !/^\d{2}:\d{2}$/.test(wall.time)) {
      timeError.textContent = "Bitte Datum und Uhrzeit angeben.";
      timeError.hidden = false;
      return;
    }
    try {
      time = { kind, wall, at: planningInstant(wall) };
    } catch (error) {
      timeError.textContent = (error as Error).message;
      timeError.hidden = false;
      return;
    }
  }
  openTimeForm(false);
  timeButton.focus();
  // A new time keeps start and destination; old connections disappear at once and a late answer is dropped.
  plan.time = time;
  showNotices();
  if (plan.start && plan.destination) {
    planConnections();
    showMode();
    showAnswer();
  }
});

// Like a new time: the shown connections were found with the other setting, so they go and the search runs again.
regionalOnlyButton.addEventListener("click", () => {
  plan.regionalOnly = !plan.regionalOnly;
  storeRegionalOnly(plan.regionalOnly);
  showNotices();
  // Switched off where the service cannot plan it, the button goes; the focus must not fall back to the page start.
  if (regionalOnlyButton.hidden) timeButton.focus();
  if (plan.start && plan.destination) {
    planConnections();
    showMode();
    showAnswer();
  }
});

const noConnection = () => (plan.regionalOnly ? NO_REGIONAL_CONNECTION : NO_CONNECTION);

// --- Planning -----------------------------------------------------------------------------------------------------------
/** Asks every mode at once for the chosen start and destination (#232, as the app's plan()); the shown one first. */
function planAll() {
  if (!plan.start || !plan.destination) return;
  const order: Mode[] = [plan.mode, ...(["transit", "bicycle", "car"] as const).filter((mode) => mode !== plan.mode)];
  for (const mode of order) {
    if (mode === "transit") planConnections();
    // The car only where the own service plans car routes (it says so in its status), or when it is the chosen mode (a link).
    else if (mode === "bicycle" || dataStatus?.carArea || plan.mode === "car") askRoute(mode);
  }
  showMode();
  showAnswer();
}

/** "Erneut versuchen" and "Verbindungen aktualisieren": only the shown mode is asked again. */
function planNow() {
  if (plan.mode === "transit") planConnections();
  else askRoute(plan.mode);
  showMode();
  showAnswer();
}

/** What went wrong, as the person reads it; a point outside the data is pre-selected for the next search or map click. */
function failure(error: unknown, fallback: string): ServiceError {
  const found = error instanceof ServiceError ? error : new ServiceError(fallback);
  if (found.recovery === "start" || found.recovery === "destination") plan.selection = found.recovery;
  // Maintenance ends with a data switch; the shown data stand must follow it.
  if (found.message === MAINTENANCE) refreshStatus();
  return found;
}

function showFailure(found: ServiceError) {
  const action = found.recovery === "retry" ? retryWith(planNow)
    : found.recovery === "time" ? { label: "Andere Zeit wählen", run: () => openTimeForm(true) }
    : undefined;
  say(planMessage, found.message, true, action);
}

/** The shown mode's answer: asking, the route or the connections, or why there is none. */
function showAnswer() {
  const complete = plan.start !== null && plan.destination !== null;
  const street = plan.mode === "transit" ? null : plan.routes[plan.mode];
  routeCard.hidden = !complete || !street?.route;
  connectionsCard.hidden = !complete || plan.mode !== "transit" || !plan.connections;
  if (!complete) return;
  if (street) {
    if (street.loading) say(planMessage, "Route wird berechnet …");
    else if (street.failure) showFailure(street.failure);
    else if (!street.route && plan.mode === "car" && !dataStatus?.carArea) say(planMessage, NO_CAR_SERVICE);
    else say(planMessage, "");
    if (street.route) showRoute(street.route, new Date());
  } else {
    if (plan.transitLoading) say(planMessage, "Verbindungen werden gesucht …");
    else if (plan.transitFailure) showFailure(plan.transitFailure);
    else say(planMessage, "");
    if (plan.connections) showConnections();
  }
  showNotices();
}

/** A bicycle or car route; its answer is kept for the switch and shown at once if its mode is the shown one. */
async function askRoute(mode: Street) {
  const start = plan.start;
  const destination = plan.destination;
  if (!start || !destination) return;
  plan.routes[mode].request?.abort();
  const controller = new AbortController();
  const asked: RouteAnswer = { loading: true, route: null, failure: null, request: controller };
  plan.routes[mode] = asked;
  try {
    asked.route = await (mode === "car" ? carRoute : bicycleRoute)(start, destination, controller.signal);
  } catch (error) {
    if ((error as Error).name === "AbortError" || plan.routes[mode] !== asked) return;
    asked.failure = failure(error, "Die Route konnte nicht geladen werden. Bitte erneut versuchen.");
  }
  if (plan.routes[mode] !== asked) return;
  asked.loading = false;
  asked.request = null;
  showMode();
  if (plan.mode !== mode) return;
  showAnswer();
  drawOverlays();
  if (asked.route) frame();
}

function showRoute(route: BicycleRoute, now: Date) {
  element("route-duration").textContent = duration(route.seconds);
  routeCard.setAttribute("aria-label", plan.mode === "car" ? "Autoroute" : "Fahrradroute");
  element("route-details").textContent = `${kilometres(route.meters)} · ${arrival(now, route.seconds)}`;
  const last = route.coordinates[route.coordinates.length - 1];
  const steps: RouteStep[] = [...route.steps, { turn: "ARRIVE", street: null, at: last, meters: 0 }];
  stepsList.replaceChildren(
    ...steps.map((step) => {
      const item = document.createElement("li");
      const button = document.createElement("button");
      button.type = "button";
      const text = document.createElement("span");
      text.textContent = instruction(step);
      button.append(text);
      // What follows the manoeuvre: how far to ride before the next one.
      if (step.turn !== "ARRIVE") {
        const distance = document.createElement("span");
        distance.className = "muted";
        distance.textContent = distanceLabel(step.meters);
        button.append(distance);
      }
      button.title = "Auf der Karte zeigen";
      button.addEventListener("click", () => map.flyTo({ center: step.at, zoom: Math.max(map.getZoom(), STEP_ZOOM) }));
      item.append(button);
      return item;
    }),
  );
  routeCard.hidden = false;
}

/** "Abfahrt jetzt" takes the time when the request is made. */
function requestedTime(): { at: number; arriveBy: boolean } {
  const time = plan.time;
  return time.kind === "now" ? { at: Date.now(), arriveBy: false } : { at: time.at, arriveBy: time.kind === "arrive" };
}

async function planConnections() {
  const start = plan.start;
  const destination = plan.destination;
  if (!start || !destination) return;
  clearTransit();
  const controller = new AbortController();
  request = controller;
  const { at, arriveBy } = requestedTime();
  const wall = plan.time.kind === "now" ? requestWall(at, false) : plan.time.wall;
  const regionalOnly = plan.regionalOnly;
  plan.transitLoading = true;
  plan.transitAsked = { wall, arriveBy, regionalOnly };
  try {
    const found = await transit(start, destination, wall, arriveBy, "walk", regionalOnly, controller.signal);
    if (request !== controller) return;
    if (found.length === 0) plan.transitFailure = failure(new ServiceError(regionalOnly ? NO_REGIONAL_CONNECTION : NO_CONNECTION, "time"), "");
    else {
      plan.connections = atMostThreeRunning(found);
      plan.requestedAt = at;
    }
  } catch (error) {
    if (request !== controller || (error as Error).name === "AbortError") return;
    plan.transitFailure = failure(error, "Die Verbindungen konnten nicht geladen werden. Bitte erneut versuchen.");
  }
  request = null;
  plan.transitLoading = false;
  showMode();
  if (plan.mode !== "transit") return;
  showAnswer();
  suggestAlternatives();
  drawOverlays();
  if (plan.connections) frame();
}

/**
 * Bike & Ride and the rental bicycle are asked once for the shown connections, and only while the transit list is shown: the
 * answers for the other modes never trigger them (as the app, #209).
 */
function suggestAlternatives() {
  const asked = plan.transitAsked;
  if (plan.suggestionsAsked || plan.mode !== "transit" || !plan.connections || !asked || !plan.start || !plan.destination) return;
  plan.suggestionsAsked = true;
  suggestBikeAndRide(plan.start, plan.destination, asked.wall, asked.arriveBy, asked.regionalOnly);
  if (dataStatus?.rental) suggestRental(plan.start, plan.destination, asked.wall, asked.arriveBy, asked.regionalOnly);
  // Their quiet stand-ins at the end of the list while they are asked.
  showSuggestion();
}

/**
 * Asked only after the connections arrived, so it never takes the gateway's last transit token from them. Any refusal,
 * also "cycling is faster" or a rate limit, just leaves it out.
 */
async function suggestBikeAndRide(start: Endpoint, destination: Endpoint, wall: Wall, arriveBy: boolean, regionalOnly: boolean) {
  const controller = new AbortController();
  suggestionRequest = controller;
  try {
    const found = await transit(start, destination, wall, arriveBy, "park", regionalOnly, controller.signal);
    if (suggestionRequest !== controller) return;
    plan.bikeAndRide = quickestBikeAndRide(found);
  } catch {
    if (suggestionRequest !== controller) return;
  }
  suggestionRequest = null;
  // Only the suggestion is drawn anew, so the focus stays where it is in the list.
  if (plan.connections) showSuggestion();
}

/** Like the Bike & Ride suggestion: asked after the connections, and any refusal just leaves it out. */
async function suggestRental(start: Endpoint, destination: Endpoint, wall: Wall, arriveBy: boolean, regionalOnly: boolean) {
  const controller = new AbortController();
  rentalRequest = controller;
  try {
    const found = await transit(start, destination, wall, arriveBy, "rental", regionalOnly, controller.signal);
    if (rentalRequest !== controller) return;
    plan.rental = quickestRental(found);
  } catch {
    if (rentalRequest !== controller) return;
  }
  rentalRequest = null;
  if (plan.connections) showSuggestion();
}

/**
 * The connections as rows with their line bands (#233, the app's #210): Bike & Ride and the rental bicycle at the end of them, a
 * quiet stand-in while they are asked; or, once one is opened, the trip in its place.
 */
function showConnections() {
  if (!showList()) return;
  const trip = plan.open !== null && plan.mode === "transit";
  tripSection.hidden = !trip;
  if (plan.open) {
    // A live refresh draws the trip anew; the keyboard stays on the same control.
    const controls = () => [...tripSection.querySelectorAll<HTMLElement>("button, a")];
    const focused = controls().indexOf(document.activeElement as HTMLElement);
    tripSection.replaceChildren(...tripView(plan.open, {
      reference: plan.requestedAt, dark: darkScheme.matches, openStops: plan.openStops,
      startName: plan.start?.label ?? "Start", destinationName: plan.destination?.label ?? "Ziel", back: () => closeTrip(true),
    }));
    if (focused >= 0) controls()[focused]?.focus({ preventScroll: true });
  } else {
    tripSection.replaceChildren();
  }
  showNotices();
}

/**
 * The rows, drawn anew with the focus kept on the row that had it. False when the open trip is a suggestion that a faster
 * connection on a new page, or a cancellation, retired: then nothing of it stays open.
 */
function showList(): boolean {
  const connections = plan.connections ?? [];
  const listed = plan.mode === "transit";
  const trip = plan.open !== null && listed;
  const suggestions = shownSuggestions();
  if (plan.open && !connections.includes(plan.open) && !suggestions.includes(plan.open)) {
    closeTrip(false);
    return false;
  }
  const focused = [...rows].find(([, item]) => item.contains(document.activeElement))?.[0] ?? null;
  const all = [...connections, ...suggestions];
  const liveColumn = all.some((connection) => punctuality(connection) !== null);
  // The tint links the row to the map; with a single row there is nothing to tell apart.
  const shown = all.length > 1 ? shownConnection() : null;
  const row = (connection: Connection, note: string | null = null) => {
    const item = connectionRow(connection, {
      reference: plan.requestedAt, shown: connection === shown, liveColumn, dark: darkScheme.matches, note,
      open: () => openTrip(connection), point: (on) => pointAt(on ? connection : null),
    });
    rows.set(connection, item);
    return item;
  };
  rows.clear();
  connectionList.replaceChildren(...connections.map((connection) => row(connection)));
  const [bikeAndRide, rental] = [fasterBikeAndRide(connections, plan.bikeAndRide), fasterBikeAndRide(connections, plan.rental)];
  const systems = rental ? [...new Set(rental.legs.flatMap((leg) => (leg.rental?.system ? [leg.rental.system] : [])))].join(", ") : "";
  suggestionList.replaceChildren(
    ...(suggestionRequest ? [pendingRow("Rad + Bahn wird gesucht …")] : bikeAndRide ? [row(bikeAndRide)] : []),
    // No own bicycle is needed, but an account with each system on the way.
    ...(rentalRequest ? [pendingRow("Leihrad + Bahn wird gesucht …")] : rental ? [row(rental, systems ? `Braucht ein Konto bei ${systems}.` : null)] : []),
  );
  suggestionList.hidden = suggestionList.childElementCount === 0;
  if (focused) rows.get(focused)?.querySelector<HTMLButtonElement>(".row")?.focus({ preventScroll: true });
  for (const direction of ["earlier", "later"] as const) {
    const button = pageButtons[direction];
    const busy = plan.paging === direction;
    button.disabled = plan.paging !== null;
    button.textContent = busy ? (direction === "earlier" ? "Frühere Verbindungen werden gesucht …" : "Spätere Verbindungen werden gesucht …")
      : direction === "earlier" ? "Früher" : "Später";
  }
  pageButtons.earlier.hidden = connections.length === 0 || trip;
  pageNotices.earlier.hidden ||= trip;
  connectionsCard.hidden = connections.length === 0 || trip || !listed;
  transitHeader.hidden = !listed || trip;
  return true;
}

/** A suggestion's answer draws only the rows; an open trip stays as it is. */
function showSuggestion() {
  if (showList() && plan.open === null) drawOverlays();
  showNotices();
}

/** Bike & Ride and the rental bicycle while they are faster than every connection in the list. */
function shownSuggestions(): Connection[] {
  const connections = plan.connections ?? [];
  return [fasterBikeAndRide(connections, plan.bikeAndRide), fasterBikeAndRide(connections, plan.rental)].filter((it): it is Connection => it !== null);
}

/** The map follows the row under the pointer or the keyboard while the list is shown; it is not framed anew, so nothing jumps. */
function pointAt(connection: Connection | null) {
  if (plan.open || plan.pointed === connection) return;
  // Leaving a row only returns to the first one when no other row took over.
  plan.pointed = connection;
  drawOverlays();
  const shown = rows.size > 1 ? shownConnection() : null;
  for (const [listed, item] of rows) item.classList.toggle("shown", listed === shown);
}

/** Opens a connection as the trip in the column, framed on the map; the list keeps its place for the way back. */
function openTrip(connection: Connection) {
  plan.listScroll = content.scrollTop;
  plan.open = connection;
  plan.pointed = null;
  plan.openStops = new Set();
  showView();
  showConnections();
  drawOverlays();
  frame();
  content.scrollTop = 0;
  startLiveRefresh();
  tripSection.querySelector<HTMLButtonElement>(".trip-back")?.focus();
}

/** Back to all connections, at the same place; [focus] returns to the row of the trip that was open. */
function closeTrip(focus: boolean) {
  const connection = plan.open;
  plan.open = null;
  stopLiveRefresh();
  showView();
  showConnections();
  drawOverlays();
  content.scrollTop = plan.listScroll;
  if (!focus || !connection) return;
  const index = plan.connections?.indexOf(connection) ?? -1;
  const suggestion = shownSuggestions().indexOf(connection);
  const item = index >= 0 ? connectionList.children[index] : suggestion >= 0 ? suggestionList.children[suggestion] : null;
  item?.querySelector<HTMLButtonElement>(".row")?.focus();
}

tripSection.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && plan.open) closeTrip(true);
});

/** "Früher" / "Später": adds earlier or later connections to the shown ones; the open one stays open. */
async function loadMore(direction: PageDirection) {
  const shownConnections = plan.connections;
  const start = plan.start;
  const destination = plan.destination;
  if (!shownConnections || !start || !destination || plan.paging || plan.mode !== "transit") return;
  const time = pageTime(shownConnections, direction);
  if (!time) return;
  const controller = new AbortController();
  request = controller;
  plan.paging = direction;
  for (const notice of Object.values(pageNotices)) notice.hidden = true;
  showConnections();
  const none = direction === "earlier" ? "Keine früheren Verbindungen gefunden." : "Keine späteren Verbindungen gefunden.";
  let notice: string | null = null;
  try {
    const page = await transit(start, destination, requestWall(time.at, time.arriveBy), time.arriveBy, "walk", plan.regionalOnly, controller.signal);
    if (request !== controller) return;
    const merged = withPage(shownConnections, atMostThreeRunning(page));
    if (merged.length === shownConnections.length) notice = none;
    plan.connections = merged;
  } catch (error) {
    if (request !== controller || (error as Error).name === "AbortError") return;
    const message = error instanceof ServiceError ? error.message : "Weitere Verbindungen konnten nicht geladen werden. Bitte erneut versuchen.";
    notice = message === noConnection() ? none : message;
  }
  request = null;
  plan.paging = null;
  showConnections();
  pageNotices[direction].textContent = notice ?? "";
  pageNotices[direction].hidden = notice === null;
}

pageButtons.earlier.addEventListener("click", () => loadMore("earlier"));
pageButtons.later.addEventListener("click", () => loadMore("later"));
refreshButton.addEventListener("click", () => {
  planConnections();
  showMode();
  showAnswer();
});

// --- Live state of the open connection ----------------------------------------------------------------------------------
let liveTimer: number | undefined;
let liveRequest: AbortController | null = null;

function startLiveRefresh() {
  stopLiveRefresh();
  liveTimer = window.setInterval(refreshLive, LIVE_REFRESH_MS);
}

function stopLiveRefresh() {
  window.clearInterval(liveTimer);
  liveTimer = undefined;
  liveRequest?.abort();
  liveRequest = null;
}

/**
 * Asks /trips for the rides of the open connection, while the page is visible, the gateway has live data and the
 * connection has not arrived yet. Times move by the change in delay; the walk after a ride starts when it arrives.
 */
async function refreshLive() {
  const connection = plan.open;
  if (!connection || !connection.live || document.hidden || Date.now() > connection.arrival) return;
  const asked = connection.legs.map((leg) => (onStreet(leg) || leg.cancelled ? null : tripRef(leg))).map((ref, index) => ({ ref, index }))
    .filter((item): item is { ref: NonNullable<typeof item.ref>; index: number } => item.ref !== null).slice(0, 6);
  if (asked.length === 0) return;
  liveRequest?.abort();
  const controller = new AbortController();
  liveRequest = controller;
  try {
    const answers = await trips(asked.map((item) => item.ref), controller.signal);
    if (liveRequest !== controller || plan.open !== connection) return;
    liveRequest = null;
    asked.forEach(({ index }, i) => {
      const leg = connection.legs[index];
      const state = answers[i];
      const departure = leg.departure - (leg.departureDelay ?? 0) * 1000 + (state.departureDelay ?? 0) * 1000;
      const arrival = leg.arrival - (leg.arrivalDelay ?? 0) * 1000 + (state.arrivalDelay ?? 0) * 1000;
      const shift = arrival - leg.arrival;
      Object.assign(leg, { departure, arrival, departureDelay: state.departureDelay, arrivalDelay: state.arrivalDelay, cancelled: state.cancelled });
      for (let next = index + 1; next < connection.legs.length && onStreet(connection.legs[next]); next++) {
        connection.legs[next].departure += shift;
        connection.legs[next].arrival += shift;
      }
    });
    connection.departure = connection.legs[0].departure;
    connection.arrival = connection.legs[connection.legs.length - 1].arrival;
    showConnections();
  } catch {
    // A failed refresh keeps what is shown; the next one tries again.
  }
}

// --- Data status (timetable, live data, attribution) --------------------------------------------------------------------
let statusRequest: Promise<void> | null = null;

function refreshStatus() {
  statusRequest ??= status().then((answer) => {
    statusRequest = null;
    if (answer) dataStatus = answer;
    // Car routes where the status names a car area that was not known when the route was asked for.
    const car = plan.routes.car;
    if (dataStatus?.carArea && plan.start && plan.destination && !car.loading && !car.route && !car.failure) askRoute("car");
    showMode();
    if (plan.mode === "car") showAnswer();
  });
}

refreshStatus();
showMode();
showView();

// --- Own position: only after a click, only while the page is visible --------------------------------------------
let watch: number | null = null;
let wanted = false;
let centerOnFix = false;

function showPositionMessage(text: string) {
  positionMessage.textContent = text;
  positionMessage.hidden = text === "";
}

function startWatching() {
  if (watch !== null) return;
  watch = navigator.geolocation.watchPosition(
    (fix) => {
      position = fix.coords;
      drawOverlays();
      showPositionMessage("");
      if (centerOnFix) {
        centerOnFix = false;
        map.flyTo({ center: [fix.coords.longitude, fix.coords.latitude], zoom: Math.max(map.getZoom(), LOCATE_ZOOM) });
      }
      if (locatingStart) setEndpoint("start", ownPosition(fix.coords));
    },
    (error) => {
      const denied = error.code === error.PERMISSION_DENIED;
      if (denied) {
        stopWatching();
        wanted = false;
        position = null;
        drawOverlays();
      }
      if (locatingStart) {
        startUnavailable(
          denied
            ? "Standort nicht freigegeben. Start suchen oder auf der Karte antippen – die Planung funktioniert auch ohne Standort. Die Freigabe lässt sich in den Einstellungen des Browsers ändern."
            : "Aktueller Standort gerade nicht ermittelbar. Erneut versuchen – oder Start suchen bzw. auf der Karte antippen.",
        );
      } else if (denied) {
        showPositionMessage("Der Standort ist nicht freigegeben. Erlaube ihn in den Einstellungen des Browsers oder wähle Orte über die Suche.");
      } else if (!position) {
        showPositionMessage("Der Standort ist gerade nicht verfügbar. Bitte gleich noch einmal versuchen oder Orte über die Suche wählen.");
      }
    },
    { enableHighAccuracy: true, maximumAge: 10_000, timeout: 20_000 },
  );
}

function stopWatching() {
  if (watch !== null) navigator.geolocation.clearWatch(watch);
  watch = null;
}

locateButton.addEventListener("click", () => {
  if (!("geolocation" in navigator)) {
    showPositionMessage("Dieser Browser kann keinen Standort bestimmen. Wähle Orte über die Suche.");
    return;
  }
  wanted = true;
  if (position) {
    map.flyTo({ center: [position.longitude, position.latitude], zoom: Math.max(map.getZoom(), LOCATE_ZOOM) });
  } else {
    centerOnFix = true;
    showPositionMessage("Standort wird bestimmt …");
  }
  startWatching();
});

document.addEventListener("visibilitychange", () => {
  if (document.hidden) stopWatching();
  else if (wanted) startWatching();
  // Back on the page, the open connection's live state is brought up to date at once.
  if (!document.hidden && plan.open) refreshLive();
});

// --- First view (#186): where the person is, without asking ------------------------------------------------------------
// With the position allowed before, the browser's last position (up to a day old) or a new one; otherwise, or when there is
// none, the city the own service finds for the connection's IP address. Never once the map was moved by hand or something
// is planned.
const GEOIP_ATTRIBUTION = '<a href="https://db-ip.com">IP Geolocation by DB-IP</a> (CC BY 4.0)';
const AREA_ZOOM = 13;
const ROUGH_ZOOM = 11;
let roughStart = false;
let startViewOpen = true;
map.on("movestart", (event) => { if ((event as { originalEvent?: Event }).originalEvent) startViewOpen = false; });

function startAt(point: Point, zoom: number, rough = false) {
  if (!startViewOpen || plan.start || plan.destination) return;
  startViewOpen = false;
  map.jumpTo({ center: [point.lon, point.lat], zoom });
  if (rough) {
    roughStart = true;
    if (map.isStyleLoaded()) addOverlays();
  }
}

async function showWhereThePersonIs() {
  const rough = () => roughLocation().then((point) => { if (point) startAt(point, ROUGH_ZOOM, true); });
  const allowed = "geolocation" in navigator && navigator.permissions
    ? await navigator.permissions.query({ name: "geolocation" }).then((permission) => permission.state === "granted", () => false)
    : false;
  if (!allowed) return rough();
  navigator.geolocation.getCurrentPosition(
    (fix) => startAt({ lat: fix.coords.latitude, lon: fix.coords.longitude }, fix.coords.accuracy > 500 ? AREA_ZOOM : LOCATE_ZOOM),
    () => { void rough(); },
    { maximumAge: 24 * 60 * 60_000, timeout: 10_000 },
  );
}

// --- Map data --------------------------------------------------------------------------------------------------------------
// Tiles that do not load leave the map blank there; that is said, with what to do, and disappears once tiles load again.
let tilesFailed = false;
map.on("error", (event) => {
  if ((event as { sourceId?: string }).sourceId !== "world") return;
  tilesFailed = true;
  mapMessage.textContent = navigator.onLine === false
    ? "Keine Internetverbindung: Die Karte zeigt nur, was schon geladen ist. Suche und Planung gehen wieder, sobald die Verbindung zurück ist."
    : "Teile der Karte konnten nicht geladen werden. Die Karte versucht es beim Verschieben oder Zoomen erneut; Suche und Planung funktionieren weiter.";
  mapMessage.hidden = false;
});
map.on("data", (event) => {
  if (!tilesFailed || event.dataType !== "source" || (event as { sourceId?: string }).sourceId !== "world" || !(event as { tile?: unknown }).tile) return;
  tilesFailed = false;
  mapMessage.hidden = true;
});

// --- Route to the app (#126) ---------------------------------------------------------------------------------------------
/** The own position as a start; a shared route leaves it out, so the phone starts at its own position instead. */
const ownPositions = new WeakSet<Endpoint>();
function ownPosition(fix: GeolocationCoordinates): Endpoint {
  const endpoint = { lat: fix.latitude, lon: fix.longitude, label: positionLabel(fix.accuracy) };
  ownPositions.add(endpoint);
  return endpoint;
}

const android = /Android/i.test(navigator.userAgent);

function sharedRoute(): SharedRoute | null {
  if (!plan.destination) return null;
  const start = plan.start && !ownPositions.has(plan.start) ? plan.start : null;
  return { start, destination: plan.destination, mode: plan.mode };
}

/** Kept up to date while open, so the code always holds the route on screen. */
function showShare() {
  const route = sharedRoute();
  shareButton.hidden = route === null;
  if (!route) {
    openShare(false);
    return;
  }
  if (shareCard.hidden) return;
  const link = routeLink(route, origin);
  shareLink.value = link;
  shareQr.replaceChildren(qrSvg(link));
  openAppLink.hidden = !android;
  openAppLink.href = androidIntent(route, origin);
  const start = route.start ? "" : " Start ist dort der eigene Standort, sobald er freigegeben ist.";
  shareHint.textContent = (android
    ? "Öffnet die Route in Quervia für Android; ohne App bleibt sie hier."
    : "Mit der Handykamera scannen: Die Route öffnet sich in Quervia für Android, ohne App hier auf der Website.") + start;
  copyStatus.textContent = "";
}

function openShare(open: boolean) {
  shareCard.hidden = !open;
  shareButton.setAttribute("aria-expanded", String(open));
  if (open) showShare();
}

shareButton.addEventListener("click", () => openShare(shareCard.hidden !== false));
shareCard.addEventListener("keydown", (event) => {
  if (event.key !== "Escape") return;
  openShare(false);
  shareButton.focus();
});
copyButton.addEventListener("click", async () => {
  try {
    await navigator.clipboard.writeText(shareLink.value);
    copyStatus.textContent = "Link kopiert.";
  } catch {
    shareLink.select();
    copyStatus.textContent = "Kopieren ging nicht automatisch: Der Link ist markiert, bitte selbst kopieren.";
  }
});

/** A link https://quervia.de/route#… opened here (no app on this device): the route is planned as if chosen by hand. */
function openSharedRoute() {
  if (window.location.pathname !== ROUTE_PATH) return;
  const route = parseRoute(window.location.hash);
  // The address goes back to the start page either way, so a reload does not repeat it and nothing of it stays visible.
  window.history.replaceState(null, "", "/");
  if (!route) {
    say(searchMessage, "Der Link enthält keine gültige Route. Ziel bitte suchen oder auf der Karte wählen.", true);
    return;
  }
  if (route.mode !== plan.mode) {
    plan.mode = route.mode;
    showMode();
  }
  if (route.start) setEndpoint("start", route.start);
  setEndpoint("destination", route.destination);
}

// For the page's own tests (web/tests): the map, and a mark once its style has loaded.
(window as unknown as { quervia: { map: MapLibreMap; refreshLive: () => Promise<void> } }).quervia = { map, refreshLive };
map.once("load", () => {
  openSharedRoute();
  // After a route from a link, which is framed instead.
  void showWhereThePersonIs();
  document.body.setAttribute("data-map", "ready");
});
