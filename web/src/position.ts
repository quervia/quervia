import type { Map as MapLibreMap } from "maplibre-gl";
import { type Endpoint, type Point, roughLocation } from "./api";
import { positionLabel } from "./directions";
import { el, element } from "./dom";
import type { MapScene } from "./mapScene";
import { flyCloser } from "./mapScene";

export const LOCATE_ZOOM = 15;
/** A position less accurate than this opens the map on its area, not on the street. */
const ROUGH_FIX_METRES = 500;
const AREA_ZOOM = 13;
const ROUGH_ZOOM = 11;
const GEOIP_CREDIT = { text: "IP Geolocation by DB-IP", link: "https://db-ip.com", licence: "CC BY 4.0" };

/** A shared route leaves the own position out, so the phone starts at its own position instead. */
const ownPositions = new WeakSet<Endpoint>();

export function positionEndpoint(fix: GeolocationCoordinates): Endpoint {
  const endpoint = { lat: fix.latitude, lon: fix.longitude, label: positionLabel(fix.accuracy) };
  ownPositions.add(endpoint);
  return endpoint;
}

export const isOwnPosition = (endpoint: Endpoint) => ownPositions.has(endpoint);

/** Whether the person allowed the position before, so it can be asked for without a prompt. */
async function geolocationAllowed(): Promise<boolean> {
  if (!("geolocation" in navigator) || !navigator.permissions) return false;
  return navigator.permissions.query({ name: "geolocation" }).then(
    (permission) => permission.state === "granted",
    () => false,
  );
}

export interface PositionHost {
  /** A new position, or none after the person refused it. */
  moved(fix: GeolocationCoordinates | null): void;
  /** No position could be found; true when the planning explains it, else the map's own line does. */
  failed(denied: boolean): boolean;
}

/** The own position, only after a click and only while the page is visible. */
export class OwnPosition {
  private fix: GeolocationCoordinates | null = null;
  private readonly button = element<HTMLButtonElement>("locate");
  private readonly message = element<HTMLDivElement>("position-message");
  private watch: number | null = null;
  /** The person asked for the position, so it is watched again once the page is visible again. */
  private wanted = false;
  private centerOnFix = false;

  constructor(
    private readonly map: MapLibreMap,
    private readonly host: PositionHost,
  ) {
    // The button joins MapLibre's control stack above the zoom buttons, so it can never cover them.
    map.addControl(
      {
        onAdd: () => el("div", "maplibregl-ctrl locate-control", this.button),
        onRemove: () => {},
      },
      "bottom-right",
    );
    this.button.addEventListener("click", () => this.locate());
    document.addEventListener("visibilitychange", () => {
      if (document.hidden) this.stop();
      else if (this.wanted) this.start();
    });
  }

  get current(): GeolocationCoordinates | null {
    return this.fix;
  }

  get point(): Point | null {
    return this.fix ? { lat: this.fix.latitude, lon: this.fix.longitude } : null;
  }

  /** The position with the radius the browser reports, as the map shows it. */
  get located(): (Point & { accuracy: number }) | null {
    return this.fix ? { lat: this.fix.latitude, lon: this.fix.longitude, accuracy: this.fix.accuracy } : null;
  }

  /** Watches the position for the planning's start. */
  want() {
    this.wanted = true;
    this.start();
  }

  private locate() {
    if (!("geolocation" in navigator)) {
      this.say("Dieser Browser kann keinen Standort bestimmen. Wähle Orte über die Suche.");
      return;
    }
    this.wanted = true;
    if (this.fix) {
      this.flyTo(this.fix);
    } else {
      this.centerOnFix = true;
      this.say("Standort wird bestimmt …");
    }
    this.start();
  }

  private say(text: string) {
    this.message.textContent = text;
    this.message.hidden = text === "";
  }

  private flyTo(fix: GeolocationCoordinates) {
    flyCloser(this.map, [fix.longitude, fix.latitude], LOCATE_ZOOM);
  }

  private start() {
    if (this.watch !== null) return;
    this.watch = navigator.geolocation.watchPosition(
      (fix) => this.fixed(fix.coords),
      (error) => this.failed(error),
      { enableHighAccuracy: true, maximumAge: 10_000, timeout: 20_000 },
    );
  }

  private stop() {
    if (this.watch !== null) navigator.geolocation.clearWatch(this.watch);
    this.watch = null;
  }

  private fixed(fix: GeolocationCoordinates) {
    this.fix = fix;
    this.say("");
    if (this.centerOnFix) {
      this.centerOnFix = false;
      this.flyTo(fix);
    }
    this.host.moved(fix);
  }

  private failed(error: GeolocationPositionError) {
    const denied = error.code === error.PERMISSION_DENIED;
    if (denied) {
      this.stop();
      this.wanted = false;
      this.fix = null;
      this.host.moved(null);
    }
    if (this.host.failed(denied)) return;
    if (denied) {
      this.say("Der Standort ist nicht freigegeben. Erlaube ihn in den Einstellungen des Browsers oder wähle Orte über die Suche.");
    } else if (!this.fix) {
      this.say("Der Standort ist gerade nicht verfügbar. Bitte gleich noch einmal versuchen oder Orte über die Suche wählen.");
    }
  }
}

/**
 * The first view: where the person is, without asking. With the position allowed before, the browser's last position (up to a
 * day old) or a new one; otherwise, or when there is none, the city the own service finds for the connection's IP address.
 * Never once the map was moved by hand or [planned] says something is planned.
 */
export function showWhereThePersonIs(map: MapLibreMap, scene: MapScene, planned: () => boolean) {
  let open = true;
  map.on("movestart", (event) => {
    if ((event as { originalEvent?: Event }).originalEvent) open = false;
  });
  const startAt = (point: Point, zoom: number, rough = false) => {
    if (!open || planned()) return;
    open = false;
    map.jumpTo({ center: [point.lon, point.lat], zoom });
    if (rough) scene.credit("geoip", GEOIP_CREDIT);
  };
  const rough = () =>
    roughLocation().then((point) => {
      if (point) startAt(point, ROUGH_ZOOM, true);
    });
  return async () => {
    if (!(await geolocationAllowed())) return rough();
    navigator.geolocation.getCurrentPosition(
      (fix) =>
        startAt({ lat: fix.coords.latitude, lon: fix.coords.longitude }, fix.coords.accuracy > ROUGH_FIX_METRES ? AREA_ZOOM : LOCATE_ZOOM),
      () => {
        void rough();
      },
      { maximumAge: 24 * 60 * 60_000, timeout: 10_000 },
    );
  };
}

export interface StartHost {
  hasStart(): boolean;
  setStart(endpoint: Endpoint): void;
  /** The next search hit or map click goes to the start. */
  selectStart(): void;
  say(text: string, error?: boolean): void;
}

/** "Mein Standort als Start": the own position becomes the start once it is found, or the planning says why it is not. */
export class PositionStart {
  private locating = false;

  constructor(
    private readonly position: OwnPosition,
    private readonly button: HTMLButtonElement,
    private readonly host: StartHost,
  ) {
    button.addEventListener("click", () => this.use());
  }

  use() {
    if (!("geolocation" in navigator)) {
      this.host.say("Dieser Browser kann keinen Standort bestimmen. Start suchen oder auf der Karte antippen.", true);
      return;
    }
    if (this.position.current) {
      this.host.setStart(positionEndpoint(this.position.current));
      return;
    }
    if (!this.host.hasStart()) this.host.selectStart();
    this.show(true);
    this.host.say("");
    this.position.want();
  }

  /** As in the app: the route starts at the own position, but only once the person has allowed it before and [wanted] still holds. */
  useIfAllowed(wanted: () => boolean) {
    void geolocationAllowed().then((allowed) => {
      if (allowed && wanted()) this.use();
    });
  }

  /** The start was chosen otherwise, or the planning closed. */
  stop() {
    this.show(false);
  }

  fixed(fix: GeolocationCoordinates) {
    if (this.locating) this.host.setStart(positionEndpoint(fix));
  }

  /** True when the failure concerns the start and was said. */
  failed(denied: boolean): boolean {
    if (!this.locating) return false;
    this.show(false);
    // Point the next map click at the start only when there is none yet; never redirect a pending destination choice.
    if (!this.host.hasStart()) this.host.selectStart();
    this.host.say(
      denied
        ? "Standort nicht freigegeben. Start suchen oder auf der Karte antippen – die Planung funktioniert auch ohne Standort. Die Freigabe lässt sich in den Einstellungen des Browsers ändern."
        : "Aktueller Standort gerade nicht ermittelbar. Erneut versuchen – oder Start suchen bzw. auf der Karte antippen.",
      true,
    );
    return true;
  }

  private show(locating: boolean) {
    this.locating = locating;
    this.button.disabled = locating;
    this.button.textContent = locating ? "Standort wird ermittelt …" : "Mein Standort als Start";
  }
}
