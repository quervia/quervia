import { describe, expect, test } from "vitest";
import type { BicycleRoute, Connection, DataStatus, Leg } from "../src/api";
import { distanceLabel, duration, instruction, mapPointLabel } from "../src/directions";
import { isOwnPosition, positionEndpoint } from "../src/position";
import { delayLabel, quickestSeconds, requestedTime, rideMinutes, stopLabel, timeChoice, timeLabel } from "../src/transit";
import { footnote, hasLiveData, type NoticeState } from "../src/transitNotes";
import { HEIDELBERG, WUPPERTAL } from "./walks";

// The planning's small rules that main.ts and its parts apply to the page, without a browser.

const NOW = Date.parse("2026-11-26T13:00:00Z");

function connection(minutes: number, { cancelled = false, live = false } = {}): Connection {
  return { departure: NOW, arrival: NOW + minutes * 60_000, legs: [{ cancelled } as Leg], live };
}

describe("time choice", () => {
  test("now needs no date or time", () => {
    expect(timeChoice("now", { date: "", time: "" })).toEqual({ kind: "now" });
  });

  test("a departure or arrival in Köln keeps its wall-clock time and its instant", () => {
    const wall = { date: "2026-11-26", time: "14:00" };
    expect(timeChoice("depart", wall)).toEqual({ kind: "depart", wall, at: NOW });
    expect(timeChoice("arrive", wall)).toEqual({ kind: "arrive", wall, at: NOW });
  });

  test("an empty field or a time the clock change skips is refused with the reason", () => {
    expect(timeChoice("depart", { date: "2026-11-26", time: "" })).toEqual({ error: "Bitte Datum und Uhrzeit angeben." });
    const skipped = timeChoice("depart", { date: "2026-03-29", time: "02:30" });
    expect("error" in skipped && skipped.error).toContain("Sommerzeit");
  });

  test("reads in full on the button's title", () => {
    expect(timeLabel({ kind: "now" })).toBe("Abfahrt jetzt");
    expect(timeLabel({ kind: "depart", wall: { date: "2026-11-26", time: "14:00" }, at: NOW })).toBe("Abfahrt Do 26.11. 14:00");
    expect(timeLabel({ kind: "arrive", wall: { date: "2026-11-27", time: "09:30" }, at: NOW })).toBe("Ankunft bis Fr 27.11. 09:30");
  });

  test("now is asked as the moment of the request, a chosen time as its instant", () => {
    expect(requestedTime({ kind: "now" }, NOW + 5)).toEqual({ at: NOW + 5, arriveBy: false });
    const wall = { date: "2026-11-26", time: "15:00" };
    expect(requestedTime({ kind: "arrive", wall, at: NOW + 3_600_000 }, NOW)).toEqual({ at: NOW + 3_600_000, arriveBy: true });
    expect(requestedTime({ kind: "depart", wall, at: NOW + 3_600_000 }, NOW)).toEqual({ at: NOW + 3_600_000, arriveBy: false });
  });
});

describe("transit field", () => {
  test("shows the quickest connection that runs", () => {
    expect(quickestSeconds([connection(40), connection(25, { cancelled: true }), connection(31)])).toBe(31 * 60);
  });

  test("shows nothing without a connection that runs", () => {
    expect(quickestSeconds([])).toBeNull();
    expect(quickestSeconds([connection(25, { cancelled: true })])).toBeNull();
  });
});

describe("notices", () => {
  const status = {
    realtime: true,
    transitAttribution: "Fahrplan: DELFI e.V., CC BY 4.0",
    feedVersion: "2026-11-24",
    rentalAttribution: "Leihräder: nextbike, CC0",
  } as DataStatus;
  const state = (change: Partial<NoticeState>): NoticeState => ({
    mode: "transit",
    regionalOnly: false,
    status,
    connections: null,
    rental: false,
    ...change,
  });

  test("the street modes say what the estimate leaves out", () => {
    expect(footnote(state({ mode: "bicycle" }))).toBe("Entfernung und Fahrzeit sind Schätzungen.");
    expect(footnote(state({ mode: "walk" }))).toBe("Entfernung und Gehzeit sind Schätzungen.");
    expect(footnote(state({ mode: "car" }))).toContain("ohne aktuelle Verkehrslage");
  });

  test("transit names its sources, the rental bicycles' only while one is offered", () => {
    expect(footnote(state({}))).toBe("Fahrplan: DELFI e.V., CC BY 4.0\u00A0· 2026-11-24.");
    expect(footnote(state({ rental: true }))).toBe("Fahrplan: DELFI e.V., CC BY 4.0\u00A0· 2026-11-24. Leihräder: nextbike, CC0.");
    expect(footnote(state({ status: null }))).toBe("");
  });

  test("live data as the connections say, before any as the service's status", () => {
    expect(hasLiveData(state({}))).toBe(true);
    expect(hasLiveData(state({ status: { ...status, realtime: false } }))).toBe(false);
    expect(hasLiveData(state({ connections: [connection(30)] }))).toBe(false);
    expect(hasLiveData(state({ connections: [connection(30), connection(40, { live: true })] }))).toBe(true);
  });
});

describe("own position as start", () => {
  test("is named with its accuracy and recognised as the own position, a copy of it is not", () => {
    const endpoint = positionEndpoint({ latitude: 50.94, longitude: 6.96, accuracy: 24 } as GeolocationCoordinates);
    expect(endpoint).toEqual({ lat: 50.94, lon: 6.96, label: "Mein Standort\u00A0· ±\u00A020\u00A0m" });
    expect(isOwnPosition(endpoint)).toBe(true);
    expect(isOwnPosition({ ...endpoint })).toBe(false);
  });
});

describe("steps on foot", () => {
  const read = ({ steps }: BicycleRoute) => steps.map((step, index) => instruction(step, steps[index - 1], true));

  test("stairs are always named, also straight ahead", () => {
    expect(read(HEIDELBERG)).toEqual([
      "Los auf Ingrimstraße",
      "Rechts abbiegen auf Zwingerstraße",
      "Leicht links auf Burgweg",
      "Weiter auf die Treppe",
      "Geradeaus weiter",
      "Rechts abbiegen auf die Treppe",
      "Geradeaus weiter",
      "Links abbiegen auf Altan",
    ]);
  });

  test("stairs with a name of their own, stairs on a street, and the way on after them", () => {
    const steps = read(WUPPERTAL);
    expect(steps[0]).toBe("Losgehen");
    expect(steps[5]).toBe("Weiter auf die Kieseltreppe");
    expect(steps.slice(11, 13)).toEqual(["Weiter über die Treppe auf Hans-Joachim-Thias-Weg", "Weiter auf Hans-Joachim-Thias-Weg"]);
  });

  test("from one flight without a name to the next", () => {
    const flight = { street: null, way: "stairs" } as const;
    const first = { ...flight, turn: "RIGHT" } as const;
    expect(instruction({ ...flight, turn: "LEFT" }, first, true)).toBe("Links abbiegen, weiter auf der Treppe");
    expect(instruction({ ...flight, turn: "CONTINUE" }, first, true)).toBe("Weiter auf der Treppe");
    expect(instruction({ ...flight, turn: "DEPART" }, undefined, true)).toBe("Los auf die Treppe");
  });

  test("a ride still sets off", () => {
    expect(instruction({ turn: "DEPART", street: null })).toBe("Losfahren");
  });
});

describe("non-breaking spaces", () => {
  test("numbers keep their units and dots stay attached to the word before them", () => {
    expect(rideMinutes(3599)).toBe("1\u00A0Std.");
    expect(rideMinutes(3660)).toBe("1\u00A0Std. 1\u00A0Min.");
    expect(delayLabel(5640)).toBe("+1\u00A0Std. 34\u00A0Min.");
    expect(rideMinutes(360)).toBe("6\u00A0Min.");
    expect(delayLabel(720)).toBe("+12\u00A0Min.");
    expect(delayLabel(-60)).toBe("−1\u00A0Min.");
    expect(stopLabel({ name: "Köln Hbf", platform: "2", id: null }, "RAIL")).toBe("Köln Hbf\u00A0· Gleis\u00A02");
    expect(stopLabel({ name: "Neumarkt", platform: "A", id: null }, "BUS")).toBe("Neumarkt\u00A0· Steig\u00A0A");
    expect(distanceLabel(300)).toBe("300\u00A0m");
    expect(distanceLabel(2_300)).toBe("2,3\u00A0km");
    expect(duration(5_400)).toBe("1\u00A0Std. 30\u00A0Min.");
    expect(mapPointLabel(50.9413, 6.9583)).toBe("Kartenpunkt\u00A0· 50.9413, 6.9583");
  });
});
