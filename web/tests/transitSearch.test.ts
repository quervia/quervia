import { describe, expect, test } from "vitest";
import type { Access, Connection, Endpoint, Leg, TripRef, TripStatus } from "../src/api";
import { ServiceError } from "../src/failures";
import type { Wall } from "../src/transit";
import { LIVE_REFRESH_MS, type TransitChange, type TransitQuery, TransitSearch, withLiveStates } from "../src/transitSearch";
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
    visible: () => visible,
    every: (ms: number, run: () => void) => {
      const timer = { ms, run, stopped: false };
      timers.push(timer);
      return () => {
        timer.stopped = true;
      };
    },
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
    expect(setup.search.state).toMatchObject({ open: null, bikeAndRide: null, connections: [FIRST] });
    expect(setup.changes.at(-1)).toEqual({ kind: "live", retired: true });
    expect(setup.timers[0].stopped).toBe(true);
  });

  test("is not asked for while the page is hidden, without live data or once the trip has arrived", async () => {
    for (const { trip, visible } of [
      { trip: FIRST, visible: false },
      { trip: { ...FIRST, live: false }, visible: true },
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

describe("withLiveStates", () => {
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
