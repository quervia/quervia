import type { Map as MapLibreMap } from "maplibre-gl";
import { type Endpoint, type Point, placeAt } from "./api";
import { distanceLabel, metresBetween } from "./directions";
import { element } from "./dom";
import { pointOf } from "./mapScene";
import { destinationPlace, placeEndpoint, placeLike, type ShownPlace, shownPlace } from "./places";
import { detailRows, hoursBlock, lineState, nowInKoeln } from "./placeView";
import { type SavedView, showStar } from "./savedView";
import type { Target } from "./search";
import { DOT } from "./text";

/** The state of today's opening hours moves on with the clock; checked this often. */
const HOURS_REFRESH_MS = 30_000;
/** The place symbols and stops a click may mean, as the app's PLACE_LAYERS. */
const PLACE_LAYERS = ["stops-near", "stops", "stops-dot", "poi-major", "poi", "poi-shop", "poi-other"];
/** How far from a symbol a click still means it: about a finger's width. */
const REACH_PX = 16;
/** The search knows no place by a name shorter or longer than this. */
const NAME_LENGTH = { min: 2, max: 200 };

export interface PlaceHost {
  /** The view opens: the search and the share card give way. */
  opening(): void;
  /** The view opened, closed or changed what the column and the map show. */
  changed(): void;
  closed(): void;
  /** Where the keyboard goes back to in the planning when the view was not opened from its line. */
  focusPlanning(): void;
  /** The place becomes the start or destination. */
  choose(target: Target, endpoint: Endpoint): void;
  /** Measures the column's parts, so the map knows its free part. */
  measure(): void;
  position(): Point | null;
  destination(): Endpoint | null;
  favorites: Pick<SavedView, "isFavorite" | "toggle">;
}

interface OpenPlace {
  place: ShownPlace;
  /** What the place becomes when it is used. */
  target: Target;
  /** The search is asked for more. */
  loading: boolean;
  /** Opened from the planning, to which it leads back. */
  planned: boolean;
  request: AbortController | null;
}

/**
 * The place view (as the app's PlaceSheet): a place tapped on the map becomes the start or destination it was opened for; opened
 * from the planning's line it shows the destination and leads back there.
 */
export class PlaceSheet {
  readonly bar = element<HTMLDivElement>("place-bar");
  private readonly barName = element<HTMLSpanElement>("place-bar-name");
  private readonly line = element<HTMLButtonElement>("place-line");
  private readonly lineState = element<HTMLSpanElement>("place-line-state");
  private readonly section = element<HTMLElement>("place");
  private readonly name = element<HTMLHeadingElement>("place-name");
  private readonly kind = element<HTMLParagraphElement>("place-kind");
  private readonly loading = element<HTMLDivElement>("place-loading");
  private readonly hours = element<HTMLDivElement>("place-hours");
  private readonly rows = element<HTMLUListElement>("place-rows");
  private readonly source = element<HTMLParagraphElement>("place-source");
  private readonly use = element<HTMLButtonElement>("place-route");
  private readonly favorite = element<HTMLButtonElement>("place-favorite");
  private readonly closeButton = element<HTMLButtonElement>("close-place");
  private view: OpenPlace | null = null;
  /** The place last chosen as destination from a hit or the view, with its details, for the planning's line. */
  private chosen: ShownPlace | null = null;

  constructor(
    private readonly map: MapLibreMap,
    private readonly host: PlaceHost,
  ) {
    this.closeButton.addEventListener("click", () => this.close(true));
    this.use.addEventListener("click", () => this.usePlace());
    this.line.addEventListener("click", () => this.showDestination());
    this.favorite.addEventListener("click", () => {
      if (this.view) host.favorites.toggle(placeEndpoint(this.view.place));
    });
    for (const box of [this.bar, this.section]) {
      box.addEventListener("keydown", (event) => {
        if (event.key === "Escape") this.close(true);
      });
    }
    window.setInterval(() => {
      if (this.view) this.show();
      if (!this.line.hidden) this.showLine();
    }, HOURS_REFRESH_MS);
  }

  get open(): boolean {
    return this.view !== null;
  }

  get place(): ShownPlace | null {
    return this.view?.place ?? null;
  }

  /** A search hit chosen as destination: its details stay for the planning's line. */
  remember(place: ShownPlace) {
    this.chosen = place;
  }

  /** Which of the view's parts the column shows. */
  showParts(parts: { bar: boolean; section: boolean; line: boolean }) {
    this.bar.hidden = !parts.bar;
    this.section.hidden = !parts.section;
    this.line.hidden = !parts.line;
    if (parts.line) this.showLine();
  }

  /**
   * A named place symbol within reach of [point], or null. The OSM name goes to the search, which knows the place by it; a symbol
   * without one is ignored, as the map shows no label for it either (the app's tappedPlace).
   */
  tapped(point: { x: number; y: number }): { name: string; point: Point } | null {
    const layers = PLACE_LAYERS.filter((id) => this.map.getLayer(id));
    if (!layers.length) return null;
    const box: [[number, number], [number, number]] = [
      [point.x - REACH_PX, point.y - REACH_PX],
      [point.x + REACH_PX, point.y + REACH_PX],
    ];
    for (const feature of this.map.queryRenderedFeatures(box, { layers })) {
      const properties = feature.properties ?? {};
      const name = ["name", "name:de", "name:latin"]
        .map((key) => properties[key])
        .find((value) => typeof value === "string" && value.trim() !== "") as string | undefined;
      if (!name) continue;
      const at = feature.geometry.type === "Point" ? feature.geometry.coordinates : null;
      return { name: name.trim(), point: at ? { lat: at[1], lon: at[0] } : pointOf(this.map.unproject([point.x, point.y]).wrap()) };
    }
    return null;
  }

  /**
   * A named place clicked on the map opens the view at once with what the map knows, its name; the own search is then asked for
   * its kind, address, opening hours and contact. Without an answer the view stays with the name.
   */
  openTapped(name: string, point: Point, target: Target) {
    this.openPlace({ name, lat: point.lat, lon: point.lon, detail: null, station: false }, target, false, true);
  }

  /** Back to the map or the planning it was opened from; [focus] puts the keyboard where the view was opened. */
  close(focus: boolean) {
    const view = this.view;
    if (!view) return;
    view.request?.abort();
    this.view = null;
    this.host.closed();
    if (!focus) return;
    if (view.planned && !this.line.hidden) this.line.focus();
    else this.host.focusPlanning();
  }

  showFavorite() {
    if (!this.view) return;
    showStar(this.favorite, this.host.favorites.isFavorite(placeEndpoint(this.view.place)), "Ort merken");
  }

  /** The destination's view, with what it was chosen with; the search adds the rest. */
  private showDestination() {
    const destination = this.host.destination();
    if (!destination || !placeLike(destination)) return;
    const { place, known } = destinationPlace(destination, this.chosen);
    this.openPlace(place, "destination", true, !known);
  }

  private openPlace(place: ShownPlace, target: Target, planned: boolean, ask: boolean) {
    this.host.opening();
    this.view?.request?.abort();
    const name = place.name.trim();
    const loading = ask && name.length >= NAME_LENGTH.min && name.length <= NAME_LENGTH.max;
    const request = loading ? new AbortController() : null;
    const view: OpenPlace = { place, target, loading, planned, request };
    this.view = view;
    this.show();
    this.host.changed();
    this.inSight(place);
    this.closeButton.focus({ preventScroll: true });
    if (!request) return;
    const answered = () => {
      view.loading = false;
      this.show();
      // The sheet grew with what the search knows; the place stays above it.
      this.inSight(view.place);
    };
    placeAt(name, place, request.signal).then(
      (found) => {
        if (this.view !== view) return;
        if (found) {
          // The search's own position and name: the same place as the symbol, within about 100 m.
          view.place = shownPlace(found);
          if (planned) this.chosen = view.place;
        }
        answered();
        this.host.changed();
      },
      () => {
        if (this.view === view) answered();
      },
    );
  }

  /** The map moves the place into its free part only where the column or the sheet would hide it (never under the sheet). */
  private inSight(place: Point) {
    this.host.measure();
    this.map.resize();
    const box = this.map.getContainer();
    const at = this.map.project([place.lon, place.lat]);
    const margin = 40;
    if (at.x < margin || at.y < margin || at.x > box.clientWidth - margin || at.y > box.clientHeight - margin) {
      // Under prefers-reduced-motion MapLibre makes every move without "essential" a jump, so no own check is needed.
      this.map.easeTo({ center: [place.lon, place.lat], duration: 400 });
    }
  }

  private show() {
    const view = this.view;
    if (!view) return;
    const { place } = view;
    this.barName.textContent = place.name;
    this.name.textContent = place.name;
    const position = this.host.position();
    const here = position ? distanceLabel(metresBetween(position, place)) : null;
    const kind = [place.detail, here].filter(Boolean).join(DOT);
    this.kind.textContent = kind;
    this.kind.hidden = kind === "";
    this.loading.hidden = !view.loading;
    const hours = place.details?.openingHours;
    this.hours.replaceChildren(...(hours ? [hoursBlock(hours, nowInKoeln())] : []));
    this.hours.hidden = !hours;
    const rows = detailRows(place.details);
    this.rows.replaceChildren(...rows);
    this.rows.hidden = rows.length === 0;
    this.source.textContent = place.details
      ? "Angaben laut OpenStreetMap, ohne Gewähr."
      : "Keine Öffnungszeiten oder Kontaktdaten bekannt.";
    this.source.hidden = view.loading;
    this.use.textContent = view.planned ? "Zurück zur Route" : view.target === "start" ? "Als Start wählen" : "Route hierhin";
    this.showFavorite();
  }

  private showLine() {
    this.lineState.replaceChildren(...lineState(this.host.destination()?.hours, nowInKoeln()));
  }

  /** The main button: the place becomes the start or destination it was opened for, or the planning returns. */
  private usePlace() {
    const view = this.view;
    if (!view) return;
    if (view.planned) {
      this.close(true);
      return;
    }
    if (view.target === "destination") this.chosen = view.place;
    this.close(false);
    this.host.choose(view.target, placeEndpoint(view.place));
  }
}
