import { afterEach, describe, expect, test, vi } from "vitest";
import {
  bicycleRoute,
  carRoute,
  type Endpoint,
  type Leg,
  placeAt,
  placeDetails,
  search,
  status,
  transit,
  tripRef,
  trips,
  walkRoute,
} from "../src/api";
import { type Failure, ServiceError } from "../src/failures";
import { HEIDELBERG } from "./walks";

// The gateway adapter in api.ts without a browser: what goes to the gateway, what the page makes of its answers,
// and which kind of failure each refusal is (failures.test.ts covers the wording). fetch is the only thing replaced.

const KOELN: Endpoint = { lat: 50.943, lon: 6.959, label: "Köln Hbf", station: true };
const BONN: Endpoint = { lat: 50.7323, lon: 7.0966, label: "Bonn, Poppelsdorfer Allee" };
const AT = { date: "2026-12-04", time: "16:00" };

const DEPARTURE = Date.parse("2026-12-04T15:05:00Z");
const ARRIVAL = Date.parse("2026-12-04T15:31:00Z");

/** One ride Köln → Bonn as the gateway sends it. */
function ride(overrides: Record<string, unknown> = {}) {
  return {
    mode: "REGIONAL_RAIL",
    line: "RE 5",
    lineName: "RE5",
    tripName: "RE 10519",
    headsign: "Koblenz Hbf",
    from: { name: "Köln Hbf", platform: "5", id: "de:05315:11201" },
    to: { name: "Bonn Hbf", platform: "1", id: "de:05314:61101" },
    departure: DEPARTURE,
    arrival: ARRIVAL,
    departureDelay: 120,
    arrivalDelay: null,
    meters: 28_400,
    coordinates: [
      [6.959, 50.943],
      [7.0, 50.85],
      [7.097, 50.732],
    ],
    trip: "RE10519-20261204",
    serviceDate: "2026-12-04",
    color: "#ff0000",
    textColor: "#FFFFFF",
    service: "REGIONAL",
    stops: [
      { name: "Köln Süd", at: [6.93, 50.92], arrival: DEPARTURE + 240_000 },
      { name: "Brühl", at: [6.9, 50.83] },
    ],
    ...overrides,
  };
}

function answer(legs: unknown[], extra: Record<string, unknown> = {}) {
  return { schedule: "realtime", connections: [{ departure: DEPARTURE, arrival: ARRIVAL, legs }], ...extra };
}

/** Replaces fetch with one answer and keeps every request the page sends. */
function gateway(status: number, body: unknown, headers: Record<string, string> = {}) {
  const sent: { url: string; body: unknown }[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      sent.push({ url, body: init.body === undefined ? undefined : JSON.parse(String(init.body)) });
      return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", ...headers } });
    }),
  );
  return sent;
}

async function refusal(promise: Promise<unknown>): Promise<ServiceError> {
  const error = await promise.then(
    () => null,
    (e: unknown) => e,
  );
  expect(error).toBeInstanceOf(ServiceError);
  return error as ServiceError;
}

async function failureOf(promise: Promise<unknown>): Promise<Failure> {
  return (await refusal(promise)).failure;
}

const walk = () => transit(KOELN, BONN, AT, false, "walk", false);

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("transit request", () => {
  test("sends both points, the wall-clock time and the chosen options, and nothing about the labels", async () => {
    const sent = gateway(200, answer([ride({ mode: "BICYCLE", stops: [] }), ride()]));
    await transit(KOELN, BONN, AT, true, "park", true);
    expect(sent).toEqual([
      {
        url: "/api/transit",
        body: {
          start: { lat: 50.943, lon: 6.959, station: true },
          destination: { lat: 50.7323, lon: 7.0966 },
          date: "2026-12-04",
          time: "16:00",
          arriveBy: true,
          bicycle: "park",
          regionalOnly: true,
        },
      },
    ]);
  });

  test("on foot and with all trains leaves the bicycle and the regional flag out", async () => {
    const sent = gateway(200, answer([ride()]));
    await transit(BONN, KOELN, AT, false, "walk", false);
    expect(sent[0].body).toEqual({
      start: { lat: 50.7323, lon: 7.0966 },
      destination: { lat: 50.943, lon: 6.959, station: true },
      date: "2026-12-04",
      time: "16:00",
      arriveBy: false,
    });
  });
});

describe("transit answer", () => {
  test("becomes a connection with the ride as the page shows it", async () => {
    gateway(200, answer([ride()]));
    const [connection] = await transit(KOELN, BONN, AT, false, "walk", false);
    expect(connection.live).toBe(true);
    expect(connection.departure).toBe(DEPARTURE);
    expect(connection.arrival).toBe(ARRIVAL);
    expect(connection.legs).toHaveLength(1);
    const leg = connection.legs[0];
    expect(leg).toMatchObject({
      mode: "REGIONAL_RAIL",
      line: "RE 5",
      headsign: "Koblenz Hbf",
      departureDelay: 120,
      arrivalDelay: null,
      cancelled: false,
      from: { name: "Köln Hbf", platform: "5", id: "de:05315:11201" },
      to: { name: "Bonn Hbf", platform: "1", id: "de:05314:61101" },
      color: "#ff0000",
      textColor: "#ffffff",
      service: "REGIONAL",
      rental: null,
      steps: [],
    });
    // A passed stop without its time is left out; the ride is still shown.
    expect(leg.stops).toEqual([{ name: "Köln Süd", at: [6.93, 50.92], arrival: DEPARTURE + 240_000 }]);
  });

  test("planned times only are not live", async () => {
    gateway(200, answer([ride()], { schedule: "planned" }));
    const [connection] = await transit(KOELN, BONN, AT, false, "walk", false);
    expect(connection.live).toBe(false);
  });

  test("one ride that does not hold together refuses the whole answer instead of showing part of it", async () => {
    gateway(200, answer([ride(), ride({ departure: ARRIVAL, arrival: DEPARTURE })]));
    expect(await failureOf(walk())).toEqual({ kind: "invalid_answer", service: "transit" });
    gateway(200, { connections: [{ departure: DEPARTURE, arrival: ARRIVAL, legs: [] }] });
    expect(await failureOf(walk())).toEqual({ kind: "invalid_answer", service: "transit" });
  });

  test("a rental keeps only a plain https link of the operator", async () => {
    const bike = (link: string) => ride({ mode: "BICYCLE", stops: [], rental: { system: "nextbike", pickUp: "Neumarkt", link } });
    gateway(200, answer([bike("https://nextbike.de/de/koeln/")]));
    const [kept] = await transit(KOELN, BONN, AT, false, "rental", false);
    expect(kept.legs[0].rental).toEqual({
      system: "nextbike",
      pickUp: "Neumarkt",
      dropOff: null,
      electric: false,
      link: "https://nextbike.de/de/koeln/",
      returnTo: null,
    });
    for (const link of ["javascript:alert(1)", "http://nextbike.de/", "https://user:pw@nextbike.de/", "https://nextbike.de:8443/"]) {
      gateway(200, answer([bike(link)]));
      const [dropped] = await transit(KOELN, BONN, AT, false, "rental", false);
      expect(dropped.legs[0].rental?.link).toBeNull();
    }
  });

  test("a gateway that ignores the bicycle and answers with walks is no answer to Bike & Ride", async () => {
    gateway(200, answer([ride()]));
    expect(await failureOf(transit(KOELN, BONN, AT, false, "park", false))).toEqual({ kind: "not_offered", what: "bike_and_ride" });
  });
});

describe("transit refusals", () => {
  test("no connection is found nothing, with the regional choice it was asked with", async () => {
    gateway(422, { error: "no_connection" });
    expect(await failureOf(walk())).toEqual({ kind: "nothing_found", planning: "transit", regionalOnly: false });
    expect(await failureOf(transit(KOELN, BONN, AT, false, "walk", true))).toEqual({
      kind: "nothing_found",
      planning: "transit",
      regionalOnly: true,
    });
  });

  test("outside the area names the points and the area", async () => {
    gateway(422, { error: "outside_area", points: ["destination"], area: " Deutschland " });
    expect(await failureOf(walk())).toEqual({ kind: "outside_area", planning: "transit", points: "destination", area: "Deutschland" });
    gateway(422, { error: "outside_area", points: ["start", "destination"], area: "x".repeat(61) });
    expect(await failureOf(walk())).toEqual({ kind: "outside_area", planning: "transit", points: "both", area: null });
  });

  test("outside the area without a point it names is only no connection", async () => {
    gateway(422, { error: "outside_area", points: ["somewhere"] });
    expect(await failureOf(walk())).toEqual({ kind: "nothing_found", planning: "transit", regionalOnly: false });
  });

  test("outside the timetable keeps the loaded days only when they hold together", async () => {
    gateway(422, { error: "outside_schedule", serviceDays: ["2026-12-01", "2026-12-14"] });
    expect(await failureOf(walk())).toEqual({ kind: "outside_schedule", days: ["2026-12-01", "2026-12-14"] });
    for (const serviceDays of [["2026-12-14", "2026-12-01"], ["2026-12-01"], ["1.12.2026", "2026-12-14"], null]) {
      gateway(422, { error: "outside_schedule", serviceDays });
      expect(await failureOf(walk())).toEqual({ kind: "outside_schedule", days: null });
    }
  });

  test("only regional trains or rental bicycles the service does not offer", async () => {
    gateway(422, { error: "regional_unavailable" });
    expect(await failureOf(transit(KOELN, BONN, AT, false, "walk", true))).toEqual({ kind: "not_offered", what: "regional_only" });
    gateway(422, { error: "rental_unavailable" });
    expect(await failureOf(transit(KOELN, BONN, AT, false, "rental", false))).toEqual({ kind: "not_offered", what: "rental" });
  });

  test("Bike & Ride slower than cycling the whole way keeps the way only when it is plausible", async () => {
    const park = () => transit(KOELN, BONN, AT, false, "park", false);
    gateway(422, { error: "cycling_faster", cycling: { seconds: 2700, meters: 24_000 } });
    expect(await failureOf(park())).toEqual({ kind: "cycling_faster", seconds: 2700, meters: 24_000 });
    gateway(422, { error: "cycling_faster", cycling: { seconds: 0, meters: 24_000 } });
    expect(await failureOf(park())).toEqual({ kind: "cycling_faster", seconds: null, meters: null });
    gateway(422, { error: "no_connection" });
    expect(await failureOf(park())).toEqual({ kind: "nothing_found", planning: "park", regionalOnly: false });
  });

  test("maintenance, too many requests, another refusal and no network", async () => {
    gateway(503, { error: "maintenance" });
    expect(await failureOf(walk())).toEqual({ kind: "maintenance" });
    gateway(503, { error: "overloaded" });
    expect(await failureOf(walk())).toEqual({ kind: "unavailable", service: "transit" });
    gateway(429, { error: "rate_limited" }, { "Retry-After": "90" });
    expect(await failureOf(walk())).toEqual({ kind: "rate_limited", retryAfter: "90" });
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        throw new TypeError("Failed to fetch");
      }),
    );
    expect(await failureOf(walk())).toEqual({ kind: "unreachable", service: "transit" });
  });

  test("a request the page gave up on stays an abort, never a failure the person reads", async () => {
    const controller = new AbortController();
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        controller.abort();
        throw new DOMException("aborted", "AbortError");
      }),
    );
    const error = await transit(KOELN, BONN, AT, false, "walk", false, controller.signal).then(
      () => null,
      (e: unknown) => e,
    );
    expect(error).not.toBeInstanceOf(ServiceError);
    expect((error as Error).name).toBe("AbortError");
  });
});

describe("street routes", () => {
  const route = {
    coordinates: [
      [6.959, 50.943],
      [7.097, 50.732],
    ],
    meters: 31_200,
    seconds: 6300,
    steps: [
      { turn: "DEPART", street: " ", at: [6.959, 50.943], meters: 400 },
      { turn: "ROUNDABOUT", street: "Ring", at: [7.0, 50.8], meters: 800, exit: "2", ref: " B 9 " },
      { turn: "FLY", street: "Luft", at: [7.0, 50.8], meters: 1 },
    ],
  };

  test("the car asks with its mode and keeps the turns the page knows", async () => {
    const sent = gateway(200, route);
    const found = await carRoute(KOELN, BONN);
    expect(sent).toEqual([
      { url: "/api/route", body: { start: { lat: 50.943, lon: 6.959 }, destination: { lat: 50.7323, lon: 7.0966 }, mode: "car" } },
    ]);
    expect(found.steps).toEqual([
      { turn: "DEPART", street: null, at: [6.959, 50.943], meters: 400 },
      { turn: "ROUNDABOUT", street: "Ring", at: [7.0, 50.8], meters: 800, exit: "2", ref: "B 9" },
    ]);
  });

  test("walking asks with its mode and keeps which steps are stairs, no other kind of way", async () => {
    const sent = gateway(200, HEIDELBERG);
    const found = await walkRoute(KOELN, BONN);
    expect(sent).toEqual([
      { url: "/api/route", body: { start: { lat: 50.943, lon: 6.959 }, destination: { lat: 50.7323, lon: 7.0966 }, mode: "walk" } },
    ]);
    expect(found).toEqual(HEIDELBERG);
    gateway(200, { ...route, steps: [{ turn: "LEFT", street: null, at: [7.0, 50.8], meters: 5, way: "cycleway" }] });
    expect((await bicycleRoute(KOELN, BONN)).steps).toEqual([{ turn: "LEFT", street: null, at: [7.0, 50.8], meters: 5 }]);
  });

  test("refusals of a walk: too far, no way, outside, a service that does not know the mode", async () => {
    const walk = () => failureOf(walkRoute(KOELN, BONN));
    gateway(422, { error: "too_far" });
    expect(await walk()).toEqual({ kind: "too_far" });
    gateway(422, { error: "no_route" });
    expect(await walk()).toEqual({ kind: "nothing_found", planning: "walk", regionalOnly: false });
    gateway(422, { error: "outside_area", points: ["destination"], area: "Deutschland" });
    expect(await walk()).toEqual({ kind: "outside_area", planning: "walk", points: "destination", area: "Deutschland" });
    gateway(502, { error: "routing_unavailable" });
    expect(await walk()).toEqual({ kind: "unavailable", service: "route" });
    gateway(400, { error: "invalid_request" });
    expect(await walk()).toEqual({ kind: "not_offered", what: "walk" });
    expect(await failureOf(bicycleRoute(KOELN, BONN))).toEqual({ kind: "unavailable", service: "route" });
  });

  test("refusals by mode", async () => {
    gateway(422, { error: "no_route" });
    expect(await failureOf(bicycleRoute(KOELN, BONN))).toEqual({ kind: "nothing_found", planning: "bicycle", regionalOnly: false });
    expect(await failureOf(carRoute(KOELN, BONN))).toEqual({ kind: "nothing_found", planning: "car", regionalOnly: false });
    gateway(422, { error: "no_car" });
    expect(await failureOf(carRoute(KOELN, BONN))).toEqual({ kind: "not_offered", what: "car" });
    gateway(422, { error: "outside_area", points: ["start"] });
    expect(await failureOf(bicycleRoute(KOELN, BONN))).toEqual({ kind: "outside_area", planning: "bicycle", points: "start", area: null });
    gateway(200, { coordinates: [[6.959, 50.943]], meters: 1, seconds: 1 });
    expect(await failureOf(bicycleRoute(KOELN, BONN))).toEqual({ kind: "invalid_answer", service: "route" });
  });
});

describe("search", () => {
  test("sends the text and the place to search near; places without a name or position are left out", async () => {
    const sent = gateway(200, {
      places: [
        {
          name: "Kölner Dom",
          lat: 50.9413,
          lon: 6.9583,
          locality: "Köln",
          category: " ",
          type: "place_of_worship",
          details: { wheelchair: "yes" },
        },
        { name: " ", lat: 50.9, lon: 6.9 },
        { name: "Ohne Lage", lat: "50.9", lon: 6.9 },
      ],
    });
    const places = await search("Dom", { lat: 50.94, lon: 6.96 });
    expect(sent).toEqual([{ url: "/api/search", body: { query: "Dom", near: { lat: 50.94, lon: 6.96 } } }]);
    expect(places).toEqual([
      {
        name: "Kölner Dom",
        lat: 50.9413,
        lon: 6.9583,
        locality: "Köln",
        category: null,
        type: "place_of_worship",
        details: { wheelchair: "yes" },
      },
    ]);
  });

  test("refusals", async () => {
    gateway(400, { error: "bad_query" });
    expect(await failureOf(search("%%%", null))).toEqual({ kind: "query_refused" });
    gateway(400, { error: "bad_place" });
    expect(await failureOf(placeAt("Dom", { lat: 50.94, lon: 6.96 }))).toEqual({ kind: "place_refused" });
    gateway(200, { results: [] });
    expect(await failureOf(search("Dom", null))).toEqual({ kind: "invalid_answer", service: "search" });
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        throw new TypeError("Failed to fetch");
      }),
    );
    expect(await failureOf(search("Dom", null))).toEqual({ kind: "unreachable", service: "search" });
  });
});

describe("live state of rides", () => {
  const ref = { trip: "RE10519", serviceDate: "2026-12-04", from: "a", to: "b" };

  test("one state per ride asked", async () => {
    gateway(200, { trips: [{ cancelled: true, departureDelay: 60, arrivalDelay: null }] });
    expect(await trips([ref])).toEqual([{ cancelled: true, departureDelay: 60, arrivalDelay: null }]);
  });

  test("rides from stops whose DELFI ids hold spaces or # are asked for, ids the gateway refuses are not", () => {
    const leg = (trip: string, from: string) =>
      ({
        trip,
        serviceDate: "2026-12-07",
        from: { name: "Blumenstraße", platform: null, id: from },
        to: { name: "Hauptbahnhof", platform: null, id: "delfi_de:09162:6:2:1" },
      }) as unknown as Leg;
    const trip = "20261207_07:16_delfi_3500953608";
    expect(tripRef(leg(trip, "delfi_de:09162:113:3:BMN 1"))).toEqual({
      trip,
      serviceDate: "2026-12-07",
      from: "delfi_de:09162:113:3:BMN 1",
      to: "delfi_de:09162:6:2:1",
    });
    expect(tripRef(leg(trip, "delfi_de:05112:16032:1:#4"))?.from).toBe("delfi_de:05112:16032:1:#4");
    for (const from of ["a,b", "a\nb", "x".repeat(81)]) expect(tripRef(leg(trip, from))).toBeNull();
    expect(tripRef(leg("a b", "delfi_de:09162:113:3:BMN 1"))).toBeNull();
  });

  test("an answer for fewer rides or with an impossible delay is no answer", async () => {
    gateway(200, { trips: [] });
    expect(await failureOf(trips([ref]))).toEqual({ kind: "invalid_answer", service: "transit" });
    gateway(200, { trips: [{ departureDelay: 90_000 }] });
    expect(await failureOf(trips([ref]))).toEqual({ kind: "invalid_answer", service: "transit" });
  });
});

describe("data status", () => {
  test("states only what the release says", async () => {
    gateway(200, {
      maintenance: false,
      realtime: true,
      release: {
        timetable: { firstDay: "2026-12-01", lastDay: "14.12.2026", feedVersion: " 2026-49 " },
        transitAttribution: "DELFI",
        planningAreas: { transit: "Deutschland", car: null },
        regionalOnly: true,
        rental: { attribution: "nextbike" },
      },
    });
    expect(await status()).toEqual({
      maintenance: false,
      realtime: true,
      firstDay: "2026-12-01",
      lastDay: null,
      feedVersion: "2026-49",
      transitAttribution: "DELFI",
      transitArea: "Deutschland",
      carArea: null,
      walk: false,
      regionalOnly: true,
      rental: true,
      rentalAttribution: "nextbike",
    });
  });

  test("walking only where the release says so in so many words", async () => {
    for (const [walk, offered] of [
      [true, true],
      [false, false],
      ["yes", false],
      [undefined, false],
    ]) {
      gateway(200, { release: { id: "r", walk } });
      expect((await status())?.walk).toBe(offered);
    }
  });

  test("without an answer the page knows nothing", async () => {
    gateway(502, {});
    expect(await status()).toBeNull();
  });
});

describe("place details", () => {
  test("keeps what the app would show", () => {
    expect(
      placeDetails({
        openingHours: " Mo-Fr 08:00-18:00 ",
        phone: "+49 221 123456",
        website: "https://example.org/cafe",
        wheelchair: "limited",
      }),
    ).toEqual({ openingHours: "Mo-Fr 08:00-18:00", phone: "+49 221 123456", website: "https://example.org/cafe", wheelchair: "limited" });
  });

  test("leaves out links that are not http or https, numbers that are no phone numbers and control characters", () => {
    expect(
      placeDetails({ website: "javascript:alert(1)", phone: "call me", openingHours: "24/7\u0007", wheelchair: "maybe" }),
    ).toBeUndefined();
    expect(placeDetails({ website: "https://user:secret@example.org/" })).toBeUndefined();
    expect(placeDetails(null)).toBeUndefined();
  });
});
