"""Versioned public data releases for map, search and routing: build, validate, activate, roll back.

A release is built next to the active one from public bulk downloads only, checked, validated on a separate stack and
only then activated. A failing step never replaces the last good release. No user request triggers anything here.

    python3 backend/data_release.py build        # download, check and build a new release (graph, tiles, search)
    python3 backend/data_release.py build --new-bicycle-graph   # the same with a new Germany-wide bicycle graph
    python3 backend/data_release.py build --new-car-graph       # the same with a new Germany-wide car graph
    python3 backend/data_release.py validate ID  # probe the release on a separate stack
    python3 backend/data_release.py activate ID  # switch the live stack, roll back automatically on failure
    python3 backend/data_release.py rollback     # switch back to the previous release
    python3 backend/data_release.py status
    python3 backend/data_release.py prune        # remove releases that are neither active nor previous
    python3 backend/data_release.py update       # on new timetables or a weekly due OSM and search refresh: build, validate, activate;
                                                 # also renews the GeoIP table (geoip.py) once DB-IP publishes a new month
"""

import argparse
import fcntl
import json
import sys

import geoip
from pipeline import Rejected, build, feeds, graphs, search, stack, store, tiles, update


def status():
    state = store.registry()
    print(json.dumps({"active": state["active"], "previous": state["previous"], "maintenance": store.MAINTENANCE.exists()}, indent=2))
    if state.get("switchingTo"):
        print(f"Interrupted switch to {state['switchingTo']}: the live stack may run either release; run activate again.")
    for folder, value in store.manifests().items():
        timetable, osm = value["timetable"], value["osm"]["replicationTimestamp"]
        print(
            f"{folder.name}: timetable {feeds.timetable_of(value)} {timetable['firstDay']}..{timetable['lastDay']}, OSM {osm},"
            f" validated {value.get('validation', {}).get('passed')}"
        )


def recipe(arguments):
    """What the build command builds from: the active release's graphs, timetable and, with --keep-active-base, its base."""
    active = store.registry().get("active")
    current = store.manifest(active) if active else {}
    keep = arguments.keep_active_base
    # Before the graphs, which take up to 70 minutes.
    if keep and not search.reusable_search(active, current):
        raise Rejected("the active release has no search index to take over")
    return build.Recipe(
        bicycle=graphs.street_graph("bicycle", arguments.inputs) if arguments.new_bicycle_graph else current.get("bicycle"),
        car=graphs.street_graph("car", arguments.inputs) if arguments.new_car_graph else current.get("car"),
        timetable=arguments.timetable or feeds.timetable_of(current),
        base=active if keep else None,
        world=tiles.active_world(active, current) if keep else None,
        extract=arguments.world_extract,
        inputs=arguments.inputs,
    )


def parser():
    commands_parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = commands_parser.add_subparsers(dest="command", required=True)
    build_parser = commands.add_parser("build")
    build_parser.add_argument(
        "--inputs",
        help="folder with the files named in SOURCES (and bicycle.osm.pbf or car.osm.pbf for a new graph) instead of downloading",
    )
    build_parser.add_argument(
        "--world-extract", metavar="W,S,E,N", help="cut this bounding box from the world tiles instead of downloading the planet"
    )
    build_parser.add_argument(
        "--new-bicycle-graph", action="store_true", help="build a new Germany-wide bicycle graph instead of taking over the active one"
    )
    build_parser.add_argument(
        "--new-car-graph", action="store_true", help="build a new Germany-wide car graph instead of taking over the active one"
    )
    build_parser.add_argument(
        "--keep-active-base", action="store_true", help="take over the active release's world tiles, search index and Germany's streets"
    )
    build_parser.add_argument(
        "--timetable",
        choices=sorted(feeds.TIMETABLES),
        help="build from this timetable instead of the active release's (gtfs.de without an active release)",
    )
    for name in ("validate", "activate"):
        commands.add_parser(name).add_argument("release")
    for name in ("rollback", "status", "prune", "update"):
        commands.add_parser(name)
    return commands_parser


def main():
    arguments = parser().parse_args()
    try:
        if arguments.command == "status":
            return status()
        store.REGISTRY.parent.mkdir(parents=True, exist_ok=True)
        with store.REGISTRY.with_suffix(".lock").open("a") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                raise Rejected("another data release command is running; retry when it finishes") from None
            if arguments.command == "build":
                build.release(recipe(arguments))
            elif arguments.command in ("validate", "activate"):
                {"validate": stack.validate, "activate": stack.activate}[arguments.command](arguments.release)
            else:
                if arguments.command == "update":
                    # Rides on the update timer instead of a timer of its own: at most one attempt a day, never failing the update.
                    geoip.refresh(store.DATA / "geoip" / "de.bin")
                {"rollback": stack.rollback, "prune": store.prune, "update": update.update}[arguments.command]()
    except Rejected as reason:
        sys.exit(f"Rejected: {reason}")


if __name__ == "__main__":
    main()
