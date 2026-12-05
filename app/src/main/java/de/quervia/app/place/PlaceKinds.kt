package de.quervia.app.place

import de.quervia.app.data.isOwnPosition
import de.quervia.app.data.label
import de.quervia.app.planner.Endpoint
import de.quervia.app.planner.label
import de.quervia.app.transit.label

private val placeTypes = mapOf(
    "railway" to mapOf(
        "station" to "Bahnhof",
        "halt" to "Haltepunkt",
        "platform" to "Bahnsteig",
        "stop" to "Halteposition",
        "tram_stop" to "Straßenbahnhaltestelle",
        "subway_entrance" to "U-Bahn-Eingang"
    ),
    "public_transport" to mapOf(
        "station" to "Bahnhof",
        "platform" to "Bahnsteig",
        "stop_position" to "Haltestelle",
        "stop_area" to "Haltestelle"
    ),
    "highway" to mapOf("bus_stop" to "Bushaltestelle", "platform" to "Bussteig"),
    "building" to mapOf("train_station" to "Bahnhofsgebäude"),
    "amenity" to mapOf(
        "university" to "Universität", "school" to "Schule", "hospital" to "Krankenhaus", "townhall" to "Rathaus",
        "library" to "Bibliothek", "place_of_worship" to "Gotteshaus", "restaurant" to "Restaurant", "cafe" to "Café",
        "pharmacy" to "Apotheke", "parking" to "Parkplatz", "bicycle_parking" to "Fahrradparkplatz", "kindergarten" to "Kita",
        "atm" to "Geldautomat", "post_box" to "Briefkasten", "parcel_locker" to "Paketstation", "fast_food" to "Imbiss", "bar" to "Bar",
        "pub" to "Kneipe", "biergarten" to "Biergarten", "ice_cream" to "Eiscafé", "bank" to "Bank", "post_office" to "Post",
        "doctors" to "Arztpraxis", "dentist" to "Zahnarztpraxis", "cinema" to "Kino", "theatre" to "Theater"
    ),
    // Shops with opening hours are what the place view is mostly opened for; their kind says more than "Geschäft".
    "shop" to mapOf(
        "bakery" to "Bäckerei", "supermarket" to "Supermarkt", "butcher" to "Metzgerei", "kiosk" to "Kiosk",
        "convenience" to "Lebensmittel", "chemist" to "Drogerie", "florist" to "Blumenladen", "hairdresser" to "Friseur",
        "clothes" to "Bekleidung", "shoes" to "Schuhgeschäft", "books" to "Buchhandlung", "bicycle" to "Fahrradladen",
        "optician" to "Optiker", "hardware" to "Baumarkt", "doityourself" to "Baumarkt", "electronics" to "Elektronik",
        "beverages" to "Getränkemarkt", "department_store" to "Kaufhaus", "mall" to "Einkaufszentrum"
    ),
    "place" to mapOf(
        "house" to "Adresse",
        "city" to "Stadt",
        "town" to "Stadt",
        "village" to "Dorf",
        "suburb" to "Ortsteil",
        "quarter" to "Stadtviertel",
        "neighbourhood" to "Viertel",
        "square" to "Platz"
    ),
    "tourism" to mapOf("museum" to "Museum", "hotel" to "Hotel", "zoo" to "Zoo", "attraction" to "Sehenswürdigkeit"),
    "leisure" to mapOf("park" to "Park", "stadium" to "Stadion", "sports_centre" to "Sportzentrum")
)

private val placeCategories = mapOf(
    "building" to "Gebäude", "highway" to "Straße", "place" to "Ort", "railway" to "Bahnanlage", "public_transport" to "ÖPNV",
    "amenity" to "Einrichtung", "shop" to "Geschäft", "tourism" to "Tourismus", "leisure" to "Freizeit", "office" to "Büro",
    "historic" to "Historischer Ort", "natural" to "Natur", "landuse" to "Gebiet", "boundary" to "Gebiet", "waterway" to "Gewässer",
    "man_made" to "Bauwerk", "craft" to "Handwerk", "aeroway" to "Luftverkehr", "emergency" to "Notfalleinrichtung",
    "healthcare" to "Gesundheit", "club" to "Verein", "bridge" to "Brücke", "power" to "Energieanlage", "military" to "Militärgelände"
)

private val stations = setOf("railway" to "station", "railway" to "halt", "public_transport" to "station", "building" to "train_station")

/** A search hit for a railway station, where transit should start or end at the trains. */
internal fun isStation(category: String?, type: String?): Boolean = (category to type) in stations

internal fun placeKind(category: String?, type: String?): String = placeTypes[category]?.get(type) ?: placeCategories[category] ?: "Ort"

/** Kinds that name an address, a street or an area rather than a place with opening hours or contact details. */
private val areaKinds = placeTypes.getValue("place").values.toSet() + setOf("Ort", "Straße", "Gebiet")

/**
 * A destination with something to see in the place view: opening hours, or the kind of a shop, station or sight. An
 * address, a point on the map or the own position has nothing beyond what the planning shows.
 */
internal val Endpoint.placeLike: Boolean
    get() = label != null && !isOwnPosition && (hours != null || detail?.substringBefore(" · ")?.let { it !in areaKinds } == true)
