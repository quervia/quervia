import { describe, expect, test } from "vitest";
import { answerView, columnView, modeFields, type Planned } from "../src/view";

// What the column shows for a state of the planning, without a browser. The page applies these views in render().

const ZOO = { label: "Kölner Zoo" };
const DOM = { label: "Kölner Dom" };
const none = { loading: false, seconds: null };

function planned(change: Partial<Planned> = {}): Planned {
  return {
    start: null,
    destination: null,
    editing: false,
    mode: "bicycle",
    placing: false,
    searching: false,
    tripOpen: false,
    destinationIsPlace: false,
    appPagePublic: false,
    answers: { transit: none, bicycle: none, car: none },
    carOffered: false,
    ...change,
  };
}
const both = { start: ZOO, destination: DOM };

/** The parts of the column that are shown, by name. */
const shown = (change: Partial<Planned>) => {
  const view = columnView(planned(change));
  return Object.entries({ ...view, close: view.close.shown })
    .filter(([, on]) => on === true)
    .map(([name]) => name)
    .sort();
};

describe("column", () => {
  test("the start: search, favourites and recent destinations, the legal links", () => {
    expect(shown({})).toEqual(["legal", "saved", "search"]);
    expect(columnView(planned()).body).toEqual({ planning: false, transit: false, searching: false, trip: false, place: false });
  });

  test("search hits take the place of the saved destinations", () => {
    expect(shown({ searching: true })).toEqual(["legal", "search"]);
    expect(columnView(planned({ searching: true })).body.searching).toBe(true);
  });

  test("one point chosen: both fields, the own position, the modes and the answer", () => {
    expect(shown({ destination: DOM })).toEqual(["close", "destinationMark", "modes", "search", "sheet", "startField", "usePosition"]);
    expect(columnView(planned({ destination: DOM })).close.label).toBe("Route schließen");
  });

  test("both chosen: the header instead of the fields, with the place line for a place", () => {
    expect(shown(both)).toEqual(["close", "destinationMark", "header", "modes", "sheet", "startField"]);
    expect(shown({ ...both, destinationIsPlace: true })).toContain("placeLine");
    expect(columnView(planned(both)).title).toEqual({ destination: "Kölner Dom", from: "von Kölner Zoo" });
  });

  test("opened from the header: the fields again, closing leads back to the route", () => {
    const view = columnView(planned({ ...both, editing: true }));
    expect(view.search).toBe(true);
    expect(view.header).toBe(false);
    expect(view.title).toBeNull();
    expect(view.close.label).toBe("Zurück zur Route");
    // Editing without both points is plain choosing.
    expect(columnView(planned({ destination: DOM, editing: true })).close.label).toBe("Route schließen");
  });

  test("an open trip has its own head: no header, no modes, no place line", () => {
    const view = columnView(planned({ ...both, mode: "transit", tripOpen: true, destinationIsPlace: true }));
    expect(view.header).toBe(false);
    expect(view.modes).toBe(false);
    expect(view.placeLine).toBe(false);
    expect(view.body).toMatchObject({ trip: true, transit: true });
    // A trip kept for transit is no trip while another mode is shown.
    expect(columnView(planned({ ...both, mode: "bicycle", tripOpen: true })).body.trip).toBe(false);
  });

  test("a place view takes the whole column and hides sharing", () => {
    expect(shown({ ...both, placing: true, searching: true })).toEqual([
      "close",
      "destinationMark",
      "placeBar",
      "placeSection",
      "shareHidden",
      "startField",
    ]);
    expect(columnView(planned({ placing: true })).body).toEqual({
      planning: false,
      transit: false,
      searching: false,
      trip: false,
      place: true,
    });
  });

  test("the hint to the Android app only once its page is public, and only on the start", () => {
    expect(shown({ appPagePublic: true })).toContain("appHint");
    expect(shown({ appPagePublic: true, destination: DOM })).not.toContain("appHint");
  });
});

describe("mode switch", () => {
  const fields = (change: Partial<Planned>) => Object.fromEntries(modeFields(planned(change)).map((field) => [field.mode, field]));

  test('each field shows its duration once its answer is there, "…" while asked and "–" without a route', () => {
    const shownFields = fields({
      ...both,
      answers: { transit: { loading: true, seconds: null }, bicycle: { loading: false, seconds: 780 }, car: none },
      carOffered: true,
    });
    expect(shownFields.transit).toMatchObject({ time: "…", said: " wird berechnet", selected: false });
    expect(shownFields.bicycle).toMatchObject({ time: "13\u00A0Min.", said: " 13\u00A0Min.", selected: true, hidden: false });
    expect(shownFields.car).toMatchObject({ time: "–", said: " keine Route", hidden: false });
  });

  test("transit rounds, the street modes start minutes; an hour and more in hours", () => {
    const answers = {
      transit: { loading: false, seconds: 5_490 },
      bicycle: { loading: false, seconds: 61 },
      car: { loading: false, seconds: 3_600 },
    };
    const shownFields = fields({ ...both, answers, carOffered: true });
    expect([shownFields.transit.time, shownFields.bicycle.time, shownFields.car.time]).toEqual([
      "1\u00A0Std. 32\u00A0Min.",
      "2\u00A0Min.",
      "1\u00A0Std.",
    ]);
  });

  test("after closing the route no field keeps a duration of the old one", () => {
    const old = { transit: { loading: false, seconds: 1_800 }, bicycle: { loading: false, seconds: 780 }, car: none };
    for (const change of [{}, { destination: DOM }, { start: ZOO }]) {
      expect(modeFields(planned({ ...change, answers: old })).map((field) => [field.time, field.said])).toEqual([
        ["", ""],
        ["", ""],
        ["", ""],
      ]);
    }
  });

  test("the car only where the service plans car routes, or while it is the chosen mode", () => {
    expect(fields(both).car.hidden).toBe(true);
    expect(fields({ ...both, mode: "car" }).car).toMatchObject({ hidden: false, selected: true });
    expect(fields({ ...both, carOffered: true }).car.hidden).toBe(false);
  });
});

describe("answer", () => {
  const route = { loading: false, failure: null, route: true, connections: false };

  test("nothing is said while a point is missing, so the page's own hints stay", () => {
    expect(answerView(planned({ destination: DOM }), route)).toEqual({ routeCard: false, connectionsCard: false, message: null });
  });

  test("asking, the route, and the connections unless a trip is open", () => {
    expect(answerView(planned(both), { ...route, loading: true, route: false }).message).toEqual({
      text: "Route wird berechnet …",
      error: false,
      recovery: null,
    });
    expect(answerView(planned(both), route)).toEqual({
      routeCard: true,
      connectionsCard: false,
      message: { text: "", error: false, recovery: null },
    });
    const transit = planned({ ...both, mode: "transit" });
    const listed = { loading: false, failure: null, route: false, connections: true };
    expect(answerView(transit, { ...listed, loading: true, connections: false }).message?.text).toBe("Verbindungen werden gesucht …");
    expect(answerView(transit, listed).connectionsCard).toBe(true);
    expect(answerView(planned({ ...both, mode: "transit", tripOpen: true }), listed).connectionsCard).toBe(false);
  });

  test("a failure says what happened and offers the next step that can help", () => {
    const failed = (failure: Parameters<typeof answerView>[1]["failure"]) =>
      answerView(planned(both), { ...route, route: false, failure }).message;
    expect(failed({ kind: "unavailable", service: "route" })).toEqual({
      text: "Der eigene Routendienst ist gerade nicht verfügbar. Bitte erneut versuchen.",
      error: true,
      recovery: "retry",
    });
    expect(failed({ kind: "outside_schedule", days: null })?.recovery).toBe("time");
    // Another start or destination is chosen on the map or in the search, not with a button here.
    expect(failed({ kind: "outside_area", planning: "bicycle", points: "start", area: null })?.recovery).toBeNull();
  });

  test("the car where the service has none says so instead of an empty answer", () => {
    expect(answerView(planned({ ...both, mode: "car" }), { ...route, route: false }).message).toEqual({
      text: "Der eigene Dienst plant gerade keine Autorouten. Fahrrad oder ÖPNV wählen.",
      error: false,
      recovery: null,
    });
    expect(answerView(planned({ ...both, mode: "car", carOffered: true }), { ...route, route: false }).message?.text).toBe("");
  });
});
