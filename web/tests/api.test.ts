import { afterEach, describe, expect, test, vi } from "vitest";
import { MAINTENANCE, NO_CONNECTION, NO_REGIONAL_CONNECTION, ServiceError, placeDetails, transit, type Endpoint } from "../src/api";

// The gateway adapter in api.ts without a browser (#328): what goes to POST /api/transit, what the page makes of the answer,
// and how refusals read. fetch is the only thing replaced; everything behind it runs as on the page.

const KOELN: Endpoint = { lat: 50.9430, lon: 6.9590, label: "Köln Hbf", station: true };
const BONN: Endpoint = { lat: 50.7323, lon: 7.0966, label: "Bonn, Poppelsdorfer Allee" };
const AT = { date: "2026-12-04", time: "16:00" };

const DEPARTURE = Date.parse("2026-12-04T15:05:00Z");
const ARRIVAL = Date.parse("2026-12-04T15:31:00Z");

/** One ride Köln → Bonn as the gateway sends it. */
function ride(overrides: Record<string, unknown> = {}) {
  return {
    mode: "REGIONAL_RAIL", line: "RE 5", lineName: "RE5", tripName: "RE 10519", headsign: "Koblenz Hbf",
    from: { name: "Köln Hbf", platform: "5", id: "de:05315:11201" }, to: { name: "Bonn Hbf", platform: "1", id: "de:05314:61101" },
    departure: DEPARTURE, arrival: ARRIVAL, departureDelay: 120, arrivalDelay: null, meters: 28_400,
    coordinates: [[6.959, 50.943], [7.0, 50.85], [7.097, 50.732]],
    trip: "RE10519-20261204", serviceDate: "2026-12-04", color: "#ff0000", textColor: "#FFFFFF", service: "REGIONAL",
    stops: [{ name: "Köln Süd", at: [6.93, 50.92], arrival: DEPARTURE + 240_000 }, { name: "Brühl", at: [6.9, 50.83] }],
    ...overrides,
  };
}

function answer(legs: unknown[], extra: Record<string, unknown> = {}) {
  return { schedule: "realtime", connections: [{ departure: DEPARTURE, arrival: ARRIVAL, legs }], ...extra };
}

/** Replaces fetch with one answer and keeps every request the page sends. */
function gateway(status: number, body: unknown, headers: Record<string, string> = {}) {
  const sent: { url: string; body: unknown }[] = [];
  vi.stubGlobal("fetch", vi.fn(async (url: string, init: RequestInit) => {
    sent.push({ url, body: JSON.parse(String(init.body)) });
    return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", ...headers } });
  }));
  return sent;
}

async function refusal(promise: Promise<unknown>): Promise<ServiceError> {
  const error = await promise.then(() => null, (e: unknown) => e);
  expect(error).toBeInstanceOf(ServiceError);
  return error as ServiceError;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("transit request", () => {
  test("sends both points, the wall-clock time and the chosen options, and nothing about the labels", async () => {
    const sent = gateway(200, answer([ride({ mode: "BICYCLE", stops: [] }), ride()]));
    await transit(KOELN, BONN, AT, true, "park", true);
    expect(sent).toEqual([{
      url: "/api/transit",
      body: {
        start: { lat: 50.943, lon: 6.959, station: true }, destination: { lat: 50.7323, lon: 7.0966 },
        date: "2026-12-04", time: "16:00", arriveBy: true, bicycle: "park", regionalOnly: true,
      },
    }]);
  });

  test("on foot and with all trains leaves the bicycle and the regional flag out", async () => {
    const sent = gateway(200, answer([ride()]));
    await transit(BONN, KOELN, AT, false, "walk", false);
    expect(sent[0].body).toEqual({
      start: { lat: 50.7323, lon: 7.0966 }, destination: { lat: 50.943, lon: 6.959, station: true },
      date: "2026-12-04", time: "16:00", arriveBy: false,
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
      mode: "REGIONAL_RAIL", line: "RE 5", headsign: "Koblenz Hbf", departureDelay: 120, arrivalDelay: null, cancelled: false,
      from: { name: "Köln Hbf", platform: "5", id: "de:05315:11201" }, to: { name: "Bonn Hbf", platform: "1", id: "de:05314:61101" },
      color: "#ff0000", textColor: "#ffffff", service: "REGIONAL", rental: null, steps: [],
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
    const error = await refusal(transit(KOELN, BONN, AT, false, "walk", false));
    expect(error.message).toBe("Der eigene ÖPNV-Dienst hat keine gültigen Verbindungen geliefert. Bitte erneut versuchen.");
    expect(error.recovery).toBe("retry");
  });

  test("a rental keeps only a plain https link of the operator", async () => {
    const bike = (link: string) => ride({ mode: "BICYCLE", stops: [], rental: { system: "nextbike", pickUp: "Neumarkt", link } });
    gateway(200, answer([bike("https://nextbike.de/de/koeln/")]));
    const [kept] = await transit(KOELN, BONN, AT, false, "rental", false);
    expect(kept.legs[0].rental).toEqual({ system: "nextbike", pickUp: "Neumarkt", dropOff: null, electric: false, link: "https://nextbike.de/de/koeln/", returnTo: null });
    for (const link of ["javascript:alert(1)", "http://nextbike.de/", "https://user:pw@nextbike.de/", "https://nextbike.de:8443/"]) {
      gateway(200, answer([bike(link)]));
      const [dropped] = await transit(KOELN, BONN, AT, false, "rental", false);
      expect(dropped.legs[0].rental?.link).toBeNull();
    }
  });

  test("a gateway that ignores the bicycle and answers with walks is no answer to Bike & Ride", async () => {
    gateway(200, answer([ride()]));
    const error = await refusal(transit(KOELN, BONN, AT, false, "park", false));
    expect(error.message).toBe("Der eigene Dienst plant Rad + ÖPNV noch nicht.");
    expect(error.recovery).toBe("none");
  });
});

describe("transit refusals", () => {
  test("no connection, with and without only regional trains", async () => {
    gateway(422, { error: "no_connection" });
    expect((await refusal(transit(KOELN, BONN, AT, false, "walk", false))).message).toBe(NO_CONNECTION);
    expect((await refusal(transit(KOELN, BONN, AT, false, "walk", true))).message).toBe(NO_REGIONAL_CONNECTION);
  });

  test("outside the area names the point and the area, and sends the user to it", async () => {
    gateway(422, { error: "outside_area", points: ["destination"], area: "Deutschland" });
    const error = await refusal(transit(KOELN, BONN, AT, false, "walk", false));
    expect(error.message).toBe("Das Ziel liegt außerhalb des Gebiets Deutschland, in dem der eigene Dienst bisher ÖPNV planen kann. Ziel im Planungsgebiet suchen oder auf der Karte antippen.");
    expect(error.recovery).toBe("destination");
  });

  test("outside the timetable names the loaded days", async () => {
    gateway(422, { error: "outside_schedule", serviceDays: ["2026-12-01", "2026-12-14"] });
    const error = await refusal(transit(KOELN, BONN, AT, false, "walk", false));
    expect(error.message).toBe("Für diese Zeit liegt kein Sollfahrplan vor. Geladen ist der Fahrplan von Di 01.12.2026 bis Mo 14.12.2026 – bitte eine Zeit in diesem Zeitraum wählen.");
    expect(error.recovery).toBe("time");
  });

  test("maintenance, too many requests and no network each say what to do", async () => {
    gateway(503, { error: "maintenance" });
    expect((await refusal(transit(KOELN, BONN, AT, false, "walk", false))).message).toBe(MAINTENANCE);

    gateway(429, { error: "rate_limited" }, { "Retry-After": "90" });
    expect((await refusal(transit(KOELN, BONN, AT, false, "walk", false))).message).toContain("bitte in 90 Sekunden erneut versuchen");

    vi.stubGlobal("fetch", vi.fn(async () => { throw new TypeError("Failed to fetch"); }));
    const offline = await refusal(transit(KOELN, BONN, AT, false, "walk", false));
    expect(offline.message).toBe("Keine Verbindung zum eigenen ÖPNV-Dienst. Prüfe die Internetverbindung und versuche es erneut.");
    expect(offline.recovery).toBe("retry");
  });
});

describe("place details", () => {
  test("keeps what the app would show", () => {
    expect(placeDetails({ openingHours: " Mo-Fr 08:00-18:00 ", phone: "+49 221 123456", website: "https://example.org/cafe", wheelchair: "limited" }))
      .toEqual({ openingHours: "Mo-Fr 08:00-18:00", phone: "+49 221 123456", website: "https://example.org/cafe", wheelchair: "limited" });
  });

  test("leaves out links that are not http or https, numbers that are no phone numbers and control characters", () => {
    expect(placeDetails({ website: "javascript:alert(1)", phone: "call me", openingHours: "24/7\u0007", wheelchair: "maybe" })).toBeUndefined();
    expect(placeDetails({ website: "https://user:secret@example.org/" })).toBeUndefined();
    expect(placeDetails(null)).toBeUndefined();
  });
});
