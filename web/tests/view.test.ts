import { describe, expect, test } from "vitest";
import type { Failure } from "../src/failures";
import { answerView, columnView, type Mode, modeFields, type Planned } from "../src/view";

// What the column shows for a state of the planning, without a browser. The page applies these views in render().

const ZOO = { label: "Kölner Zoo" };
const DOM = { label: "Kölner Dom" };
const none = { loading: false, seconds: null, failure: null };
const took = (seconds: number) => ({ ...none, seconds });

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
    answers: { transit: none, bicycle: none, walk: none, car: none },
    carOffered: false,
    walkOffered: false,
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

  test('each field shows its duration once its answer is there, "…" while asked and the reason without a route', () => {
    const shownFields = fields({
      ...both,
      answers: { transit: { ...none, loading: true }, bicycle: took(780), walk: none, car: none },
      carOffered: true,
    });
    expect(shownFields.transit).toMatchObject({ time: "…", said: " wird berechnet", selected: false });
    expect(shownFields.bicycle).toMatchObject({ time: "13\u00A0Min.", said: " 13 Minuten", selected: true, hidden: false });
    expect(shownFields.car).toMatchObject({ time: "keine Route", said: " keine Route", hidden: false });
  });

  test("transit rounds, the street modes start minutes; from an hour the short form, said in full words", () => {
    const answers = { transit: took(5_490), bicycle: took(61), walk: took(9_241), car: took(3_600) };
    expect(modeFields(planned({ ...both, answers })).map((field) => [field.mode, field.time, field.said])).toEqual([
      ["transit", "1:32\u00A0h", " 1 Stunde 32 Minuten"],
      ["bicycle", "2\u00A0Min.", " 2 Minuten"],
      ["walk", "2:35\u00A0h", " 2 Stunden 35 Minuten"],
      ["car", "1:00\u00A0h", " 1 Stunde"],
    ]);
    const short = { ...answers, bicycle: took(3_600), walk: took(3_601), car: took(3_540) };
    expect(modeFields(planned({ ...both, answers: short })).map((field) => field.time)).toEqual([
      "1:32\u00A0h",
      "1:00\u00A0h",
      "1:01\u00A0h",
      "59\u00A0Min.",
    ]);
  });

  test("a field without a duration says why in a word or two", () => {
    const why = (mode: Mode, failure: Failure | null) =>
      fields({ ...both, answers: { transit: none, bicycle: none, walk: none, car: none, [mode]: { ...none, failure } } })[mode].time;
    expect(why("walk", { kind: "too_far" })).toBe("zu weit");
    expect(why("walk", { kind: "nothing_found", planning: "walk", regionalOnly: false })).toBe("keine Route");
    expect(why("walk", { kind: "outside_area", planning: "walk", points: "start", area: null })).toBe("außerhalb");
    expect(why("car", { kind: "not_offered", what: "car" })).toBe("entfällt");
    expect(why("bicycle", { kind: "unavailable", service: "route" })).toBe("Fehler");
    expect(why("transit", { kind: "maintenance" })).toBe("Fehler");
    expect(why("transit", { kind: "outside_schedule", days: null })).toBe("keine Fahrt");
    // Connections, but none that runs.
    expect(why("transit", null)).toBe("keine Fahrt");
  });

  test("after closing the route no field keeps a duration of the old one", () => {
    const old = { transit: took(1_800), bicycle: took(780), walk: took(2_400), car: none };
    for (const change of [{}, { destination: DOM }, { start: ZOO }]) {
      expect(modeFields(planned({ ...change, answers: old })).map((field) => [field.time, field.said])).toEqual([
        ["", ""],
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

  test("walking stands between bicycle and car, and only where the service plans it", () => {
    const names = (change: Partial<Planned>) =>
      modeFields(planned({ ...both, carOffered: true, ...change }))
        .filter((field) => !field.hidden)
        .map((field) => field.mode);
    expect(names({ walkOffered: true })).toEqual(["transit", "bicycle", "walk", "car"]);
    expect(names({})).toEqual(["transit", "bicycle", "car"]);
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
    expect(failed({ kind: "too_far" })).toEqual({
      text: "Zu Fuß ist das zu weit: Fußwege gibt es bis 6\u00A0Stunden, das sind etwa 25\u00A0km.",
      error: true,
      recovery: "transit",
    });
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
