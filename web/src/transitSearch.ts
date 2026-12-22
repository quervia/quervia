import { type Connection, type Endpoint, type TripRef, type TripStatus, type transit, tripRef, type trips } from "./api";
import { ServiceError } from "./failures";
import {
  atMostThreeRunning,
  cancelled,
  fasterBikeAndRide,
  onStreet,
  type PageDirection,
  pageTime,
  quickestBikeAndRide,
  quickestRental,
  requestWall,
  type Wall,
  withPage,
} from "./transit";

/** The open connection's live state is asked for about once a minute, like the app does while guiding. */
export const LIVE_REFRESH_MS = 60_000;
/** The gateway's /trips answers for at most this many rides at once. */
const LIVE_RIDES = 6;

/** What a transit search asks: both points, the wall-clock time in Köln and its instant [at], and the regional choice. */
export interface TransitQuery {
  start: Endpoint;
  destination: Endpoint;
  wall: Wall;
  arriveBy: boolean;
  regionalOnly: boolean;
  /** The instant asked for: the reference day for "(+1)" marks. */
  at: number;
}

/** The gateway as the search uses it: api.ts in the page, a stand-in in the tests. */
export interface TransitGateway {
  transit: typeof transit;
  trips: typeof trips;
}

/** Time and the page's visibility: the browser's in the page, a stand-in in the tests. */
export interface TransitClock {
  now(): number;
  /** Runs [run] every [ms] until the returned function is called. */
  every(ms: number, run: () => void): () => void;
  /** Whether the page is on screen; live states are only asked for then. */
  visible(): boolean;
}

/** What the search knows, as one snapshot; a new one after every change. */
export interface TransitState {
  query: TransitQuery | null;
  loading: boolean;
  failure: ServiceError | null;
  connections: Connection[] | null;
  /** The connection the map shows while none is open: the first that ran on the first page, for as long as it runs. */
  preview: Connection | null;
  /** Bike & Ride and the rental bicycle, each only while it is faster than every connection in the list. */
  bikeAndRide: Connection | null;
  rental: Connection | null;
  /** The suggestions still being asked for. */
  askingBikeAndRide: boolean;
  askingRental: boolean;
  /** The connection opened as the trip; its live state is asked for while it is open. */
  open: Connection | null;
  paging: PageDirection | null;
  /** What the last page in a direction found nothing new or failed with. */
  pageNotice: { direction: PageDirection; text: string } | null;
}

/**
 * What an answer changed: the connections (or why there are none), a suggestion, a page, or the open trip's live state.
 * [retired] says the open trip is gone: a cancellation or a faster connection took its suggestion out of the list.
 */
export interface TransitChange {
  kind: "connections" | "suggestions" | "page" | "live";
  retired: boolean;
}

const EMPTY: TransitState = {
  query: null,
  loading: false,
  failure: null,
  connections: null,
  preview: null,
  bikeAndRide: null,
  rental: null,
  askingBikeAndRide: false,
  askingRental: false,
  open: null,
  paging: null,
  pageNotice: null,
};

/**
 * Transit on the website as one thing: the connections for a query, Bike & Ride and rental suggestions beside them,
 * earlier and later pages, the open trip and its live state. It owns every request and drops answers that came too late, so
 * a late answer never replaces a newer one. Calls change the state at once; answers arrive later and are announced through
 * [onChange], after which [state] holds them.
 */
export class TransitSearch {
  #state: TransitState = EMPTY;
  /** Raw suggestions; [state] shows them only while they are faster than every connection. */
  #bikeAndRide: Connection | null = null;
  #rental: Connection | null = null;
  #suggested = false;
  #request: AbortController | null = null;
  #page: AbortController | null = null;
  #bikeAndRideRequest: AbortController | null = null;
  #rentalRequest: AbortController | null = null;
  #liveRequest: AbortController | null = null;
  #stopLive: (() => void) | null = null;

  constructor(
    private readonly gateway: TransitGateway,
    private readonly clock: TransitClock,
    private readonly onChange: (change: TransitChange) => void,
  ) {}

  get state(): TransitState {
    return this.#state;
  }

  /** Drops the connections, their suggestions, the open trip and every request for them. */
  clear() {
    for (const request of [this.#request, this.#page, this.#bikeAndRideRequest, this.#rentalRequest]) request?.abort();
    this.#request = this.#page = this.#bikeAndRideRequest = this.#rentalRequest = null;
    this.#stopLiveRefresh();
    this.#bikeAndRide = this.#rental = null;
    this.#suggested = false;
    this.#state = EMPTY;
  }

  /** Asks for the connections of [query]; whatever was shown before goes at once. */
  ask(query: TransitQuery) {
    this.clear();
    const controller = new AbortController();
    this.#request = controller;
    this.#set({ query, loading: true });
    this.gateway.transit(query.start, query.destination, query.wall, query.arriveBy, "walk", query.regionalOnly, controller.signal).then(
      (found) => {
        if (this.#request !== controller) return;
        this.#request = null;
        if (found.length === 0)
          this.#set({
            loading: false,
            failure: new ServiceError({ kind: "nothing_found", planning: "transit", regionalOnly: query.regionalOnly }),
          });
        else this.#set({ loading: false, connections: atMostThreeRunning(found) });
        this.onChange({ kind: "connections", retired: false });
      },
      (error: unknown) => {
        if (this.#request !== controller || (error as Error).name === "AbortError") return;
        this.#request = null;
        this.#set({ loading: false, failure: ServiceError.of(error, "connections") });
        this.onChange({ kind: "connections", retired: false });
      },
    );
  }

  /**
   * Asks once for Bike & Ride, and with [rental] for the rental bicycle, for the same query as the shown connections; false
   * when there is nothing to ask for them or they were asked already. Any refusal, also "cycling is faster" or a rate limit,
   * just leaves a suggestion out.
   */
  suggest(rental: boolean): boolean {
    const query = this.#state.query;
    if (this.#suggested || !this.#state.connections || !query) return false;
    this.#suggested = true;
    this.#bikeAndRideRequest = this.#suggestion(
      query,
      "park",
      (found) => {
        this.#bikeAndRide = quickestBikeAndRide(found);
      },
      () => this.#bikeAndRideRequest,
    );
    if (rental)
      this.#rentalRequest = this.#suggestion(
        query,
        "rental",
        (found) => {
          this.#rental = quickestRental(found);
        },
        () => this.#rentalRequest,
      );
    this.#set({});
    return true;
  }

  #suggestion(
    query: TransitQuery,
    access: "park" | "rental",
    keep: (found: Connection[]) => void,
    current: () => AbortController | null,
  ): AbortController {
    const controller = new AbortController();
    const done = () => {
      if (access === "park") this.#bikeAndRideRequest = null;
      else this.#rentalRequest = null;
      this.#set({});
      this.onChange({ kind: "suggestions", retired: false });
    };
    this.gateway.transit(query.start, query.destination, query.wall, query.arriveBy, access, query.regionalOnly, controller.signal).then(
      (found) => {
        if (current() !== controller) return;
        keep(found);
        done();
      },
      () => {
        if (current() !== controller) return;
        done();
      },
    );
    return controller;
  }

  /**
   * "Früher" / "Später": adds earlier or later connections to the shown ones, on foot like the connections; the open one stays
   * open unless the new ones retire it. False when there is nothing to page from or a page is being asked for.
   */
  more(direction: PageDirection): boolean {
    const { connections, query, paging } = this.#state;
    if (!connections || !query || paging) return false;
    const time = pageTime(connections, direction);
    if (!time) return false;
    const controller = new AbortController();
    this.#page = controller;
    this.#set({ paging: direction, pageNotice: null });
    const none = direction === "earlier" ? "Keine früheren Verbindungen gefunden." : "Keine späteren Verbindungen gefunden.";
    const finish = (change: Partial<TransitState>, text: string | null) => {
      this.#page = null;
      this.#set({ ...change, paging: null, pageNotice: text === null ? null : { direction, text } });
      this.onChange({ kind: "page", retired: this.#retire() });
    };
    this.gateway
      .transit(
        query.start,
        query.destination,
        requestWall(time.at, time.arriveBy),
        time.arriveBy,
        "walk",
        query.regionalOnly,
        controller.signal,
      )
      .then(
        (page) => {
          if (this.#page !== controller) return;
          const merged = withPage(connections, atMostThreeRunning(page));
          finish({ connections: merged }, merged.length === connections.length ? none : null);
        },
        (error: unknown) => {
          if (this.#page !== controller || (error as Error).name === "AbortError") return;
          const found = ServiceError.of(error, "more");
          // No connection in that direction is no failure here: the shown ones are simply all there are.
          finish({}, found.failure.kind === "nothing_found" ? none : found.message);
        },
      );
    return true;
  }

  /** Opens [connection] as the trip; its live state is asked for about once a minute while it stays open. */
  open(connection: Connection) {
    this.#stopLiveRefresh();
    this.#set({ open: connection });
    this.#stopLive = this.clock.every(LIVE_REFRESH_MS, () => void this.tick());
  }

  /** Closes the trip; the list stays. */
  close() {
    this.#stopLiveRefresh();
    this.#set({ open: null });
  }

  /**
   * Asks /trips for the rides of the open connection, while the page is visible, the gateway had live data and the connection
   * has not arrived yet. A failed refresh keeps what is shown; the next one tries again.
   */
  async tick(): Promise<void> {
    const connection = this.#state.open;
    if (!connection?.live || !this.clock.visible() || this.clock.now() > connection.arrival) return;
    const asked = liveRides(connection);
    if (asked.length === 0) return;
    this.#liveRequest?.abort();
    const controller = new AbortController();
    this.#liveRequest = controller;
    let states: TripStatus[];
    try {
      states = await this.gateway.trips(
        asked.map((ride) => ride.ref),
        controller.signal,
      );
    } catch {
      return;
    }
    if (this.#liveRequest !== controller || this.#state.open !== connection) return;
    this.#liveRequest = null;
    const updated = withLiveStates(
      connection,
      asked.map((ride, i) => ({ index: ride.index, state: states[i] })),
    );
    const swap = (it: Connection | null) => (it === connection ? updated : it);
    this.#bikeAndRide = swap(this.#bikeAndRide);
    this.#rental = swap(this.#rental);
    this.#set({ preview: swap(this.#state.preview), connections: this.#state.connections?.map((it) => swap(it)!) ?? null, open: updated });
    this.onChange({ kind: "live", retired: this.#retire() });
  }

  /** An open trip that is no longer listed (a cancelled or slower suggestion) closes; true if it did. */
  #retire(): boolean {
    const { open, connections, bikeAndRide, rental } = this.#state;
    if (!open || connections?.includes(open) || open === bikeAndRide || open === rental) return false;
    this.close();
    return true;
  }

  #stopLiveRefresh() {
    this.#stopLive?.();
    this.#stopLive = null;
    this.#liveRequest?.abort();
    this.#liveRequest = null;
  }

  /** The next snapshot; the shown suggestions and the marked connection follow from the connections each time. */
  #set(change: Partial<TransitState>) {
    const next = { ...this.#state, ...change };
    const connections = next.connections ?? [];
    this.#state = {
      ...next,
      preview: next.preview && !cancelled(next.preview) ? next.preview : (connections.find((it) => !cancelled(it)) ?? null),
      bikeAndRide: fasterBikeAndRide(connections, this.#bikeAndRide),
      rental: fasterBikeAndRide(connections, this.#rental),
      askingBikeAndRide: this.#bikeAndRideRequest !== null,
      askingRental: this.#rentalRequest !== null,
    };
  }
}

/** The rides of [connection] whose live state the gateway can tell, by their place among its legs; at most six. */
export function liveRides(connection: Connection): { index: number; ref: TripRef }[] {
  return connection.legs
    .flatMap((leg, index) => {
      const ref = onStreet(leg) || leg.cancelled ? null : tripRef(leg);
      return ref ? [{ index, ref }] : [];
    })
    .slice(0, LIVE_RIDES);
}

/**
 * [connection] with the live states of its rides: times move by the change in delay, and the walk or ride by bicycle after a
 * ride starts when it arrives. A new connection; the one given stays as it was.
 */
export function withLiveStates(connection: Connection, states: { index: number; state: TripStatus }[]): Connection {
  const legs = connection.legs.map((leg) => ({ ...leg }));
  for (const { index, state } of states) {
    const leg = legs[index];
    const departure = leg.departure - (leg.departureDelay ?? 0) * 1000 + (state.departureDelay ?? 0) * 1000;
    const arrival = leg.arrival - (leg.arrivalDelay ?? 0) * 1000 + (state.arrivalDelay ?? 0) * 1000;
    const shift = arrival - leg.arrival;
    legs[index] = {
      ...leg,
      departure,
      arrival,
      departureDelay: state.departureDelay,
      arrivalDelay: state.arrivalDelay,
      cancelled: state.cancelled,
    };
    for (let next = index + 1; next < legs.length && onStreet(legs[next]); next++) {
      legs[next].departure += shift;
      legs[next].arrival += shift;
    }
  }
  return { ...connection, legs, departure: legs[0].departure, arrival: legs[legs.length - 1].arrival };
}
