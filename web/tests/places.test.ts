import { describe, expect, test } from "vitest";
import type { Place } from "../src/api";
import { metresBetween } from "../src/directions";
import { destinationPlace, placeEndpoint, shownPlace } from "../src/places";

const CAFE: Place = {
  name: "Café Reichard",
  lat: 50.9409,
  lon: 6.9568,
  locality: "Altstadt-Nord, Köln",
  category: "amenity",
  type: "cafe",
  details: { openingHours: "Mo-Su 08:30-20:00", phone: "+49 221 2578542" },
};
const STATION: Place = { name: "Köln Hbf", lat: 50.9432, lon: 6.9586, locality: "Köln", category: "railway", type: "station" };

describe("a hit as a place", () => {
  test("keeps kind and locality as its detail, its details and whether it is a station", () => {
    expect(shownPlace(CAFE)).toEqual({
      name: "Café Reichard",
      lat: 50.9409,
      lon: 6.9568,
      station: false,
      detail: "Café\u00A0· Altstadt-Nord, Köln",
      details: CAFE.details,
    });
    expect(shownPlace(STATION).station).toBe(true);
  });

  test("without category or locality has no detail", () => {
    expect(shownPlace({ ...CAFE, category: null, type: null, locality: null }).detail).toBeNull();
  });

  test("as an endpoint keeps the station mark, the detail and the opening hours, and nothing that is unknown", () => {
    expect(placeEndpoint(shownPlace(CAFE))).toEqual({
      lat: 50.9409,
      lon: 6.9568,
      label: "Café Reichard",
      detail: "Café\u00A0· Altstadt-Nord, Köln",
      hours: "Mo-Su 08:30-20:00",
    });
    expect(placeEndpoint(shownPlace({ ...STATION, locality: null, category: null }))).toEqual({
      lat: 50.9432,
      lon: 6.9586,
      label: "Köln Hbf",
    });
  });
});

describe("the destination's place view", () => {
  const destination = placeEndpoint(shownPlace(CAFE));

  test("shows the place it was chosen with, with all its details", () => {
    const chosen = shownPlace(CAFE);
    expect(destinationPlace(destination, chosen)).toEqual({ place: chosen, known: true });
  });

  test("of another destination shows what the destination keeps, and is asked for the rest", () => {
    const other = shownPlace(STATION);
    expect(destinationPlace(destination, other)).toEqual({
      place: {
        name: "Café Reichard",
        lat: 50.9409,
        lon: 6.9568,
        detail: "Café\u00A0· Altstadt-Nord, Köln",
        station: false,
        details: { openingHours: "Mo-Su 08:30-20:00" },
      },
      known: false,
    });
    expect(destinationPlace({ lat: 1, lon: 2, label: "Kartenpunkt" }, null).place).toEqual({
      name: "Kartenpunkt",
      lat: 1,
      lon: 2,
      detail: null,
      station: false,
    });
  });
});

describe("distance", () => {
  test("Dom to Hauptbahnhof is about 210 m, either way", () => {
    const dom = { lat: 50.9413, lon: 6.9583 };
    const hbf = { lat: 50.9432, lon: 6.9586 };
    expect(metresBetween(dom, hbf)).toBeCloseTo(211, -1);
    expect(metresBetween(hbf, dom)).toBeCloseTo(metresBetween(dom, hbf), 6);
  });

  test("a degree of longitude shrinks towards the poles", () => {
    expect(metresBetween({ lat: 0, lon: 0 }, { lat: 0, lon: 1 })).toBeCloseTo(111_320, 0);
    expect(metresBetween({ lat: 60, lon: 0 }, { lat: 60, lon: 1 })).toBeCloseTo(55_660, -1);
  });
});
