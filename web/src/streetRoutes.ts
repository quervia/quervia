import type { Map as MapLibreMap } from "maplibre-gl";
import { type BicycleRoute, bicycleRoute, carRoute, type Endpoint, type RouteStep } from "./api";
import { arrival, distanceLabel, duration, instruction, kilometres } from "./directions";
import { button, el, element } from "./dom";
import { ServiceError } from "./failures";
import { CLOSE_ZOOM, flyCloser } from "./mapScene";
import { DOT } from "./text";
import type { Mode } from "./view";

export type Street = Exclude<Mode, "transit">;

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

/** The bicycle and car routes: asked together, kept for the mode switch, and the shown one as steps. */
export class StreetRoutes {
  private readonly card = element<HTMLElement>("route");
  private readonly duration = element<HTMLElement>("route-duration");
  private readonly details = element<HTMLElement>("route-details");
  private readonly steps = element<HTMLOListElement>("steps");
  private readonly answers: Record<Street, RouteAnswer> = { bicycle: unasked(), car: unasked() };

  constructor(
    private readonly map: MapLibreMap,
    private readonly host: RoutesHost,
  ) {}

  of(mode: Street): RouteAnswer {
    return this.answers[mode];
  }

  /** Not asked yet, or a car field shown before the service named its area. */
  unasked(mode: Street): boolean {
    const { loading, route, failure } = this.answers[mode];
    return !loading && !route && !failure;
  }

  showCard(shown: boolean) {
    this.card.hidden = !shown;
  }

  /** Drops every answer and any request still running for them. */
  clear() {
    for (const mode of ["bicycle", "car"] as const) {
      this.answers[mode].request?.abort();
      this.answers[mode] = unasked();
    }
  }

  async ask(mode: Street) {
    const endpoints = this.host.endpoints();
    if (!endpoints) return;
    this.answers[mode].request?.abort();
    const controller = new AbortController();
    const asked: RouteAnswer = { loading: true, route: null, failure: null, request: controller };
    this.answers[mode] = asked;
    try {
      asked.route = await (mode === "car" ? carRoute : bicycleRoute)(endpoints.start, endpoints.destination, controller.signal);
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
    this.card.setAttribute("aria-label", mode === "car" ? "Autoroute" : "Fahrradroute");
    this.details.textContent = `${kilometres(route.meters)}${DOT}${arrival(now, route.seconds)}`;
    const last = route.coordinates[route.coordinates.length - 1];
    const steps: RouteStep[] = [...route.steps, { turn: "ARRIVE", street: null, at: last, meters: 0 }];
    this.steps.replaceChildren(...steps.map((step) => el("li", null, this.stepButton(step))));
    this.card.hidden = false;
  }

  private stepButton(step: RouteStep): HTMLButtonElement {
    const show = button(
      null,
      el("span", null, instruction(step)),
      // What follows the manoeuvre: how far to ride before the next one.
      step.turn !== "ARRIVE" ? el("span", "muted", distanceLabel(step.meters)) : null,
    );
    show.title = "Auf der Karte zeigen";
    // A step is shown as close as a framed route at most.
    show.addEventListener("click", () => flyCloser(this.map, step.at, CLOSE_ZOOM));
    return show;
  }
}
