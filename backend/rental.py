"""Fetches the public GBFS feeds of nextbike's systems in Germany and of Call a Bike on a fixed timer (`rental.py`) and writes them as files into
the volume the transit service (MOTIS) reads its rental bicycles from. Like realtime-fetch it is the only one with
internet, takes no requests and sends nothing that depends on a user: the same files every minute, whether anyone plans or not.

Layout, as MOTIS reads a GBFS directory: per group (nextbike, callabike) <RENTAL_DIR>/<group>/manifest.json lists the systems
(Lamassu format), and each system has its own folder with gbfs.json and one <feed>.json per feed. A system whose station status is older than STALE_AFTER leaves
the manifest, so MOTIS never sends anyone to bicycles that may long be gone. A group without any such system lists the stand-in
EMPTY instead: MOTIS 2.11.4 stops updating rentals for good at a manifest without systems."""

import contextlib
import gzip
import io
import json
import os
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor

RENTAL_DIR = os.environ.get("RENTAL_DIR", "/rental")
# nextbike's own list of its systems ("countries" are brands such as KVB-Rad, each with its domain); nextbike publishes no
# GBFS manifest. Every system's GBFS lives at GBFS_URL with its domain.
SYSTEMS_URL = "https://api.nextbike.net/maps/nextbike-live.json?list_cities=1"
GBFS_URL = "https://gbfs.nextbike.net/maps/gbfs/v2/nextbike_{domain}/gbfs.json"
# Call a Bike (Deutsche Bahn Connect) as MobiData BW of the NVBW republishes it, open and without a key; dl-de/by-2-0, with the
# NVBW named where the data is shown. Only this one system of MobiData BW: its nextbike systems are fetched from nextbike itself.
FIXED = {"callabike": {"callabike": "https://api.mobidata-bw.de/sharing/gbfs/v2/callabike/gbfs"}}
# Only these hosts are ever asked, also when a discovery file names another one.
HOSTS = ("api.nextbike.net", "gbfs.nextbike.net", "api.mobidata-bw.de")
COUNTRY = "DE"
GROUP = "nextbike"
# One folder, and one feed for MOTIS, per group.
GROUPS = (GROUP, *FIXED)
# The feeds MOTIS reads; system_hours, system_regions and system_pricing_plans stay out.
FEEDS = (
    "system_information",
    "vehicle_types",
    "station_information",
    "station_status",
    "free_bike_status",
    "vehicle_status",
    "geofencing_zones",
)
# The system a group lists when none of its own can be planned with: a folder with a system but no stations and no bicycles.
# At a manifest without systems MOTIS 2.11.4 waits on an empty set of tasks that never ends, and with it every rental update
# until the transit service restarts (nobody got a rental bicycle for 25 hours). Fixed upstream after 2.11.4, in
# update_aggregated_feed_provider_feeds. nextbike's systems are called nextbike_<domain>, Call a Bike's callabike.
EMPTY = "keine"
EMPTY_FEEDS = {
    "system_information": {"system_id": EMPTY, "language": "de", "name": "Keine Leihräder", "timezone": "Europe/Berlin"},
    "station_information": {"stations": []},
    "station_status": {"stations": []},
}
# Without these a system cannot be planned with; the others are optional.
REQUIRED = ("system_information", "station_information", "station_status")
# What changes by the minute; the rest (names, places, zones) at most hourly, whatever ttl a feed announces.
LIVE_FEEDS = ("station_status", "free_bike_status", "vehicle_status")
INTERVAL = 60
STATIC_INTERVAL = 3600
# Which systems exist is asked once a day; a failed attempt again after DISCOVERY_RETRY.
DISCOVERY_INTERVAL = 24 * 3600
DISCOVERY_RETRY = 600
STALE_AFTER = 300
# KVB-Rad's free_bike_status alone is 850 KB a minute, Call a Bike's 2.3 MB; compressed, all of Germany stays a few megabytes.
MAX_BYTES = 32 << 20
USER_AGENT = "quervia-rental"
# A few systems at a time, so one round stays well within the minute.
PARALLEL = 4
LANGUAGES = ("de", "en")


def allowed(url):
    parts = urllib.parse.urlsplit(url)
    return parts.scheme == "https" and parts.hostname in HOSTS and parts.port is None


def get(url):
    if not allowed(url):
        raise ValueError("host")
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept-Encoding": "gzip"})
    with urllib.request.urlopen(request, timeout=30) as response:
        body = response.read(MAX_BYTES + 1)
        if response.headers.get("Content-Encoding") == "gzip" and len(body) <= MAX_BYTES:
            with gzip.GzipFile(fileobj=io.BytesIO(body)) as unpacked:
                body = unpacked.read(MAX_BYTES + 1)
    if len(body) > MAX_BYTES:
        raise ValueError("too large")
    value = json.loads(body)
    if not isinstance(value, dict):
        raise ValueError("not an object")
    return value


def domains(listing, country=COUNTRY):
    """The domains of nextbike's systems in one country, from its own list."""
    found = []
    for brand in listing.get("countries") or []:
        if not isinstance(brand, dict) or brand.get("country") != country:
            continue
        domain = brand.get("domain")
        if isinstance(domain, str) and domain.isascii() and domain.isalnum() and domain not in found:
            found.append(domain)
    return found


def feed_urls(discovery):
    """Feed name -> URL from a GBFS 2 discovery file, in German where there is German."""
    data = discovery.get("data")
    if not isinstance(data, dict):
        raise ValueError("discovery")
    languages = [language for language in LANGUAGES if language in data] + [language for language in data if language not in LANGUAGES]
    for language in languages:
        feeds = data[language].get("feeds") if isinstance(data[language], dict) else None
        if isinstance(feeds, list):
            urls = {
                feed["name"]: feed["url"]
                for feed in feeds
                if isinstance(feed, dict) and feed.get("name") in FEEDS and isinstance(feed.get("url"), str) and allowed(feed["url"])
            }
            if urls:
                return language, urls
    raise ValueError("discovery")


def write_json(path, value):
    """Replaced in one step, so MOTIS never reads half a file."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    partial = f"{path}.partial"
    with open(partial, "w", encoding="utf-8") as file:
        json.dump(value, file, ensure_ascii=False, separators=(",", ":"))
    os.replace(partial, path)


class System:
    def __init__(self, system_id, language, urls, group=GROUP):
        self.id, self.language, self.urls, self.group = system_id, language, urls, group
        # Per feed: when it was last written and when it is asked again.
        self.written, self.due = {}, {}

    def discovery(self):
        """The discovery file MOTIS reads for the feed names, only of feeds already written; the URLs stay nextbike's, MOTIS reads
        the files next to it."""
        return {
            "last_updated": int(time.time()),
            "ttl": STATIC_INTERVAL,
            "version": "2.3",
            "data": {self.language: {"feeds": [{"name": name, "url": url} for name, url in self.urls.items() if name in self.written]}},
        }

    def refresh(self, folder, now):
        """Fetches the feeds that are due; a failing feed keeps its last file and is asked again next round."""
        for name, url in self.urls.items():
            if self.due.get(name, 0) > now:
                continue
            try:
                value = get(url)
            except Exception:
                continue
            interval = INTERVAL if name in LIVE_FEEDS else STATIC_INTERVAL
            # MOTIS reads a file again after its ttl; it is written anew at least that often.
            write_json(os.path.join(folder, f"{name}.json"), {**value, "ttl": interval})
            self.written[name], self.due[name] = now, now + interval

    def usable(self, now):
        return all(name in self.written for name in REQUIRED) and now - self.written["station_status"] <= STALE_AFTER


def discover(listing=None):
    """The German nextbike systems and Call a Bike with their feeds; a system whose discovery fails is left out this time, also
    when nextbike's own list cannot be had."""
    found = [
        (GROUP, f"nextbike_{domain}", GBFS_URL.format(domain=domain))
        for domain in domains(listing if listing is not None else get(SYSTEMS_URL))
    ]
    found += [(group, system_id, url) for group, systems in FIXED.items() for system_id, url in systems.items()]
    systems = {}
    for group, system_id, url in found:
        try:
            language, urls = feed_urls(get(url))
        except Exception:
            continue
        if all(name in urls for name in REQUIRED):
            systems[system_id] = System(system_id, language, urls, group)
    return systems


def manifest(systems, now, group=GROUP):
    listed = [system.id for system in systems.values() if system.group == group and system.usable(now)] or [EMPTY]
    return {
        "last_updated": int(now),
        "ttl": INTERVAL,
        "version": "2.3",
        "systems": [{"id": system_id, "url": system_id} for system_id in listed],
    }


def write_empty(folder, now):
    """The stand-in's feeds as MOTIS reads them from a folder; it takes only the feed names from the discovery file."""
    for name, data in EMPTY_FEEDS.items():
        write_json(os.path.join(folder, f"{name}.json"), {"last_updated": int(now), "ttl": STATIC_INTERVAL, "version": "2.3", "data": data})
    write_json(
        os.path.join(folder, "gbfs.json"),
        {
            "last_updated": int(now),
            "ttl": STATIC_INTERVAL,
            "version": "2.3",
            "data": {"de": {"feeds": [{"name": name, "url": f"{name}.json"} for name in EMPTY_FEEDS]}},
        },
    )


def round_trip(root, systems, now):
    def refresh(system):
        target = os.path.join(root, system.group, system.id)
        system.refresh(target, now)
        if system.usable(now):
            write_json(os.path.join(target, "gbfs.json"), system.discovery())

    with ThreadPoolExecutor(PARALLEL) as pool:
        list(pool.map(refresh, systems.values()))
    # Every group gets its manifest, also one without a system of its own, so MOTIS never reads a group's last systems after
    # they went stale; then it lists the stand-in, whose files are there before the manifest names it.
    for group in GROUPS:
        listed = manifest(systems, now, group)
        if listed["systems"] == [{"id": EMPTY, "url": EMPTY}]:
            write_empty(os.path.join(root, group, EMPTY), now)
        write_json(os.path.join(root, group, "manifest.json"), listed)


def keep_fetching(root, stopped, clock=time.time):
    systems, discovered = {}, None
    while not stopped.is_set():
        now = clock()
        if discovered is None or now - discovered >= (DISCOVERY_INTERVAL if systems else DISCOVERY_RETRY):
            try:
                found = discover()
                # Without nextbike's list, the systems already known stay; one that is gone leaves with the next good list.
                if not any(system.group == GROUP for system in found.values()):
                    found = {**{key: value for key, value in systems.items() if value.group == GROUP}, **found}
                # Feeds already fetched stay; a system nextbike no longer lists leaves.
                systems = {
                    key: systems[key] if key in systems and systems[key].urls == value.urls else value for key, value in found.items()
                }
            except Exception:
                pass
            discovered = now
        with contextlib.suppress(OSError):
            round_trip(root, systems, now)
        stopped.wait(max(1, INTERVAL - (clock() - now)))


if __name__ == "__main__":
    if sys.argv[1:]:
        raise SystemExit("usage: rental.py")
    keep_fetching(RENTAL_DIR, threading.Event())
