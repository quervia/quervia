import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import type { Access, Connection, Endpoint, Leg, TripRef, TripStatus } from "../src/api";
import { browserClock } from "../src/clock";
import { type Failure, ServiceError } from "../src/failures";
import { endangeredConnection, liveSummary, notKnown, punctuality, type Wall } from "../src/transit";
import {
  LIVE_MAX_AGE_MS,
  LIVE_REFRESH_MS,
  onScreen,
  type TransitChange,
  type TransitQuery,
  TransitSearch,
  withLiveStates,
} from "../src/transitSearch";
import { at, leg as legAt, NOW } from "./legs";

// Transit on the website without a browser: which requests reach the gateway, which answers count, and what the
// search then shows. The gateway and the clock are stand-ins that answer when the test says so.

const ZOO: Endpoint = { lat: 50.9584, lon: 6.9739, label: "Kölner Zoo" };
const DOM: Endpoint = { lat: 50.9413, lon: 6.9583, label: "Kölner Dom" };
const QUERY: TransitQuery = {
  start: ZOO,
  destination: DOM,
  wall: { date: "2026-11-26", time: "14:00" },
  arriveBy: false,
  regionalOnly: false,
  at: NOW,
};

const stop = (name: string, id: string) => ({ name, platform: null, id });
const FLORA = stop("Köln Zoo/Flora", "de:05315:11111");
const HBF = stop("Köln Hbf", "de:05315:11000");
const BONN = stop("Bonn Hbf", "de:05314:61000");

const leg = (mode: string, from: number, to: number, extra: Partial<Leg> = {}) =>
  legAt(mode, from, to, {
    meters: 1000,
    coordinates: [
      [6.97, 50.95],
      [6.96, 50.94],
    ],
    ...extra,
  });

function ride(line: string, from: typeof FLORA, to: typeof FLORA, dep: number, arr: number, extra: Partial<Leg> = {}): Leg {
  return leg("RAIL", dep, arr, { line, from, to, trip: `trip-${line.replace(/\W/g, "")}-${dep}`, serviceDate: "2026-11-26", ...extra });
}

function connection(legs: Leg[], live = true): Connection {
  return { departure: legs[0].departure, arrival: legs[legs.length - 1].arrival, legs, live };
}

/** Walk, tram 18 two minutes late, walk to the platform, RE 5, walk: 14:04 – 14:57. */
const FIRST = connection([
  leg("WALK", 4, 8, { to: FLORA }),
  ride("18", FLORA, HBF, 8, 20, { mode: "TRAM", departureDelay: 0, arrivalDelay: 120 }),
  leg("WALK", 22, 25),
  ride("RE 5", HBF, BONN, 28, 52, { departureDelay: 0, arrivalDelay: 0 }),
  leg("WALK", 52, 57),
]);
const THIRD = connection([leg("WALK", 24, 28), ride("S 23", FLORA, BONN, 28, 70)]);
const LATER = connection([leg("WALK", 40, 44), ride("RB 26", FLORA, BONN, 44, 85)]);
/** By bicycle to Köln Hbf, then RE 5: 14:10 – 14:57, six minutes quicker than FIRST. */
const QUICK = connection([leg("BICYCLE", 10, 26, { to: HBF }), ...FIRST.legs.slice(3)]);
const RENTAL = connection([
  leg("BICYCLE", 12, 26, {
    to: HBF,
    rental: { system: "KVB Rad", pickUp: null, dropOff: null, electric: false, link: null, returnTo: null },
  }),
  ...FIRST.legs.slice(3),
]);

interface Asked {
  start: Endpoint;
  destination: Endpoint;
  at: Wall;
  arriveBy: boolean;
  access: Access;
  regionalOnly: boolean;
  signal?: AbortSignal;
  answer(connections: Connection[]): Promise<void>;
  refuse(error: unknown): Promise<void>;
}

/** The gateway stand-in: keeps every request, answers only when told to. */
function setUp(visible = true) {
  const asked: Asked[] = [];
  const tripsAsked: { refs: TripRef[]; answer(states: TripStatus[]): Promise<void>; refuse(): Promise<void> }[] = [];
  const timers: { ms: number; run: () => void; stopped: boolean }[] = [];
  const changes: TransitChange[] = [];
  const clock = {
    now: () => NOW,
    elapsed: () => 0,
    visible: () => visible,
    every: (ms: number, run: () => void) => {
      const timer = { ms, run, stopped: false };
      timers.push(timer);
      return () => {
        timer.stopped = true;
      };
    },
    // Time stands still here; what happens as it passes is tested on a fake clock below.
    after: () => () => {},
  };
  // An answer is settled, then the search's own reaction to it has run.
  const settled = () => new Promise<void>((done) => setTimeout(done, 0));
  const search = new TransitSearch(
    {
      transit: (start, destination, at, arriveBy, access, regionalOnly, signal) =>
        new Promise((resolve, reject) => {
          asked.push({
            start,
            destination,
            at,
            arriveBy,
            access,
            regionalOnly,
            signal,
            answer: (connections) => {
              resolve(connections);
              return settled();
            },
            refuse: (error) => {
              reject(error);
              return settled();
            },
          });
        }),
      trips: (refs) =>
        new Promise((resolve, reject) => {
          tripsAsked.push({
            refs,
            answer: (states) => {
              resolve(states);
              return settled();
            },
            refuse: () => {
              reject(new ServiceError({ kind: "unavailable", service: "transit" }));
              return settled();
            },
          });
        }),
    },
    clock,
    (change) => changes.push(change),
  );
  const onFoot = () => asked.filter((request) => request.access === "walk");
  const by = (access: Access) => asked.filter((request) => request.access === access);
  return { search, asked, onFoot, by, tripsAsked, timers, changes };
}

describe("connections", () => {
  test("asks on foot for the query and shows up to three that run", async () => {
    const { search, asked, changes } = setUp();
    search.ask(QUERY);
    expect(search.state.loading).toBe(true);
    expect(asked).toHaveLength(1);
    expect(asked[0]).toMatchObject({ start: ZOO, destination: DOM, at: QUERY.wall, arriveBy: false, access: "walk", regionalOnly: false });
    const cancelled = connection([leg("WALK", 14, 18), ride("16", FLORA, BONN, 18, 60, { cancelled: true })]);
    await asked[0].answer([FIRST, cancelled, THIRD, LATER, connection([ride("RE 9", FLORA, BONN, 50, 90)])]);
    expect(search.state.loading).toBe(false);
    // A cancelled one stays listed between them and never takes a running one's place.
    expect(search.state.connections).toEqual([FIRST, cancelled, THIRD, LATER]);
    expect(changes).toEqual([{ kind: "connections", retired: false }]);
  });

  test("a late answer never replaces a newer one", async () => {
    const { search, asked } = setUp();
    search.ask(QUERY);
    search.ask({ ...QUERY, wall: { date: "2026-11-26", time: "15:00" } });
    expect(asked[0].signal?.aborted).toBe(true);
    await asked[1].answer([LATER]);
    await asked[0].answer([FIRST]);
    expect(search.state.connections).toEqual([LATER]);
  });

  test("an empty answer is no connection, with the regional choice it was asked with", async () => {
    const { search, asked } = setUp();
    search.ask({ ...QUERY, regionalOnly: true });
    expect(asked[0].regionalOnly).toBe(true);
    await asked[0].answer([]);
    expect(search.state.connections).toBeNull();
    expect(search.state.failure?.failure).toEqual({ kind: "nothing_found", planning: "transit", regionalOnly: true });
  });

  test("a refusal keeps its kind; anything else is unexpected", async () => {
    const { search, asked } = setUp();
    search.ask(QUERY);
    await asked[0].refuse(new ServiceError({ kind: "outside_schedule", days: null }));
    expect(search.state.failure?.failure).toEqual({ kind: "outside_schedule", days: null });
    search.ask(QUERY);
    await asked[1].refuse(new TypeError("broken"));
    expect(search.state.failure?.failure).toEqual({ kind: "unexpected", task: "connections" });
  });

  test("clearing drops everything and the answers still on their way", async () => {
    const { search, asked, changes } = setUp();
    search.ask(QUERY);
    search.clear();
    await asked[0].answer([FIRST]);
    expect(search.state.connections).toBeNull();
    expect(search.state.loading).toBe(false);
    expect(changes).toEqual([]);
  });
});

describe("Bike & Ride and the rental bicycle", () => {
  async function listed(connections = [FIRST]) {
    const setup = setUp();
    setup.search.ask(QUERY);
    await setup.asked[0].answer(connections);
    return setup;
  }

  test("are asked once, after the connections, for the same query", async () => {
    const { search, by } = setUp();
    expect(search.suggest(true)).toBe(false);
    search.ask(QUERY);
    expect(search.suggest(true)).toBe(false);
    expect(by("park")).toHaveLength(0);
  });

  test("a faster one is shown, a quiet stand-in while it is asked", async () => {
    const { search, by, changes } = await listed();
    expect(search.suggest(true)).toBe(true);
    expect(search.suggest(true)).toBe(false);
    expect(by("park")).toHaveLength(1);
    expect(by("rental")).toHaveLength(1);
    expect(by("park")[0]).toMatchObject({ start: ZOO, destination: DOM, at: QUERY.wall, arriveBy: false, regionalOnly: false });
    expect(search.state).toMatchObject({ askingBikeAndRide: true, askingRental: true, bikeAndRide: null });
    await by("park")[0].answer([QUICK]);
    expect(search.state).toMatchObject({ askingBikeAndRide: false, askingRental: true, bikeAndRide: QUICK });
    await by("rental")[0].answer([RENTAL]);
    expect(search.state).toMatchObject({ askingRental: false, rental: RENTAL });
    expect(changes.slice(1)).toEqual([
      { kind: "suggestions", retired: false },
      { kind: "suggestions", retired: false },
    ]);
  });

  test("the rental bicycle only where the service plans with it", async () => {
    const { search, by } = await listed();
    search.suggest(false);
    expect(by("park")).toHaveLength(1);
    expect(by("rental")).toHaveLength(0);
    expect(search.state.askingRental).toBe(false);
  });

  test("one not faster than every connection, or refused, is left out", async () => {
    const { search, by } = await listed([FIRST]);
    search.suggest(true);
    // 14:04 – 14:57: as long as FIRST.
    await by("park")[0].answer([connection([leg("BICYCLE", 4, 26, { to: HBF }), ...FIRST.legs.slice(3)])]);
    await by("rental")[0].refuse(new ServiceError({ kind: "rate_limited", retryAfter: "5" }));
    expect(search.state).toMatchObject({ bikeAndRide: null, rental: null, askingBikeAndRide: false, askingRental: false, failure: null });
  });
});

describe("earlier and later connections", () => {
  async function listed(connections: Connection[]) {
    const setup = setUp();
    setup.search.ask(QUERY);
    await setup.asked[0].answer(connections);
    return setup;
  }

  test("later ones leave from a minute after the last shown departure, and join the list in order", async () => {
    const { search, onFoot, changes } = await listed([FIRST, THIRD]);
    expect(search.more("later")).toBe(true);
    expect(search.state.paging).toBe("later");
    expect(search.more("earlier")).toBe(false);
    expect(onFoot()[1]).toMatchObject({ at: { date: "2026-11-26", time: "14:25" }, arriveBy: false, access: "walk" });
    await onFoot()[1].answer([THIRD, LATER]);
    expect(search.state).toMatchObject({ paging: null, pageNotice: null, connections: [FIRST, THIRD, LATER] });
    expect(changes.at(-1)).toEqual({ kind: "page", retired: false });
  });

  test("earlier ones arrive by a minute before the first shown arrival; none new says so", async () => {
    const { search, onFoot } = await listed([FIRST, THIRD]);
    search.more("earlier");
    expect(onFoot()[1]).toMatchObject({ at: { date: "2026-11-26", time: "14:56" }, arriveBy: true });
    await onFoot()[1].answer([FIRST]);
    expect(search.state.connections).toEqual([FIRST, THIRD]);
    expect(search.state.pageNotice).toEqual({ direction: "earlier", text: "Keine früheren Verbindungen gefunden." });
  });

  test("no connection there is no failure; another refusal says what it is", async () => {
    const { search, onFoot } = await listed([FIRST]);
    search.more("later");
    await onFoot()[1].refuse(new ServiceError({ kind: "nothing_found", planning: "transit", regionalOnly: false }));
    expect(search.state.pageNotice).toEqual({ direction: "later", text: "Keine späteren Verbindungen gefunden." });
    search.more("later");
    expect(search.state.pageNotice).toBeNull();
    await onFoot()[2].refuse(new ServiceError({ kind: "unreachable", service: "transit" }));
    expect(search.state.pageNotice).toEqual({
      direction: "later",
      text: "Keine Verbindung zum eigenen ÖPNV-Dienst. Prüfe die Internetverbindung und versuche es erneut.",
    });
    expect(search.state.connections).toEqual([FIRST]);
  });

  test("a faster later connection retires the open suggestion, and pages are asked for on foot", async () => {
    const { search, onFoot, by, changes } = await listed([FIRST]);
    search.suggest(false);
    await by("park")[0].answer([QUICK]);
    search.open(QUICK);
    search.more("later");
    expect(onFoot()[1].access).toBe("walk");
    const QUICKER = connection([ride("RE 9", FLORA, BONN, 30, 70)]);
    await onFoot()[1].answer([QUICKER]);
    expect(search.state).toMatchObject({ connections: [FIRST, QUICKER], bikeAndRide: null, open: null });
    expect(changes.at(-1)).toEqual({ kind: "page", retired: true });
    expect(by("park")).toHaveLength(1);
  });

  test("a new question drops a page still on its way", async () => {
    const { search, onFoot, asked } = await listed([FIRST]);
    search.more("later");
    search.ask(QUERY);
    await onFoot()[1].answer([LATER]);
    expect(search.state).toMatchObject({ connections: null, paging: null, loading: true });
    await asked[2].answer([THIRD]);
    expect(search.state.connections).toEqual([THIRD]);
  });
});

describe("live state of the open trip", () => {
  async function opened(trip = FIRST, visible = true) {
    const setup = setUp(visible);
    setup.search.ask(QUERY);
    await setup.asked[0].answer([trip]);
    setup.search.open(trip);
    return setup;
  }

  test("is asked for once a minute while the trip is open", async () => {
    const { search, timers } = await opened();
    expect(timers).toHaveLength(1);
    expect(timers[0]).toMatchObject({ ms: LIVE_REFRESH_MS, stopped: false });
    expect(LIVE_REFRESH_MS).toBe(60_000);
    search.close();
    expect(timers[0].stopped).toBe(true);
    search.open(FIRST);
    search.clear();
    expect(timers[1].stopped).toBe(true);
  });

  test("asks for its rides and moves the times by the new delays; the walk after a ride starts when it arrives", async () => {
    const { search, tripsAsked, timers, changes } = await opened();
    timers[0].run();
    expect(tripsAsked).toHaveLength(1);
    expect(tripsAsked[0].refs).toEqual([
      { trip: "trip-18-8", serviceDate: "2026-11-26", from: FLORA.id, to: HBF.id },
      { trip: "trip-RE5-28", serviceDate: "2026-11-26", from: HBF.id, to: BONN.id },
    ]);
    await tripsAsked[0].answer([
      { cancelled: false, departureDelay: 60, arrivalDelay: 300 },
      { cancelled: false, departureDelay: 240, arrivalDelay: 240 },
    ]);
    const updated = search.state.open!;
    // Tram: 14:08 + 1 Min., 14:20 − 2 + 5 Min.; the walk after it moves along, RE 5 and the walk after it by 4 Min.
    expect(updated.legs.map((it) => [(it.departure - NOW) / 60_000, (it.arrival - NOW) / 60_000])).toEqual([
      [4, 8],
      [9, 23],
      [25, 28],
      [32, 56],
      [56, 61],
    ]);
    expect(updated.legs[1]).toMatchObject({ departureDelay: 60, arrivalDelay: 300 });
    expect([updated.departure, updated.arrival]).toEqual([at(4), at(61)]);
    // The list shows the same connection with its new times.
    expect(search.state.connections).toEqual([updated]);
    expect(changes.at(-1)).toEqual({ kind: "live", retired: false });
    // The connection that was answered stays as it was.
    expect(FIRST.arrival).toBe(at(57));
  });

  test("the marked connection gives way to the first that runs once it is cancelled, and stays through pages", async () => {
    const { search, onFoot, asked, tripsAsked } = setUp();
    search.ask(QUERY);
    await asked[0].answer([FIRST, THIRD]);
    search.more("earlier");
    await onFoot()[1].answer([connection([leg("WALK", -6, 0), ride("12", FLORA, BONN, 0, 48)])]);
    expect(search.state.connections).toHaveLength(3);
    expect(search.state.preview).toBe(FIRST);
    search.open(FIRST);
    void search.tick();
    await tripsAsked[0].answer([
      { cancelled: true, departureDelay: null, arrivalDelay: null },
      { cancelled: false, departureDelay: null, arrivalDelay: null },
    ]);
    expect(search.state.preview).toBe(search.state.connections![0]);
  });

  test("a page brings the marked connection when none on the first ran", async () => {
    const { search, onFoot, asked } = setUp();
    const gone = connection([ride("16", FLORA, BONN, 18, 60, { cancelled: true })]);
    search.ask(QUERY);
    await asked[0].answer([gone]);
    expect(search.state.preview).toBeNull();
    search.more("later");
    await onFoot()[1].answer([LATER]);
    expect(search.state.preview).toBe(LATER);
  });

  test("an open suggestion whose ride turns out cancelled is withdrawn", async () => {
    const setup = setUp();
    setup.search.ask(QUERY);
    await setup.asked[0].answer([FIRST]);
    setup.search.suggest(false);
    await setup.by("park")[0].answer([QUICK]);
    setup.search.open(QUICK);
    void setup.search.tick();
    await setup.tripsAsked[0].answer([{ cancelled: true, departureDelay: null, arrivalDelay: null }]);
    expect(setup.search.state).toMatchObject({ open: null, bikeAndRide: null });
    // The connection on foot takes the same train.
    expect(liveSummary(setup.search.state.connections![0], NOW)).toBe("Fällt aus: RE 5");
    expect(setup.changes.at(-1)).toEqual({ kind: "live", retired: true });
    expect(setup.timers[0].stopped).toBe(true);
  });

  test("is not asked for while the page is hidden, without a ride or once the trip has arrived", async () => {
    for (const { trip, visible } of [
      { trip: FIRST, visible: false },
      { trip: { ...FIRST, arrival: NOW - 1 }, visible: true },
      { trip: connection([leg("WALK", 4, 30)]), visible: true },
    ]) {
      const { search, tripsAsked } = await opened(trip, visible);
      await search.tick();
      expect(tripsAsked).toHaveLength(0);
    }
  });

  test("a failed refresh, or one for a trip closed meanwhile, keeps what is shown", async () => {
    const { search, tripsAsked } = await opened();
    void search.tick();
    await tripsAsked[0].refuse();
    expect(search.state.open).toBe(FIRST);
    void search.tick();
    search.close();
    await tripsAsked[1].answer([
      { cancelled: true, departureDelay: null, arrivalDelay: null },
      { cancelled: false, departureDelay: null, arrivalDelay: null },
    ]);
    expect(search.state.connections).toEqual([FIRST]);
  });
});

describe("live states as time passes", () => {
  const ON_TIME: TripStatus = { cancelled: false, departureDelay: 0, arrivalDelay: 0 };
  const late = (seconds: number): TripStatus => ({ cancelled: false, departureDelay: seconds, arrivalDelay: seconds });
  const GONE: TripStatus = { cancelled: true, departureDelay: null, arrivalDelay: null };
  const UNTOLD: TripStatus = { cancelled: false, departureDelay: null, arrivalDelay: null };
  const MINUTE = 60_000;
  type Told = (TripStatus | null)[] | null | Failure;

  beforeEach(() => {
    vi.useFakeTimers({ now: NOW });
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  /** The search on the browser's own clock and timers, which the test moves; [service] tells the states of the rides asked for. */
  async function listed(connections: Connection[], service: (refs: TripRef[]) => Told, suggested: Connection[] = []) {
    const page = { visible: true };
    const asked: { at: number; trips: string[] }[] = [];
    const changes: TransitChange[] = [];
    const search = new TransitSearch(
      {
        transit: async (_start, _destination, _at, _arriveBy, access) => (access === "walk" ? connections : suggested),
        trips: async (refs) => {
          asked.push({ at: (Date.now() - NOW) / MINUTE, trips: refs.map((ref) => ref.trip) });
          const told = service(refs);
          if (told !== null && !Array.isArray(told)) throw new ServiceError(told);
          return told;
        },
      },
      { ...browserClock, visible: () => page.visible },
      (change) => changes.push(change),
    );
    search.ask(QUERY);
    await vi.advanceTimersByTimeAsync(0);
    return { search, page, asked, changes };
  }
  const minutes = (count: number) => vi.advanceTimersByTimeAsync(count * MINUTE);
  const down: Failure = { kind: "unavailable", service: "transit" };
  /** [count] rides of ten minutes each, one after the other from 14:10. */
  const long = (count: number, extra: (index: number) => Partial<Leg> = () => ({})) =>
    connection(Array.from({ length: count }, (_, i) => ride(`L${i}`, FLORA, BONN, 10 + i * 10, 20 + i * 10, extra(i))));
  const names = (from: number, to: number) => Array.from({ length: to - from }, (_, i) => `trip-L${from + i}-${10 + (from + i) * 10}`);

  test("every ride is asked for in groups of six, a cancelled one too, and one that runs again is shown so", async () => {
    const trip = long(8, (i) => (i === 7 ? { cancelled: true } : {}));
    const { search, asked } = await listed([trip], (refs) => refs.map(() => ON_TIME));
    search.open(trip);
    await minutes(1);
    expect(asked).toEqual([
      { at: 1, trips: names(0, 6) },
      { at: 1, trips: names(6, 8) },
    ]);
    expect(search.state.open?.legs.map((it) => [it.cancelled, it.departureDelay])).toEqual(Array(8).fill([false, 0]));
  });

  test("the current ride and those ahead come first, those already over last", async () => {
    const trip = long(8);
    const { search, asked } = await listed([trip], (refs) => refs.map(() => ON_TIME));
    search.open(trip);
    await minutes(35);
    // 14:35: the rides until 14:20 and 14:30 are over, the third runs until 14:40.
    expect(asked.slice(-2)).toEqual([
      { at: 35, trips: names(2, 8) },
      { at: 35, trips: names(0, 2) },
    ]);
  });

  test("a group that fails leaves the next one alone; a service out of reach is not asked again before the next minute", async () => {
    const trip = long(8);
    let failure: Failure = down;
    const { search, asked } = await listed([trip], (refs) => (refs.length === 6 ? failure : refs.map(() => late(120))));
    search.open(trip);
    await minutes(1);
    expect(asked).toHaveLength(2);
    expect(search.state.open?.legs.map((it) => it.departureDelay)).toEqual([null, null, null, null, null, null, 120, 120]);
    for (failure of [
      { kind: "unreachable", service: "transit" },
      { kind: "timed_out", service: "transit" },
      { kind: "rate_limited", retryAfter: "10" },
      { kind: "maintenance" },
    ] satisfies Failure[]) {
      const before = asked.length;
      await minutes(1);
      expect(asked).toHaveLength(before + 1);
    }
  });

  test("without fresh data for five minutes a delay goes back to the timetable, and comes back by itself", async () => {
    let told: Told = down;
    const { search, changes } = await listed([FIRST], () => told);
    search.open(FIRST);
    await vi.advanceTimersByTimeAsync(LIVE_MAX_AGE_MS - 1);
    expect(search.state.open).toBe(FIRST);
    expect(punctuality(search.state.open!)?.text).toBe("+2\u00A0Min.");

    await vi.advanceTimersByTimeAsync(1);
    const planned = search.state.open!;
    expect(planned.live).toBe(false);
    expect(notKnown(planned)).toBe(true);
    // The tram two minutes late at Köln Hbf arrives as planned again, and the walk after it starts then.
    expect(planned.legs[1]).toMatchObject({ arrival: at(18), departureDelay: null, arrivalDelay: null });
    expect(planned.legs[2].departure).toBe(at(20));
    expect(changes.at(-1)).toEqual({ kind: "live", retired: false });

    told = [late(180), ON_TIME];
    await minutes(1);
    expect(search.state.open).toMatchObject({ live: true });
    expect(punctuality(search.state.open!)?.text).toBe("+3\u00A0Min.");
    expect(search.latest(FIRST)).toBe(search.state.open);
  });

  /** Planned 14:18 – 15:00. */
  const cancelledTrip = (live = true) =>
    connection([leg("WALK", 14, 18, { to: FLORA }), ride("16", FLORA, BONN, 18, 60, { cancelled: live })], live);

  test("a cancellation without fresh data stays, marked with when it was last told, until the ride would be over", async () => {
    const trip = cancelledTrip();
    let told: Told = [GONE];
    const { search, changes } = await listed([trip], () => told);
    search.open(trip);
    await minutes(2);
    told = down;
    await minutes(4.9);
    expect(liveSummary(search.state.open!, NOW)).toBe("Fällt aus");
    // Told last at 14:02 (13:02 UTC), and it keeps that time however long the data are away.
    await minutes(0.1);
    expect(liveSummary(search.state.open!, NOW)).toBe("Fällt aus (Stand\u00A014:02)");
    expect(changes.at(-1)).toEqual({ kind: "live", retired: false });
    await minutes(50);
    expect(liveSummary(search.state.open!, NOW)).toBe("Fällt aus (Stand\u00A014:02)");
    expect(search.state.preview).toBeNull();
    // 15:00, its planned arrival.
    await minutes(3);
    expect(liveSummary(search.state.open!, NOW)).toBeNull();
    expect(notKnown(search.state.open!)).toBe(true);
  });

  test("a service that says its data are not fresh does not take a cancellation back; a fresh answer without it does at once", async () => {
    const trip = cancelledTrip();
    let told: Told = [null];
    const { search } = await listed([trip], () => told);
    search.open(trip);
    await minutes(10);
    expect(liveSummary(search.state.open!, NOW)).toBe("Fällt aus (Stand\u00A014:00)");
    told = [UNTOLD];
    await minutes(1);
    expect(liveSummary(search.state.open!, NOW)).toBeNull();
    expect(search.state.open?.legs[1]).toMatchObject({ cancelled: false, lastKnown: undefined });
    expect(search.state.preview).toBe(search.state.open);
  });

  test("a cancellation told again is a fresh one, without a time beside it", async () => {
    const trip = cancelledTrip();
    let told: Told = down;
    const { search } = await listed([trip], () => told);
    search.open(trip);
    await minutes(6);
    told = [GONE];
    await minutes(1);
    expect(liveSummary(search.state.open!, NOW)).toBe("Fällt aus");
  });

  test("the other rides of a cancelled connection go back to the timetable, only the cancelled one is marked", async () => {
    const trip = connection([
      ride("18", FLORA, HBF, 8, 20, { departureDelay: 120, arrivalDelay: 120 }),
      ride("RE 5", HBF, BONN, 28, 52, { cancelled: true }),
    ]);
    const { search } = await listed([trip], () => down);
    await minutes(5);
    const [aged] = search.state.connections!;
    expect(liveSummary(aged, NOW)).toBe("Fällt aus: RE 5 (Stand\u00A014:00)");
    expect(aged.legs.map((it) => [it.arrival, it.arrivalDelay, it.lastKnown])).toEqual([
      [at(18), null, undefined],
      [at(52), null, NOW],
    ]);
  });

  test("a new search without fresh data still knows the cancellation; one with fresh data takes it back", async () => {
    const answers = [cancelledTrip()];
    const { search } = await listed(answers, () => down);
    await minutes(5);
    const again = async (answer: Connection) => {
      answers[0] = answer;
      search.ask(QUERY);
      await minutes(0);
      return search.state.connections![0];
    };
    const planned = await again(cancelledTrip(false));
    expect(planned.live).toBe(false);
    expect(liveSummary(planned, NOW)).toBe("Fällt aus (Stand\u00A014:00)");
    expect(search.state.preview).toBeNull();
    const fresh = connection([leg("WALK", 14, 18, { to: FLORA }), ride("16", FLORA, BONN, 18, 60)]);
    expect(liveSummary(await again(fresh), NOW)).toBeNull();
    // Taken back it stays so, also without data.
    expect(liveSummary(await again(cancelledTrip(false)), NOW)).toBeNull();
  });

  test("a new search answered without fresh data still shows as live what was told within the five minutes", async () => {
    const answers = [cancelledTrip()];
    const { search } = await listed(answers, () => down);
    await minutes(3);
    answers[0] = cancelledTrip(false);
    search.ask(QUERY);
    await minutes(0);
    expect(search.state.connections![0].live).toBe(true);
    expect(liveSummary(search.state.connections![0], NOW)).toBe("Fällt aus");
    await minutes(2);
    expect(liveSummary(search.state.connections![0], NOW)).toBe("Fällt aus (Stand\u00A014:00)");
  });

  test("a fresh page that names the ride as running takes the last known cancellation off the listed one", async () => {
    const answers = [cancelledTrip()];
    const { search } = await listed(answers, () => down);
    await minutes(6);
    expect(liveSummary(search.state.connections![0], NOW)).toContain("Stand");
    answers[0] = connection([leg("WALK", 14, 18, { to: FLORA }), ride("16", FLORA, BONN, 18, 60)]);
    search.more("later");
    await minutes(0);
    expect(search.state.connections).toHaveLength(1);
    expect(liveSummary(search.state.connections![0], NOW)).toBeNull();
  });

  /** Tram 16 as in [cancelledTrip], running by fresh data. */
  const running = () => connection([leg("WALK", 14, 18, { to: FLORA }), ride("16", FLORA, BONN, 18, 60)]);

  test("a fresh page within the five minutes takes a listed cancellation back at once, and for good", async () => {
    const answers = [cancelledTrip()];
    const { search } = await listed(answers, () => down);
    await minutes(2);
    answers[0] = running();
    search.more("later");
    await minutes(0);
    expect(liveSummary(search.state.connections![0], NOW)).toBeNull();
    expect(search.state.preview).toBe(search.state.connections![0]);
    await minutes(10);
    expect(liveSummary(search.state.connections![0], NOW)).toBeNull();
  });

  test("what the open trip learns of a ride holds for every listed connection with it", async () => {
    // Tram 16 again, by another way to the stop.
    const other = connection([leg("WALK", 10, 18, { to: FLORA }), ...cancelledTrip().legs.slice(1), leg("WALK", 60, 65)]);
    let told: Told = [ON_TIME];
    const { search } = await listed([cancelledTrip(), other], () => told);
    search.open(search.state.connections![0]);
    await minutes(1);
    expect(search.state.connections!.map((it) => liveSummary(it, NOW))).toEqual(["Live: pünktlich", "Live: pünktlich"]);
    told = [GONE];
    await minutes(1);
    search.close();
    expect(search.state.connections!.map((it) => liveSummary(it, NOW))).toEqual(["Fällt aus", "Fällt aus"]);
    await minutes(5);
    expect(search.state.connections!.map((it) => liveSummary(it, NOW))).toEqual(Array(2).fill("Fällt aus (Stand\u00A014:02)"));
  });

  test("a cancellation learned in the open trip withdraws Bike & Ride and the rental bicycle on the same ride", async () => {
    const slow = connection([ride("S 23", FLORA, BONN, 28, 100)]);
    const { search } = await listed([FIRST, slow], () => [ON_TIME, GONE], [QUICK, RENTAL]);
    search.suggest(true);
    await minutes(0);
    expect(search.state).toMatchObject({ bikeAndRide: QUICK, rental: RENTAL });
    search.open(FIRST);
    await minutes(1);
    search.close();
    expect(liveSummary(search.state.connections![0], NOW)).toBe("Fällt aus: RE 5");
    expect(search.state).toMatchObject({ bikeAndRide: null, rental: null });
    // Not offered again once RE 5 would be over.
    await minutes(60);
    expect(search.state).toMatchObject({ bikeAndRide: null, rental: null });
  });

  test("a suggestion's answer that cancels a ride of the open trip shows there at once", async () => {
    const gone = connection([QUICK.legs[0], { ...QUICK.legs[1], cancelled: true }]);
    const { search, changes } = await listed([FIRST], () => down, [gone]);
    search.suggest(false);
    search.open(FIRST);
    await minutes(0);
    expect(liveSummary(search.state.open!, NOW)).toBe("Fällt aus: RE 5");
    expect(changes.at(-1)).toEqual({ kind: "live", retired: false });
  });

  test("a device clock set back neither keeps old states live nor stops the asking", async () => {
    const { search, asked } = await listed([FIRST], () => down);
    await minutes(1);
    vi.setSystemTime(NOW - 60 * MINUTE);
    await minutes(4);
    expect(notKnown(search.state.connections![0])).toBe(true);
    search.open(search.state.connections![0]);
    await minutes(0);
    expect(asked).toHaveLength(1);
    vi.setSystemTime(NOW - 120 * MINUTE);
    search.close();
    await minutes(1);
    search.open(search.state.connections![0]);
    await minutes(0);
    expect(asked).toHaveLength(2);
  });

  test("states grow old while the computer sleeps", async () => {
    const { search } = await listed([FIRST], () => down);
    // Timers and the time since the page was loaded may stand still meanwhile.
    vi.setSystemTime(NOW + 60 * MINUTE);
    search.resume();
    expect(notKnown(search.state.connections![0])).toBe(true);
  });

  test("a service without fresh data is asked for no further group before the next minute", async () => {
    const trip = long(8);
    const { search, asked } = await listed([trip], () => null);
    search.open(trip);
    await minutes(1);
    expect(asked).toHaveLength(1);
    await minutes(1);
    expect(asked).toHaveLength(2);
  });

  test("the notes speak of what is on screen: the open trip, or the list with its suggestions", async () => {
    const planned = connection([ride("S 23", FLORA, BONN, 28, 90)], false);
    const { search } = await listed([planned], () => down, [QUICK]);
    expect(onScreen(search.state)).toEqual([planned]);
    search.suggest(false);
    await minutes(0);
    expect(onScreen(search.state)).toEqual([planned, QUICK]);
    search.open(planned);
    expect(onScreen(search.state)).toEqual([planned]);
    search.clear();
    expect(onScreen(search.state)).toBeNull();
  });

  test("each ride ages by itself: the one told goes on, the other is not known", async () => {
    const { search } = await listed([FIRST], () => [late(120), null]);
    search.open(FIRST);
    // Past the refresh that falls into the same moment.
    await minutes(5.1);
    expect(search.state.open?.live).toBe(true);
    expect(search.state.open?.legs.map((it) => it.arrivalDelay)).toEqual([null, 120, null, null, null]);
    expect(punctuality(search.state.open!)).toEqual({ text: "+2\u00A0Min.", late: true, partly: " (nicht für alle Fahrten)" });
  });

  test("a fresh answer that knows nothing of a ride takes its delay away at once", async () => {
    const { search } = await listed([FIRST], () => [UNTOLD, UNTOLD]);
    search.open(FIRST);
    await minutes(1);
    expect(search.state.open?.live).toBe(true);
    expect(notKnown(search.state.open!)).toBe(true);
  });

  test("an unchanged answer keeps the delay fresh without drawing anything anew", async () => {
    const trip = connection([ride("18", FLORA, BONN, 8, 50, { departureDelay: 60, arrivalDelay: 60 })]);
    const { search, changes } = await listed([trip], () => [late(60)]);
    search.open(trip);
    await minutes(20);
    expect(search.state.open).toBe(trip);
    expect(changes.map((change) => change.kind)).toEqual(["connections"]);
  });

  test("a late trip is asked for until it really arrives, also while its delay is not known", async () => {
    // Planned 14:08 – 14:20, 30 minutes late.
    const trip = connection([ride("18", FLORA, BONN, 38, 50, { departureDelay: 1800, arrivalDelay: 1800 })]);
    let told: Told = down;
    const { search, asked } = await listed([trip], () => told);
    search.open(trip);
    await minutes(25);
    expect(search.state.open?.arrival).toBe(at(20));
    told = [late(1800)];
    await minutes(1);
    expect(search.state.open?.arrival).toBe(at(50));
    await minutes(60);
    expect(asked.at(-1)?.at).toBe(50);
  });

  test("a connection planned without live data gets them once the service has some", async () => {
    const trip = connection([ride("18", FLORA, BONN, 8, 50)], false);
    let told: Told = [null];
    const { search } = await listed([trip], () => told);
    search.open(trip);
    await minutes(3);
    expect(search.state.open).toBe(trip);
    told = [ON_TIME];
    await minutes(1);
    expect(search.state.open?.live).toBe(true);
    expect(punctuality(search.state.open!)?.text).toBe("pünktlich");
  });

  test("the list ages without a request; the trip opened from it is asked for at once", async () => {
    const { search, asked, changes } = await listed([FIRST, THIRD], () => [ON_TIME, ON_TIME]);
    await minutes(5);
    expect(asked).toEqual([]);
    expect(search.state.connections?.map((it) => it.live)).toEqual([false, false]);
    expect(changes.at(-1)).toEqual({ kind: "live", retired: false });
    search.open(search.latest(FIRST));
    await minutes(0);
    expect(asked).toHaveLength(1);
    expect(punctuality(search.state.open!)?.text).toBe("pünktlich");
    // Opened again right away it was asked for just now.
    const open = search.state.open!;
    search.close();
    search.open(open);
    await minutes(0);
    expect(asked).toHaveLength(1);
  });

  test("behind an open trip the list stays as it was and ages when the trip closes", async () => {
    const other = connection([ride("5", FLORA, BONN, 20, 60, { departureDelay: 60, arrivalDelay: 60 })]);
    const { search } = await listed([FIRST, other], () => [ON_TIME, ON_TIME]);
    search.open(FIRST);
    await minutes(6);
    expect(search.state.connections?.[1]).toBe(other);
    search.close();
    expect(notKnown(search.state.connections![1])).toBe(true);
    expect(punctuality(search.state.connections![0])?.text).toBe("pünktlich");
  });

  test("a hidden page asks nothing; back on screen old states go and the trip is asked for once, then every minute", async () => {
    let told: Told = down;
    const { search, page, asked, changes } = await listed([FIRST], () => told);
    search.open(FIRST);
    page.visible = false;
    await minutes(7.5);
    expect(asked).toEqual([]);
    told = [late(240), late(240)];
    page.visible = true;
    search.resume();
    await minutes(0);
    expect(asked.map(({ at }) => at)).toEqual([7.5]);
    expect(punctuality(search.state.open!)?.text).toBe("+4\u00A0Min.");
    expect(changes.at(-1)?.kind).toBe("live");
    // Looking away and back within the minute asks nothing more.
    search.resume();
    await minutes(1);
    expect(asked.map(({ at }) => at)).toEqual([7.5, 8.5]);
  });

  test("an open page asks once a minute for up to six rides, twice for up to twelve, and never for the list", async () => {
    for (const [rides, perMinute] of [
      [2, 1],
      [6, 1],
      [7, 2],
      [12, 2],
    ]) {
      const trip = long(rides);
      const { search, asked } = await listed([trip], (refs) => refs.map(() => ON_TIME));
      await minutes(0.5);
      search.open(trip);
      await minutes(10);
      expect(asked).toHaveLength(10 * perMinute);
      search.close();
      await minutes(10);
      expect(asked).toHaveLength(10 * perMinute);
      search.clear();
      vi.setSystemTime(NOW);
    }
  });

  test("a page asked for while states grow old joins the list as it is then", async () => {
    let answerPage: (page: Connection[]) => void = () => {};
    let calls = 0;
    const search = new TransitSearch(
      {
        transit: () => (++calls === 1 ? Promise.resolve([FIRST]) : new Promise((resolve) => (answerPage = resolve))),
        trips: async () => [],
      },
      { ...browserClock, visible: () => true },
      () => {},
    );
    search.ask(QUERY);
    await minutes(4.9);
    search.more("later");
    await minutes(0.2);
    answerPage([LATER]);
    await minutes(0);
    expect(search.state.connections).toEqual([search.latest(FIRST), LATER]);
    expect(notKnown(search.state.connections![0])).toBe(true);
  });
});

describe("the rental bicycle once the status names it", () => {
  test("is asked for later, Bike & Ride not again", async () => {
    const { search, by, asked } = setUp();
    search.ask(QUERY);
    await asked[0].answer([FIRST]);
    expect(search.suggest(false)).toBe(true);
    expect(search.suggest(false)).toBe(false);
    expect(search.suggest(true)).toBe(true);
    expect(search.suggest(true)).toBe(false);
    expect([by("park").length, by("rental").length]).toEqual([1, 1]);
  });
});

describe("withLiveStates", () => {
  test("the way to the first ride never ends after it leaves, and the stops in between move with the departure", () => {
    const stops = [{ name: "Brühl", at: [6.9, 50.83] as [number, number], arrival: at(40) }];
    const trip = connection([
      leg("WALK", 25, 30, { to: FLORA }),
      ride("RE 5", FLORA, BONN, 30, 60, { departureDelay: 300, arrivalDelay: 300, stops }),
    ]);
    const planned = withLiveStates(trip, [{ index: 1, state: { cancelled: false, departureDelay: null, arrivalDelay: null } }]);
    expect(planned.legs.map((it) => [it.departure, it.arrival])).toEqual([
      [at(20), at(25)],
      [at(25), at(55)],
    ]);
    expect(planned.departure).toBe(at(20));
    expect(planned.legs[1].stops[0].arrival).toBe(at(35));
  });

  test("a ride without delays before keeps its planned times plus the new delay", () => {
    const plain = connection([ride("S 23", FLORA, BONN, 28, 70), leg("WALK", 70, 75)]);
    const moved = withLiveStates(plain, [{ index: 0, state: { cancelled: false, departureDelay: -60, arrivalDelay: 120 } }]);
    expect(moved.legs.map((it) => [(it.departure - NOW) / 60_000, (it.arrival - NOW) / 60_000])).toEqual([
      [27, 72],
      [72, 77],
    ]);
    expect(moved.arrival).toBe(at(77));
    expect(plain.legs[1].arrival).toBe(at(75));
  });
});

describe("a cancelled connection in words", () => {
  test("the last known time counts its day from the one the times beside it count from", () => {
    // Asked at 23:55 for a tram at 00:10, told then that it is cancelled.
    const evening = Date.parse("2026-11-26T22:55:00Z");
    const tram = ride("18", FLORA, BONN, 610, 640, { cancelled: true, lastKnown: evening });
    expect(liveSummary(connection([tram], false), evening)).toBe("Fällt aus (Stand\u00A023:55)");
    expect(liveSummary(connection([tram], false), tram.departure)).toBe("Fällt aus (Stand\u00A023:55 (-1))");
  });

  test("no transfer is endangered where the connection does not run anyway", () => {
    const late = ride("18", FLORA, HBF, 18, 30, { departureDelay: 600, arrivalDelay: 600 });
    expect(endangeredConnection(connection([late, ride("RE 5", HBF, BONN, 28, 52)]))?.line).toBe("RE 5");
    for (const lastKnown of [undefined, NOW])
      expect(endangeredConnection(connection([late, ride("RE 5", HBF, BONN, 28, 52, { cancelled: true, lastKnown })]))).toBeNull();
  });
});
