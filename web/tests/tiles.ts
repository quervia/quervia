import { GeoJSONVT } from "@maplibre/geojson-vt";
import { fromGeojsonVt } from "@maplibre/vt-pbf";
import type { FeatureCollection } from "geojson";

/** A café and a town in Köln as OpenMapTiles layers, cut into real vector tiles for any z/x/y. */
export const CAFE = { name: "Testcafé", lat: 50.9413, lon: 6.9583 };

const layers: Record<string, FeatureCollection> = {
  poi: {
    type: "FeatureCollection",
    features: [
      {
        type: "Feature",
        properties: { name: CAFE.name, class: "cafe", subclass: "cafe", rank: 1 },
        geometry: { type: "Point", coordinates: [CAFE.lon, CAFE.lat] },
      },
    ],
  },
  place: {
    type: "FeatureCollection",
    features: [
      {
        type: "Feature",
        properties: { name: "Teststadt", "name:de": "Teststadt", class: "city", rank: 1 },
        geometry: { type: "Point", coordinates: [6.95, 50.93] },
      },
    ],
  },
};

const indexes = Object.fromEntries(
  Object.entries(layers).map(([name, data]) => [name, new GeoJSONVT(data, { maxZoom: 14, indexMaxZoom: 14 })]),
);

export function tile(z: number, x: number, y: number): Buffer {
  const found = Object.fromEntries(
    Object.entries(indexes).flatMap(([name, index]) => {
      const cut = index.getTile(z, x, y);
      return cut ? [[name, cut]] : [];
    }),
  );
  return Buffer.from(fromGeojsonVt(found, { version: 2, extent: 4096 }));
}
