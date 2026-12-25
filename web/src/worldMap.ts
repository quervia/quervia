import { AttributionControl, getGlobalDispatcher, Map as MapLibreMap, NavigationControl, setWorkerUrl } from "maplibre-gl";
// Bundled under its own hashed name; MapLibre would otherwise look for it next to the main bundle.
import workerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?url";
import { element } from "./dom";
import { POI_KINDS, poiSymbol, STOP_IMAGE, stopSymbol, worldStyle } from "./mapStyle";

/**
 * The map of the page in the light or dark scheme of the browser, following it; [schemeChanged] redraws what the page itself
 * coloured for the scheme. Tiles that do not load leave the map blank there; that is said, with what to do, and the line goes
 * once tiles load again. The same holds for the map's worker, without which there is no map at all; it is started again.
 */
export function worldMap(origin: string, dark: MediaQueryList, schemeChanged: () => void): MapLibreMap {
  setWorkerUrl(workerUrl);
  const map = new MapLibreMap({
    container: "map",
    style: worldStyle(origin, dark.matches),
    // Where the app starts too: Köln.
    center: [6.96, 50.94],
    zoom: 12.4,
    attributionControl: false,
    maxPitch: 0,
  });
  map.addControl(new AttributionControl({ compact: false }), "bottom-right");
  map.addControl(new NavigationControl({ showCompass: false }), "bottom-right");

  // Place symbols are drawn here instead of loaded as a sprite; MapLibre asks for each one the style uses.
  const kinds = new Map(POI_KINDS.map((kind) => [kind.image, kind]));
  const pixelRatio = () => window.devicePixelRatio || 1;
  map.setMissingStyleImageResolver((id) => {
    const kind = kinds.get(id);
    const ratio = pixelRatio();
    const image = id === STOP_IMAGE ? stopSymbol(ratio, dark.matches) : kind && poiSymbol(kind, ratio, dark.matches);
    if (image && !map.hasImage(id)) map.addImage(id, image, { pixelRatio: ratio });
  });
  dark.addEventListener("change", () => {
    map.setStyle(worldStyle(origin, dark.matches));
    schemeChanged();
    // Place symbols that outlive the style change are redrawn for the new scheme; any other is asked for again.
    for (const [id, kind] of kinds) {
      const image = map.hasImage(id) && poiSymbol(kind, pixelRatio(), dark.matches);
      if (image) map.updateImage(id, image);
    }
    const stop = map.hasImage(STOP_IMAGE) && stopSymbol(pixelRatio(), dark.matches);
    if (stop) map.updateImage(STOP_IMAGE, stop);
  });

  const message = element<HTMLDivElement>("map-message");
  const fromWorld = (event: unknown) => (event as { sourceId?: string }).sourceId === "world";
  let failed = false;
  const say = (text: string) => {
    failed = true;
    message.textContent = text;
    message.hidden = false;
  };
  map.on("error", (event) => {
    if (!fromWorld(event)) return;
    say(
      navigator.onLine === false
        ? "Keine Internetverbindung: Die Karte zeigt nur, was schon geladen ist. Suche und Planung gehen wieder, sobald die Verbindung zurück ist."
        : "Teile der Karte konnten nicht geladen werden. Die Karte versucht es beim Verschieben oder Zoomen erneut; Suche und Planung funktionieren weiter.",
    );
  });
  map.on("data", (event) => {
    if (!failed || event.dataType !== "source" || !fromWorld(event) || !(event as { tile?: unknown }).tile) return;
    failed = false;
    message.hidden = true;
  });
  restartFailedWorkers(() =>
    say(
      "Die Karte konnte nicht geladen werden und wird gleich erneut geladen. Hilft das nicht, lade die Seite neu; Suche und Planung funktionieren weiter.",
    ),
  );
  return map;
}

/** Between two attempts to start the workers: at once, then ever longer up to this. */
const LONGEST_RESTART_WAIT_MS = 30_000;

/**
 * MapLibre asks for its worker script once. When that request fails (a change of the network is enough), the map stays empty and
 * its "load" never comes, so the workers are started again until they answer; [failed] says so each time.
 */
function restartFailedWorkers(failed: () => void) {
  const workers = getGlobalDispatcher();
  let restarting = false;
  let wait = 0;
  workers.on("error", async ({ error }) => {
    // MapLibre logs an error only while nobody listens for it.
    console.error(error);
    // An error inside a running worker comes here too; that worker still answers.
    if (restarting) return;
    restarting = true;
    if (!(await workers.ping())) {
      failed();
      await new Promise((resolve) => window.setTimeout(resolve, wait));
      wait = Math.min(LONGEST_RESTART_WAIT_MS, 2 * wait || 1_000);
      await workers.ensureWorkers();
    }
    restarting = false;
  });
}
