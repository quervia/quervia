import { switchDuration } from "./directions";
import { explain, type Failure, type Recovery } from "./failures";

/**
 * What the column shows, derived from what is planned: which parts are visible, how the modes and the header read, and
 * what the line above the answer says. Pure functions; main.ts applies the result to the page in render() and keeps only
 * the focus to itself.
 */

export type Mode = "bicycle" | "transit" | "walk" | "car";
export const MODES: readonly Mode[] = ["transit", "bicycle", "walk", "car"];

/** What the view depends on. */
export interface Planned {
  start: { label: string } | null;
  destination: { label: string } | null;
  /** Start and destination are open as fields although both are chosen (from the header). */
  editing: boolean;
  mode: Mode;
  /** A place view is open; it takes the whole column, or the sheet on a phone. */
  placing: boolean;
  /** Search hits are listed. */
  searching: boolean;
  /** A transit connection is open as the trip. */
  tripOpen: boolean;
  /** The destination is a place with a view of its own (not an address or a point on the map). */
  destinationIsPlace: boolean;
  /** The Android download page is public, so the start may point there. */
  appPagePublic: boolean;
  /** Each mode's answer: being asked, its duration in seconds, or neither and, where it is known, why. */
  answers: Record<Mode, { loading: boolean; seconds: number | null; failure: Failure | null }>;
  /** The own service plans car routes (its status names an area for them). */
  carOffered: boolean;
  /** The own service plans ways on foot (its status says so). */
  walkOffered: boolean;
}

export interface ColumnView {
  search: boolean;
  header: boolean;
  placeBar: boolean;
  placeSection: boolean;
  placeLine: boolean;
  startField: boolean;
  destinationMark: boolean;
  close: { shown: boolean; label: "Zurück zur Route" | "Route schließen" };
  usePosition: boolean;
  modes: boolean;
  sheet: boolean;
  saved: boolean;
  appHint: boolean;
  legal: boolean;
  /** "An die App senden" only goes, it is never forced on: a place view hides it, otherwise showShare decides. */
  shareHidden: boolean;
  /** The header's title and "von …", while it is shown. */
  title: { destination: string; from: string } | null;
  /** Classes of the body, which the layout (style.css) and the phone's sheet heights follow. */
  body: { planning: boolean; transit: boolean; searching: boolean; trip: boolean; place: boolean };
}

/**
 * What the column shows: on the start the search with favourites and recent destinations; with a point missing (or opened
 * from the header) the two fields; with both chosen the header. The modes and the answer as soon as anything is chosen.
 */
export function columnView(planned: Planned): ColumnView {
  const { planning, complete, placing, header, searching, trip, routeShown } = columnState(planned);
  return {
    search: !header && !placing,
    header: routeShown,
    placeBar: placing,
    placeSection: placing,
    placeLine: routeShown && planned.destinationIsPlace,
    startField: planning,
    destinationMark: planning,
    close: { shown: planning, label: planned.editing && complete ? "Zurück zur Route" : "Route schließen" },
    usePosition: planning && !header && !placing,
    modes: planning && !trip && !placing,
    sheet: planning && !placing,
    saved: !planning && !searching && !placing,
    appHint: planned.appPagePublic && !planning && !placing,
    legal: !planning && !placing,
    shareHidden: placing,
    title: header ? { destination: planned.destination!.label, from: `von ${planned.start!.label}` } : null,
    body: { planning, transit: planning && planned.mode === "transit" && !searching && !placing, searching, trip, place: placing },
  };
}

interface ColumnState {
  /** Start or destination is chosen. */
  planning: boolean;
  complete: boolean;
  /** A place view takes the whole column, or the sheet at the bottom on a phone; the rest waits behind it. */
  placing: boolean;
  /** Both points are chosen and not open as fields. */
  header: boolean;
  searching: boolean;
  /** The trip has its own head in the colour of its first line, with the way back to the list. */
  trip: boolean;
  /** The header with the route, not hidden by the trip's head or a place view. */
  routeShown: boolean;
}

function columnState(planned: Planned): ColumnState {
  const complete = planned.start !== null && planned.destination !== null;
  const placing = planned.placing;
  const header = complete && !planned.editing;
  const trip = planned.tripOpen && planned.mode === "transit" && !placing;
  return {
    planning: planned.start !== null || planned.destination !== null,
    complete,
    placing,
    header,
    searching: planned.searching && !placing,
    trip,
    routeShown: header && !trip && !placing,
  };
}

export interface ModeField {
  mode: Mode;
  hidden: boolean;
  selected: boolean;
  /** What the field shows below its name: the duration, "…" while asked, the reason without a route, nothing before both points. */
  time: string;
  /** The same for a screen reader, in full words. */
  said: string;
  /** [time] is a reason, which may be longer than the field is wide at its usual size. */
  reason: boolean;
}

/**
 * The mode switch (as in the app): each field's duration once its answer is there, "…" until then and the reason without
 * one. Before start and destination are both chosen no field shows any time, so a closed route leaves none behind.
 */
export function modeFields(planned: Planned): ModeField[] {
  const complete = planned.start !== null && planned.destination !== null;
  return MODES.map((mode) => {
    const selected = mode === planned.mode;
    const shown = complete ? fieldTime(mode, planned.answers[mode]) : { time: "", said: "", reason: false };
    return {
      mode,
      // The car only where the own service plans car routes; a chosen car field stays until the user switches.
      // Walking not even then: a service that does not plan it could never answer, so nobody gets to choose it.
      hidden: (mode === "car" && !planned.carOffered && !selected) || (mode === "walk" && !planned.walkOffered),
      selected,
      ...shown,
    };
  });
}

function fieldTime(mode: Mode, { loading, seconds, failure }: Planned["answers"][Mode]): Pick<ModeField, "time" | "said" | "reason"> {
  if (loading) return { time: "…", said: " wird berechnet", reason: false };
  if (seconds === null) {
    const reason = missing(mode, failure);
    return { time: reason, said: ` ${reason}`, reason: true };
  }
  const { time, said } = switchDuration(seconds, mode === "transit");
  return { time, said: ` ${said}`, reason: false };
}

/** Why a field has no duration, in one or two words as in the app; the line above the answer says it in a sentence. */
function missing(mode: Mode, failure: Failure | null): string {
  if (failure?.kind === "too_far") return "zu weit";
  if (failure?.kind === "not_offered") return "entfällt";
  if (failure?.kind === "outside_area") return "außerhalb";
  if (failure && explain(failure).recovery === "retry") return "Fehler";
  return mode === "transit" ? "keine Fahrt" : "keine Route";
}

/** The shown mode's state of asking, as the line above the answer and which card is shown. */
export interface AnswerState {
  loading: boolean;
  failure: Failure | null;
  /** A route by bicycle, by car or on foot is there. */
  route: boolean;
  /** Transit connections are there (at least one). */
  connections: boolean;
}

/** The line above the answer while there is one. */
export type PlanMessage = NonNullable<AnswerView["message"]>;

export interface AnswerView {
  routeCard: boolean;
  connectionsCard: boolean;
  /**
   * The line above the answer with the next step it offers, or null while start or destination is still missing: then the
   * page's own hints there ("Ziel suchen …", the own position) stay.
   */
  message: { text: string; error: boolean; recovery: Recovery | null } | null;
}

export function answerView(planned: Planned, answer: AnswerState): AnswerView {
  const complete = planned.start !== null && planned.destination !== null;
  const transit = planned.mode === "transit";
  const view = {
    routeCard: complete && !transit && answer.route,
    connectionsCard: complete && transit && answer.connections && !planned.tripOpen,
  };
  if (!complete) return { ...view, message: null };
  if (answer.loading)
    return {
      ...view,
      message: { text: transit ? "Verbindungen werden gesucht …" : "Route wird berechnet …", error: false, recovery: null },
    };
  if (answer.failure) {
    const { text, recovery } = explain(answer.failure);
    return {
      ...view,
      message: { text, error: true, recovery: recovery === "start" || recovery === "destination" || recovery === "none" ? null : recovery },
    };
  }
  if (planned.mode === "car" && !answer.route && !planned.carOffered) {
    return { ...view, message: { text: explain({ kind: "not_offered", what: "car" }).text, error: false, recovery: null } };
  }
  return { ...view, message: { text: "", error: false, recovery: null } };
}
