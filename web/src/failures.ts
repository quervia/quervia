import { distanceLabel, duration } from "./directions";
import { NBSP } from "./text";
import { dayLabel } from "./transit";

/**
 * Why a request to the own services failed, as a fixed kind with what the explanation needs. api.ts reads the
 * gateway's answers into these; the page decides by the kind, never by the wording. [explain] turns one into the sentence
 * the person reads and the next step, worded as the app's PlanningService.
 */
export type Failure =
  /** The service switches to new map and timetable data (503 "maintenance"). */
  | { kind: "maintenance" }
  /** Too many requests (429); [retryAfter] as the gateway's Retry-After header. */
  | { kind: "rate_limited"; retryAfter: string | null }
  /** No answer at all: no network, or the service cannot be reached. */
  | { kind: "unreachable"; service: Service }
  /** No whole answer in the time the page waits for one. */
  | { kind: "timed_out"; service: Service }
  /** An answer, but a refusal without a reason of its own. */
  | { kind: "unavailable"; service: Service }
  /** An answer that does not hold together. */
  | { kind: "invalid_answer"; service: Service }
  /** The search refuses the text (400). */
  | { kind: "query_refused" }
  /** The search cannot look up the tapped place (400). */
  | { kind: "place_refused" }
  /** Start, destination or both lie outside the area the service plans [planning] in; [area] as the gateway names it. */
  | { kind: "outside_area"; planning: Planning; points: "start" | "destination" | "both"; area: string | null }
  /** No timetable for the chosen time; [days] are the first and last loaded day where the gateway names them. */
  | { kind: "outside_schedule"; days: [string, string] | null }
  /** The service planned and found nothing for [planning]; with [regionalOnly] transit was asked without long-distance trains. */
  | { kind: "nothing_found"; planning: Planning; regionalOnly: boolean }
  /** The way on foot is longer than the service plans. */
  | { kind: "too_far" }
  /** The service does not plan this at the moment, or a gateway from before it does not know it. */
  | { kind: "not_offered"; what: "car" | "walk" | "regional_only" | "bike_and_ride" | "rental" }
  /** Every Bike & Ride connection took longer than cycling the whole way; the way by bicycle where the gateway sends it. */
  | { kind: "cycling_faster"; seconds: number | null; meters: number | null }
  /** Anything else that went wrong while the page did [task]. */
  | { kind: "unexpected"; task: "search" | "route" | "connections" | "more" };

/** The own services by what they do; the wording names them. */
export type Service = "search" | "route" | "transit";

/** What was planned: a street mode, transit, transit with the own bicycle to the first stop ("park") or with a rental bicycle. */
export type Planning = "bicycle" | "car" | "walk" | "transit" | "park" | "rental";

/** What can make the next attempt succeed, as the app's Recovery: ask again, choose another time, start or destination, take bus and train instead ("transit"), or nothing. */
export type Recovery = "retry" | "time" | "transit" | "start" | "destination" | "none";

export interface Explanation {
  text: string;
  recovery: Recovery;
}

const SERVICE_NAMES: Record<Service, string> = { search: "Suchdienst", route: "Routendienst", transit: "ÖPNV-Dienst" };

/** What the service plans in its area, as "… in dem der eigene Dienst bisher [x] kann". */
const PLANS: Record<Planning, string> = {
  bicycle: "Fahrradrouten planen",
  car: "Autorouten planen",
  walk: "Fußwege planen",
  transit: "ÖPNV planen",
  park: "Rad + ÖPNV planen",
  rental: "mit Leihrad planen",
};

export const CYCLING_FASTER = "Mit dem Rad direkt bist du schneller am Ziel";

/** The sentence the person reads and the next step that can help. */
export function explain(failure: Failure): Explanation {
  switch (failure.kind) {
    case "maintenance":
      return retry(
        "Der eigene Dienst wird gerade auf neue Karten- und Fahrplandaten umgestellt. Eingaben bleiben erhalten – bitte in ein paar Minuten erneut versuchen.",
      );
    case "rate_limited":
      return retry(
        `Zu viele Anfragen in kurzer Zeit – der eigene Dienst bremst kurz, damit er für alle erreichbar bleibt. Eingaben bleiben erhalten, bitte ${wait(failure.retryAfter)} erneut versuchen.`,
      );
    case "unreachable":
      return retry(`Keine Verbindung zum eigenen ${SERVICE_NAMES[failure.service]}. Prüfe die Internetverbindung und versuche es erneut.`);
    case "timed_out":
      return retry(`Der eigene ${SERVICE_NAMES[failure.service]} braucht gerade zu lange. Bitte erneut versuchen.`);
    case "unavailable":
      return retry(`Der eigene ${SERVICE_NAMES[failure.service]} ist gerade nicht verfügbar. Bitte erneut versuchen.`);
    case "invalid_answer":
      return retry(
        failure.service === "transit"
          ? "Der eigene ÖPNV-Dienst hat keine gültigen Verbindungen geliefert. Bitte erneut versuchen."
          : `Der eigene ${SERVICE_NAMES[failure.service]} hat unverständlich geantwortet. Bitte erneut versuchen.`,
      );
    case "query_refused":
      return { text: "Diesen Suchtext kann die Suche nicht verarbeiten. Bitte kürzer und ohne Sonderzeichen eingeben.", recovery: "none" };
    case "place_refused":
      return { text: "Zu diesem Ort kann die Suche nichts nachschlagen.", recovery: "none" };
    case "outside_area": {
      const area = `außerhalb des Gebiets${failure.area ? ` ${failure.area}` : ""}, in dem der eigene Dienst bisher ${PLANS[failure.planning]} kann`;
      if (failure.points === "both")
        return { text: `Start und Ziel liegen ${area}. Beide im Planungsgebiet suchen oder auf der Karte antippen.`, recovery: "start" };
      if (failure.points === "start")
        return { text: `Der Start liegt ${area}. Start im Planungsgebiet suchen oder auf der Karte antippen.`, recovery: "start" };
      return { text: `Das Ziel liegt ${area}. Ziel im Planungsgebiet suchen oder auf der Karte antippen.`, recovery: "destination" };
    }
    case "outside_schedule": {
      const loaded = failure.days
        ? ` Geladen ist der Fahrplan von ${dayLabel(failure.days[0], true)} bis ${dayLabel(failure.days[1], true)} – bitte eine Zeit in diesem Zeitraum wählen.`
        : " Bitte eine andere Zeit wählen.";
      return { text: `Für diese Zeit liegt kein Sollfahrplan vor.${loaded}`, recovery: "time" };
    }
    case "nothing_found":
      return nothingFound(failure.planning, failure.regionalOnly);
    case "too_far":
      return {
        text: `Zu Fuß ist das zu weit: Fußwege gibt es bis 6${NBSP}Stunden, das sind etwa 25${NBSP}km.`,
        recovery: "transit",
      };
    case "not_offered":
      return { text: NOT_OFFERED[failure.what], recovery: "none" };
    case "cycling_faster": {
      const { seconds, meters } = failure;
      const way = seconds !== null && meters !== null ? ` (${duration(seconds)}, ${distanceLabel(meters)})` : "";
      return { text: `${CYCLING_FASTER}${way} als mit jeder Verbindung mit Rad und ÖPNV. Modus Fahrrad wählen.`, recovery: "none" };
    }
    case "unexpected":
      return retry(UNEXPECTED[failure.task]);
  }
}

const retry = (text: string): Explanation => ({ text, recovery: "retry" });

/** "gleich", "in 90 Sekunden", "in 3 Minuten": Retry-After in whole seconds; anything else or beyond an hour says "gleich". */
function wait(retryAfter: string | null): string {
  const raw = retryAfter?.trim() ?? "";
  const seconds = /^\d+$/.test(raw) ? Number(raw) : NaN;
  return !(seconds >= 1 && seconds <= 3600)
    ? "gleich"
    : seconds === 1
      ? "in einer Sekunde"
      : seconds < 120
        ? `in ${seconds} Sekunden`
        : `in ${Math.ceil(seconds / 60)} Minuten`;
}

/** A street route that does not exist needs other points; a connection may exist at another time. */
function nothingFound(planning: Planning, regionalOnly: boolean): Explanation {
  switch (planning) {
    case "bicycle":
      return {
        text: "Für diese Punkte wurde keine Fahrradroute gefunden. Start oder Ziel an einer anderen Stelle wählen.",
        recovery: "none",
      };
    case "car":
      return { text: "Für diese Punkte wurde keine Autoroute gefunden. Start oder Ziel an einer anderen Stelle wählen.", recovery: "none" };
    case "walk":
      return { text: "Für diese Punkte wurde kein Fußweg gefunden. Start oder Ziel an einer anderen Stelle wählen.", recovery: "none" };
    case "transit":
      return {
        text: regionalOnly
          ? "Nur mit Nahverkehr keine Verbindung für diese Punkte zur gewählten Zeit gefunden. Andere Zeit wählen oder „Nur Nahverkehr“ ausschalten."
          : "Keine ÖPNV-Verbindung für diese Punkte zur gewählten Zeit gefunden. Andere Zeit wählen oder Start bzw. Ziel ändern.",
        recovery: "time",
      };
    // Bike & Ride and the rental bicycle are only suggestions beside transit: the page leaves them out and never shows these.
    case "park":
      return { text: "Keine Verbindung mit Rad und ÖPNV für diese Punkte zur gewählten Zeit gefunden.", recovery: "time" };
    case "rental":
      return { text: "Keine Verbindung mit Leihrad und ÖPNV für diese Punkte zur gewählten Zeit gefunden.", recovery: "time" };
  }
}

const NOT_OFFERED: Record<Extract<Failure, { kind: "not_offered" }>["what"], string> = {
  car: "Der eigene Dienst plant gerade keine Autorouten. Fahrrad oder ÖPNV wählen.",
  walk: "Der eigene Dienst plant gerade keine Fußwege. Fahrrad oder ÖPNV wählen.",
  regional_only:
    "Der eigene Dienst kann gerade nicht nur mit Nahverkehr planen. „Nur Nahverkehr“ ausschalten, um alle Verbindungen zu sehen.",
  bike_and_ride: "Der eigene Dienst plant Rad + ÖPNV noch nicht.",
  rental: "Der eigene Dienst plant gerade nicht mit Leihrädern.",
};

const UNEXPECTED: Record<Extract<Failure, { kind: "unexpected" }>["task"], string> = {
  search: "Die Suche konnte nicht geladen werden. Bitte erneut versuchen.",
  route: "Die Route konnte nicht geladen werden. Bitte erneut versuchen.",
  connections: "Die Verbindungen konnten nicht geladen werden. Bitte erneut versuchen.",
  more: "Weitere Verbindungen konnten nicht geladen werden. Bitte erneut versuchen.",
};

/** A failure the page explains in words: its [failure] decides what the page does, [message] is what the person reads. */
export class ServiceError extends Error {
  readonly recovery: Recovery;

  constructor(readonly failure: Failure) {
    const { text, recovery } = explain(failure);
    super(text);
    this.recovery = recovery;
  }

  /** [error] as it is, if it is one of these; anything else is unexpected while the page did [task]. */
  static of(error: unknown, task: Extract<Failure, { kind: "unexpected" }>["task"]): ServiceError {
    return error instanceof ServiceError ? error : new ServiceError({ kind: "unexpected", task });
  }
}
