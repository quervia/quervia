import { type Endpoint, transit, trips } from "./api";
import type { ServiceError } from "./failures";
import { requestedTime, requestWall, type TransitTime } from "./transit";
import { type ListHost, TransitList } from "./transitList";
import { type TransitChange, TransitSearch } from "./transitSearch";

export interface TransitHost extends ListHost {
  /** Both points, the time choice and "Nur Nahverkehr"; null while a point is missing. */
  request(): { start: Endpoint; destination: Endpoint; time: TransitTime; regionalOnly: boolean } | null;
  failed(error: ServiceError): void;
  /** The shown mode's answer is drawn anew. */
  answer(): void;
  /** The service plans with rental bicycles. */
  rentalOffered(): boolean;
}

/**
 * Transit in the page: the search asks the own gateway with the browser's clock, the list draws what it announces. Bike & Ride
 * and the rental bicycle are asked once for the shown connections, and only while the list is shown: the answers for the other
 * modes never trigger them (as the app).
 */
export class TransitPlanner {
  readonly search: TransitSearch;
  readonly list: TransitList;

  constructor(
    content: HTMLElement,
    private readonly host: TransitHost,
  ) {
    this.search = new TransitSearch(
      { transit, trips },
      {
        now: () => Date.now(),
        every: (ms, run) => {
          const timer = window.setInterval(run, ms);
          return () => window.clearInterval(timer);
        },
        visible: () => !document.hidden,
      },
      (change) => this.changed(change),
    );
    this.list = new TransitList(this.search, content, host);
    // Back on the page, the open connection's live state is brought up to date at once.
    document.addEventListener("visibilitychange", () => {
      if (!document.hidden) void this.search.tick();
    });
  }

  get state() {
    return this.search.state;
  }

  ask() {
    const request = this.host.request();
    if (!request) return;
    this.list.clear();
    const { start, destination, time, regionalOnly } = request;
    const { at, arriveBy } = requestedTime(time, Date.now());
    const wall = time.kind === "now" ? requestWall(at, false) : time.wall;
    this.search.ask({ start, destination, wall, arriveBy, regionalOnly, at });
  }

  /** The list again instead of the trip, without drawing anything. */
  closeTrip() {
    this.search.close();
  }

  /** Drops the connections, their suggestions and requests. */
  clear() {
    this.search.clear();
    this.list.clear();
  }

  /** Asks for the suggestions once the list is shown; their quiet stand-ins end the list while they are asked. */
  suggest() {
    if (!this.host.transitShown()) return;
    if (this.search.suggest(this.host.rentalOffered())) this.list.showSuggestion();
  }

  private changed(change: TransitChange) {
    const found = this.search.state;
    if (change.retired) this.list.tripClosed(null);
    switch (change.kind) {
      case "connections":
        if (found.failure) this.host.failed(found.failure);
        this.host.render();
        if (!this.host.transitShown()) return;
        this.host.answer();
        this.suggest();
        this.host.draw();
        if (found.connections) this.host.frame();
        return;
      case "suggestions":
        if (found.connections) this.list.showSuggestion();
        return;
      case "page":
        if (!change.retired) this.list.show();
        this.list.showPageNotices();
        return;
      case "live":
        // Drawn anew, the keyboard stays on the same control.
        if (!change.retired) this.list.show();
        return;
    }
  }
}
