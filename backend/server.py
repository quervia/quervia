"""Own planning endpoint. Only fixed local upstreams, no request/access logging."""

import contextlib
import hashlib
import hmac
import ipaddress
import json
import math
import os
import re
import secrets
import threading
import time
import unicodedata
import urllib.parse
from collections.abc import Callable, Iterable, Mapping
from concurrent.futures import Future, ThreadPoolExecutor, wait
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from socketserver import BaseRequestHandler
from typing import Any

import geoip
import transit
from motis import add_platforms, fill_platforms, motis_time
from release import JSON, Location, Release
from services import Photon, Services, closure_areas, motorway_stretches
from transit import NotPlannable, Unavailable, distance

TILE_PATH = re.compile(r"/tiles/(\d{1,2})/(\d{1,7})/(\d{1,7})\Z")
RELEASE_DIR = os.environ.get("RELEASE_DIR", "/release")
STATE_DIR = os.environ.get("STATE_DIR", "/state")
# Burst size and refill per second for one sender. Measured on the VPS: about 3.4 transit plans/s saturated four
# cores of the router then, so one sender gets a small share of that; a map view needs up to a few hundred tiles at once.
# A guided connection asks for its live state about once a minute; the bucket leaves room for a few riders behind one address.
LIMITS = {
    "transit": (10, 0.2),
    "route": (20, 0.5),
    "search": (60, 3.0),
    "place": (60, 3.0),
    "trips": (10, 0.1),
    # Start, search and place view each ask for the stop they show; a board shown for long asks again now and then.
    "departures": (30, 1.0),
    "tiles": (600, 30.0),
    # The app asks once when it starts without a known position.
    "locate": (10, 0.1),
}
FORGET_AFTER = 300


def point(value: object) -> Location:
    if not isinstance(value, dict):
        raise ValueError("point")
    lat: Any = value.get("lat")
    lon: Any = value.get("lon")
    if (
        type(lat) not in (float, int)
        or type(lon) not in (float, int)
        or not math.isfinite(lat)
        or not math.isfinite(lon)
        or not -90 <= lat <= 90
        or not -180 <= lon <= 180
    ):
        raise ValueError("point")
    return {"lat": lat, "lon": lon}


def transit_point(value: Any) -> Location:
    """A transit start or destination; "station": true marks a station the person chose by name, not a point on the map. "stop"
    names the stop itself by its MOTIS id: a guided connection searched again from the stop the rider gets off at."""
    location = point(value)
    station = value.get("station", False)
    if type(station) is not bool:
        raise ValueError("station")
    stop = value.get("stop")
    if stop is not None and (not isinstance(stop, str) or not STOP_ID.fullmatch(stop)):
        raise ValueError("stop")
    return location | ({"station": True} if station else {}) | ({"stop": stop} if stop else {})


ROUTE_MODES = ("bicycle", "car")


def route(services: Services, release: Release, start: Location, destination: Location, mode: str = "bicycle") -> JSON:
    if mode == "car":
        # The app offers the car only where /status names its area; a shared link or a rollback can still ask for it.
        if not release.graph("car"):
            raise NotPlannable({"error": "no_car"})
        found, motorway, incidents = around_closures(services, release, start, destination)
        # Without fresh jams the route goes out without "traffic", so the app says nothing about jams rather than "none";
        # the same for "incidents".
        traffic = services.traffic.on(found, motorway)
        known = {"traffic": traffic, "incidents": incidents}
        return found | {key: value for key, value in known.items() if value is not None}
    # Every release has a Germany-wide bicycle graph; one without it cannot be planned with (OTP is gone).
    if not release.graph("bicycle"):
        raise Unavailable("bicycle")
    return services.bicycle.route(release, start, destination)


def around_closures(services: Services, release: Release, start: Location, destination: Location) -> tuple[JSON, Any, JSON | None]:
    """The car route, its motorway stretches and its incidents. A route through a closure is planned again with the closed
    carriageways blocked, where the car graph has the landmarks for it; the new route is taken when it passes fewer of the
    closures, and those it no longer passes go out as "avoided". When planning again fails or takes too long, the route through
    the closure goes out with the closure named."""
    found = services.car.route(release, start, destination)
    classes = found.pop("classes", None)
    motorway = motorway_stretches(classes)
    incidents = services.incidents.on(found, motorway)
    if incidents is None:
        return found, motorway, None
    unchanged = found, motorway, {**incidents, "avoided": []}
    closures = incidents["closures"]
    if not closures or not (release.graph("car") or {}).get("landmarks"):
        return unchanged
    try:
        other = services.car.route(release, start, destination, avoid=closure_areas(found["coordinates"], closures, classes))
    except (Unavailable, NotPlannable):
        return unchanged
    other_motorway = motorway_stretches(other.pop("classes", None))
    other_incidents = services.incidents.on(other, other_motorway)
    if other_incidents is None or len(other_incidents["closures"]) >= len(closures):
        return unchanged
    still = {closure["id"] for closure in other_incidents["closures"]}
    avoided = [{"road": closure["road"], "text": closure["text"]} for closure in closures if closure["id"] not in still]
    return other, other_motorway, {**other_incidents, "avoided": avoided}


def departure(date: object, time: object) -> tuple[str, str]:
    """Local date/time in the data region (Europe/Berlin), see motis.motis_time.

    A time in the spring-forward gap does not exist and one in the autumn overlap is ambiguous. The app therefore never sends a
    planned time from a gap or overlap (the user has to pick an unambiguous one) and maps "now" inside the repeated hour
    conservatively before it gets here.
    """
    if not isinstance(date, str) or not isinstance(time, str):
        raise ValueError("time")
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", date) or not re.fullmatch(r"\d{2}:\d{2}", time):
        raise ValueError("time")
    datetime.strptime(f"{date} {time}", "%Y-%m-%d %H:%M")
    return date, time


def strict_bool(value: object, name: str) -> bool:
    """Strict JSON boolean; no truthy strings or numbers."""
    if type(value) is not bool:
        raise ValueError(name)
    return value


def text(value: object) -> str | None:
    return value.strip() if isinstance(value, str) and value.strip() else None


TRIP_ID = re.compile(r"[A-Za-z0-9_.:-]{1,80}")
# GTFS ids may be any text: 930 of DELFI's 542,466 stop ids hold spaces, "#", "/", "+", ">" or umlauts ("de:09162:113:3:BMN 1", 5.12.2026).
# No comma: MOTIS reads a place with commas as coordinates.
STOP_ID = re.compile(r"[^\x00-\x1f\x7f,]{1,80}")
SERVICE_DATE = re.compile(r"\d{4}-\d{2}-\d{2}")


def trip_requests(body: object) -> list[list[str]]:
    trips = body.get("trips") if isinstance(body, dict) else None
    if not isinstance(trips, list) or not 1 <= len(trips) <= 6:
        raise ValueError("trips")
    requests = []
    for item in trips:
        values: list[Any] = [item.get(key) if isinstance(item, dict) else None for key in ("trip", "serviceDate", "from", "to")]
        if (
            not all(isinstance(v, str) for v in values)
            or not SERVICE_DATE.fullmatch(values[1])
            or not TRIP_ID.fullmatch(values[0])
            or not all(STOP_ID.fullmatch(v) for v in values[2:])
        ):
            raise ValueError("trip")
        requests.append(values)
    return requests


def trip_status(release: Release, router: transit.Router, trip: str, service_date: str, boarding: str, alighting: str) -> JSON:
    """The live state of one ride for a guided connection: cancelled, and delays at the boarding and alighting stop."""
    if not release.transit:
        raise Unavailable("transit")
    return router.trip(trip, boarding, alighting)


DEPARTURES_LIMIT = 20


def stop_request(body: JSON) -> tuple[str | None, Location | None, str | None, int, tuple[str, str] | None]:
    """A stop as /departures names it: by MOTIS id ("stop", as a connection's stops carry it), or by the point and name of a
    stop on the map or in the search, which come from OpenStreetMap. limit: departures wanted; date and time: from when."""
    stop = body.get("stop")
    if stop is not None and (not isinstance(stop, str) or not STOP_ID.fullmatch(stop)):
        raise ValueError("stop")
    location = point(body.get("point")) if stop is None else None
    name = validated_query(body["name"]) if stop is None and body.get("name") is not None else None
    limit = body.get("limit", 3)
    if type(limit) is not int or not 1 <= limit <= DEPARTURES_LIMIT:
        raise ValueError("limit")
    when = departure(body.get("date"), body.get("time")) if body.get("date") is not None or body.get("time") is not None else None
    return stop, location, name, limit, when


def stop_departures(
    services: Services,
    release: Release,
    stop: str | None,
    location: Location | None,
    name: str | None,
    limit: int,
    when: tuple[str, str] | None,
) -> JSON:
    """The next departures of a stop and the lines that serve it (MotisRouter.departures), with the platforms DELFI's SIRI
    deliveries name where the timetable has none."""
    if not release.transit:
        raise Unavailable("transit")
    router = services.transit
    if stop is None and location is not None:
        stop = router.stop_at(location, name)
    if stop is None:
        raise NotPlannable({"error": "no_stop"})
    live = services.realtime.fresh()
    try:
        answer = router.departures(stop, motis_time(*when) if when else None, limit, live)
    except transit.OutsideSchedule as reason:
        raise NotPlannable({"error": "outside_schedule", "serviceDays": release.service_days or reason.days}) from None
    if live:
        calls = [
            (departure["trip"], {"id": departure["stop"], "platform": departure["platform"]}, True) for departure in answer["departures"]
        ]
        fill_platforms(calls, services.realtime.platforms)
        for departure, (_, call, _) in zip(answer["departures"], calls, strict=True):
            departure["platform"] = call["platform"]
    return {"live": live, **answer}


def bicycle_access(value: object) -> transit.Bicycle | None:
    """How the first stop is reached: on foot (None), by bicycle, which is left there ("park", Bike & Ride), or also with a
    rental bicycle, to the first stop and from the last ("rental")."""
    if value is None or value in ("park", "rental"):
        return value
    raise ValueError("bicycle")


def validated_query(value: object) -> str:
    if not isinstance(value, str):
        raise ValueError("query")
    text = value.strip()
    if not 2 <= len(text) <= 200 or any(ord(char) < 32 or ord(char) == 127 for char in text):
        raise ValueError("query")
    return text


# A phone number as OSM writes it: digits, a leading plus, spaces and the usual separators.
PHONE = re.compile(r"\+?[0-9][0-9 ()/.\-]{2,30}")
WHEELCHAIR = {"yes": "yes", "designated": "yes", "limited": "limited", "no": "no"}


def detail_text(extra: JSON, keys: Iterable[str], limit: int) -> str | None:
    """The first of the keys with a usable value; OSM separates several values with ";", only the first is shown."""
    for key in keys:
        value = extra.get(key)
        if not isinstance(value, str):
            continue
        value = value.split(";")[0].strip() if key != "opening_hours" else value.strip()
        if value and len(value) <= limit and not any(ord(char) < 32 or ord(char) == 127 for char in value):
            return value
    return None


def place_details(extra: object) -> dict[str, str]:
    """Opening hours, phone, website and wheelchair access of a place, as far as OSM has them; Photon keeps only the
    tags pipeline.search.PLACE_DETAIL_TAGS names. Values are checked here, so the app gets nothing it would have to distrust."""
    if not isinstance(extra, dict):
        return {}
    details = {}
    hours = detail_text(extra, ("opening_hours",), 255)
    if hours:
        details["openingHours"] = hours
    phone = detail_text(extra, ("phone", "contact:phone"), 40)
    if phone and PHONE.fullmatch(phone):
        details["phone"] = phone
    website = detail_text(extra, ("website", "contact:website"), 255)
    if website and "://" not in website and re.match(r"(?i)www\.", website):
        website = "https://" + website
    if website:
        try:
            parts = urllib.parse.urlsplit(website)
            if parts.scheme.lower() in ("http", "https") and parts.hostname and not parts.username and " " not in website:
                details["website"] = website
        except ValueError:
            pass
    tag = extra.get("wheelchair")
    wheelchair = WHEELCHAIR.get(tag) if isinstance(tag, str) else None
    if wheelchair:
        details["wheelchair"] = wheelchair
    return details


def place(feature: JSON, labels: dict[str, str] | None = None) -> JSON:
    """With labels (category -> word), an unnamed place is called by its kind and its street goes to the locality."""
    properties = feature.get("properties") or {}
    street = " ".join(part for part in (properties.get("street"), properties.get("housenumber")) if part)
    label = (labels or {}).get(f"osm.{properties.get('osm_key')}.{properties.get('osm_value')}")
    name = properties.get("name") or label or street
    lon, lat = feature["geometry"]["coordinates"][:2]
    coordinates = point({"lat": float(lat), "lon": float(lon)})
    if not name:
        raise ValueError("name")
    near = properties.get("locality") or properties.get("district")
    town = properties.get("city")
    nameless = not properties.get("name") and label
    locality = ", ".join(dict.fromkeys(part for part in (street if nameless else None, near, town) if part and part != name)) or None
    details = place_details(properties.get("extra"))
    return {
        "name": name,
        "locality": locality,
        "category": properties.get("osm_key"),
        "type": properties.get("osm_value"),
        **coordinates,
        **({"details": details} if details else {}),
    }


def folded(text: str) -> str:
    """Lower case without accents or umlaut dots and with single spaces, so "Cafés", "cafes" and "CAFÉS" are one word."""
    decomposed = unicodedata.normalize("NFKD", text.casefold())
    return " ".join("".join(char for char in decomposed if not unicodedata.combining(char)).split())


def category_terms(path: str) -> tuple[dict[str, list[str]], dict[str, str]]:
    """Search word -> Photon categories, and category -> its first word as the name of unnamed places, from the same list
    Photon loads as classification terms."""
    with open(path, encoding="utf-8") as stream:
        entries = json.load(stream)["classification_terms"]
    terms: dict[str, list[str]] = {}
    labels: dict[str, str] = {}
    for entry in entries:
        category = f"osm.{entry['key']}.{entry['value']}"
        labels.setdefault(category, entry["terms"][0])
        for term in entry["terms"]:
            terms.setdefault(folded(term), []).append(category)
    return terms, labels


CATEGORY_TERMS, CATEGORY_LABELS = category_terms(
    os.environ.get("SEARCH_TERMS", os.path.join(os.path.dirname(os.path.abspath(__file__)), "search_terms.json"))
)
# "Apotheke in der Nähe" asks for the same as "Apotheke"; "Cafés in Ehrenfeld" names the place to look around.
NEARBY = re.compile(r" (?:in der nahe|in meiner nahe|in der umgebung|hier|nahebei|near me|nearby)\Z")
# Only plain prepositions: "Café im Hof" or "Restaurant am Markt" are more likely names than "cafés in the town of Hof".
AROUND = re.compile(r"(.+?) (?:in|bei|nahe) (.+)")
# Places a category search may be centred on; streets and houses would pull in every shop on that street's name.
AROUND_LAYERS = ["city", "district", "locality"]


def category_request(text: str) -> tuple[list[str], str | None] | None:
    """The categories and the place to look around (None: near the user) when the text names a kind of place, else None."""
    words = NEARBY.sub("", folded(text))
    if words in CATEGORY_TERMS:
        return CATEGORY_TERMS[words], None
    around = AROUND.fullmatch(words)
    if around and around.group(1) in CATEGORY_TERMS:
        return CATEGORY_TERMS[around.group(1)], around.group(2)
    return None


def places_of(features: Iterable[JSON], labels: dict[str, str] | None = None) -> list[JSON]:
    places = []
    for feature in features:
        try:
            places.append(place(feature, labels))
        except (KeyError, TypeError, ValueError, IndexError):
            continue
    return places


def photon(index: Photon, parameters: dict[str, Any], labels: dict[str, str] | None = None) -> list[JSON]:
    return places_of(index.features(parameters), labels)


def distinct(places: Iterable[JSON], metres: float) -> list[JSON]:
    """One entry per name within the given distance: long streets and stops come in pieces, a shop as node and building."""
    kept: list[JSON] = []
    for candidate in places:
        same = next((other for other in kept if other["name"] == candidate["name"] and distance(other, candidate) < metres), None)
        if same is None:
            kept.append(candidate)
        elif candidate.get("details") and not same.get("details"):
            # Opening hours are often on the shop's node while the building ranks first.
            same["details"] = candidate["details"]
    return kept


def rounded(near: Mapping[str, Any]) -> Location:
    # Rounded to about a kilometre: enough to rank nearby places first, not enough to locate anyone.
    return {"lat": round(near["lat"], 2), "lon": round(near["lon"], 2)}


def nearby(index: Photon, categories: list[str], center: Mapping[str, Any]) -> list[JSON]:
    """The closest places of these categories within about 3 km of the rounded centre, or within about 13 km when fewer
    than three are that close.

    Photon only gets the rounded centre; the order by distance to the exact one happens here."""
    approximate = rounded(center)
    places: list[JSON] = []
    for reach in (0.03, 0.12):
        span = reach / math.cos(math.radians(approximate["lat"]))
        box = (approximate["lon"] - span, approximate["lat"] - reach, approximate["lon"] + span, approximate["lat"] + reach)
        found = photon(
            index,
            {
                "include": ",".join(categories),
                **approximate,
                "zoom": 16,
                "location_bias_scale": 0,
                "limit": 40,
                "lang": "de",
                "bbox": ",".join(f"{value:.4f}" for value in box),
            },
            CATEGORY_LABELS,
        )
        # The wider box holds everything the narrower one did, so its answer replaces the first.
        places = distinct(sorted(found, key=lambda hit: distance(center, hit)), 50)[:8] or places
        if len(places) >= 3:
            break
    return places


# Stops, platforms and their lifts carry the town in their name ("Oper Köln") without being the place that is meant.
STOP_PARTS = {
    ("highway", "bus_stop"),
    ("highway", "platform"),
    ("highway", "elevator"),
    ("railway", "platform"),
    ("railway", "tram_stop"),
    ("railway", "subway_entrance"),
    ("railway", "stop"),
    ("public_transport", "platform"),
    ("public_transport", "stop_position"),
}
# Small words of town names that never start the town's own adjective ("Frankfurt am Main", "Bad Honnef").
TOWN_FILLERS = {"am", "an", "der", "im", "in", "bei", "ob", "vor", "bad", "st", "sankt"}


def words(text: str) -> list[str]:
    return re.findall(r"\w+", folded(text))


def town_stems(town: str) -> set[str]:
    """The beginnings that name a town inside a place's name: "Köln" for "Kölner Dom", "Aach" for "Aachener Dom", "Münch" for
    "Münchner Freiheit"."""
    stems = set()
    for word in words(town):
        if word in TOWN_FILLERS or len(word) < 3:
            continue
        stems.add(word[:-2] if word.endswith("en") and len(word) > 5 else word)
    return stems


def town_landmark(index: Photon, text: str, near: Location, features: list[JSON], parameters: dict[str, Any]) -> JSON | None:
    """The town's own place of that name for a single word, or None: in Köln "Dom" means the Kölner Dom and "Zoo" the Kölner Zoo.

    Photon ranks a place named exactly like the word (kiosk "Dom") far above "Kölner Dom", which then misses the list even with
    40 hits; with the town added it comes first. The town is the one of the closest hit, so Photon learns nothing new
    about the user."""
    query = words(text)
    if len(query) != 1 or len(query[0]) < 3 or any(char.isdigit() for char in query[0]):
        return None
    towns: list[tuple[float, str]] = []
    for feature in features:
        try:
            town = feature["properties"].get("city")
            lon, lat = feature["geometry"]["coordinates"][:2]
            gap = distance(near, {"lat": float(lat), "lon": float(lon)})
        except (AttributeError, KeyError, TypeError, ValueError, IndexError):
            continue
        if isinstance(town, str) and town.strip() and gap <= 10_000:
            towns.append((gap, town.strip()))
    if not towns:
        return None
    town = min(towns)[1]
    stems = town_stems(town)
    if not stems or any(word.startswith(stem) for word in query for stem in stems):
        return None
    try:
        answer = index.features({**parameters, "q": f"{text} {town}"})
    except Unavailable:
        # The plain answer still stands; only the town's own place is missing from it.
        return None
    for feature in answer:
        properties = feature.get("properties") if isinstance(feature, dict) else None
        if not isinstance(properties, dict):
            continue
        if (properties.get("osm_key"), properties.get("osm_value")) in STOP_PARTS or properties.get("osm_key") == "public_transport":
            continue
        # Only Photon's best answer counts: further down come shops like "Motel One Köln-Neumarkt", not the town's Neumarkt.
        found = places_of([feature])
        if not found:
            return None
        name = words(found[0]["name"])
        named_for_town = any(word.startswith(stem) for word in name if word not in query for stem in stems)
        if set(query) <= set(name) and named_for_town and distance(near, found[0]) <= 30_000:
            return found[0]
        return None
    return None


def search(index: Photon, text: str, near: Location | None = None) -> list[JSON]:
    request = category_request(text)
    if request:
        categories, where = request
        if where:
            # The place's own coordinates are public; only the user's position is withheld beyond about a kilometre.
            found = photon(
                index, {"q": where, "limit": 1, "lang": "de", "layer": AROUND_LAYERS, **({**rounded(near), "zoom": 12} if near else {})}
            )
            center: Mapping[str, Any] | None = found[0] if found else None
        else:
            center = near
        places = nearby(index, categories, center) if center else []
        if places:
            return places
    # "Hbf" is how stations are written on signs; the index only knows the full word.
    text = re.sub(r"(?i)\bhbf\b", "Hauptbahnhof", text)
    parameters = {"q": text, "limit": 12, "lang": "de"}
    if near:
        parameters |= {**rounded(near), "zoom": 14, "location_bias_scale": 0.1}
    features = index.features(parameters)
    places = places_of(features)
    landmark = town_landmark(index, text, near, features, parameters) if near else None
    return distinct(([landmark] if landmark else []) + places, 500)[:8]


# The kinds of OSM place that are stops: a search hit of these kinds carries the lines that leave there.
STOP_KINDS = {
    ("highway", "bus_stop"),
    ("railway", "station"),
    ("railway", "halt"),
    ("railway", "tram_stop"),
    ("public_transport", "station"),
    ("public_transport", "stop_position"),
    ("public_transport", "platform"),
    ("railway", "stop"),
    ("amenity", "bus_station"),
}
# At most this many stop hits of one search are asked for their lines, two short requests to MOTIS each.
STOP_HITS_WITH_LINES = 4
# Lines and nearest stops are extras: a search or a place waits at most this long for them, whatever MOTIS does.
STOP_EXTRAS_SECONDS = 2.0
# Shared by all requests, so a hanging MOTIS ties up a few threads, never one per search.
STOP_EXTRAS = ThreadPoolExecutor(max_workers=8, thread_name_prefix="stop-extras")


def with_stop_lines(services: Services, release: Release | None, places: list[JSON]) -> list[JSON]:
    """The hits that are stops with the lines that leave there in the next hours ("lines"). The search never fails for them: a
    stop the timetable does not know, or a timetable that cannot answer in time, leaves the hit as it was."""
    if release is None or not release.transit:
        return places
    stops = [hit for hit in places if (hit.get("category"), hit.get("type")) in STOP_KINDS][:STOP_HITS_WITH_LINES]
    asked = [(hit, STOP_EXTRAS.submit(services.transit.lines_at, {"lat": hit["lat"], "lon": hit["lon"]}, hit["name"])) for hit in stops]
    wait([future for _, future in asked], timeout=STOP_EXTRAS_SECONDS)
    for hit, future in asked:
        lines = answer_of(future)
        if lines:
            hit["lines"] = lines
    return places


def with_nearest_stop(services: Services, release: Release | None, found: JSON | None) -> JSON | None:
    """A place with the nearest stop within about ten minutes on foot ("nearestStop"); without one, for a place that is a stop
    itself, or without an answer of the timetable in time, the place as it was."""
    if found is None or release is None or not release.transit:
        return found
    if (found.get("category"), found.get("type")) in STOP_KINDS:
        return found
    asked = STOP_EXTRAS.submit(services.transit.nearest_stop, {"lat": found["lat"], "lon": found["lon"]})
    wait([asked], timeout=STOP_EXTRAS_SECONDS)
    stop = answer_of(asked)
    return {**found, "nearestStop": stop} if stop else found


def answer_of(asked: Future[Any]) -> Any:
    """What an extra request answered, or None while it still runs or after it failed. One not started yet is dropped, so a slow
    timetable does not pile up requests nobody waits for any more."""
    if not asked.done():
        asked.cancel()
        return None
    if asked.exception() is not None:
        return None
    return asked.result()


def place_at(index: Photon, name: str, near: Location) -> JSON | None:
    """The search entry of a place tapped on the map: the same name within about 100 m of its symbol, or None.

    Only the public place's own position goes to Photon, never the user's."""
    reach = 0.001
    span = reach / math.cos(math.radians(near["lat"]))
    box = (near["lon"] - span, near["lat"] - reach, near["lon"] + span, near["lat"] + reach)
    found = photon(
        index,
        {
            "q": name,
            "lat": round(near["lat"], 3),
            "lon": round(near["lon"], 3),
            "zoom": 18,
            "location_bias_scale": 0,
            "limit": 10,
            "lang": "de",
            "bbox": ",".join(f"{value:.4f}" for value in box),
        },
    )
    wanted = folded(name)
    matches = [hit for hit in found if folded(hit["name"]) == wanted and distance(hit, near) <= 120]
    if not matches:
        return None
    # A shop is often both a node and a building; the one with details and then the closer one is meant.
    best = min(matches, key=lambda hit: (not hit.get("details"), distance(hit, near)))
    details = next((hit["details"] for hit in matches if hit.get("details")), None)
    return {**best, **({"details": details} if details else {})}


def maintenance() -> bool:
    """Set by data_release.py while services switch to another data release."""
    return os.path.exists(os.path.join(STATE_DIR, "maintenance"))


def maintenance_probe(token: str | None) -> bool:
    """The switch's own probes carry the random token written into the maintenance flag; nobody else passes."""
    try:
        with open(os.path.join(STATE_DIR, "maintenance"), encoding="ascii") as stream:
            expected = stream.read().strip()
    except (OSError, ValueError):
        return False
    return bool(expected) and isinstance(token, str) and hmac.compare_digest(token, expected)


def data_status(services: Services, release: Release) -> JSON:
    return {"maintenance": maintenance(), "release": release.status(), "realtime": services.realtime.fresh()}


class RateLimiter:
    """Token buckets per sender, only in memory. Senders are kept as digests under a key that dies with the process."""

    def __init__(self, clock: Callable[[], float] = time.monotonic) -> None:
        self.clock, self.key, self.lock = clock, secrets.token_bytes(32), threading.Lock()
        self.buckets: dict[tuple[bytes, str], tuple[float, float]] = {}
        self.swept = clock()

    def sender(self, address: str) -> bytes:
        ip = ipaddress.ip_address(address.strip())
        if ip.version == 6 and ip.ipv4_mapped:
            ip = ip.ipv4_mapped
        # One IPv6 subscriber usually holds a whole /64, so per-address buckets would not slow anyone down.
        network = ipaddress.ip_network(f"{ip}/64", strict=False) if ip.version == 6 else ip
        return hmac.new(self.key, str(network).encode(), hashlib.sha256).digest()[:16]

    def allow(self, kind: str, address: str) -> int | None:
        """None if allowed, otherwise the seconds after which the next request of this kind gets through."""
        capacity, rate = LIMITS[kind]
        now = self.clock()
        with self.lock:
            if now - self.swept > 60:
                self.buckets = {key: value for key, value in self.buckets.items() if now - value[1] <= FORGET_AFTER}
                self.swept = now
            key = (self.sender(address), kind)
            tokens, updated = self.buckets.get(key, (capacity, now))
            tokens = min(capacity, tokens + (now - updated) * rate)
            if tokens < 1:
                self.buckets[key] = (tokens, now)
                return math.ceil((1 - tokens) / rate)
            self.buckets[key] = (tokens - 1, now)
            return None


LIMITER = RateLimiter()
GEOIP = geoip.Table()


def rough_place(forwarded: str | None) -> Location | None:
    """The city of the address the TLS proxy saw, or None. Only that address is looked up, never one a client names,
    so the gateway is no lookup service for other addresses. Nothing about it is kept."""
    if not forwarded:
        return None
    found = GEOIP.lookup(forwarded.split(",")[-1])
    return {"lat": found[0], "lon": found[1]} if found else None


class Handler(BaseHTTPRequestHandler):
    server: "Server"

    # Seconds a connection may stay silent while the gateway reads a request or writes its answer. Without it a
    # request that announces a body and never sends it holds its thread for good, and every connection gets one.
    timeout = 15

    # Never call the default HTTP access logger: request paths can contain viewed tile coordinates.
    def log_message(self, *_: Any) -> None:
        pass

    def respond(
        self,
        status: int,
        body: object,
        content_type: str = "application/json",
        encoding: str | None = None,
        headers: Iterable[tuple[str, str]] = (),
    ) -> None:
        if not isinstance(body, bytes):
            body = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        if encoding:
            self.send_header("Content-Encoding", encoding)
        for name, value in headers:
            self.send_header(name, value)
        self.end_headers()
        with contextlib.suppress(BrokenPipeError, ConnectionResetError):
            self.wfile.write(body)

    def limited(self, kind: str) -> bool:
        """Only the TLS proxy sets X-Forwarded-For; without it the request came from the server itself (loopback port)."""
        forwarded = self.headers.get("X-Forwarded-For")
        if not forwarded:
            return False
        try:
            wait = LIMITER.allow(kind, forwarded.split(",")[-1])
        except ValueError:
            wait = None
        if wait is None:
            return False
        self.respond(429, {"error": "rate_limited"}, headers=[("Retry-After", str(wait))])
        return True

    def do_GET(self) -> None:
        if self.path == "/health":
            self.respond(200, {"status": "up"})
            return
        if self.path == "/status":
            self.respond(200, data_status(self.server.services, self.server.release()))
            return
        if self.path == "/locate":
            if not self.limited("locate"):
                self.respond(200, {"place": rough_place(self.headers.get("X-Forwarded-For"))})
            return
        match = TILE_PATH.fullmatch(self.path)
        if not match:
            self.respond(404, {"error": "not_found"})
            return
        z, x, y = map(int, match.groups())
        if z > 14 or x >= 2**z or y >= 2**z:
            self.respond(400, {"error": "invalid_tile"})
            return
        if self.limited("tiles"):
            return
        try:
            # World tiles reach several hundred KB; pass Martin's gzip through instead of inflating it for the client.
            gzip = "gzip" in (self.headers.get("Accept-Encoding") or "")
            status, tile, encoding = self.server.services.tiles.tile(z, x, y, gzip)
        except Exception:
            self.respond(502, {"error": "tiles_unavailable"})
            return
        self.respond(status, tile, "application/x-protobuf", encoding)

    def json_body(self) -> JSON:
        size = int(self.headers.get("Content-Length", "0"))
        if not 0 < size <= 4096:
            raise ValueError("length")
        body = json.loads(self.rfile.read(size))
        if not isinstance(body, dict):
            raise ValueError("body")
        return body

    def do_POST(self) -> None:
        handler = {
            "/route": self.post_route,
            "/search": self.post_search,
            "/place": self.post_place,
            "/transit": self.post_transit,
            "/trips": self.post_trips,
            "/departures": self.post_departures,
        }.get(self.path)
        if not handler:
            self.respond(404, {"error": "not_found"})
            return
        if maintenance() and not maintenance_probe(self.headers.get("X-Maintenance-Probe")):
            self.respond(503, {"error": "maintenance"})
            return
        if self.limited(self.path.strip("/")):
            return
        try:
            body = self.json_body()
        except (ValueError, TypeError):
            self.respond(400, {"error": "invalid_request"})
            return
        handler(body)

    def post_route(self, body: JSON) -> None:
        try:
            start, destination = point(body.get("start")), point(body.get("destination"))
            mode = body.get("mode", "bicycle")
            if mode not in ROUTE_MODES:
                raise ValueError("mode")
        except (ValueError, TypeError):
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            self.respond(200, route(self.server.services, self.server.release(), start, destination, mode))
        except NotPlannable as reason:
            self.respond(422, reason.body)
        except Exception:
            self.respond(502, {"error": "routing_unavailable"})

    def post_transit(self, body: JSON) -> None:
        try:
            start, destination = transit_point(body.get("start")), transit_point(body.get("destination"))
            date, time = departure(body.get("date"), body.get("time"))
            latest_arrival = strict_bool(body.get("arriveBy", False), "arriveBy")
            bicycle = bicycle_access(body.get("bicycle"))
            regional = strict_bool(body.get("regionalOnly", False), "regionalOnly")
        except (ValueError, TypeError):
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            services = self.server.services
            answer = transit.plan(
                self.server.release(),
                services.transit,
                services.realtime.fresh(),
                start,
                destination,
                date,
                time,
                latest_arrival,
                bicycle,
                regional,
            )
            add_platforms(answer["connections"], services.realtime.platforms)
            self.respond(200, answer)
        except NotPlannable as reason:
            self.respond(422, reason.body)
        except Exception:
            self.respond(502, {"error": "routing_unavailable"})

    def post_trips(self, body: JSON) -> None:
        try:
            requests = trip_requests(body)
        except (ValueError, TypeError, AttributeError):
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            release = self.server.release()
            services = self.server.services
            self.respond(
                200,
                {"live": services.realtime.fresh(), "trips": [trip_status(release, services.transit, *request) for request in requests]},
            )
        except Exception:
            self.respond(502, {"error": "routing_unavailable"})

    def post_departures(self, body: JSON) -> None:
        try:
            request = stop_request(body)
        except (ValueError, TypeError):
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            self.respond(200, stop_departures(self.server.services, self.server.release(), *request))
        except NotPlannable as reason:
            self.respond(422, reason.body)
        except Exception:
            self.respond(502, {"error": "routing_unavailable"})

    def optional_release(self) -> Release | None:
        """The active release for what only adds to an answer; the search answers without one."""
        try:
            return self.server.release()
        except Exception:
            return None

    def post_search(self, body: JSON) -> None:
        try:
            text = validated_query(body.get("query"))
            near = point(body["near"]) if body.get("near") is not None else None
        except ValueError:
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            services = self.server.services
            places = with_stop_lines(services, self.optional_release(), search(services.search, text, near))
            self.respond(200, {"places": places})
        except Exception:
            self.respond(502, {"error": "search_unavailable"})

    def post_place(self, body: JSON) -> None:
        try:
            name = validated_query(body.get("name"))
            near = point(body.get("point"))
        except ValueError:
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            services = self.server.services
            found = with_nearest_stop(services, self.optional_release(), place_at(services.search, name, near))
            self.respond(200, {"place": found})
        except Exception:
            self.respond(502, {"error": "search_unavailable"})


class Server(ThreadingHTTPServer):
    def __init__(
        self,
        address: tuple[str, int],
        handler: Callable[..., BaseRequestHandler],
        release: Callable[[], Release] = lambda: Release.load(RELEASE_DIR),
        services: Services | None = None,
    ) -> None:
        """release gives the active release; each request calls it once and plans with that one only. services are the own
        services behind the gateway; without them those of the Compose stack."""
        super().__init__(address, handler)
        self.release, self.services = release, services or Services.of()

    def handle_error(self, request: Any, client_address: Any) -> None:
        """The default prints a traceback whose locals can hold request content; the client already got its answer."""


if __name__ == "__main__":
    Server((os.environ.get("BIND_HOST", "0.0.0.0"), int(os.environ.get("PORT", "8080"))), Handler).serve_forever()
