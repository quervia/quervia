import type { Endpoint } from "./api";
import { mapPointLabel } from "./directions";

/**
 * A route handed to Quervia for Android: `https://quervia.de/route#from=…&to=…&mode=…`. Everything is in the part
 * after `#`, which a browser never sends to a server; the app reads the same format (RouteLink.kt). Without the app the
 * same link opens the route on this website.
 */
export type SharedMode = "bicycle" | "transit" | "walk" | "car";

export interface SharedRoute {
  /** Null: the receiving phone starts at its own position, once that is allowed there. */
  start: Endpoint | null;
  destination: Endpoint;
  mode: SharedMode;
}

export const ROUTE_PATH = "/route";
/** The map's own address (backend/Caddyfile); "/" is the page about Quervia. */
export const MAP_PATH = "/karte";
export const APP_PACKAGE = "de.quervia.app";
const MAX_NAME = 200;

/** About a metre; more digits would only lengthen the link and the QR code. */
const coordinate = (value: number) => value.toFixed(5).replace(/\.?0+$/, "");

export function routeFragment(route: SharedRoute): string {
  const parts = new URLSearchParams();
  const put = (prefix: "from" | "to", point: Endpoint) => {
    parts.set(prefix, `${coordinate(point.lat)},${coordinate(point.lon)}`);
    parts.set(`${prefix}Name`, point.label.slice(0, MAX_NAME));
    if (point.station) parts.set(`${prefix}Station`, "1");
  };
  if (route.start) put("from", route.start);
  put("to", route.destination);
  parts.set("mode", route.mode);
  return parts.toString();
}

export const routeLink = (route: SharedRoute, origin: string) => `${origin}${ROUTE_PATH}#${routeFragment(route)}`;

function point(parts: URLSearchParams, prefix: "from" | "to"): Endpoint | null {
  const match = /^(-?\d{1,2}(?:\.\d{1,7})?),(-?\d{1,3}(?:\.\d{1,7})?)$/.exec(parts.get(prefix) ?? "");
  if (!match) return null;
  const lat = Number(match[1]);
  const lon = Number(match[2]);
  if (Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
  const name = (parts.get(`${prefix}Name`) ?? "").trim().slice(0, MAX_NAME);
  return { lat, lon, label: name || mapPointLabel(lat, lon), ...(parts.get(`${prefix}Station`) === "1" ? { station: true } : {}) };
}

/** The route in a link's `#` part, or null when it names no valid destination; a broken start only drops the start. */
export function parseRoute(fragment: string): SharedRoute | null {
  const parts = new URLSearchParams(fragment.replace(/^#/, ""));
  const destination = point(parts, "to");
  if (!destination) return null;
  const mode = parts.get("mode");
  return { start: point(parts, "from"), destination, mode: mode === "transit" || mode === "walk" || mode === "car" ? mode : "bicycle" };
}

/**
 * Chrome on Android opens an app for a link only when the link leaves the site, so "In der App öffnen" uses an intent
 * link. Its own `#` part is the intent, so the route travels as the extra "route"; without the app Chrome opens the same
 * route here instead.
 */
export function androidIntent(route: SharedRoute, origin: string): string {
  const host = new URL(origin).host;
  return (
    `intent://${host}${ROUTE_PATH}#Intent;scheme=https;package=${APP_PACKAGE};` +
    `S.route=${encodeURIComponent(routeFragment(route))};S.browser_fallback_url=${encodeURIComponent(routeLink(route, origin))};end`
  );
}
