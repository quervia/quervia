"""The update timer: renews the active release when its timetable is republished, and its OSM extract and search index weekly."""

from datetime import UTC, datetime, timedelta

from pipeline import build, feeds, graphs, search, sources, stack, store, tiles

# gtfs.de publishes on Saturday, mostly around 09:30-10:00 UTC (likely an hour earlier in summer), but on 28.11.2026 already at
# 02:38. The timer polls every 15 minutes in the night hours and every 5 minutes in the morning hours (UTC); update() only asks
# gtfs.de that often until this Saturday's publication is in.
NIGHT_PUBLICATION_HOURS = range(8)
PUBLICATION_HOURS = range(8, 13)
SATURDAY = 5
# A timetable-only release keeps the active OSM extract and search index; this renews them at night, at least weekly.
BASE_MAX_AGE = timedelta(days=6)
BASE_REFRESH_HOURS = range(1, 5)


def publication_check_due(now, last_publication):
    """In the Saturday windows the timer fires every 15 or 5 minutes; once this week's timetables are in, hourly is enough again."""
    if now.weekday() != SATURDAY or (now.hour not in NIGHT_PUBLICATION_HOURS and now.hour not in PUBLICATION_HOURS):
        return True
    return last_publication is None or now - last_publication > timedelta(days=1) or now.minute < 5


def base_refresh_due(now, current, last_attempt):
    # Not in Saturday's night: a new OSM extract computes all routes' courses afresh (about 1.5 hours), and the update would wait
    # that long to take over gtfs.de's new timetables, whose realtime does not match the old ones. Sunday instead.
    if now.hour not in BASE_REFRESH_HOURS or now.weekday() == SATURDAY or last_attempt == now.date().isoformat():
        return False
    retrieved = current.get("sources", {}).get(sources.GERMANY_OSM_SOURCE, {}).get("retrievedAt")
    return not retrieved or now - datetime.fromisoformat(retrieved) >= BASE_MAX_AGE


def reusable_base(active, current):
    osm = sources.GERMANY_OSM_SOURCE
    return search.reusable_search(active, current) and bool(
        current.get("sources", {}).get(osm) and (store.RELEASES / active / osm).exists()
    )


def renew(active, current, base, attempt, timeout, now):
    store.prune()
    full = base is None
    bicycle = graphs.renewed("bicycle", current, full, now)
    # Two new graphs would both start fresh on the validation stack and make the night's build twice as long; the car waits for
    # the next full refresh, about a week later.
    car = graphs.renewed("car", current, full and bicycle == current.get("bicycle"), now)
    world = tiles.active_world(active, current)
    release = build.release(build.Recipe(bicycle=bicycle, car=car, timetable=feeds.timetable_of(current), base=base, world=world))
    # Only a release that got built counts as an attempt: a failed download is tried again on the next run.
    store.save_registry({**store.registry(), **attempt})
    stack.validate(release, timeout)
    stack.activate(release, timeout)
    store.prune()


def publication(values):
    """What lastAttempt records for the publications of a timetable: one source's Last-Modified as is (as before DELFI),
    several as a list."""
    return values[0] if len(values) == 1 else list(values)


def update(timeout=900, now=None):
    """Follows the publications of the active release's timetable: realtime only matches the newest timetables, and gtfs.de's
    trip ids change with every publication. A new publication only renews timetables and graph; OSM and search follow at night
    once they are BASE_MAX_AGE old. Each publication and each night is attempted once, so a release that fails validation is not
    rebuilt every run."""
    now = now or datetime.now(UTC)
    state = store.registry()
    active = state.get("active")
    current = store.manifest(active) if active else {}
    names = feeds.PUBLICATIONS[feeds.timetable_of(current)]
    known = [current.get("sources", {}).get(name, {}).get("lastModified") for name in names]
    attempted = state.get("lastAttempt")
    seen = [sources.http_date(value) for value in [*known, *(attempted if isinstance(attempted, list) else [attempted])]]
    if publication_check_due(now, max((moment for moment in seen if moment), default=None)):
        announced = publication([sources.published(sources.SOURCES[name]["url"], since=since) for name, since in zip(names, known)])
        if announced not in (publication(known), attempted):
            renew(active, current, active if reusable_base(active, current) else None, {"lastAttempt": announced}, timeout, now)
            return
        print(f"No new timetables since {announced}")
    if base_refresh_due(now, current, state.get("lastBaseAttempt")):
        renew(active, current, None, {"lastBaseAttempt": now.date().isoformat()}, timeout, now)
