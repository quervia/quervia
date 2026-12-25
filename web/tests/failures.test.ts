import { describe, expect, test } from "vitest";
import { explain, type Failure, ServiceError } from "../src/failures";

// What the person reads for each kind of failure, and what the page offers as the next step. The sentences are the
// app's PlanningService's; the page decides by the kind, so a change of wording never changes what the page does.

const said = (failure: Failure) => explain(failure);

describe("wording", () => {
  test("no connection depends on whether only regional trains were asked for", () => {
    expect(said({ kind: "nothing_found", planning: "transit", regionalOnly: false })).toEqual({
      text: "Keine ÖPNV-Verbindung für diese Punkte zur gewählten Zeit gefunden. Andere Zeit wählen oder Start bzw. Ziel ändern.",
      recovery: "time",
    });
    expect(said({ kind: "nothing_found", planning: "transit", regionalOnly: true })).toEqual({
      text: "Nur mit Nahverkehr keine Verbindung für diese Punkte zur gewählten Zeit gefunden. Andere Zeit wählen oder „Nur Nahverkehr“ ausschalten.",
      recovery: "time",
    });
  });

  test("no street route needs other points, not another time", () => {
    expect(said({ kind: "nothing_found", planning: "bicycle", regionalOnly: false })).toEqual({
      text: "Für diese Punkte wurde keine Fahrradroute gefunden. Start oder Ziel an einer anderen Stelle wählen.",
      recovery: "none",
    });
    expect(said({ kind: "nothing_found", planning: "car", regionalOnly: false }).text).toBe(
      "Für diese Punkte wurde keine Autoroute gefunden. Start oder Ziel an einer anderen Stelle wählen.",
    );
    expect(said({ kind: "nothing_found", planning: "walk", regionalOnly: false })).toEqual({
      text: "Für diese Punkte wurde kein Fußweg gefunden. Start oder Ziel an einer anderen Stelle wählen.",
      recovery: "none",
    });
  });

  test("outside the area names the point, the area and what the service plans there, and leads to that point", () => {
    expect(said({ kind: "outside_area", planning: "bicycle", points: "destination", area: "Deutschland" })).toEqual({
      text: "Das Ziel liegt außerhalb des Gebiets Deutschland, in dem der eigene Dienst bisher Fahrradrouten planen kann. Ziel im Planungsgebiet suchen oder auf der Karte antippen.",
      recovery: "destination",
    });
    expect(said({ kind: "outside_area", planning: "transit", points: "start", area: null })).toEqual({
      text: "Der Start liegt außerhalb des Gebiets, in dem der eigene Dienst bisher ÖPNV planen kann. Start im Planungsgebiet suchen oder auf der Karte antippen.",
      recovery: "start",
    });
    expect(said({ kind: "outside_area", planning: "rental", points: "both", area: "NRW" })).toEqual({
      text: "Start und Ziel liegen außerhalb des Gebiets NRW, in dem der eigene Dienst bisher mit Leihrad planen kann. Beide im Planungsgebiet suchen oder auf der Karte antippen.",
      recovery: "start",
    });
  });

  test("outside the timetable names the loaded days where known", () => {
    expect(said({ kind: "outside_schedule", days: ["2026-12-01", "2026-12-14"] })).toEqual({
      text: "Für diese Zeit liegt kein Sollfahrplan vor. Geladen ist der Fahrplan von Di 01.12.2026 bis Mo 14.12.2026 – bitte eine Zeit in diesem Zeitraum wählen.",
      recovery: "time",
    });
    expect(said({ kind: "outside_schedule", days: null }).text).toBe(
      "Für diese Zeit liegt kein Sollfahrplan vor. Bitte eine andere Zeit wählen.",
    );
  });

  test("a service that takes too long is named and can be asked again", () => {
    expect(said({ kind: "timed_out", service: "transit" })).toEqual({
      text: "Der eigene ÖPNV-Dienst braucht gerade zu lange. Bitte erneut versuchen.",
      recovery: "retry",
    });
  });

  test("too many requests says how long to wait", () => {
    const wait = (retryAfter: string | null) =>
      said({ kind: "rate_limited", retryAfter }).text.match(/bitte (.*) erneut versuchen\.$/)?.[1];
    expect(wait("1")).toBe("in einer Sekunde");
    expect(wait("90")).toBe("in 90 Sekunden");
    expect(wait("121")).toBe("in 3 Minuten");
    expect(wait("3601")).toBe("gleich");
    expect(wait("Wed, 21 Oct 2026 07:28:00 GMT")).toBe("gleich");
    expect(wait(null)).toBe("gleich");
    expect(said({ kind: "rate_limited", retryAfter: "5" }).recovery).toBe("retry");
  });

  test("services are named by what they do", () => {
    expect(said({ kind: "unreachable", service: "search" }).text).toBe(
      "Keine Verbindung zum eigenen Suchdienst. Prüfe die Internetverbindung und versuche es erneut.",
    );
    expect(said({ kind: "unavailable", service: "route" }).text).toBe(
      "Der eigene Routendienst ist gerade nicht verfügbar. Bitte erneut versuchen.",
    );
    expect(said({ kind: "invalid_answer", service: "transit" }).text).toBe(
      "Der eigene ÖPNV-Dienst hat keine gültigen Verbindungen geliefert. Bitte erneut versuchen.",
    );
    expect(said({ kind: "invalid_answer", service: "search" }).text).toBe(
      "Der eigene Suchdienst hat unverständlich geantwortet. Bitte erneut versuchen.",
    );
  });

  test("cycling faster than Bike & Ride shows the way only where it is known", () => {
    expect(said({ kind: "cycling_faster", seconds: 2700, meters: 24_000 })).toEqual({
      text: "Mit dem Rad direkt bist du schneller am Ziel (45\u00A0Min., 24,0\u00A0km) als mit jeder Verbindung mit Rad und ÖPNV. Modus Fahrrad wählen.",
      recovery: "none",
    });
    expect(said({ kind: "cycling_faster", seconds: null, meters: null }).text).toBe(
      "Mit dem Rad direkt bist du schneller am Ziel als mit jeder Verbindung mit Rad und ÖPNV. Modus Fahrrad wählen.",
    );
  });

  test("what the service does not offer has no next step", () => {
    for (const what of ["car", "walk", "regional_only", "bike_and_ride", "rental"] as const) {
      expect(said({ kind: "not_offered", what }).recovery).toBe("none");
    }
    expect(said({ kind: "not_offered", what: "car" }).text).toBe(
      "Der eigene Dienst plant gerade keine Autorouten. Fahrrad oder ÖPNV wählen.",
    );
  });
});

describe("ServiceError", () => {
  test("reads as its explanation and keeps its kind", () => {
    const error = new ServiceError({ kind: "maintenance" });
    expect(error.failure).toEqual({ kind: "maintenance" });
    expect(error.message).toBe(
      "Der eigene Dienst wird gerade auf neue Karten- und Fahrplandaten umgestellt. Eingaben bleiben erhalten – bitte in ein paar Minuten erneut versuchen.",
    );
    expect(error.recovery).toBe("retry");
  });

  test("anything else that goes wrong is unexpected for the task the page was doing", () => {
    const found = ServiceError.of(new TypeError("x is undefined"), "more");
    expect(found.failure).toEqual({ kind: "unexpected", task: "more" });
    expect(found.message).toBe("Weitere Verbindungen konnten nicht geladen werden. Bitte erneut versuchen.");
    const known = new ServiceError({ kind: "query_refused" });
    expect(ServiceError.of(known, "search")).toBe(known);
  });
});
