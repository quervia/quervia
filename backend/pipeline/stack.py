"""Running a release: validated on a stack of its own next to the live one, then activated on the live stack, which rolls back
to the previous release when the probes fail."""

import os
import secrets
import time
from datetime import UTC, datetime

from release import Release

from pipeline import Rejected, docker, graphs, probes, store

SERVICES = (
    "edge",
    "gateway",
    "realtime-fetch",
    "rental-fetch",
    "traffic-fetch",
    "realtime",
    "search",
    "bicycle",
    "car",
    "transit",
    "tiles",
)
# Services a release may leave out: the car graph with its jams, and rental bicycles.
OPTIONAL_SERVICES = ("car", "traffic-fetch", "rental-fetch")


def compose_environment(release, port):
    value = store.manifest(release)
    # Releases from before the world map carry their own regional MBTiles; they still start, but the app's style no longer fits them.
    tiles = value.get("tiles", {}).get("file", "region.mbtiles")
    graph, car = value.get("bicycle", {}).get("graph"), value.get("car", {}).get("graph")
    return {
        "OPEN_MAPS_DATA_DIR": str(store.RELEASES / release),
        "OPEN_MAPS_SEARCH_VOLUME": value["searchVolume"],
        "OPEN_MAPS_PORT": str(port),
        "OPEN_MAPS_TILES_FILE": tiles,
        "OPEN_MAPS_TILES_SOURCE": tiles.rsplit(".", 1)[0],
        **({"OPEN_MAPS_BICYCLE_DIR": str(store.BICYCLE / graph / "graph")} if graph else {}),
        **({"OPEN_MAPS_CAR_DIR": str(store.CAR / car / "graph")} if car else {}),
        **({"OPEN_MAPS_CAR_CONFIG": graphs.LANDMARKS_CONFIG} if car and value["car"].get("landmarks") else {}),
        # Always named: compose would otherwise take the live release's config from .env for a graph it does not fit.
        **({"OPEN_MAPS_BICYCLE_CONFIG": graphs.ELEVATION_CONFIG if value["bicycle"].get("elevation") else "bicycle.yml"} if graph else {}),
    }


def stack_services(value, search=True):
    """The services a release runs; one without a car graph plans no car routes and needs no jams, and rental bicycles are
    fetched only for releases whose MOTIS reads them."""
    planned = Release(value)
    return tuple(
        name
        for name in SERVICES
        if (search or name != "search")
        and (planned.graph("car") or name not in ("car", "traffic-fetch"))
        and (planned.rental or name != "rental-fetch")
    )


def write_env(release):
    store.ENV.write_text("".join(f"{key}={value}\n" for key, value in compose_environment(release, docker.LIVE_PORT).items()))


def compose(project, environment, *arguments):
    docker.run(["docker", "compose", "-f", str(store.ROOT / "compose.yaml"), "-p", project, *arguments], env={**os.environ, **environment})


def serves_live_search(value):
    active = store.registry().get("active")
    return bool(active) and active != value["id"] and store.manifest(active).get("searchVolume") == value["searchVolume"]


def validate(release, timeout=900):
    """Runs the release on its own stack and port next to the live one; the live stack is untouched."""
    value = store.manifest(release)
    environment = compose_environment(release, docker.VALIDATION_PORT)
    # A second Photon on the volume the live search runs on would corrupt its index; activation probes that search instead.
    search = not serves_live_search(value)
    started = time.monotonic()
    compose(docker.VALIDATION_PROJECT, environment, "up", "-d", "--build", "--quiet-pull", *stack_services(value, search))
    try:
        failures = probes.wait_until_answering(docker.VALIDATION_PORT, value, timeout, search=search, project=docker.VALIDATION_PROJECT)
    finally:
        compose(docker.VALIDATION_PROJECT, environment, "down")
    value["validation"] = {
        "at": datetime.now(UTC).isoformat(),
        "passed": not failures,
        "failures": failures,
        "seconds": round(time.monotonic() - started),
        "searchProbed": search,
    }
    store.save_manifest(release, value)
    if failures:
        raise Rejected("validation failed: " + "; ".join(failures))
    print(f"Release {release} validated in {value['validation']['seconds']} s")


def switch(release, timeout, token):
    write_env(release)
    started = time.monotonic()
    services = stack_services(store.manifest(release))
    environment = compose_environment(release, docker.LIVE_PORT)
    compose(docker.LIVE_PROJECT, environment, "up", "-d", "--build", "--quiet-pull", *services)
    # Services the previous release ran and this one does not. compose rm without service names removes the whole stack.
    unused = [name for name in OPTIONAL_SERVICES if name not in services]
    if unused:
        compose(docker.LIVE_PROJECT, environment, "rm", "--stop", "--force", *unused)
    failures = probes.wait_until_answering(docker.LIVE_PORT, store.manifest(release), timeout, token, project=docker.LIVE_PROJECT)
    return failures, round(time.monotonic() - started)


def activate(release, timeout=900, require_validation=True):
    """Maintenance is announced while services restart; failing probes bring the previous release back."""
    value = store.manifest(release)
    if not Release(value).plannable:
        # Also refuses a rollback to an OTP release: the gateway could neither route bicycles nor plan transit with it.
        raise Rejected(f"release {release} was not built for MOTIS with a Germany-wide bicycle graph")
    if require_validation and not value.get("validation", {}).get("passed"):
        raise Rejected(f"release {release} is not validated")
    state = store.registry()
    previous = state["active"]
    store.MAINTENANCE.parent.mkdir(parents=True, exist_ok=True)
    # Users get the maintenance answer; only the switch's own probes, which know this token, reach the services.
    token = secrets.token_hex(16)
    store.MAINTENANCE.write_text(token)
    # Stays behind if this process dies mid-switch (host sleep, kill), so status can tell what the stack may be running.
    store.save_registry({**state, "switchingTo": release})
    try:
        failures, seconds = switch(release, timeout, token)
        if failures:
            raise Rejected("activation failed: " + "; ".join(failures))
    except Exception as error:
        if not previous or previous == release:
            raise
        rollback_failures, rollback_seconds = switch(previous, timeout, token)
        if rollback_failures:
            raise Rejected(f"{error}; rollback failed: " + "; ".join(rollback_failures)) from error
        state.pop("switchingTo", None)
        store.save_registry(state)
        store.MAINTENANCE.unlink(missing_ok=True)
        print(f"Rolled back to {previous} in {rollback_seconds} s")
        raise
    value.setdefault("activations", []).append({"at": datetime.now(UTC).isoformat(), "maintenanceSeconds": seconds})
    store.save_manifest(release, value)
    store.save_registry({"active": release, "previous": previous if previous != release else state.get("previous")})
    store.MAINTENANCE.unlink(missing_ok=True)
    print(f"Release {release} active; maintenance took {seconds} s")


def rollback(timeout=900):
    state = store.registry()
    if not state.get("previous"):
        raise Rejected("no previous release")
    activate(state["previous"], timeout, require_validation=False)
