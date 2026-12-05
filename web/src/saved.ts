import type { Endpoint } from "./api";

/** As the app's SavedDestinations.kt: ten recent destinations, fifty favourites, newest first. */
export const MAX_RECENTS = 10;
export const MAX_FAVORITES = 50;

const KEY = "quervia.destinations";

export interface SavedDestinations {
  favorites: Endpoint[];
  recents: Endpoint[];
}

/** One place is one point: the same point under another name stays one entry, as in the app. */
const same = (a: Endpoint, b: Endpoint) => a.lat === b.lat && a.lon === b.lon;

export const isFavorite = (saved: SavedDestinations, endpoint: Endpoint) => saved.favorites.some((it) => same(it, endpoint));

export const withFavorite = (saved: SavedDestinations, endpoint: Endpoint): SavedDestinations => ({
  ...saved,
  favorites: [endpoint, ...saved.favorites.filter((it) => !same(it, endpoint))].slice(0, MAX_FAVORITES),
});

export const withoutFavorite = (saved: SavedDestinations, endpoint: Endpoint): SavedDestinations => ({
  ...saved,
  favorites: saved.favorites.filter((it) => !same(it, endpoint)),
});

export const withRecent = (saved: SavedDestinations, endpoint: Endpoint): SavedDestinations => ({
  ...saved,
  recents: [endpoint, ...saved.recents.filter((it) => !same(it, endpoint))].slice(0, MAX_RECENTS),
});

export const withoutRecents = (saved: SavedDestinations): SavedDestinations => ({ ...saved, recents: [] });

/** A stored place, or null when it is not one; a broken entry costs only itself, never the whole list. */
function endpoint(value: unknown): Endpoint | null {
  if (typeof value !== "object" || value === null) return null;
  const { lat, lon, label, station, detail, hours } = value as Record<string, unknown>;
  if (typeof lat !== "number" || typeof lon !== "number" || !Number.isFinite(lat) || !Number.isFinite(lon)) return null;
  if (Math.abs(lat) > 90 || Math.abs(lon) > 180 || typeof label !== "string" || label.trim() === "") return null;
  // Kind and opening hours come along where they were saved with the place; anything odd costs only them.
  const text = (it: unknown, limit: number) => (typeof it === "string" && it.trim() !== "" && it.length <= limit ? it : undefined);
  return plain({ lat, lon, label, station: station === true, detail: text(detail, 200), hours: text(hours, 255) });
}

/** Only the fields that carry something, so stored entries stay as small as before. */
function plain({ lat, lon, label, station, detail, hours }: Endpoint): Endpoint {
  return { lat, lon, label, ...(station ? { station: true } : {}), ...(detail ? { detail } : {}), ...(hours ? { hours } : {}) };
}

function list(value: unknown, max: number): Endpoint[] {
  return Array.isArray(value)
    ? value
        .map(endpoint)
        .filter((it): it is Endpoint => it !== null)
        .slice(0, max)
    : [];
}

/**
 * Only in this browser (localStorage), never on the server. Storage can be missing or refuse (private windows, blocked
 * site data); then the lists are simply empty and saving does nothing, the page works on without them.
 */
export function loadSaved(): SavedDestinations {
  try {
    const stored = JSON.parse(window.localStorage.getItem(KEY) ?? "null") as Record<string, unknown> | null;
    return { favorites: list(stored?.favorites, MAX_FAVORITES), recents: list(stored?.recents, MAX_RECENTS) };
  } catch {
    return { favorites: [], recents: [] };
  }
}

/** False when the browser did not keep the lists. */
export function storeSaved(saved: SavedDestinations): boolean {
  try {
    window.localStorage.setItem(KEY, JSON.stringify({ favorites: saved.favorites.map(plain), recents: saved.recents.map(plain) }));
    return true;
  } catch {
    return false;
  }
}
