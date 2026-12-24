import type { Map as MapLibreMap } from "maplibre-gl";
import { type BicycleRoute, bicycleRoute, carRoute, type Endpoint, type RouteStep, walkRoute } from "./api";
import { arrival, distanceLabel, duration, instruction, kilometres } from "./directions";
import { button, el, element } from "./dom";
import { ServiceError } from "./failures";
import { CLOSE_ZOOM, flyCloser } from "./mapScene";
import { DOT } from "./text";
import type { Mode } from "./view";

export type Street = Exclude<Mode, "transit">;

/** Shorter stretches round to 0 m (distanceLabel). */
const SHORTEST_SHOWN_METERS = 5;

const PLANNED = {
  bicycle: { ask: bicycleRoute, name: "Fahrradroute" },
  walk: { ask: walkRoute, name: "Fußweg" },
  car: { ask: carRoute, name: "Autoroute" },
};

/** One street mode's answer: asking, the route, or why there is none. */
export interface RouteAnswer {
  loading: boolean;
  route: BicycleRoute | null;
  failure: ServiceError | null;
  request: AbortController | null;
}

const unasked = (): RouteAnswer => ({ loading: false, route: null, failure: null, request: null });

export interface RoutesHost {
  endpoints(): { start: Endpoint; destination: Endpoint } | null;
  failed(error: ServiceError): void;
  answered(mode: Street, answer: RouteAnswer): void;
}

/** The routes by bicycle, by car and on foot: asked together, kept for the mode switch, and the shown one as steps. */
export class StreetRoutes {
  private readonly card = element<HTMLElement>("route");
  private readonly duration = element<HTMLElement>("route-duration");
  private readonly details = element<HTMLElement>("route-details");
  /** What the time on foot leaves out. */
  private readonly note = element<HTMLElement>("route-note");
  private readonly steps = element<HTMLOListElement>("steps");
  private readonly answers: Record<Street, RouteAnswer> = { bicycle: unasked(), walk: unasked(), car: unasked() };

  constructor(
    private readonly map: MapLibreMap,
    private readonly host: RoutesHost,
  ) {}

  of(mode: Street): RouteAnswer {
    return this.answers[mode];
  }

  /** Not asked yet, or before the service said that it plans this mode. */
  unasked(mode: Street): boolean {
    const { loading, route, failure } = this.answers[mode];
    return !loading && !route && !failure;
  }

  showCard(shown: boolean) {
    this.card.hidden = !shown;
  }

  /** Drops every answer and any request still running for them. */
  clear() {
    for (const mode of ["bicycle", "walk", "car"] as const) this.drop(mode);
  }

  /** Drops [mode]'s answer and a request still running for it. */
  drop(mode: Street) {
    this.answers[mode].request?.abort();
    this.answers[mode] = unasked();
  }

  async ask(mode: Street) {
    const endpoints = this.host.endpoints();
    if (!endpoints) return;
    this.answers[mode].request?.abort();
    const controller = new AbortController();
    const asked: RouteAnswer = { loading: true, route: null, failure: null, request: controller };
    this.answers[mode] = asked;
    try {
      asked.route = await PLANNED[mode].ask(endpoints.start, endpoints.destination, controller.signal);
    } catch (error) {
      if ((error as Error).name === "AbortError" || this.answers[mode] !== asked) return;
      asked.failure = ServiceError.of(error, "route");
      this.host.failed(asked.failure);
    }
    if (this.answers[mode] !== asked) return;
    asked.loading = false;
    asked.request = null;
    this.host.answered(mode, asked);
  }

  /** [mode]'s route as steps, each a button that shows it on the map. */
  show(mode: Street, now: Date) {
    const route = this.answers[mode].route;
    if (!route) return;
    this.duration.textContent = duration(route.seconds);
    this.card.setAttribute("aria-label", PLANNED[mode].name);
    this.details.textContent = `${kilometres(route.meters)}${DOT}${arrival(now, route.seconds)}`;
    this.note.hidden = mode !== "walk";
    const last = route.coordinates[route.coordinates.length - 1];
    const steps: RouteStep[] = [...route.steps, { turn: "ARRIVE", street: null, at: last, meters: 0 }];
    this.steps.replaceChildren(
      ...steps.map((step, index) => el("li", null, this.stepButton(step, instruction(step, steps[index - 1], mode === "walk")))),
    );
    this.card.hidden = false;
  }

  private stepButton(step: RouteStep, words: string): HTMLButtonElement {
    const show = button(
      null,
      el("span", null, words),
      // What follows the manoeuvre: how far to go before the next one. A few steps of stairs would read "0 m".
      step.turn !== "ARRIVE" && step.meters >= SHORTEST_SHOWN_METERS ? el("span", "muted", distanceLabel(step.meters)) : null,
    );
    show.title = "Auf der Karte zeigen";
    // A step is shown as close as a framed route at most.
    show.addEventListener("click", () => flyCloser(this.map, step.at, CLOSE_ZOOM));
    return show;
  }
}
