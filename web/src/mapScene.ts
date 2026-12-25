import { type ExpressionSpecification, type GeoJSONSource, type LngLat, LngLatBounds, type Map as MapLibreMap } from "maplibre-gl";
import type { Point } from "./api";
import { drawnAsCapsule, framed, type Scene, type SceneSource, sceneSources } from "./scene";

/** The part of MapLibre's map the scene uses; a stand-in in the tests. */
export type SceneMap = Pick<
  MapLibreMap,
  | "getSource"
  | "addSource"
  | "getLayer"
  | "addLayer"
  | "getStyle"
  | "isStyleLoaded"
  | "hasImage"
  | "addImage"
  | "on"
  | "fitBounds"
  | "resize"
  | "getContainer"
  | "getZoom"
>;

/** The page's colours from theme.css, read when the layers are made (light or dark). */
export interface SceneColours {
  accent: string;
  surface: string;
  ink: string;
}

const colour = (name: string, fallback: string) => getComputedStyle(document.documentElement).getPropertyValue(name).trim() || fallback;

/** The page's colours (theme.css) for the scene, read anew for each scheme. */
export const pageColours = (): SceneColours => ({
  accent: colour("--accent", "#111418"),
  surface: colour("--surface", "#ffffff"),
  ink: colour("--text", "#111418"),
});

export const EMPTY_SCENE: Scene = { endpoints: [], place: null, lines: [], stops: [], transfers: [], position: null };

const SOURCES: SceneSource[] = ["route", "stops", "transfers", "endpoints", "place", "position", "accuracy"];

/** Room around a framed scene for the zoom and position buttons on the right and the attribution below. */
const FRAME_ROOM = { top: 40, bottom: 50, left: 40, right: 80 };
/** On a small map (a phone's strip above the transit list) at most this share of its size, and never under 8 px. */
const FRAME_ROOM_SHARE = 1 / 6;
const FRAME_ROOM_LEAST = 8;
/** A framed scene is never shown closer than this: a short walk would otherwise fill the screen with a few houses. */
export const CLOSE_ZOOM = 17;

/**
 * A walk's dots as in the app, in CSS pixels. MapLibre sets them anew at each whole zoom, and their distance grows to twice
 * this up to the next: 6 to 12, around the 8.5 of DESIGN.md.
 */
const WALK_DOT_RADIUS = 2.2;
const WALK_DOT_SPACING = 6;
/** Pixels of the dot's image per CSS pixel. */
const DOT_SCALE = 4;

/** A round dot as a signed distance field, which MapLibre draws in the layer's colour: 191 at the edge, 32 less per pixel outwards. */
function walkDot() {
  const radius = WALK_DOT_RADIUS * DOT_SCALE;
  const size = 2 * Math.ceil(radius + 6);
  const data = new Uint8Array(size * size * 4);
  for (let i = 0; i < size * size; i++) {
    const outside = Math.hypot((i % size) + 0.5 - size / 2, Math.floor(i / size) + 0.5 - size / 2) - radius;
    data[i * 4 + 3] = Math.max(0, Math.min(255, 191 - 32 * outside));
  }
  return { width: size, height: size, data };
}

/** A source of data named in the map's attribution: its name, where it comes from and under which licence. */
export interface Credit {
  text: string;
  link: string;
  licence: string;
}

/** MapLibre shows a source's attribution as HTML; the parts are escaped, so a name can never become markup. */
function attribution({ text, link, licence }: Credit): string {
  const escapeHtml = (value: string) => value.replace(/[&<>"']/g, (char) => `&#${char.charCodeAt(0)};`);
  return `<a href="${escapeHtml(link)}">${escapeHtml(text)}</a> (${escapeHtml(licence)})`;
}

/**
 * The map's own layers for the scene: it owns their sources and layers, makes them again whenever the map's style is
 * replaced (a change to the dark scheme), and shows the scene it was given last.
 */
export class MapScene {
  #scene = EMPTY_SCENE;
  /** Which of the scene's transfers were drawn as capsules, as a key. */
  #capsules = "";
  #credits = new Map<string, Credit>();

  constructor(
    private readonly map: SceneMap,
    private readonly colours: () => SceneColours,
  ) {
    map.on("style.load", () => this.#build());
    // A transfer is a capsule only while its stops read as one place, which the zoom decides; only a change is drawn, as a source
    // being set makes the style count as loading.
    map.on("zoomend", () => this.#drawTransfers());
  }

  /** Shows [scene]; it stays across style changes. */
  show(scene: Scene) {
    this.#scene = scene;
    this.#draw();
  }

  /**
   * Names a source of data the map uses in its attribution, with the map's own. The licence of DB-IP (CC BY 4.0) asks for that
   * where its data is used: once the map opened on the city it found.
   */
  credit(id: string, credit: Credit) {
    this.#credits.set(id, credit);
    // Before the style has loaded, its "style.load" adds it with the rest.
    if (this.map.isStyleLoaded()) this.#addCredits();
  }

  /**
   * Fits the map to the scene's lines and both chosen points, with room for its controls. A route begins and ends on the nearest
   * way, which can lie well beside a point chosen on the map or a place's centre; both stay in view.
   */
  frame(scene: Scene = this.#scene) {
    const points = framed(scene);
    if (points.length === 0) return;
    const bounds = points.reduce((box, point) => box.extend(point), new LngLatBounds(points[0], points[0]));
    this.map.resize();
    const { clientWidth: width, clientHeight: height } = this.map.getContainer();
    const room = (size: number, wanted: number) => Math.max(FRAME_ROOM_LEAST, Math.min(wanted, size * FRAME_ROOM_SHARE));
    const padding = {
      top: room(height, FRAME_ROOM.top),
      bottom: room(height, FRAME_ROOM.bottom),
      left: room(width, FRAME_ROOM.left),
      right: room(width, FRAME_ROOM.right),
    };
    this.map.fitBounds(bounds, { padding, maxZoom: CLOSE_ZOOM });
  }

  #draw() {
    const data = sceneSources(this.#scene, this.map.getZoom());
    for (const id of SOURCES) (this.map.getSource(id) as GeoJSONSource | undefined)?.setData(data[id]);
    this.#capsules = capsulesAt(this.#scene, this.map.getZoom());
  }

  #drawTransfers() {
    const capsules = capsulesAt(this.#scene, this.map.getZoom());
    if (capsules === this.#capsules) return;
    this.#capsules = capsules;
    (this.map.getSource("transfers") as GeoJSONSource | undefined)?.setData(sceneSources(this.#scene, this.map.getZoom()).transfers);
  }

  #addCredits() {
    for (const [id, credit] of this.#credits) {
      if (this.map.getSource(id)) continue;
      this.map.addSource(id, { type: "geojson", data: { type: "FeatureCollection", features: [] }, attribution: attribution(credit) });
      // A source shows its attribution only while a layer uses it.
      this.map.addLayer({ id, type: "circle", source: id });
    }
  }

  #build() {
    const { accent, surface, ink } = this.colours();
    for (const id of SOURCES) {
      if (!this.map.getSource(id)) this.map.addSource(id, { type: "geojson", data: { type: "FeatureCollection", features: [] } });
    }
    if (!this.map.getLayer("accuracy")) {
      const map = this.map;
      map.addLayer({
        id: "accuracy",
        type: "fill",
        source: "accuracy",
        paint: { "fill-color": accent, "fill-opacity": 0.12, "fill-outline-color": accent },
      });
      // As in the app's RouteMap: rides in their line colours and the bicycle route in ink, solid with a light casing; walks
      // dotted in ink. Each line carries its colour. The route with its stops lies below the map's names, so a name keeps
      // its letters over it; start, destination, place and own position stay on top.
      const names = map.getStyle().layers.find((layer) => layer.type === "symbol")?.id;
      const line = { "line-cap": "round", "line-join": "round" } as const;
      const ridden: ExpressionSpecification = ["==", ["get", "walk"], false];
      const own: ExpressionSpecification = ["coalesce", ["get", "color"], accent];
      map.addLayer(
        {
          id: "route-casing",
          type: "line",
          source: "route",
          filter: ridden,
          layout: line,
          paint: { "line-color": surface, "line-width": 10 },
        },
        names,
      );
      map.addLayer(
        { id: "route", type: "line", source: "route", filter: ridden, layout: line, paint: { "line-color": own, "line-width": 6 } },
        names,
      );
      // Dots set along the line, not a dash array: MapLibre stretches dashes, and a line's pattern too, between two whole zooms.
      if (!map.hasImage("walk-dot")) map.addImage("walk-dot", walkDot(), { pixelRatio: DOT_SCALE, sdf: true });
      map.addLayer(
        {
          id: "route-walk",
          type: "symbol",
          source: "route",
          filter: ["==", ["get", "walk"], true],
          layout: {
            "symbol-placement": "line",
            "symbol-spacing": WALK_DOT_SPACING,
            "icon-image": "walk-dot",
            // There is no text, but MapLibre measures an icon's room along the line by the text size: at the default of 16 it
            // sets no dot on a walk of a few pixels, and widens the spacing. At 0 it draws none at all.
            "text-size": 1,
            "icon-padding": 0,
            "icon-allow-overlap": true,
            "icon-ignore-placement": true,
          },
          paint: { "icon-color": ink },
        },
        names,
      );
      // A transfer as the app draws it: a white capsule with an ink edge around the stop of arrival and the one of departure,
      // while both read as one place.
      map.addLayer(
        { id: "transfer-edge", type: "line", source: "transfers", layout: line, paint: { "line-color": ink, "line-width": 18 } },
        names,
      );
      map.addLayer(
        { id: "transfer", type: "line", source: "transfers", layout: line, paint: { "line-color": surface, "line-width": 14 } },
        names,
      );
      // Getting on and off: white points with a ring in the line's colour.
      map.addLayer(
        {
          id: "stops-ridden",
          type: "circle",
          source: "stops",
          paint: { "circle-radius": 5, "circle-color": surface, "circle-stroke-color": ["get", "color"], "circle-stroke-width": 3 },
        },
        names,
      );
      // Same symbols as the app: the start a hollow ring, the destination a filled dot.
      const start: ExpressionSpecification = ["==", ["get", "kind"], "start"];
      map.addLayer({
        id: "endpoints",
        type: "circle",
        source: "endpoints",
        paint: {
          "circle-radius": 7,
          "circle-color": ["case", start, surface, accent],
          "circle-stroke-color": ["case", start, accent, surface],
          "circle-stroke-width": ["case", start, 3, 2],
        },
      });
      // The open place (as in the app): a point in ink with a halo.
      map.addLayer({
        id: "place-halo",
        type: "circle",
        source: "place",
        paint: { "circle-radius": 15, "circle-color": ink, "circle-opacity": 0.16 },
      });
      map.addLayer({
        id: "place-point",
        type: "circle",
        source: "place",
        paint: { "circle-radius": 7, "circle-color": ink, "circle-stroke-color": surface, "circle-stroke-width": 2 },
      });
      map.addLayer({
        id: "position-halo",
        type: "circle",
        source: "position",
        paint: { "circle-radius": 14, "circle-color": accent, "circle-opacity": 0.2 },
      });
      map.addLayer({
        id: "position",
        type: "circle",
        source: "position",
        paint: { "circle-radius": 7, "circle-color": accent, "circle-stroke-color": surface, "circle-stroke-width": 2 },
      });
      // Room for start, destination and the own position among the names (as in the app): an empty symbol of the dot's size,
      // placed before the names below it, so a town's name moves beside the dot or yields instead of being cut by it.
      if (!map.hasImage("dot-room")) map.addImage("dot-room", { width: 24, height: 24, data: new Uint8Array(24 * 24 * 4) });
      for (const source of ["endpoints", "position"]) {
        map.addLayer({ id: `${source}-room`, type: "symbol", source, layout: { "icon-image": "dot-room", "icon-allow-overlap": true } });
      }
    }
    this.#addCredits();
    this.#draw();
  }
}

/** Which transfers of [scene] are capsules at [zoom], as a key. */
const capsulesAt = (scene: Scene, zoom: number) => scene.transfers.map((line) => (drawnAsCapsule(line, zoom) ? "1" : "0")).join("");

export const pointOf = ({ lat, lng }: LngLat): Point => ({ lat, lon: lng });

/** Flies to [center], closer if the map shows less than [zoom], never farther away. */
export function flyCloser(map: MapLibreMap, center: [number, number], zoom: number) {
  map.flyTo({ center, zoom: Math.max(map.getZoom(), zoom) });
}
