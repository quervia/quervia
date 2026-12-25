import { describe, expect, test } from "vitest";
import type { Connection, Leg } from "../src/api";
import { EMPTY_SCENE, MapScene, type SceneMap } from "../src/mapScene";
import { accuracyCircle, drawnAsCapsule, framed, type Shown, sceneOf, sceneSources } from "../src/scene";

// What the map draws above its own layers, without a browser: the scene from the state, and a map stand-in that keeps
// what the adapter hands to MapLibre.

const ZOO = { lat: 50.9584, lon: 6.9739 };
const DOM = { lat: 50.9413, lon: 6.9583 };
const nothing: Shown = { start: null, destination: null, place: null, route: null, onFoot: false, connection: null, position: null };

function leg(mode: string, coordinates: [number, number][], extra: Partial<Leg> = {}): Leg {
  return {
    mode,
    line: null,
    lineName: null,
    tripName: null,
    headsign: null,
    from: null,
    to: null,
    departure: 0,
    arrival: 60_000,
    departureDelay: null,
    arrivalDelay: null,
    cancelled: false,
    meters: 100,
    coordinates,
    steps: [],
    trip: null,
    serviceDate: null,
    rental: null,
    color: null,
    textColor: null,
    service: null,
    stops: [],
    ...extra,
  };
}

const A: [number, number] = [6.97, 50.95];
const B: [number, number] = [6.968, 50.953];
const C: [number, number] = [6.959, 50.943];
const D: [number, number] = [6.958, 50.942];
const E: [number, number] = [7.1, 50.73];
/** Walk, tram 18 in red, walk to the platform, RE 5 in grey, walk. */
const CONNECTION: Connection = {
  departure: 0,
  arrival: 300_000,
  live: false,
  legs: [
    leg("WALK", [A, B]),
    leg("TRAM", [B, C], { line: "18", color: "#e3000f", departure: 60_000, arrival: 120_000 }),
    leg("WALK", [C, D], { departure: 120_000, arrival: 150_000 }),
    leg("RAIL", [D, E], { line: "RE 5", color: "#808080", departure: 180_000, arrival: 240_000 }),
    leg("WALK", [E, E], { departure: 240_000, arrival: 300_000 }),
  ],
};

describe("scene", () => {
  test("nothing chosen: nothing drawn", () => {
    expect(sceneOf(nothing)).toEqual(EMPTY_SCENE);
  });

  test("a destination alone, then both: the destination a filled dot, the start a ring", () => {
    expect(sceneOf({ ...nothing, destination: DOM }).endpoints).toEqual([{ kind: "destination", at: [DOM.lon, DOM.lat] }]);
    expect(sceneOf({ ...nothing, start: ZOO, destination: DOM }).endpoints.map((point) => point.kind)).toEqual(["start", "destination"]);
  });

  test("a street route is one line in the accent", () => {
    const route = { coordinates: [A, C], meters: 3000, seconds: 700, steps: [] };
    const scene = sceneOf({ ...nothing, start: ZOO, destination: DOM, route });
    expect(scene.lines).toEqual([{ coordinates: [A, C], walk: false, color: null }]);
    expect(scene.stops).toEqual([]);
    expect(framed(scene)).toEqual([A, C, [ZOO.lon, ZOO.lat], [DOM.lon, DOM.lat]]);
  });

  test("a route on foot is dotted like the walks of a connection", () => {
    const route = { coordinates: [A, C], meters: 1300, seconds: 1114, steps: [] };
    const { lines } = sceneOf({ ...nothing, route, onFoot: true });
    expect(lines).toEqual([{ coordinates: [A, C], walk: true, color: null }]);
    expect(lines[0]).toMatchObject({ walk: true, color: sceneOf({ ...nothing, connection: CONNECTION }).lines[0].color });
  });

  test("a connection: rides in their colours, walks dotted, stops where rides begin and end, the transfer on foot as a capsule", () => {
    const scene = sceneOf({ ...nothing, connection: CONNECTION });
    expect(scene.lines.map(({ walk, color }) => [walk, color])).toEqual([
      [true, null],
      [false, "#e3000f"],
      [true, null],
      [false, "#808080"],
      [true, null],
    ]);
    expect(scene.stops).toEqual([
      { at: B, color: "#e3000f" },
      { at: C, color: "#e3000f" },
      { at: D, color: "#808080" },
      { at: E, color: "#808080" },
    ]);
    expect(scene.transfers).toEqual([[C, D]]);
  });

  test("a ride by bicycle between two rides is drawn as itself, not as a transfer", () => {
    const legs = [...CONNECTION.legs];
    legs[2] = leg("BICYCLE", [C, D], { departure: 120_000, arrival: 150_000 });
    const scene = sceneOf({ ...nothing, connection: { ...CONNECTION, legs } });
    expect(scene.transfers).toEqual([]);
    expect(scene.lines[2]).toEqual({ coordinates: [C, D], walk: false, color: null });
  });

  test("a leg without a line to draw is left out", () => {
    const scene = sceneOf({ ...nothing, connection: { ...CONNECTION, legs: [leg("RAIL", [A], { line: "S 1" })] } });
    expect(scene).toMatchObject({ lines: [], stops: [], transfers: [] });
  });

  test("the own position with its accuracy; the open place", () => {
    const scene = sceneOf({ ...nothing, place: DOM, position: { ...ZOO, accuracy: 25 } });
    expect(scene.position).toEqual({ at: [ZOO.lon, ZOO.lat], accuracy: 25 });
    expect(scene.place).toEqual([DOM.lon, DOM.lat]);
    // Neither is framed: the frame holds the route and the chosen points.
    expect(framed(scene)).toEqual([]);
  });
});

describe("accuracy circle", () => {
  test("a closed ring of 64 segments, the accuracy away in every direction", () => {
    const ring = accuracyCircle([ZOO.lon, ZOO.lat], 100);
    expect(ring).toHaveLength(65);
    expect(ring[64][0]).toBeCloseTo(ring[0][0], 10);
    expect(ring[64][1]).toBeCloseTo(ring[0][1], 10);
    const metres = ([lon, lat]: [number, number]) =>
      Math.hypot((lon - ZOO.lon) * 111_320 * Math.cos((ZOO.lat * Math.PI) / 180), (lat - ZOO.lat) * 111_320);
    for (const corner of ring) expect(metres(corner)).toBeCloseTo(100, 6);
  });
});

describe("sources", () => {
  test("each part of the scene as the GeoJSON its layer draws", () => {
    const sources = sceneSources(
      sceneOf({ ...nothing, start: ZOO, destination: DOM, connection: CONNECTION, position: { ...ZOO, accuracy: 10 } }),
      12,
    );
    expect(sources.endpoints.features.map((feature) => feature.properties)).toEqual([{ kind: "start" }, { kind: "destination" }]);
    expect(sources.route.features[1]).toEqual({
      type: "Feature",
      properties: { walk: false, color: "#e3000f" },
      geometry: { type: "LineString", coordinates: [B, C] },
    });
    expect(sources.transfers.features.map((feature) => feature.geometry)).toEqual([{ type: "LineString", coordinates: [C, D] }]);
    expect(sources.accuracy.features[0].geometry.type).toBe("Polygon");
    expect(sources.place.features).toEqual([]);
  });
});

describe("transfer capsule", () => {
  // C and D lie about 130 m apart.
  test("two stops read as one place while they lie at most 16 px apart: a capsule", () => {
    expect(drawnAsCapsule([C, D], 12)).toBe(true);
    expect(sceneSources(sceneOf({ ...nothing, connection: CONNECTION }), 12).transfers.features).toHaveLength(1);
  });

  test("farther apart on the screen the stops keep their own dots and the walk, no bar", () => {
    expect(drawnAsCapsule([C, D], 15)).toBe(false);
    const sources = sceneSources(sceneOf({ ...nothing, connection: CONNECTION }), 15);
    expect(sources.transfers.features).toEqual([]);
    expect(sources.stops.features.map((feature) => feature.geometry)).toContainEqual({ type: "Point", coordinates: C });
    expect(sources.stops.features.map((feature) => feature.geometry)).toContainEqual({ type: "Point", coordinates: D });
  });

  test("the rule turns at 16 px", () => {
    const latitude = (((C[1] + D[1]) / 2) * Math.PI) / 180;
    const metres = Math.hypot((D[0] - C[0]) * 111_320 * Math.cos(latitude), (D[1] - C[1]) * 111_320);
    const edge = Math.log2((16 * 40_075_016.686 * Math.cos(latitude)) / (512 * metres));
    expect(drawnAsCapsule([C, D], edge - 0.01)).toBe(true);
    expect(drawnAsCapsule([C, D], edge + 0.01)).toBe(false);
  });
});

/** A map stand-in: sources keep their data, layers their ids; "style.load" can be fired as a style change does. */
function stubMap() {
  const sources = new Map<string, { data: unknown; attribution?: string }>();
  const layers: string[] = [];
  const listeners: (() => void)[] = [];
  let styleLoaded = false;
  const fitted: unknown[] = [];
  let zoom = 12;
  const zoomed: (() => void)[] = [];
  const map = {
    getZoom: () => zoom,
    getSource: (id: string) => {
      const source = sources.get(id);
      return (
        source && {
          setData: (data: unknown) => {
            source.data = data;
          },
        }
      );
    },
    addSource: (id: string, spec: { data: unknown; attribution?: string }) => {
      sources.set(id, { data: spec.data, attribution: spec.attribution });
    },
    getLayer: (id: string) => (layers.includes(id) ? { id } : undefined),
    addLayer: (layer: { id: string }) => {
      layers.push(layer.id);
    },
    getStyle: () => ({ layers: [{ id: "place-label", type: "symbol" }] }),
    isStyleLoaded: () => styleLoaded,
    hasImage: () => false,
    addImage: () => {},
    on: (event: string, run: () => void) => {
      (event === "zoomend" ? zoomed : listeners).push(run);
    },
    fitBounds: (bounds: unknown, options: unknown) => {
      fitted.push({ bounds, options });
    },
    resize: () => {},
    getContainer: () => ({ clientWidth: 1000, clientHeight: 600 }),
  };
  /** A new style: MapLibre drops the page's own sources and layers, then announces it. */
  const newStyle = () => {
    sources.clear();
    layers.length = 0;
    styleLoaded = true;
    for (const run of listeners) run();
  };
  /** The user zooms to [to]. */
  const zoomTo = (to: number) => {
    zoom = to;
    for (const run of zoomed) run();
  };
  const data = (id: string) => (sources.get(id)?.data as { features: { properties: Record<string, unknown> }[] } | undefined)?.features;
  return { map: map as unknown as SceneMap, sources, layers, newStyle, data, fitted, zoomTo };
}

describe("map adapter", () => {
  const colours = () => ({ accent: "#111418", surface: "#ffffff", ink: "#111418" });

  test("a scene shown before the style has loaded appears once it has, and again after every style change", () => {
    const stub = stubMap();
    const scene = new MapScene(stub.map, colours);
    scene.show(sceneOf({ ...nothing, start: ZOO, destination: DOM }));
    expect(stub.sources.size).toBe(0);
    stub.newStyle();
    expect(stub.data("endpoints")?.map((feature) => feature.properties.kind)).toEqual(["start", "destination"]);
    expect(stub.layers).toContain("endpoints");
    // The dark scheme replaces the style.
    stub.newStyle();
    expect(stub.data("endpoints")).toHaveLength(2);
    scene.show(sceneOf({ ...nothing, destination: DOM }));
    expect(stub.data("endpoints")?.map((feature) => feature.properties.kind)).toEqual(["destination"]);
    scene.show(EMPTY_SCENE);
    expect(stub.data("endpoints")).toEqual([]);
  });

  test("zooming in turns a transfer's capsule into the two stops, zooming out back", () => {
    const stub = stubMap();
    const scene = new MapScene(stub.map, colours);
    stub.newStyle();
    scene.show(sceneOf({ ...nothing, connection: CONNECTION }));
    expect(stub.data("transfers")).toHaveLength(1);
    stub.zoomTo(15);
    expect(stub.data("transfers")).toEqual([]);
    expect(stub.data("stops")).toHaveLength(4);
    stub.zoomTo(12);
    expect(stub.data("transfers")).toHaveLength(1);
  });

  test("a credited source shows its attribution, also after a style change", () => {
    const stub = stubMap();
    const scene = new MapScene(stub.map, colours);
    scene.credit("geoip", { text: "IP Geolocation by DB-IP", link: "https://db-ip.com", licence: "CC BY 4.0" });
    expect(stub.sources.has("geoip")).toBe(false);
    stub.newStyle();
    expect(stub.sources.get("geoip")?.attribution).toBe('<a href="https://db-ip.com">IP Geolocation by DB-IP</a> (CC BY 4.0)');
    expect(stub.layers).toContain("geoip");
    stub.newStyle();
    expect(stub.sources.has("geoip")).toBe(true);
  });

  test("a credit's parts are text, never markup", () => {
    const stub = stubMap();
    const scene = new MapScene(stub.map, colours);
    stub.newStyle();
    scene.credit("odd", { text: "<b>A & B</b>", link: 'https://example.org/?a="1"', licence: "CC0" });
    expect(stub.sources.get("odd")?.attribution).toBe(
      '<a href="https://example.org/?a=&#34;1&#34;">&#60;b&#62;A &#38; B&#60;/b&#62;</a> (CC0)',
    );
  });

  test("framing holds the lines and both points, with room for the controls, never closer than zoom 17", () => {
    const stub = stubMap();
    const scene = new MapScene(stub.map, colours);
    scene.frame(EMPTY_SCENE);
    expect(stub.fitted).toEqual([]);
    scene.frame(sceneOf({ ...nothing, start: ZOO, destination: DOM }));
    const [{ bounds, options }] = stub.fitted as { bounds: { toArray(): number[][] }; options: unknown }[];
    expect(bounds.toArray()).toEqual([
      [DOM.lon, DOM.lat],
      [ZOO.lon, ZOO.lat],
    ]);
    expect(options).toEqual({ padding: { top: 40, bottom: 50, left: 40, right: 80 }, maxZoom: 17 });
  });
});
