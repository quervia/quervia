import type { Endpoint, Place, PlaceDetails, Point } from "./api";
import { DOT } from "./text";

// Same wording as the app's PlaceKinds.kt, so a hit reads alike in both.
const placeTypes: Record<string, Record<string, string>> = {
  railway: {
    station: "Bahnhof",
    halt: "Haltepunkt",
    platform: "Bahnsteig",
    stop: "Halteposition",
    tram_stop: "Straßenbahnhaltestelle",
    subway_entrance: "U-Bahn-Eingang",
  },
  public_transport: { station: "Bahnhof", platform: "Bahnsteig", stop_position: "Haltestelle", stop_area: "Haltestelle" },
  highway: { bus_stop: "Bushaltestelle", platform: "Bussteig" },
  building: { train_station: "Bahnhofsgebäude" },
  amenity: {
    university: "Universität",
    school: "Schule",
    hospital: "Krankenhaus",
    townhall: "Rathaus",
    library: "Bibliothek",
    place_of_worship: "Gotteshaus",
    restaurant: "Restaurant",
    cafe: "Café",
    pharmacy: "Apotheke",
    parking: "Parkplatz",
    bicycle_parking: "Fahrradparkplatz",
    kindergarten: "Kita",
    atm: "Geldautomat",
    post_box: "Briefkasten",
    parcel_locker: "Paketstation",
    fast_food: "Imbiss",
    bar: "Bar",
    pub: "Kneipe",
    biergarten: "Biergarten",
    ice_cream: "Eiscafé",
    bank: "Bank",
    post_office: "Post",
    doctors: "Arztpraxis",
    dentist: "Zahnarztpraxis",
    cinema: "Kino",
    theatre: "Theater",
  },
  // Shops with opening hours are what the place view is mostly opened for; their kind says more than "Geschäft".
  shop: {
    bakery: "Bäckerei",
    supermarket: "Supermarkt",
    butcher: "Metzgerei",
    kiosk: "Kiosk",
    convenience: "Lebensmittel",
    chemist: "Drogerie",
    florist: "Blumenladen",
    hairdresser: "Friseur",
    clothes: "Bekleidung",
    shoes: "Schuhgeschäft",
    books: "Buchhandlung",
    bicycle: "Fahrradladen",
    optician: "Optiker",
    hardware: "Baumarkt",
    doityourself: "Baumarkt",
    electronics: "Elektronik",
    beverages: "Getränkemarkt",
    department_store: "Kaufhaus",
    mall: "Einkaufszentrum",
  },
  place: {
    house: "Adresse",
    city: "Stadt",
    town: "Stadt",
    village: "Dorf",
    suburb: "Ortsteil",
    quarter: "Stadtviertel",
    neighbourhood: "Viertel",
    square: "Platz",
  },
  tourism: { museum: "Museum", hotel: "Hotel", zoo: "Zoo", attraction: "Sehenswürdigkeit" },
  leisure: { park: "Park", stadium: "Stadion", sports_centre: "Sportzentrum" },
};

const placeCategories: Record<string, string> = {
  building: "Gebäude",
  highway: "Straße",
  place: "Ort",
  railway: "Bahnanlage",
  public_transport: "ÖPNV",
  amenity: "Einrichtung",
  shop: "Geschäft",
  tourism: "Tourismus",
  leisure: "Freizeit",
  office: "Büro",
  historic: "Historischer Ort",
  natural: "Natur",
  landuse: "Gebiet",
  boundary: "Gebiet",
  waterway: "Gewässer",
  man_made: "Bauwerk",
  craft: "Handwerk",
  aeroway: "Luftverkehr",
  emergency: "Notfalleinrichtung",
  healthcare: "Gesundheit",
  club: "Verein",
  bridge: "Brücke",
  power: "Energieanlage",
  military: "Militärgelände",
};

export function placeKind(category?: string | null, type?: string | null): string {
  return (category && type && placeTypes[category]?.[type]) || (category && placeCategories[category]) || "Ort";
}

// A search hit for a railway station, where transit should start or end at the trains (the app's isStation).
const stations = new Set(["railway/station", "railway/halt", "public_transport/station", "building/train_station"]);

export function isStation(category?: string | null, type?: string | null): boolean {
  return stations.has(`${category}/${type}`);
}

/** Kinds that name an address, a street or an area rather than a place with opening hours or contact details. */
const areaKinds = new Set([...Object.values(placeTypes.place), "Ort", "Straße", "Gebiet"]);

/**
 * A destination with something to see in the place view: opening hours, or the kind of a shop, station or sight. An
 * address, a point on the map or the own position has nothing beyond what the planning shows (the app's Endpoint.placeLike).
 */
export function placeLike(endpoint: { label: string; detail?: string; hours?: string } | null): boolean {
  if (!endpoint?.label) return false;
  return endpoint.hours !== undefined || (endpoint.detail !== undefined && !areaKinds.has(endpoint.detail.split(/[ \u00A0]· /)[0]));
}

/** A place as the place view shows it: name, "kind · place", the station mark and what OSM knows about it. */
export interface ShownPlace extends Point {
  name: string;
  detail: string | null;
  station: boolean;
  details?: PlaceDetails;
}

export const shownPlace = (place: Place): ShownPlace => ({
  name: place.name,
  lat: place.lat,
  lon: place.lon,
  station: isStation(place.category, place.type),
  detail: [place.category ? placeKind(place.category, place.type) : null, place.locality].filter(Boolean).join(DOT) || null,
  ...(place.details ? { details: place.details } : {}),
});

/** The place as a start or destination, keeping its kind and opening hours for the planning's line and the saved lists. */
export const placeEndpoint = (place: ShownPlace): Endpoint => ({
  lat: place.lat,
  lon: place.lon,
  label: place.name,
  ...(place.station ? { station: true } : {}),
  ...(place.detail ? { detail: place.detail } : {}),
  ...(place.details?.openingHours ? { hours: place.details.openingHours } : {}),
});

/** The place view of a destination: what it was chosen with, if [chosen] is that place; else what the destination keeps. */
export function destinationPlace(destination: Endpoint, chosen: ShownPlace | null): { place: ShownPlace; known: boolean } {
  if (chosen && chosen.lat === destination.lat && chosen.lon === destination.lon && chosen.name === destination.label) {
    return { place: chosen, known: true };
  }
  const place: ShownPlace = {
    name: destination.label,
    lat: destination.lat,
    lon: destination.lon,
    detail: destination.detail ?? null,
    station: destination.station === true,
    ...(destination.hours ? { details: { openingHours: destination.hours } } : {}),
  };
  return { place, known: false };
}
