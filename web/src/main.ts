import { AttributionControl, Map as MapLibreMap, NavigationControl, setWorkerUrl } from "maplibre-gl";
// Bundled under its own hashed name; MapLibre would otherwise look for it next to the main bundle.
import workerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?url";
import "./style.css";
import {
  type BicycleRoute,
  bicycleRoute,
  type Connection,
  carRoute,
  type DataStatus,
  type Endpoint,
  type Place,
  type PlaceDetails,
  type Point,
  placeAt,
  type RouteStep,
  roughLocation,
  search,
  status,
  transit,
  trips,
} from "./api";
import { connectionRow, pendingRow, tripView } from "./connections";
import { arrival, distanceLabel, duration, instruction, kilometres, mapPointLabel, positionLabel } from "./directions";
import { button, el, icon, required } from "./dom";
import { ServiceError } from "./failures";
import { CLOSE_ZOOM, MapScene } from "./mapScene";
import { POI_KINDS, poiSymbol, STOP_IMAGE, stopSymbol, worldStyle } from "./mapStyle";
import { isStation, placeKind, placeLike } from "./places";
import { detailRows, hoursBlock, lineState, nowInKoeln } from "./placeView";
import { loadRegionalOnly, storeRegionalOnly } from "./preferences";
import { qrSvg } from "./qr";
import {
  isFavorite,
  loadSaved,
  type SavedDestinations,
  storeSaved,
  withFavorite,
  withoutFavorite,
  withoutRecents,
  withRecent,
} from "./saved";
import { type Scene, sceneOf } from "./scene";
import { androidIntent, parseRoute, ROUTE_PATH, routeLink, type SharedRoute } from "./share";
import {
  cancelled,
  dayLabel,
  type PageDirection,
  planningInstant,
  punctuality,
  requestWall,
  shortTimeLabel,
  timetableNotice,
  type Wall,
  wallOf,
} from "./transit";
import { type TransitChange, TransitSearch } from "./transitSearch";
import { answerView, columnView, type Mode, modeFields, type Planned } from "./view";

// Same thresholds as the app's PlannerViewModel.
const SUGGEST_FROM = 3;
const SEARCH_FROM = 2;
const SUGGEST_PAUSE_MS = 300;
const LOCATE_ZOOM = 15;
/** A step of a route is shown as close as a framed route at most. */
const STEP_ZOOM = CLOSE_ZOOM;
/** The state of today's opening hours moves on with the clock; checked this often. */
const HOURS_REFRESH_MS = 30_000;
/** A position less accurate than this opens the map on its area, not on the street. */
const ROUGH_FIX_METRES = 500;
/** Metres per degree, close enough for a distance label (as the app's metersBetween): of longitude at the equator, of latitude. */
const METRES_PER_DEGREE_LON = 111_320;
const METRES_PER_DEGREE_LAT = 110_574;

type Target = "start" | "destination";
type Street = Exclude<Mode, "transit">;
/** One street mode's answer: asking, the route, or why there is none. */
interface RouteAnswer {
  loading: boolean;
  route: BicycleRoute | null;
  failure: ServiceError | null;
  request: AbortController | null;
}
const unasked = (): RouteAnswer => ({ loading: false, route: null, failure: null, request: null });
/** The time choice for transit, as the app's TransitTime; a planned time is kept as the wall-clock time chosen and its instant. */
type TransitTime = { kind: "now" } | { kind: "depart" | "arrive"; wall: Wall; at: number };

/** An element of index.html by id; a missing one stops the script at once with its name, instead of failing later on null. */
const element = <T extends HTMLElement>(id: string) => required(document.getElementById(id), `#${id}`) as T;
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
/** The hint links to the Android download page, which keeps the tester password for now; true once it is public. */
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
/** Each mode's field with the places for its duration, looked up once. */
const modeFieldsOf = Object.fromEntries(
  (["transit", "bicycle", "car"] as const).map((mode) => {
    const tab = required(
      modeTabs.find((it) => it.dataset.mode === mode),
      `mode field "${mode}"`,
    );
    return [
      mode,
      {
        tab,
        time: required(tab.querySelector(".time"), `.time in the "${mode}" field`),
        said: required(tab.querySelector(".time-said"), `.time-said in the "${mode}" field`),
      },
    ];
  }),
) as Record<"transit" | "bicycle" | "car", { tab: HTMLButtonElement; time: Element; said: Element }>;
const modeList = required(modeTabs[0]?.parentElement, "list of mode fields");
const panel = required(document.querySelector(".panel"), ".panel");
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
      return el("div", "maplibregl-ctrl locate-control", locateButton);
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
  /** Start and destination are open as fields although both are chosen (from the header). */
  editing: false,
  /** All three modes are asked for together (as in the app); switching only shows another answer. */
  routes: { bicycle: unasked(), car: unasked() } as Record<Street, RouteAnswer>,
  /** The row under the pointer or the keyboard: the map shows it while the list is shown. */
  pointed: null as Connection | null,
  /** Rides of the open trip whose passed stops are shown. */
  openStops: new Set<number>(),
  /** Where the list was scrolled when the trip opened, so going back lands at the same place. */
  listScroll: 0,
};

/**
 * Transit's connections, suggestions, pages and the open trip with its live state: asked through the own gateway, with
 * the browser's clock; the page only draws what it announces.
 */
const transitSearch = new TransitSearch(
  { transit, trips },
  {
    now: () => Date.now(),
    every: (ms, run) => {
      const timer = window.setInterval(run, ms);
      return () => window.clearInterval(timer);
    },
    visible: () => !document.hidden,
  },
  (change) => transitChanged(change),
);
const transitNow = () => transitSearch.state;
/** The row of each listed connection, so pointing at one marks it without drawing the list anew (which would lose the focus). */
const rows = new Map<Connection, HTMLLIElement>();

/** A place as the place view shows it: name, "kind · place", the station mark and what OSM knows about it. */
interface ShownPlace extends Point {
  name: string;
  detail: string | null;
  station: boolean;
  details?: PlaceDetails;
}

/**
 * The open place view (as the app's PlaceView): for a place tapped on the map, it becomes the start or destination it was
 * opened for ([target]); opened from the planning ([planned]) it leads back there. [loading] while the search is asked for more.
 */
let placeView: { place: ShownPlace; target: Target; loading: boolean; planned: boolean; request: AbortController | null } | null = null;
/** The place last chosen as destination from a hit or the place view, with its details, for "Ort ansehen". */
let chosenPlace: ShownPlace | null = null;

const shownPlace = (place: Place): ShownPlace => ({
  name: place.name,
  lat: place.lat,
  lon: place.lon,
  station: isStation(place.category, place.type),
  detail: [place.category ? placeKind(place.category, place.type) : null, place.locality].filter(Boolean).join(" · ") || null,
  ...(place.details ? { details: place.details } : {}),
});

/** The place as a start or destination, keeping its kind and opening hours for the planning's line and the saved lists. */
const placeEndpoint = (place: ShownPlace): Endpoint => ({
  lat: place.lat,
  lon: place.lon,
  label: place.name,
  ...(place.station ? { station: true } : {}),
  ...(place.detail ? { detail: place.detail } : {}),
  ...(place.details?.openingHours ? { hours: place.details.openingHours } : {}),
});

let position: GeolocationCoordinates | null = null;
let dataStatus: DataStatus | null = null;
/** Favourites and recent destinations of this browser; [storing] is false where the browser keeps nothing. */
let saved: SavedDestinations = loadSaved();
let storing = true;
/** The own position: the browser's watch, whether the person asked for it, and whether the next fix centres the map. */
let watch: number | null = null;
let wanted = false;
let centerOnFix = false;

// --- Own overlays: route, start and destination, own position; re-added whenever the style changes (light/dark) ----

function colour(name: string, fallback: string): string {
  return getComputedStyle(document.documentElement).getPropertyValue(name).trim() || fallback;
}

/** The map's own layers: start, destination, place, route or connection, own position. */
const mapScene = new MapScene(map, () => ({
  accent: colour("--accent", "#1f6b4a"),
  surface: colour("--surface", "#ffffff"),
  ink: colour("--text", "#111418"),
}));

/**
 * The connection the map shows: the open trip; else, while the list is shown, the row under the pointer or the keyboard,
 * else the first that runs (as the app's map strip).
 */
function shownConnection(): Connection | null {
  const { connections, open } = transitNow();
  if (plan.mode !== "transit" || !connections) return null;
  return open ?? plan.pointed ?? connections.find((connection) => !cancelled(connection)) ?? null;
}

/** What the map shows now (scene.ts). */
function currentScene(): Scene {
  return sceneOf({
    start: plan.start,
    destination: plan.destination,
    place: placeView?.place ?? null,
    route: plan.mode === "transit" ? null : plan.routes[plan.mode].route,
    connection: shownConnection(),
    position: position ? { lat: position.latitude, lon: position.longitude, accuracy: position.accuracy } : null,
  });
}

function drawOverlays() {
  mapScene.show(currentScene());
}

darkScheme.addEventListener("change", () => {
  map.setStyle(worldStyle(origin, darkScheme.matches));
  // Light line colours get their edge in another case at night.
  if (transitNow().connections && plan.mode === "transit") showConnections();
  // Place symbols that outlive the style change are redrawn for the new scheme; any other is asked for again.
  for (const [id, kind] of kinds) {
    const image = map.hasImage(id) && poiSymbol(kind, window.devicePixelRatio || 1, darkScheme.matches);
    if (image) map.updateImage(id, image);
  }
  const stop = map.hasImage(STOP_IMAGE) && stopSymbol(window.devicePixelRatio || 1, darkScheme.matches);
  if (stop) map.updateImage(STOP_IMAGE, stop);
});

/** Shows the lines and both chosen points on the map, which lies beside the column or between the bars and never under them. */
function frame() {
  measureBars();
  mapScene.frame(currentScene());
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
new ResizeObserver(measureBars).observe(panel);
for (const box of [searchForm, routeBar, placeBar, modesBar, content]) new ResizeObserver(measureBars).observe(box);
phone.addEventListener("change", measureBars);

// --- Messages ----------------------------------------------------------------------------------------------------------
interface Action {
  label: string;
  run: () => void;
}

function say(box: HTMLElement, text: string, error = false, action?: Action) {
  delete box.dataset.said;
  box.textContent = text;
  box.classList.toggle("error", error);
  if (action) {
    const next = button(null, action.label);
    next.addEventListener("click", action.run);
    box.append(next);
  }
}

const retryWith = (run: () => void): Action => ({ label: "Erneut versuchen", run });

// --- Search, for whichever field is being typed in ----------------------------------------------------------------------
let pause: number | undefined;
let pending: AbortController | null = null;
let searchTarget: Target = "destination";
/** The field and text whose hits the list shows; Enter on the same text keeps them instead of searching again. */
let searched = { target: "destination" as Target, text: "" };

function near(): Point {
  if (position) return { lat: position.latitude, lon: position.longitude };
  const center = map.getCenter();
  return { lat: center.lat, lon: center.lng };
}

function closeResults() {
  results.hidden = true;
  results.replaceChildren();
  render();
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
    searched = { target, text };
    showResults(target, text, places);
  } catch (error) {
    if (pending !== controller || (error as Error).name === "AbortError") return;
    pending = null;
    searched = { target, text: "" };
    closeResults();
    const failure = ServiceError.of(error, "search");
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
    const hit = button(
      null,
      el("span", null, place.name),
      el("br", null),
      el("span", "muted", [placeKind(place.category, place.type), place.locality].filter(Boolean).join(" · ")),
    );
    hit.addEventListener("click", (event) => {
      // Straight into the planning; the place stays a click away through the line above the answer.
      const chosen = shownPlace(place);
      if (target === "destination") chosenPlace = chosen;
      setEndpoint(target, placeEndpoint(chosen));
      // From the keyboard the focus goes on, since the hit itself goes away.
      if (event.detail === 0) focusNext();
    });
    results.append(el("li", null, hit));
  }
  // A search field may not say "expanded" (axe: aria-allowed-attr); the hits are announced through the status line instead.
  results.hidden = false;
  render();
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
      searched = { target, text: "" };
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
  if (text.length < SEARCH_FROM || (searched.target === target && text === searched.text && !results.hidden)) return;
  find(target, text);
}

// With two fields a form no longer submits on Enter by itself, so each field handles Enter (see the keydown handler).
searchForm.addEventListener("submit", (event) => event.preventDefault());

results.addEventListener("keydown", (event) => {
  const buttons = [...results.querySelectorAll("button")];
  const index = buttons.indexOf(document.activeElement as HTMLButtonElement);
  if (event.key === "ArrowDown") buttons[Math.min(index + 1, buttons.length - 1)]?.focus();
  else if (event.key === "ArrowUp") (index <= 0 ? inputs[searchTarget] : buttons[index - 1]).focus();
  else if (event.key === "Escape") {
    closeResults();
    inputs[searchTarget].focus();
  } else return;
  event.preventDefault();
});

// --- Start and destination ----------------------------------------------------------------------------------------------
let locatingStart = false;

/** What the view rules (view.ts) need to know of the page's state. */
function planned(): Planned {
  const found = transitNow();
  const street = (mode: Street) => ({ loading: plan.routes[mode].loading, seconds: plan.routes[mode].route?.seconds ?? null });
  return {
    start: plan.start,
    destination: plan.destination,
    editing: plan.editing,
    mode: plan.mode,
    placing: placeView !== null,
    searching: !results.hidden,
    tripOpen: found.open !== null,
    destinationIsPlace: placeLike(plan.destination),
    appPagePublic: APP_PAGE_PUBLIC,
    answers: { transit: { loading: found.loading, seconds: transitSeconds() }, bicycle: street("bicycle"), car: street("car") },
    carOffered: Boolean(dataStatus?.carArea),
  };
}

/**
 * Shows the column as the state says: which parts are visible, the header, the mode switch with its durations, the line
 * above the answer and the notes below it. Cheap and without focus changes, so every change of state just calls it; the
 * content of an answer (route steps, connection rows) is drawn by showAnswer.
 */
function render() {
  const now = planned();
  const column = columnView(now);
  searchForm.hidden = !column.search;
  routeBar.hidden = !column.header;
  placeBar.hidden = !column.placeBar;
  placeSection.hidden = !column.placeSection;
  placeLine.hidden = !column.placeLine;
  if (!placeLine.hidden) showPlaceLine();
  startField.hidden = !column.startField;
  destinationMark.hidden = !column.destinationMark;
  closeButton.hidden = !column.close.shown;
  closeButton.setAttribute("aria-label", column.close.label);
  closeButton.title = column.close.label;
  usePositionButton.hidden = !column.usePosition;
  modesBar.hidden = !column.modes;
  sheet.hidden = !column.sheet;
  savedCard.hidden = !column.saved;
  appHint.hidden = !column.appHint;
  legalLinks.hidden = !column.legal;
  if (column.shareHidden) shareButton.hidden = true;
  if (column.title) {
    routeTitle.textContent = column.title.destination;
    routeFrom.textContent = column.title.from;
  }
  for (const [name, on] of Object.entries(column.body)) document.body.classList.toggle(name, on);

  for (const field of modeFields(now)) {
    const { tab, time, said } = modeFieldsOf[field.mode];
    tab.hidden = field.hidden;
    tab.setAttribute("aria-selected", String(field.selected));
    // Only the chosen field is in the Tab order; the arrow keys move between them.
    tab.tabIndex = field.selected ? 0 : -1;
    time.textContent = field.time;
    said.textContent = field.said;
  }
  transitHeader.hidden = plan.mode !== "transit" || now.tripOpen;

  const street = plan.mode === "transit" ? null : plan.routes[plan.mode];
  const found = transitNow();
  const answer = answerView(
    now,
    street
      ? { loading: street.loading, failure: street.failure?.failure ?? null, route: street.route !== null, connections: false }
      : {
          loading: found.loading,
          failure: found.failure?.failure ?? null,
          route: false,
          connections: (found.connections?.length ?? 0) > 0,
        },
  );
  routeCard.hidden = !answer.routeCard;
  connectionsCard.hidden = !answer.connectionsCard;
  if (answer.message) showMessage(answer.message);
  showNotices();
  measureBars();
}

/** The line above the answer; drawn anew only when it changed, so a focused "Erneut versuchen" keeps the focus. */
function showMessage(message: NonNullable<ReturnType<typeof answerView>["message"]>) {
  const key = JSON.stringify(message);
  if (planMessage.dataset.said === key) return;
  const action =
    message.recovery === "retry"
      ? retryWith(planNow)
      : message.recovery === "time"
        ? { label: "Andere Zeit wählen", run: () => openTimeForm(true) }
        : undefined;
  say(planMessage, message.text, message.error, action);
  planMessage.dataset.said = key;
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
    plan.routes[mode] = unasked();
  }
  clearTransit();
}

/** Drops the connections, their suggestions and requests: a new time or "Nur Nahverkehr" asks only transit again. */
function clearTransit() {
  transitSearch.clear();
  clearTransitView();
}

/** What the column showed of transit; the search was cleared or asks anew. */
function clearTransitView() {
  plan.pointed = null;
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
  searched = { target, text: "" };
  render();
  drawOverlays();
  showShare();
  if (plan.start && plan.destination) {
    planAll();
    return;
  }
  // The answers were just dropped: render() inside showAnswer() takes the old durations off the fields.
  showAnswer();
  say(planMessage, `${plan.selection === "start" ? "Start" : "Ziel"} suchen oder auf die Karte tippen.`);
  if (target === "destination") {
    map.flyTo({ center: [endpoint.lon, endpoint.lat], zoom: Math.max(map.getZoom(), LOCATE_ZOOM) });
    // As in the app: the route starts at the own position, but only once the person has allowed it before.
    navigator.permissions?.query({ name: "geolocation" }).then(
      (permission) => {
        if (permission.state === "granted" && !plan.start && plan.destination === endpoint) usePositionAsStart();
      },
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
  searched = { target: "destination", text: "" };
  say(searchMessage, "");
  say(planMessage, "");
  // Also the modes lose the closed route's durations.
  showAnswer();
  showFavorite();
  showShare();
  drawOverlays();
  inputs.destination.focus();
}

/** Where the keyboard goes once both points are chosen and the fields give way to the header: the chosen mode. */
function focusNext() {
  if (plan.start && plan.destination) modeFieldsOf[plan.mode].tab.focus();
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
  render();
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
  render();
  drawOverlays();
  showShare();
  planAll();
});

// A click on a named place opens its place view (as in the app); anywhere else the point is taken, as a tap in the app.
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
  const features = map.queryRenderedFeatures(
    [
      [point.x - reach, point.y - reach],
      [point.x + reach, point.y + reach],
    ],
    { layers },
  );
  for (const feature of features) {
    const properties = feature.properties ?? {};
    const name = ["name", "name:de", "name:latin"]
      .map((key) => properties[key])
      .find((value) => typeof value === "string" && value.trim() !== "") as string | undefined;
    if (!name) continue;
    const at = feature.geometry.type === "Point" ? feature.geometry.coordinates : null;
    return {
      name: name.trim(),
      point: at ? { lat: at[1], lon: at[0] } : (({ lat, lng }) => ({ lat, lon: lng }))(map.unproject([point.x, point.y]).wrap()),
    };
  }
  return null;
}

// --- The place view (as the app's PlaceSheet) ----------------------------------------------------

/**
 * A named place clicked on the map opens the place view at once with what the map knows, its name; the own search is then asked
 * for its kind, address, opening hours and contact. Without an answer the view stays with the name.
 */
function showMapPlace(name: string, point: Point) {
  openPlace({ name, lat: point.lat, lon: point.lon, detail: null, station: false }, plan.selection, false, true);
}

/** "Ort ansehen" in the planning: the destination's place view, with what it was chosen with; the search adds the rest. */
function showDestinationPlace() {
  const destination = plan.destination;
  if (!destination || !placeLike(destination)) return;
  const known =
    chosenPlace && chosenPlace.lat === destination.lat && chosenPlace.lon === destination.lon && chosenPlace.name === destination.label
      ? chosenPlace
      : null;
  const place: ShownPlace = known ?? {
    name: destination.label,
    lat: destination.lat,
    lon: destination.lon,
    detail: destination.detail ?? null,
    station: destination.station === true,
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
  render();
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

/** The map moves the place into its free part only where the column or the sheet would hide it (never under the sheet). */
function placeInSight(place: Point) {
  measureBars();
  map.resize();
  const box = map.getContainer();
  const at = map.project([place.lon, place.lat]);
  const margin = 40;
  if (at.x < margin || at.y < margin || at.x > box.clientWidth - margin || at.y > box.clientHeight - margin) {
    // Under prefers-reduced-motion MapLibre makes every move without "essential" a jump, so no own check is needed.
    map.easeTo({ center: [place.lon, place.lat], duration: 400 });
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
  // Opened from the planning: the place is the destination already, the button leads back to it.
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
  render();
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
  if (placeView) toggleFavorite(placeEndpoint(placeView.place));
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
}, HOURS_REFRESH_MS);

/** Metres between two points, close enough for a distance label (as the app's metersBetween). */
function metresBetween(a: Point, b: Point): number {
  const x = (b.lon - a.lon) * METRES_PER_DEGREE_LON * Math.cos(((a.lat + b.lat) / 2) * (Math.PI / 180));
  const y = (b.lat - a.lat) * METRES_PER_DEGREE_LAT;
  return Math.hypot(x, y);
}

// --- Favourites and recent destinations, only in this browser (as the app's SavedDestinations) --------------------------

function updateSaved(change: (current: SavedDestinations) => SavedDestinations) {
  saved = change(saved);
  storing = storeSaved(saved);
  showSaved();
}

function placeButton(endpoint: Endpoint, kind: "favorite" | "recent"): HTMLButtonElement {
  const choose = button(`place ${kind}`, endpoint.label);
  // From the keyboard (no pointer, detail 0) the focus goes on to the field still to fill, since the button itself goes away.
  choose.addEventListener("click", (event) => chooseSaved(endpoint, event.detail === 0));
  return choose;
}

/** A saved destination is planned through the same path as a search hit, as the app's chooseSaved. */
function chooseSaved(endpoint: Endpoint, keyboard: boolean) {
  setEndpoint("destination", endpoint);
  if (keyboard) focusNext();
}

/** The star of the planning and of the place: both show the same favourites, so both follow. */
function toggleFavorite(endpoint: Endpoint) {
  updateSaved((current) => (isFavorite(current, endpoint) ? withoutFavorite(current, endpoint) : withFavorite(current, endpoint)));
  showPlaceFavorite();
}

function showSaved() {
  favoritesList.replaceChildren(
    ...saved.favorites.map((favorite) => {
      const remove = button("remove", icon(["path", { d: "M6 6l12 12M18 6L6 18" }]));
      remove.setAttribute("aria-label", `${favorite.label} aus Favoriten entfernen`);
      remove.title = "Aus Favoriten entfernen";
      remove.addEventListener("click", () => {
        const index = saved.favorites.indexOf(favorite);
        updateSaved((current) => withoutFavorite(current, favorite));
        // The focus moves on to the next entry instead of falling back to the page.
        const buttons = favoritesList.querySelectorAll<HTMLButtonElement>("button.remove");
        (buttons[Math.min(index, buttons.length - 1)] ?? inputs.destination).focus();
      });
      return el("li", null, placeButton(favorite, "favorite"), remove);
    }),
  );
  recentsList.replaceChildren(...saved.recents.map((recent) => el("li", null, placeButton(recent, "recent"))));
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
  if (plan.destination) toggleFavorite(plan.destination);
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
/** The duration of the transit field: the quickest shown connection that runs. */
function transitSeconds(): number | null {
  const running = (transitNow().connections ?? []).filter((connection) => !cancelled(connection));
  return running.length > 0 ? Math.min(...running.map((connection) => (connection.arrival - connection.departure) / 1000)) : null;
}

/** Switching only shows another answer: all modes were asked together. Bike & Ride is asked once the transit list is shown. */
function selectMode(mode: Mode) {
  if (mode === plan.mode) return;
  plan.mode = mode;
  transitSearch.close();
  render();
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
modeList.addEventListener("keydown", (event) => {
  const visible = modeTabs.filter((tab) => !tab.hidden);
  const index = visible.indexOf(document.activeElement as HTMLButtonElement);
  if (index < 0 || (event.key !== "ArrowRight" && event.key !== "ArrowLeft")) return;
  const next = visible[(index + (event.key === "ArrowRight" ? 1 : visible.length - 1)) % visible.length];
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
  const connections = transitNow().connections;
  const live = connections ? connections.some((connection) => connection.live) : dataStatus?.realtime === true;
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
  footnote.textContent =
    plan.mode === "bicycle"
      ? "Entfernung und Fahrzeit sind Schätzungen."
      : plan.mode === "car"
        ? "Entfernung und Fahrzeit sind Schätzungen, ohne aktuelle Verkehrslage, Staus und Baustellen."
        : [
            dataStatus?.transitAttribution
              ? `${dataStatus.transitAttribution}${dataStatus.feedVersion ? ` · ${dataStatus.feedVersion}` : ""}.`
              : null,
            // The source of the rental bicycles, while one is offered.
            transitNow().rental && dataStatus?.rentalAttribution ? `${dataStatus.rentalAttribution}.` : null,
          ]
            .filter(Boolean)
            .join(" ");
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
  required(timeForm.querySelector<HTMLInputElement>(`input[name=time-kind][value=${time.kind}]`), `time choice "${time.kind}"`).checked =
    true;
  timeDate.value = wall.date;
  timeTime.value = wall.time;
  timeError.hidden = true;
  showTimeFields();
  timeForm.querySelector<HTMLInputElement>("input[name=time-kind]:checked")?.focus();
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
  askTransitAgain();
});

// Like a new time: the shown connections were found with the other setting, so they go and the search runs again.
regionalOnlyButton.addEventListener("click", () => {
  plan.regionalOnly = !plan.regionalOnly;
  storeRegionalOnly(plan.regionalOnly);
  showNotices();
  // Switched off where the service cannot plan it, the button goes; the focus must not fall back to the page start.
  if (regionalOnlyButton.hidden) timeButton.focus();
  askTransitAgain();
});

// --- Planning -----------------------------------------------------------------------------------------------------------
/** Asks every mode at once for the chosen start and destination (as the app's plan()); the shown one first. */
function planAll() {
  if (!plan.start || !plan.destination) return;
  const order: Mode[] = [plan.mode, ...(["transit", "bicycle", "car"] as const).filter((mode) => mode !== plan.mode)];
  for (const mode of order) {
    if (mode === "transit") planConnections();
    // The car only where the own service plans car routes (it says so in its status), or when it is the chosen mode (a link).
    else if (mode === "bicycle" || dataStatus?.carArea || plan.mode === "car") askRoute(mode);
  }
  showAnswer();
}

/** "Erneut versuchen" and "Verbindungen aktualisieren": only the shown mode is asked again. */
function planNow() {
  if (plan.mode === "transit") planConnections();
  else askRoute(plan.mode);
  showAnswer();
}

/** A new time, "Nur Nahverkehr" or "Verbindungen aktualisieren": only transit is asked again, start and destination stay. */
function askTransitAgain() {
  if (!plan.start || !plan.destination) return;
  planConnections();
  showAnswer();
}

/** A planning failure, kept for its mode: a point outside the data is pre-selected for the next search or map click. */
function planningFailed(found: ServiceError): ServiceError {
  if (found.recovery === "start" || found.recovery === "destination") plan.selection = found.recovery;
  // Maintenance ends with a data switch; the shown data stand must follow it.
  if (found.failure.kind === "maintenance") refreshStatus();
  return found;
}

/** The shown mode's answer: the column as the state says, then the route or the connections themselves. */
function showAnswer() {
  render();
  if (!plan.start || !plan.destination) return;
  if (plan.mode !== "transit") {
    const route = plan.routes[plan.mode].route;
    if (route) showRoute(route, new Date());
  } else if (transitNow().connections) {
    showConnections();
  }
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
    asked.failure = planningFailed(ServiceError.of(error, "route"));
  }
  if (plan.routes[mode] !== asked) return;
  asked.loading = false;
  asked.request = null;
  render();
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
      const show = button(
        null,
        el("span", null, instruction(step)),
        // What follows the manoeuvre: how far to ride before the next one.
        step.turn !== "ARRIVE" ? el("span", "muted", distanceLabel(step.meters)) : null,
      );
      show.title = "Auf der Karte zeigen";
      show.addEventListener("click", () => map.flyTo({ center: step.at, zoom: Math.max(map.getZoom(), STEP_ZOOM) }));
      return el("li", null, show);
    }),
  );
  routeCard.hidden = false;
}

/** "Abfahrt jetzt" takes the time when the request is made. */
function requestedTime(): { at: number; arriveBy: boolean } {
  const time = plan.time;
  return time.kind === "now" ? { at: Date.now(), arriveBy: false } : { at: time.at, arriveBy: time.kind === "arrive" };
}

function planConnections() {
  const start = plan.start;
  const destination = plan.destination;
  if (!start || !destination) return;
  clearTransitView();
  const { at, arriveBy } = requestedTime();
  const wall = plan.time.kind === "now" ? requestWall(at, false) : plan.time.wall;
  transitSearch.ask({ start, destination, wall, arriveBy, regionalOnly: plan.regionalOnly, at });
}

/** Draws what an answer of the transit search changed. */
function transitChanged(change: TransitChange) {
  const found = transitNow();
  if (change.retired) tripClosed(null);
  switch (change.kind) {
    case "connections":
      if (found.failure) planningFailed(found.failure);
      render();
      if (plan.mode !== "transit") return;
      showAnswer();
      suggestAlternatives();
      drawOverlays();
      if (found.connections) frame();
      return;
    case "suggestions":
      if (found.connections) showSuggestion();
      return;
    case "page":
      if (!change.retired) showConnections();
      for (const direction of ["earlier", "later"] as const) {
        const notice = found.pageNotice?.direction === direction ? found.pageNotice.text : null;
        pageNotices[direction].textContent = notice ?? "";
        pageNotices[direction].hidden = notice === null;
      }
      return;
    case "live":
      // Drawn anew, the keyboard stays on the same control.
      if (!change.retired) showConnections();
      return;
  }
}

/**
 * Bike & Ride and the rental bicycle are asked once for the shown connections, and only while the transit list is shown: the
 * answers for the other modes never trigger them (as the app).
 */
function suggestAlternatives() {
  if (plan.mode !== "transit") return;
  // Their quiet stand-ins at the end of the list while they are asked.
  if (transitSearch.suggest(dataStatus?.rental === true)) showSuggestion();
}

/**
 * The connections as rows with their line bands (as in the app): Bike & Ride and the rental bicycle at the end of them, a
 * quiet stand-in while they are asked; or, once one is opened, the trip in its place.
 */
function showConnections() {
  showList();
  const open = transitNow().open;
  const trip = open !== null && plan.mode === "transit";
  tripSection.hidden = !trip;
  if (open) {
    // A live refresh draws the trip anew; the keyboard stays on the same control.
    const controls = () => [...tripSection.querySelectorAll<HTMLElement>("button, a")];
    const focused = controls().indexOf(document.activeElement as HTMLElement);
    tripSection.replaceChildren(
      ...tripView(open, {
        reference: transitNow().query?.at ?? 0,
        dark: darkScheme.matches,
        openStops: plan.openStops,
        startName: plan.start?.label ?? "Start",
        destinationName: plan.destination?.label ?? "Ziel",
        back: () => closeTrip(),
      }),
    );
    if (focused >= 0) controls()[focused]?.focus({ preventScroll: true });
  } else {
    tripSection.replaceChildren();
  }
  showNotices();
}

/** The rows, drawn anew with the focus kept on the row that had it. */
function showList() {
  const found = transitNow();
  const connections = found.connections ?? [];
  const listed = plan.mode === "transit";
  const trip = found.open !== null && listed;
  const suggestions = shownSuggestions();
  const focused = [...rows].find(([, item]) => item.contains(document.activeElement))?.[0] ?? null;
  const all = [...connections, ...suggestions];
  const liveColumn = all.some((connection) => punctuality(connection) !== null);
  // The tint links the row to the map; with a single row there is nothing to tell apart.
  const marked = all.length > 1 ? shownConnection() : null;
  const row = (connection: Connection, note: string | null = null) => {
    const item = connectionRow(connection, {
      reference: found.query?.at ?? 0,
      shown: connection === marked,
      liveColumn,
      dark: darkScheme.matches,
      note,
      open: () => openTrip(connection),
      point: (on) => pointAt(on ? connection : null),
    });
    rows.set(connection, item);
    return item;
  };
  rows.clear();
  connectionList.replaceChildren(...connections.map((connection) => row(connection)));
  const { bikeAndRide, rental } = found;
  const systems = rental ? [...new Set(rental.legs.flatMap((leg) => (leg.rental?.system ? [leg.rental.system] : [])))].join(", ") : "";
  suggestionList.replaceChildren(
    ...(found.askingBikeAndRide ? [pendingRow("Rad + Bahn wird gesucht …")] : bikeAndRide ? [row(bikeAndRide)] : []),
    // No own bicycle is needed, but an account with each system on the way.
    ...(found.askingRental
      ? [pendingRow("Leihrad + Bahn wird gesucht …")]
      : rental
        ? [row(rental, systems ? `Braucht ein Konto bei ${systems}.` : null)]
        : []),
  );
  suggestionList.hidden = suggestionList.childElementCount === 0;
  if (focused) rows.get(focused)?.querySelector<HTMLButtonElement>(".row")?.focus({ preventScroll: true });
  for (const direction of ["earlier", "later"] as const) {
    const button = pageButtons[direction];
    const busy = found.paging === direction;
    button.disabled = found.paging !== null;
    button.textContent = busy
      ? direction === "earlier"
        ? "Frühere Verbindungen werden gesucht …"
        : "Spätere Verbindungen werden gesucht …"
      : direction === "earlier"
        ? "Früher"
        : "Später";
  }
  pageButtons.earlier.hidden = connections.length === 0 || trip;
  pageNotices.earlier.hidden ||= trip;
  connectionsCard.hidden = connections.length === 0 || trip || !listed;
  transitHeader.hidden = !listed || trip;
}

/** A suggestion's answer draws only the rows; an open trip stays as it is. */
function showSuggestion() {
  showList();
  if (transitNow().open === null) drawOverlays();
  showNotices();
}

/** Bike & Ride and the rental bicycle while they are faster than every connection in the list. */
function shownSuggestions(): Connection[] {
  const { bikeAndRide, rental } = transitNow();
  return [bikeAndRide, rental].filter((it): it is Connection => it !== null);
}

/** The map follows the row under the pointer or the keyboard while the list is shown; it is not framed anew, so nothing jumps. */
function pointAt(connection: Connection | null) {
  if (transitNow().open || plan.pointed === connection) return;
  // Leaving a row only returns to the first one when no other row took over.
  plan.pointed = connection;
  drawOverlays();
  const marked = rows.size > 1 ? shownConnection() : null;
  for (const [listed, item] of rows) item.classList.toggle("shown", listed === marked);
}

/** Opens a connection as the trip in the column, framed on the map; the list keeps its place for the way back. */
function openTrip(connection: Connection) {
  plan.listScroll = content.scrollTop;
  transitSearch.open(connection);
  plan.pointed = null;
  plan.openStops = new Set();
  render();
  showConnections();
  drawOverlays();
  frame();
  content.scrollTop = 0;
  tripSection.querySelector<HTMLButtonElement>(".trip-back")?.focus();
}

/** Back to all connections, at the same place; the keyboard returns to the row of the trip that was open. */
function closeTrip() {
  const connection = transitNow().open;
  transitSearch.close();
  tripClosed(connection);
}

/** The list again after the trip closed; [connection], where the keyboard was in the trip, gets it back on its row. */
function tripClosed(connection: Connection | null) {
  render();
  showConnections();
  drawOverlays();
  content.scrollTop = plan.listScroll;
  if (!connection) return;
  const index = transitNow().connections?.indexOf(connection) ?? -1;
  const suggestion = shownSuggestions().indexOf(connection);
  const item = index >= 0 ? connectionList.children[index] : suggestion >= 0 ? suggestionList.children[suggestion] : null;
  item?.querySelector<HTMLButtonElement>(".row")?.focus();
}

tripSection.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && transitNow().open) closeTrip();
});

/** "Früher" / "Später": adds earlier or later connections to the shown ones; the open one stays open. */
function loadMore(direction: PageDirection) {
  if (plan.mode !== "transit" || !transitSearch.more(direction)) return;
  for (const notice of Object.values(pageNotices)) notice.hidden = true;
  showConnections();
}

pageButtons.earlier.addEventListener("click", () => loadMore("earlier"));
pageButtons.later.addEventListener("click", () => loadMore("later"));
refreshButton.addEventListener("click", askTransitAgain);

// --- Data status (timetable, live data, attribution) --------------------------------------------------------------------
// biome-ignore lint/correctness/noUnusedVariables: read by ??= below, so a second call joins the running request.
let statusRequest: Promise<void> | null = null;

function refreshStatus() {
  statusRequest ??= status().then((answer) => {
    statusRequest = null;
    if (answer) dataStatus = answer;
    // Car routes where the status names a car area that was not known when the route was asked for.
    const car = plan.routes.car;
    if (dataStatus?.carArea && plan.start && plan.destination && !car.loading && !car.route && !car.failure) askRoute("car");
    if (plan.mode === "car") showAnswer();
    else render();
  });
}

refreshStatus();
render();

// --- Own position: only after a click, only while the page is visible --------------------------------------------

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
        showPositionMessage(
          "Der Standort ist nicht freigegeben. Erlaube ihn in den Einstellungen des Browsers oder wähle Orte über die Suche.",
        );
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
  if (!document.hidden) void transitSearch.tick();
});

// --- First view: where the person is, without asking ------------------------------------------------------------
// With the position allowed before, the browser's last position (up to a day old) or a new one; otherwise, or when there is
// none, the city the own service finds for the connection's IP address. Never once the map was moved by hand or something
// is planned.
const GEOIP_CREDIT = { text: "IP Geolocation by DB-IP", link: "https://db-ip.com", licence: "CC BY 4.0" };
const AREA_ZOOM = 13;
const ROUGH_ZOOM = 11;
let startViewOpen = true;
map.on("movestart", (event) => {
  if ((event as { originalEvent?: Event }).originalEvent) startViewOpen = false;
});

function startAt(point: Point, zoom: number, rough = false) {
  if (!startViewOpen || plan.start || plan.destination) return;
  startViewOpen = false;
  map.jumpTo({ center: [point.lon, point.lat], zoom });
  if (rough) mapScene.credit("geoip", GEOIP_CREDIT);
}

async function showWhereThePersonIs() {
  const rough = () =>
    roughLocation().then((point) => {
      if (point) startAt(point, ROUGH_ZOOM, true);
    });
  const allowed =
    "geolocation" in navigator && navigator.permissions
      ? await navigator.permissions.query({ name: "geolocation" }).then(
          (permission) => permission.state === "granted",
          () => false,
        )
      : false;
  if (!allowed) return rough();
  navigator.geolocation.getCurrentPosition(
    (fix) =>
      startAt({ lat: fix.coords.latitude, lon: fix.coords.longitude }, fix.coords.accuracy > ROUGH_FIX_METRES ? AREA_ZOOM : LOCATE_ZOOM),
    () => {
      void rough();
    },
    { maximumAge: 24 * 60 * 60_000, timeout: 10_000 },
  );
}

// --- Map data --------------------------------------------------------------------------------------------------------------
// Tiles that do not load leave the map blank there; that is said, with what to do, and disappears once tiles load again.
let tilesFailed = false;
map.on("error", (event) => {
  if ((event as { sourceId?: string }).sourceId !== "world") return;
  tilesFailed = true;
  mapMessage.textContent =
    navigator.onLine === false
      ? "Keine Internetverbindung: Die Karte zeigt nur, was schon geladen ist. Suche und Planung gehen wieder, sobald die Verbindung zurück ist."
      : "Teile der Karte konnten nicht geladen werden. Die Karte versucht es beim Verschieben oder Zoomen erneut; Suche und Planung funktionieren weiter.";
  mapMessage.hidden = false;
});
map.on("data", (event) => {
  if (
    !tilesFailed ||
    event.dataType !== "source" ||
    (event as { sourceId?: string }).sourceId !== "world" ||
    !(event as { tile?: unknown }).tile
  )
    return;
  tilesFailed = false;
  mapMessage.hidden = true;
});

// --- Route to the app ---------------------------------------------------------------------------------------------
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
  shareHint.textContent =
    (android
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
    render();
  }
  if (route.start) setEndpoint("start", route.start);
  setEndpoint("destination", route.destination);
}

// For the page's own tests (web/tests): the map, and a mark once its style has loaded.
(window as unknown as { quervia: { map: MapLibreMap } }).quervia = { map };
map.once("load", () => {
  openSharedRoute();
  // After a route from a link, which is framed instead.
  void showWhereThePersonIs();
  document.body.setAttribute("data-map", "ready");
});
