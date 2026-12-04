import type { LayerSpecification, StyleSpecification } from "maplibre-gl";
import shared from "./generated/map-style.json";

/**
 * The app's world style (WorldStyle.kt), generated into map-style.json by the app's SharedMapDataTest, so both draw the
 * same map. Tiles, glyphs and place symbols all come from the own origin.
 */
export interface PoiKind {
  image: string;
  colour: string;
  path: string;
  filled: boolean;
}

export const ATTRIBUTION: string = shared.attribution;
export const POI_KINDS: PoiKind[] = shared.poiKinds;
/** The stop sign's H (#207), drawn like the app's stopSymbol. */
export const STOP_IMAGE: string = shared.stop.image;

export function worldStyle(origin: string, dark: boolean): StyleSpecification {
  return {
    version: 8,
    glyphs: `${origin}/glyphs/{fontstack}/{range}.pbf`,
    sources: {
      world: { type: "vector", tiles: [`${origin}/api/tiles/{z}/{x}/{y}`], minzoom: 0, maxzoom: 14, attribution: ATTRIBUTION },
    },
    layers: (dark ? shared.darkLayers : shared.layers) as LayerSpecification[],
  };
}

/** Like the app's poiSymbol: a filled circle with a ring and the line symbol, white on the kind's colour by day, stepped back at night. */
export function poiSymbol(kind: PoiKind, pixelRatio: number, dark = false, sizeCss = 18): ImageData | null {
  const size = Math.max(1, Math.round(sizeCss * pixelRatio));
  const canvas = document.createElement("canvas");
  canvas.width = canvas.height = size;
  const context = canvas.getContext("2d");
  if (!context) return null;
  const night = shared.poiNight;
  const glyph = dark ? night.glyph : "#ffffff";
  const radius = size / 2;
  context.fillStyle = dark ? night.ring : "#ffffff";
  context.beginPath();
  context.arc(radius, radius, radius, 0, Math.PI * 2);
  context.fill();
  context.fillStyle = dark ? night.disc : kind.colour;
  context.beginPath();
  context.arc(radius, radius, radius - 1.5 * pixelRatio, 0, Math.PI * 2);
  context.fill();
  // The 24-unit symbol fills about 60 % of the circle.
  const unit = (size * 0.6) / 24;
  context.translate(radius - 12 * unit, radius - 12 * unit);
  context.scale(unit, unit);
  context.strokeStyle = glyph;
  context.fillStyle = glyph;
  context.lineWidth = 2.6;
  context.lineCap = "round";
  context.lineJoin = "round";
  const path = new Path2D(kind.path);
  if (kind.filled) context.fill(path);
  context.stroke(path);
  return context.getImageData(0, 0, size, size);
}

/** Like the app's stopSymbol: a yellow disc with a green rim and H, in a thin ring, white by day and in the map's ground at night. */
export function stopSymbol(pixelRatio: number, dark = false): ImageData | null {
  const stop = shared.stop;
  const size = Math.max(1, Math.round(stop.size * pixelRatio));
  const canvas = document.createElement("canvas");
  canvas.width = canvas.height = size;
  const context = canvas.getContext("2d");
  if (!context) return null;
  const radius = size / 2;
  const disc = (colour: string, inset: number) => {
    context.fillStyle = colour;
    context.beginPath();
    context.arc(radius, radius, radius - inset * pixelRatio, 0, Math.PI * 2);
    context.fill();
  };
  disc(dark ? shared.poiNight.ring : "#ffffff", 0);
  disc(stop.glyph, 1.5);
  disc(stop.disc, 2.75);
  const unit = size / 24;
  context.scale(unit, unit);
  context.strokeStyle = stop.glyph;
  context.lineWidth = 2.6;
  context.lineCap = "square";
  context.stroke(new Path2D(stop.path));
  return context.getImageData(0, 0, size, size);
}
