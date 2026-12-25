import { type Connection, type Endpoint, type Leg, type TripRef, type TripStatus, type transit, tripRef, type trips } from "./api";
import type { Clock } from "./clock";
import { ServiceError } from "./failures";
import {
  atMostThreeRunning,
  cancelled,
  fasterBikeAndRide,
  lineLabel,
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
/** A live state is shown as live for this long after the service last told it: the age at which it drops its own live data. */
export const LIVE_MAX_AGE_MS = 5 * 60_000;

/** The state of a ride as shown: as told, or a cancellation that is only the last known one, from [lastKnown] on without fresh data. */
type ShownStatus = TripStatus & { lastKnown?: number };

/** What a ride falls back to: the timetable, with nothing known about today. */
const NOT_KNOWN: ShownStatus = { cancelled: false, departureDelay: null, arrivalDelay: null };
/** By the timetable: a cancelled ride has no other end. */
const plannedArrival = (leg: Leg) => leg.arrival - (leg.arrivalDelay ?? 0) * 1000;
const plannedDeparture = (leg: Leg) => leg.departure - (leg.departureDelay ?? 0) * 1000;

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

/** A ride /trips can be asked for, by its place among the connection's legs. */
interface LiveRide {
  index: number;
  ref: TripRef;
}

/** What the service last told of a ride, the one record that every connection with that ride is shown by. */
interface Told {
  state: TripStatus;
  /** When, on the clock that only runs forward (for the age) and as an instant (to be named). */
  since: number;
  at: number;
  /** The ride's planned arrival, until which a cancellation holds. */
  until: number;
}

/** What the search keeps beside a connection, because the connection itself is only what is shown. */
interface Asked {
  /** When the service was last asked about the connection, with or without an answer, on the clock that only runs forward. */
  since: number;
  /** The latest arrival ever told: a late connection falling back to the timetable has not arrived yet. */
  arrival: number;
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
  #suggested = { bikeAndRide: false, rental: false };
  readonly #asked = new WeakMap<Connection, Asked>();
  readonly #renewed = new WeakMap<Connection, Connection>();
  /**
   * What was last told of each ride, by [rideKey]. Kept across searches: a service without fresh data plans a cancelled ride as if
   * it ran. Only here in memory, so a reload forgets it.
   */
  readonly #rides = new Map<string, Told>();
  #request: AbortController | null = null;
  #page: AbortController | null = null;
  #bikeAndRideRequest: AbortController | null = null;
  #rentalRequest: AbortController | null = null;
  #liveRequest: AbortController | null = null;
  #stopLive: (() => void) | null = null;
  #stopAging: (() => void) | null = null;

  constructor(
    private readonly gateway: TransitGateway,
    private readonly clock: Clock,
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
    this.#suggested = { bikeAndRide: false, rental: false };
    this.#stopAging?.();
    this.#stopAging = null;
    this.#state = EMPTY;
  }

  /** What became of [connection]: the same one after its live state changed, or itself. */
  latest(connection: Connection): Connection {
    let latest = connection;
    for (let next = this.#renewed.get(latest); next; next = this.#renewed.get(latest)) latest = next;
    return latest;
  }

  /** Asks for the connections of [query]; whatever was shown before goes at once. */
  ask(query: TransitQuery) {
    this.clear();
    const controller = new AbortController();
    this.#request = controller;
    this.#set({ query, loading: true });
    this.gateway.transit(query.start, query.destination, query.wall, query.arriveBy, "walk", query.regionalOnly, controller.signal).then(
      (answer) => {
        if (this.#request !== controller) return;
        this.#request = null;
        const found = this.#hear(answer);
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
   * Asks once for Bike & Ride, and once with [rental] for the rental bicycle, for the same query as the shown connections; false
   * when there is nothing to ask for them or they were asked already. Any refusal, also "cycling is faster" or a rate limit,
   * just leaves a suggestion out.
   */
  suggest(rental: boolean): boolean {
    const query = this.#state.query;
    if (!this.#state.connections || !query) return false;
    const asks = { bikeAndRide: !this.#suggested.bikeAndRide, rental: rental && !this.#suggested.rental };
    if (!asks.bikeAndRide && !asks.rental) return false;
    this.#suggested = { bikeAndRide: true, rental: this.#suggested.rental || rental };
    if (asks.bikeAndRide)
      this.#bikeAndRideRequest = this.#suggestion(
        query,
        "park",
        (found) => {
          this.#bikeAndRide = quickestBikeAndRide(found);
        },
        () => this.#bikeAndRideRequest,
      );
    if (asks.rental)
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
      const { open } = this.#state;
      // It may tell something new of the rides already shown, also of the open trip's.
      const retired = this.#update() && this.#retire();
      this.#set({});
      this.onChange({ kind: retired || this.#state.open === open ? "suggestions" : "live", retired });
    };
    this.gateway.transit(query.start, query.destination, query.wall, query.arriveBy, access, query.regionalOnly, controller.signal).then(
      (found) => {
        if (current() !== controller) return;
        keep(this.#hear(found));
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
        (answer) => {
          if (this.#page !== controller) return;
          const page = this.#hear(answer);
          // It may tell something new of the rides already shown.
          this.#update();
          const shown = this.#state.connections ?? [];
          const merged = withPage(shown, atMostThreeRunning(page));
          finish({ connections: merged }, merged.length === shown.length ? none : null);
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

  /**
   * Opens [connection] as the trip; its live state is asked for about once a minute while it stays open, and at once where
   * nothing was asked about it for that long.
   */
  open(connection: Connection) {
    this.#stopLiveRefresh();
    this.#set({ open: connection });
    this.#keepLive();
  }

  /** Closes the trip; the list stays, without what became too old while the trip stood in its place. */
  close() {
    this.#stopLiveRefresh();
    this.#set({ open: null });
    this.#update();
  }

  /** The page is on screen again: what became too old goes, and the open trip is asked for if its minute has passed. */
  resume() {
    if (this.#update()) this.onChange({ kind: "live", retired: false });
    const { open } = this.#state;
    if (open && this.clock.elapsed() - this.#of(open).since >= LIVE_REFRESH_MS) this.#keepLive();
  }

  /** Asks about the open trip every minute from now on, and right now unless it was asked for within the last one. */
  #keepLive() {
    this.#stopLive?.();
    this.#stopLive = this.clock.every(LIVE_REFRESH_MS, () => void this.tick());
    if (this.clock.elapsed() - this.#of(this.#state.open!).since >= LIVE_REFRESH_MS) void this.tick();
  }

  /**
   * Asks /trips for the rides of the open connection, while the page is visible and the connection has not arrived yet: one group
   * after the other, the rides still ahead first. A failed group keeps what is shown until that is too old; the next minute tries
   * again.
   */
  async tick(): Promise<void> {
    const { open } = this.#state;
    if (!open || !this.clock.visible()) return;
    const asked = this.#of(open);
    if (this.clock.now() > asked.arrival) return;
    const groups = liveRides(open, this.clock.now());
    if (groups.length === 0) return;
    asked.since = this.clock.elapsed();
    this.#liveRequest?.abort();
    const controller = new AbortController();
    this.#liveRequest = controller;
    for (const group of groups) {
      const states = await this.#states(group, controller.signal);
      if (this.#liveRequest !== controller) return;
      if (!states) break;
      this.#told(states);
      // The answer may have closed the trip.
      if (this.#liveRequest !== controller) return;
    }
    this.#liveRequest = null;
  }

  /**
   * What the service tells of the rides in [group], none where only this answer failed; null where asking for the next group is no
   * use either, because the service is out of reach, overrun, in maintenance or without fresh data.
   */
  async #states(group: LiveRide[], signal: AbortSignal): Promise<{ index: number; state: TripStatus }[] | null> {
    try {
      const states = await this.gateway.trips(
        group.map((ride) => ride.ref),
        signal,
      );
      if (!states) return null;
      return group.flatMap(({ index }, i) => {
        const state = states[i];
        return state ? [{ index, state }] : [];
      });
    } catch (error) {
      const kind = error instanceof ServiceError ? error.failure.kind : null;
      return kind === "unavailable" || kind === "invalid_answer" ? [] : null;
    }
  }

  /** The service told [states] of the open connection's rides. */
  #told(states: { index: number; state: TripStatus }[]) {
    const { open } = this.#state;
    if (!open) return;
    for (const { index, state } of states) this.#tell(open.legs[index], state);
    if (this.#update()) this.onChange({ kind: "live", retired: this.#retire() });
  }

  /** The service answered with [found]: with live data it just told the state of every ride in it. Gives them as they are to be shown. */
  #hear(found: Connection[]): Connection[] {
    const now = this.clock.now();
    for (const [key, told] of this.#rides) if (!this.#fresh(told) && told.until <= now) this.#rides.delete(key);
    for (const { live, legs } of found) if (live) for (const leg of legs) this.#tell(leg, leg);
    return found.map((answer) => {
      this.#asked.set(answer, { since: this.clock.elapsed(), arrival: answer.arrival });
      return this.#renew(answer, true);
    });
  }

  /** The service just told [state] of the ride [leg]. */
  #tell(leg: Leg, { cancelled, departureDelay, arrivalDelay }: TripStatus) {
    if (onStreet(leg)) return;
    this.#rides.set(rideKey(leg), {
      state: { cancelled, departureDelay, arrivalDelay },
      since: this.clock.elapsed(),
      at: this.clock.now(),
      until: plannedArrival(leg),
    });
  }

  /** Whether [it] is young enough to be shown as live. */
  #fresh(it: { since: number } | undefined): boolean {
    return it !== undefined && this.clock.elapsed() - it.since < LIVE_MAX_AGE_MS;
  }

  /**
   * How a ride is shown by what was last told of it. Delays go with their age; a cancellation stays as the last known state until
   * the ride would be over or the service tells otherwise.
   */
  #stateOf(told: Told | undefined): ShownStatus {
    if (!told) return NOT_KNOWN;
    if (this.#fresh(told)) return told.state;
    return told.state.cancelled && this.clock.now() < told.until ? { ...NOT_KNOWN, cancelled: true, lastKnown: told.at } : NOT_KNOWN;
  }

  /**
   * [connection] by what is known of its rides now; the same one where nothing changes. One that is not on screen only takes what
   * was told just now and does not age, so that an open suggestion is not measured against a list gone back to the timetable.
   */
  #renew(connection: Connection, onScreen: boolean): Connection {
    const asked = this.#of(connection);
    const rides = connection.legs.flatMap((leg, index) => (onStreet(leg) ? [] : [{ leg, index, told: this.#rides.get(rideKey(leg)) }]));
    const changed = rides.flatMap(({ leg, index, told }) => {
      const state = this.#stateOf(told);
      return sameState(leg, state) || !(onScreen || this.#fresh(told)) ? [] : [{ index, state }];
    });
    const fresh = rides.length > 0 ? rides.some(({ told }) => this.#fresh(told)) : connection.live && this.#fresh(asked);
    const live = fresh || (connection.live && !onScreen);
    if (changed.length === 0 && live === connection.live) return connection;
    const renewed = { ...withLiveStates(connection, changed), live };
    this.#asked.set(renewed, { ...asked, arrival: Math.max(asked.arrival, renewed.arrival) });
    return renewed;
  }

  #of(connection: Connection): Asked {
    const asked = this.#asked.get(connection);
    if (!asked) throw new Error("not a connection of this search");
    return asked;
  }

  /** Every connection kept, with the suggestions that are not faster just now. */
  #all(): Connection[] {
    return [...(this.#state.connections ?? []), this.#bikeAndRide, this.#rental].filter((it): it is Connection => it !== null);
  }

  #onScreen(): Connection[] {
    return this.#state.open ? [this.#state.open] : this.#all();
  }

  /** Brings every connection up to what is known of its rides now; true if that changed any. */
  #update(): boolean {
    const onScreen = new Set(this.#onScreen());
    const changes = new Map<Connection, Connection>();
    for (const connection of new Set([...this.#all(), ...onScreen])) {
      const renewed = this.#renew(connection, onScreen.has(connection));
      if (renewed !== connection) changes.set(connection, renewed);
    }
    if (changes.size > 0) this.#replace(changes);
    else this.#watchAge();
    return changes.size > 0;
  }

  /** Runs [#update] when the oldest live state on screen is due, or a ride last known as cancelled would be over. */
  #watchAge() {
    this.#stopAging?.();
    this.#stopAging = null;
    const left = this.#onScreen().flatMap((connection) =>
      [this.#of(connection), ...connection.legs.map((leg) => this.#rides.get(rideKey(leg)))].flatMap((it) => {
        if (it && this.#fresh(it)) return it.since + LIVE_MAX_AGE_MS - this.clock.elapsed();
        return it && "until" in it && this.#stateOf(it).cancelled ? it.until - this.clock.now() : [];
      }),
    );
    if (left.length === 0) return;
    this.#stopAging = this.clock.after(Math.min(...left), () => {
      if (this.#update()) this.onChange({ kind: "live", retired: false });
    });
  }

  /** Puts each connection's new state in its place, wherever it stands. */
  #replace(changes: Map<Connection, Connection>) {
    for (const [before, after] of changes) this.#renewed.set(before, after);
    const now = (it: Connection) => changes.get(it) ?? it;
    const swap = (it: Connection | null) => it && now(it);
    this.#bikeAndRide = swap(this.#bikeAndRide);
    this.#rental = swap(this.#rental);
    const { preview, connections, open } = this.#state;
    // A suggestion that is cancelled is withdrawn for good, not offered again once its ride would be over.
    if (this.#bikeAndRide && cancelled(this.#bikeAndRide)) this.#bikeAndRide = null;
    if (this.#rental && cancelled(this.#rental)) this.#rental = null;
    this.#set({ preview: swap(preview), connections: connections?.map(now) ?? null, open: swap(open) });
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
    this.#watchAge();
  }
}

/** The same ride between the same stops, in whatever connection it comes and however late it is. */
const rideKey = (leg: Leg) =>
  JSON.stringify([
    leg.trip ?? [lineLabel(leg), plannedDeparture(leg)],
    leg.serviceDate,
    leg.from?.id ?? leg.from?.name,
    leg.to?.id ?? leg.to?.name,
  ]);

/** Whether [leg] is already shown in [state]. */
const sameState = (leg: Leg, state: ShownStatus) =>
  (["cancelled", "departureDelay", "arrivalDelay", "lastKnown"] as const).every((key) => leg[key] === state[key]);

/** The connections the page speaks of: the open trip, which stands in for the list, or the list with its suggestions. */
export function onScreen({ open, connections, bikeAndRide, rental }: TransitState): Connection[] | null {
  if (open) return [open];
  return connections && [...connections, bikeAndRide, rental].filter((it): it is Connection => it !== null);
}

/**
 * The rides of [connection] whose live state the gateway can tell, by their place among its legs, in groups of the size it answers
 * for at once: the current ride and those ahead first, then those already over. A cancelled one is among them, it may run again.
 */
export function liveRides(connection: Connection, now: number): LiveRide[][] {
  const rides = connection.legs.flatMap((leg, index) => {
    const ref = onStreet(leg) ? null : tripRef(leg);
    return ref ? [{ index, ref, over: leg.arrival < now }] : [];
  });
  const ordered = [...rides.filter((ride) => !ride.over), ...rides.filter((ride) => ride.over)].map(({ index, ref }) => ({ index, ref }));
  return Array.from({ length: Math.ceil(ordered.length / LIVE_RIDES) }, (_, i) => ordered.slice(i * LIVE_RIDES, (i + 1) * LIVE_RIDES));
}

/**
 * [connection] with the live states of its rides: times move by the change in delay, and the walk or ride by bicycle after a
 * ride starts when it arrives. The way to the first ride starts earlier where that ride now leaves before its end. The stops in
 * between move with the ride's departure, as in the app: /trips tells only the delays at both ends. A new connection; the one given
 * stays as it was.
 */
export function withLiveStates(connection: Connection, states: { index: number; state: ShownStatus }[]): Connection {
  const legs = connection.legs.map((leg) => ({ ...leg }));
  for (const { index, state } of states) {
    const leg = legs[index];
    const departure = leg.departure - (leg.departureDelay ?? 0) * 1000 + (state.departureDelay ?? 0) * 1000;
    const arrival = leg.arrival - (leg.arrivalDelay ?? 0) * 1000 + (state.arrivalDelay ?? 0) * 1000;
    const shift = arrival - leg.arrival;
    const moved = departure - leg.departure;
    legs[index] = {
      ...leg,
      stops: leg.stops.map((stop) => ({ ...stop, arrival: Math.min(Math.max(stop.arrival + moved, departure), arrival) })),
      departure,
      arrival,
      departureDelay: state.departureDelay,
      arrivalDelay: state.arrivalDelay,
      cancelled: state.cancelled,
      lastKnown: state.lastKnown,
    };
    for (let next = index + 1; next < legs.length && onStreet(legs[next]); next++) {
      legs[next].departure += shift;
      legs[next].arrival += shift;
    }
    const before = legs.slice(0, index);
    const missed = index > 0 && before.every(onStreet) ? Math.max(0, before[index - 1].arrival - departure) : 0;
    for (const way of before) {
      way.departure -= missed;
      way.arrival -= missed;
    }
  }
  return { ...connection, legs, departure: legs[0].departure, arrival: legs[legs.length - 1].arrival };
}
