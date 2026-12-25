import type { Map as MapLibreMap } from "maplibre-gl";
import "./style.css";
import { type DataStatus, type Endpoint, status } from "./api";
import { browserClock } from "./clock";
import { Column } from "./column";
import { mapPointLabel } from "./directions";
import { element, oncePerFrame } from "./dom";
import type { ServiceError } from "./failures";
import { flyCloser, MapScene, pageColours, pointOf } from "./mapScene";
import { ModeSwitch } from "./modeSwitch";
import { PlaceSheet } from "./placeSheet";
import { placeEndpoint, placeLike, shownPlace } from "./places";
import { isOwnPosition, LOCATE_ZOOM, OwnPosition, PositionStart, showWhereThePersonIs } from "./position";
import { loadRegionalOnly, storeRegionalOnly } from "./preferences";
import { SavedView } from "./savedView";
import { type Scene, sceneOf } from "./scene";
import { PlaceSearch, type Target } from "./search";
import { MAP_PATH, parseRoute, ROUTE_PATH, type SharedRoute } from "./share";
import { ShareCard } from "./shareCard";
import { StatusReader } from "./statusReader";
import { type Street, StreetRoutes } from "./streetRoutes";
import { TimeForm } from "./timeForm";
import { quickestSeconds, type TransitTime } from "./transit";
import { TransitNotes } from "./transitNotes";
import { TransitPlanner } from "./transitPlanner";
import { answerView, columnView, MODES, type Mode, modeFields, type Planned } from "./view";
import { worldMap } from "./worldMap";

/** The hint links to the Android download page, which keeps the tester password for now; true once it is public. */
const APP_PAGE_PUBLIC = false;

const plan = {
  start: null as Endpoint | null,
  destination: null as Endpoint | null,
  /** Where the next search hit or map click goes, as in the app. */
  selection: "destination" as Target,
  mode: "bicycle" as Mode,
  /**
   * A link asked for walking while the status was still on its way: that one answer decides, for the link's own route. Another
   * mode, another start or destination, a swap or closing the route ends it before.
   */
  walkWanted: false,
  /** Kept across mode switches and new points, as in the app. */
  time: { kind: "now" } as TransitTime,
  /** "Nur Nahverkehr": transit and the Bike & Ride suggestion without long-distance trains; kept in this browser. */
  regionalOnly: loadRegionalOnly(),
  /** Start and destination are open as fields although both are chosen (from the header). */
  editing: false,
};
let dataStatus: DataStatus | null = null;

const darkScheme = window.matchMedia("(prefers-color-scheme: dark)");
const origin = window.location.origin;
const map = worldMap(origin, darkScheme, () => {
  // Light line colours get their edge in another case at night.
  if (transitPlanner.state.connections && plan.mode === "transit") transitPlanner.list.show();
});
const position = new OwnPosition(map, {
  moved: (fix) => {
    drawOverlays();
    if (fix) positionStart.fixed(fix);
  },
  failed: (denied) => positionStart.failed(denied),
});
const mapScene = new MapScene(map, pageColours);

const column = new Column();
const search = new PlaceSearch({
  near: () => position.point ?? pointOf(map.getCenter()),
  focused: (target) => {
    plan.selection = target;
  },
  chosen: (target, place, keyboard) => {
    // Straight into the planning; the place stays a click away through the line above the answer.
    const chosen = shownPlace(place);
    if (target === "destination") placeSheet.remember(chosen);
    setEndpoint(target, placeEndpoint(chosen));
    if (keyboard) focusNext();
  },
  changed: render,
});
const saved = new SavedView({
  destination: () => plan.destination,
  chosen: (endpoint, keyboard) => {
    setEndpoint("destination", endpoint);
    if (keyboard) focusNext();
  },
  favoritesChanged: () => placeSheet.showFavorite(),
  focusSearch: () => search.inputs.destination.focus(),
});
const share = new ShareCard(origin, sharedRoute);
const placeSheet = new PlaceSheet(map, {
  opening: () => {
    search.stop();
    share.open(false);
  },
  changed: () => {
    render();
    drawOverlays();
  },
  closed: () => {
    render();
    share.show();
    drawOverlays();
  },
  focusPlanning: () => (search.form.hidden ? column.routeEdit : search.inputs[plan.selection]).focus(),
  choose: (target, endpoint) => {
    setEndpoint(target, endpoint);
    focusNext();
  },
  measure: () => column.measure(),
  position: () => position.point,
  destination: () => plan.destination,
  favorites: saved,
});
const transitPlanner = new TransitPlanner(column.content, {
  transitShown: () => plan.mode === "transit",
  names: () => ({ start: plan.start?.label ?? "Start", destination: plan.destination?.label ?? "Ziel" }),
  dark: () => darkScheme.matches,
  render,
  draw: drawOverlays,
  frame,
  notes: showNotes,
  request: () => {
    const { start, destination, time, regionalOnly } = plan;
    return start && destination ? { start, destination, time, regionalOnly } : null;
  },
  failed: planningFailed,
  answer: showAnswer,
  rentalOffered: () => dataStatus?.rental === true,
});
const positionStart = new PositionStart(position, column.usePosition, {
  hasStart: () => plan.start !== null,
  setStart: (endpoint) => setEndpoint("start", endpoint),
  selectStart: () => {
    plan.selection = "start";
  },
  say: (text, error) => column.say(text, error),
});
const routes = new StreetRoutes(map, {
  endpoints: () => (plan.start && plan.destination ? { start: plan.start, destination: plan.destination } : null),
  failed: planningFailed,
  answered: (mode, answer) => {
    render();
    if (plan.mode !== mode) return;
    showAnswer();
    drawOverlays();
    if (answer.route) frame();
  },
});

const modes = new ModeSwitch((mode) => {
  // Chosen by hand, so an answer still on its way no longer decides.
  plan.walkWanted = false;
  selectMode(mode);
});
const times = new TimeForm({
  current: () => plan.time,
  chosen: (time) => {
    // A new time keeps start and destination; old connections disappear at once and a late answer is dropped.
    plan.time = time;
    showNotes();
    askTransitAgain();
  },
});
const notes = new TransitNotes();

// --- The map ---------------------------------------------------------------------------------------------------------------

function currentScene(): Scene {
  return sceneOf({
    start: plan.start,
    destination: plan.destination,
    place: placeSheet.place,
    route: plan.mode === "transit" ? null : routes.of(plan.mode).route,
    onFoot: plan.mode === "walk",
    connection: transitPlanner.list.shown(),
    position: position.located,
  });
}

function drawOverlays() {
  mapScene.show(currentScene());
}

/** Shows the lines and both chosen points on the map, which lies beside the column or between the bars and never under them. */
function frame() {
  column.measure();
  mapScene.frame(currentScene());
}

// A click on a named place opens its place view; anywhere else the point is taken, as a tap in the app.
map.on("click", (event) => {
  const tapped = placeSheet.tapped(event.point);
  if (tapped) {
    placeSheet.openTapped(tapped.name, tapped.point, plan.selection);
    return;
  }
  placeSheet.close(false);
  const { lat, lon } = pointOf(event.lngLat.wrap());
  setEndpoint(plan.selection, { lat, lon, label: mapPointLabel(lat, lon) });
});
const showCursor = oncePerFrame((point: { x: number; y: number }) => {
  map.getCanvas().style.cursor = placeSheet.tapped(point) ? "pointer" : "";
});
map.on("mousemove", (event) => showCursor(event.point));

// --- The column --------------------------------------------------------------------------------------------------------------

/** The own service plans whole ways on foot: its status is known and says so. */
function walkOffered(): boolean {
  return dataStatus?.walk === true;
}

function planned(): Planned {
  const found = transitPlanner.state;
  const street = (mode: Street) => {
    const { loading, route, failure } = routes.of(mode);
    return { loading, seconds: route?.seconds ?? null, failure: failure?.failure ?? null };
  };
  return {
    start: plan.start,
    destination: plan.destination,
    editing: plan.editing,
    mode: plan.mode,
    placing: placeSheet.open,
    searching: search.listing,
    tripOpen: found.open !== null,
    destinationIsPlace: placeLike(plan.destination),
    appPagePublic: APP_PAGE_PUBLIC,
    answers: {
      transit: {
        loading: found.loading,
        seconds: quickestSeconds(found.connections ?? []),
        failure: found.failure?.failure ?? null,
      },
      bicycle: street("bicycle"),
      walk: street("walk"),
      car: street("car"),
    },
    carOffered: Boolean(dataStatus?.carArea),
    walkOffered: walkOffered(),
  };
}

/**
 * Shows the column as the state says (view.ts). Cheap and without focus changes, so every change of state just calls it; the
 * content of an answer (route steps, connection rows) is drawn by showAnswer.
 */
function render() {
  const now = planned();
  const view = columnView(now);
  column.show(view);
  search.form.hidden = !view.search;
  placeSheet.showParts({ bar: view.placeBar, section: view.placeSection, line: view.placeLine });
  if (view.shareHidden) share.hide();
  modes.show(modeFields(now));
  transitPlanner.list.showHeader();
  const street = plan.mode === "transit" ? null : routes.of(plan.mode);
  const found = transitPlanner.state;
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
  routes.showCard(answer.routeCard);
  transitPlanner.list.showCard(answer.connectionsCard);
  if (answer.message) column.showMessage(answer.message, { retry: planNow, chooseTime: () => times.open(true), takeTransit });
  showNotes();
  column.measure();
}

function showNotes() {
  times.showLabel();
  const found = transitPlanner.state;
  notes.show({
    mode: plan.mode,
    regionalOnly: plan.regionalOnly,
    status: dataStatus,
    // An open trip stands in for the list, so the line speaks of that one.
    connections: found.open ? [found.open] : found.connections,
    rental: found.rental !== null,
  });
}

// --- Start and destination ---------------------------------------------------------------------------------------------------

const labels = () => ({ start: plan.start?.label, destination: plan.destination?.label });

/** A new start or destination: like the app's setEndpoint, the next choice goes to the field still missing, then it plans. */
function setEndpoint(target: Target, endpoint: Endpoint) {
  search.stop();
  clearResults();
  // A start missing in the link only completes its route; a point that is replaced makes it another one.
  if (plan[target]) plan.walkWanted = false;
  if (target === "start") positionStart.stop();
  plan[target] = endpoint;
  plan.editing = false;
  if (target === "destination") saved.remember(endpoint);
  saved.showStar();
  plan.selection = target === "destination" && !plan.start ? "start" : "destination";
  search.fill(labels());
  render();
  drawOverlays();
  share.show();
  if (plan.start && plan.destination) {
    planAll();
    return;
  }
  // The answers were just dropped: render() inside showAnswer() takes the old durations off the fields.
  showAnswer();
  column.say(`${plan.selection === "start" ? "Start" : "Ziel"} suchen oder auf die Karte tippen.`);
  if (target === "destination") {
    flyCloser(map, [endpoint.lon, endpoint.lat], LOCATE_ZOOM);
    positionStart.useIfAllowed(() => !plan.start && plan.destination === endpoint);
  }
}

/** Drops every mode's answer and any request still running for them, as the app's clearedResults. */
function clearResults() {
  routes.clear();
  transitPlanner.clear();
}

function reset() {
  clearResults();
  search.stop();
  positionStart.stop();
  plan.start = null;
  plan.destination = null;
  plan.editing = false;
  plan.walkWanted = false;
  plan.selection = "destination";
  search.fill(labels());
  column.say("");
  // Also the modes lose the closed route's durations.
  showAnswer();
  saved.showStar();
  share.show();
  drawOverlays();
  search.inputs.destination.focus();
}

/** Where the keyboard goes once both points are chosen and the fields give way to the header: the chosen mode. */
function focusNext() {
  if (plan.start && plan.destination) modes.focus(plan.mode);
  else search.inputs[plan.selection].focus();
}

/** The fields again, from the header; back returns to the header with nothing changed. */
function editRoute(open: boolean) {
  if (!plan.start || !plan.destination) return;
  plan.editing = open;
  search.stop();
  search.fill(labels());
  render();
  (open ? search.inputs.destination : column.routeEdit).focus();
}

column.closeButton.addEventListener("click", () => (plan.editing && plan.start && plan.destination ? editRoute(false) : reset()));
element("route-back").addEventListener("click", reset);
column.routeEdit.addEventListener("click", () => editRoute(true));
search.form.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && !search.listing && plan.editing) editRoute(false);
});

/** Start and destination swap places and every mode is asked again; neither becomes a recent destination (as the app). */
element("swap").addEventListener("click", () => {
  const { start, destination } = plan;
  if (!start || !destination) return;
  clearResults();
  plan.walkWanted = false;
  plan.start = destination;
  plan.destination = start;
  saved.showStar();
  render();
  drawOverlays();
  share.show();
  planAll();
});

// --- Mode, time and "Nur Nahverkehr" -------------------------------------------------------------------------------------------

/** Switching only shows another answer: all modes were asked together. Bike & Ride is asked once the transit list is shown. */
function selectMode(mode: Mode) {
  if (mode === plan.mode) return;
  plan.mode = mode;
  transitPlanner.closeTrip();
  render();
  share.show();
  if (plan.start && plan.destination) {
    // A car field shown before the service named its area was never asked.
    if (mode !== "transit" && routes.unasked(mode)) routes.ask(mode);
    showAnswer();
    transitPlanner.suggest();
  }
  drawOverlays();
  frame();
}

/** "Mit Bus und Bahn" instead of a walk that is too far; the button goes with its message, so the keyboard moves to the mode. */
function takeTransit() {
  selectMode("transit");
  modes.focus("transit");
}

// Like a new time: the shown connections were found with the other setting, so they go and the search runs again.
notes.regionalOnly.addEventListener("click", () => {
  plan.regionalOnly = !plan.regionalOnly;
  storeRegionalOnly(plan.regionalOnly);
  showNotes();
  // Switched off where the service cannot plan it, the button goes; the focus must not fall back to the page start.
  if (notes.regionalOnly.hidden) times.button.focus();
  askTransitAgain();
});

// --- Planning -----------------------------------------------------------------------------------------------------------------

/** Asks every mode at once for the chosen start and destination (as the app's plan()); the shown one first. */
function planAll() {
  if (!plan.start || !plan.destination) return;
  const order: Mode[] = [plan.mode, ...MODES.filter((mode) => mode !== plan.mode)];
  for (const mode of order) {
    if (mode === "transit") transitPlanner.ask();
    else if (asked(mode)) routes.ask(mode);
  }
  showAnswer();
}

/** The car and walking only where the own service's status says that it plans them, the car also as the chosen mode (a link). */
function asked(mode: Street): boolean {
  if (mode === "walk") return walkOffered();
  return mode === "bicycle" || Boolean(dataStatus?.carArea) || plan.mode === "car";
}

/** "Erneut versuchen": only the shown mode is asked again. */
function planNow() {
  if (plan.mode === "transit") transitPlanner.ask();
  else routes.ask(plan.mode);
  showAnswer();
}

/** A new time, "Nur Nahverkehr" or "Verbindungen aktualisieren": only transit is asked again, start and destination stay. */
function askTransitAgain() {
  if (!plan.start || !plan.destination) return;
  transitPlanner.ask();
  showAnswer();
}

element("refresh").addEventListener("click", askTransitAgain);

/** A planning failure, kept for its mode: a point outside the data is pre-selected for the next search or map click. */
function planningFailed(found: ServiceError) {
  if (found.recovery === "start" || found.recovery === "destination") plan.selection = found.recovery;
  // Maintenance ends with a data switch; the shown data stand must follow it. A service that no longer knows walks says so there.
  const { failure } = found;
  if (failure.kind === "maintenance" || (failure.kind === "not_offered" && failure.what === "walk")) statusReader.read();
}

/** The shown mode's answer: the column as the state says, then the route or the connections themselves. */
function showAnswer() {
  render();
  if (!plan.start || !plan.destination) return;
  if (plan.mode !== "transit") routes.show(plan.mode, new Date());
  else if (transitPlanner.state.connections) transitPlanner.list.show();
}

// --- Data status (timetable, live data, attribution) ---------------------------------------------------------------------------

const statusReader = new StatusReader(status, browserClock, (answer) => {
  if (answer) dataStatus = answer;
  // Car routes where the status names a car area that was not known when the route was asked for.
  if (dataStatus?.carArea && plan.start && plan.destination && routes.unasked("car")) routes.ask("car");
  if (answer) offerWalk(answer.walk);
  // Without an answer too: a later status must not change the mode of a page in use.
  plan.walkWanted = false;
  // Rental bicycles where the status names them only after the connections were found.
  transitPlanner.suggest();
  if (plan.mode === "car") showAnswer();
  else render();
});
document.addEventListener("visibilitychange", () => {
  if (!document.hidden) statusReader.resume();
});

/** The field for walking comes with a service that plans it, also after the other modes were asked, and goes with it. */
function offerWalk(offered: boolean) {
  if (offered) {
    if (plan.start && plan.destination && routes.unasked("walk")) routes.ask("walk");
    if (plan.walkWanted) selectMode("walk");
  } else {
    routes.drop("walk");
    if (plan.mode === "walk") selectMode("bicycle");
  }
}

// --- Route to and from the app -------------------------------------------------------------------------------------------------

/** The own position is left out as a start, so the phone starts at its own position instead. */
function sharedRoute(): SharedRoute | null {
  if (!plan.destination) return null;
  const start = plan.start && !isOwnPosition(plan.start) ? plan.start : null;
  return { start, destination: plan.destination, mode: plan.mode };
}

/** A link https://quervia.de/route#… opened here (no app on this device): the route is planned as if chosen by hand. */
function openSharedRoute() {
  if (window.location.pathname !== ROUTE_PATH) return;
  const route = parseRoute(window.location.hash);
  // The address goes back to the map's own either way, so a reload does not repeat it and nothing of it stays visible.
  window.history.replaceState(null, "", MAP_PATH);
  if (!route) {
    search.say("Der Link enthält keine gültige Route. Ziel bitte suchen oder auf der Karte wählen.", true);
    return;
  }
  // Walking has no field until the service offers it: the link opens with the bicycle.
  const mode = route.mode === "walk" && !walkOffered() ? "bicycle" : route.mode;
  if (mode !== plan.mode) {
    plan.mode = mode;
    render();
  }
  if (route.start) setEndpoint("start", route.start);
  setEndpoint("destination", route.destination);
  // offerWalk() switches over once the status asked for at the start says so.
  plan.walkWanted = route.mode === "walk" && !walkOffered() && statusReader.asking;
}

// --- Start -------------------------------------------------------------------------------------------------------------------

const showFirstView = showWhereThePersonIs(map, mapScene, () => plan.start !== null || plan.destination !== null);
statusReader.read();
render();

// For the page's own tests (web/tests): the map, and a mark once it has loaded its first tiles and drawn them.
(window as unknown as { quervia: { map: MapLibreMap } }).quervia = { map };
map.once("load", () => {
  openSharedRoute();
  // After a route from a link, which is framed instead.
  void showFirstView();
  document.body.setAttribute("data-map", "ready");
});
