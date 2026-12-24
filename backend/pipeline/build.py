"""Building a release next to the active one, from public bulk downloads only, as a sequence of named steps."""

import contextlib
import os
import shutil
import subprocess
import time
from dataclasses import dataclass
from datetime import UTC, date, datetime

from release import Release
from release import write as write_release_manifest

from pipeline import Rejected, docker, feeds, motis_import, search, sources, special_days, store, tiles

# What each kind of planning covers; bicycles and cars from their graphs. MOTIS plans transit (with its walks) in all of Germany.
PLANNING_AREAS = {"search": "Deutschland", "transit": "Deutschland"}


@dataclass(frozen=True)
class Recipe:
    """What a release is built from.

    bicycle and car are the infos of the Germany-wide graphs the release uses (no car graph: no car routes). base is a release
    whose OSM extract and search index are taken over, so that only timetables and the MOTIS import are new. world is (file,
    info) of world tiles to take over; without it the newest run is downloaded, or cut to extract (W,S,E,N). inputs is a folder
    with the files named in SOURCES, copied instead of downloaded."""

    bicycle: dict | None = None
    car: dict | None = None
    timetable: str = feeds.DEFAULT_TIMETABLE
    base: str | None = None
    world: tuple | None = None
    extract: str | None = None
    inputs: str | None = None
    today: date | None = None


class Build:
    """One build in its .partial folder; renamed to the release id only when every step passed."""

    def __init__(self, recipe, release, folder):
        self.recipe, self.release, self.folder, self.peaks = recipe, release, folder, None
        self.reused = store.manifest(recipe.base) if recipe.base else None
        self.volume = self.reused["searchVolume"] if self.reused else f"open-maps-search-{release.lower()}"
        self.seconds, self.sources, self.search_places = {}, {}, None
        self.osm = self.timetable = self.world = self.tiles = None

    @contextlib.contextmanager
    def step(self, name):
        started = time.monotonic()
        yield
        self.seconds[name] = round(time.monotonic() - started)

    def download(self):
        base = (store.RELEASES / self.recipe.base, self.reused) if self.reused else None
        with self.step("download"):
            self.sources = sources.download_all(self.folder, self.recipe.timetable, self.recipe.inputs, base)
        self.osm = sources.inspect_pbf(self.folder / sources.GERMANY_OSM_SOURCE)
        if not self.osm["bounds"]:
            # The gateway judges points outside the area by this box.
            raise Rejected("OSM extract names no bounding box")

    def prepare_timetable(self):
        with self.step("timetable"):
            today, patch = self.recipe.today or date.today(), None
            if self.recipe.timetable == "delfi":
                patch = special_days.prepare(self.folder, today, self.sources)
            self.timetable = feeds.whole_feeds(self.folder, self.sources, today, self.recipe.timetable, patch)
            if patch:
                print("\n".join(special_days.report_lines(patch.report)), flush=True)
                self.timetable["specialDays"] = patch.report
                (self.folder / feeds.VRS_SOURCE).unlink(missing_ok=True)

    def import_transit(self):
        with self.step("graph"):
            shapes = motis_import.shapes_of(self.recipe.base, self.folder)
            motis_import.motis_import(self.folder, self.release, self.peaks, self.timetable, motis_import.RENTAL, shapes)

    def obtain_tiles(self):
        with self.step("tiles"):
            self.world, self.tiles = self.recipe.world or tiles.world_tiles(self.recipe.extract)

    def import_search(self):
        if self.reused:
            return
        name = f"om-search-{self.release.lower()}"
        with self.step("search"):
            self.peaks.names.add(name)
            self.search_places = search.import_search(self.folder, self.volume, name)
            (self.folder / sources.SEARCH_SOURCE).unlink()

    def areas(self):
        recipe = self.recipe
        areas = {**PLANNING_AREAS, "bicycle": recipe.bicycle["area"], **({"car": recipe.car["area"]} if recipe.car else {})}
        # A taken-over search index covers what it covered when it was built, not what a new full build would cover.
        if self.reused:
            areas["search"] = Release(self.reused).areas.get("search")
        return areas

    def record(self):
        recipe, reused = self.recipe, self.reused
        delfi = {"delfi": feeds.DELFI_REALTIME} if self.timetable["source"] == "delfi" else {}
        write_release_manifest(
            self.folder,
            self.release,
            datetime.now(UTC).isoformat(),
            sources=self.sources,
            osm=self.osm,
            timetable=self.timetable,
            areas=self.areas(),
            realtime={**feeds.REALTIME, **delfi},
            rental=motis_import.RENTAL,
            tiles=self.tiles,
            search_volume=self.volume,
            bicycle=recipe.bicycle,
            car=recipe.car,
            images={
                "motis": motis_import.MOTIS_IMAGE,
                "photon": search.PHOTON_IMAGE,
                **({"pmtiles": tiles.PMTILES_IMAGE} if recipe.extract else {}),
                "graphhopper": recipe.bicycle["image"],
            },
            build={
                "seconds": self.seconds,
                "peakMemoryBytes": self.peaks.memory,
                "peakFolderBytes": self.peaks.disk,
                "releaseBytes": docker.folder_bytes(self.folder),
                "searchVolumeBytes": reused["build"].get("searchVolumeBytes") if reused else search.volume_bytes(self.volume),
                "searchPlaces": reused["build"].get("searchPlaces") if reused else self.search_places,
            },
            reused_from=recipe.base,
        )

    def finish(self):
        # A hard link, so releases sharing a world tiles run store it once; prune removes runs no release links any more.
        os.link(self.world, self.folder / "world.pmtiles")
        self.folder.rename(store.RELEASES / self.release)


def release(recipe):
    """A release that plans transit with MOTIS in all of Germany, on whole timetables of the kind feeds.TIMETABLES names;
    returns its id."""
    if not recipe.bicycle:
        # The gateway routes bicycles only with GraphHopper.
        raise Rejected("a release needs the Germany-wide bicycle graph")
    motis_import.build_image()
    release_id = datetime.now(UTC).strftime("%Y%m%dT%H%M%SZ")
    folder = store.RELEASES / f"{release_id}.partial"
    steps = Build(recipe, release_id, folder)
    folder.mkdir(parents=True)
    try:
        with docker.Peaks(folder) as peaks:
            steps.peaks = peaks
            steps.download()
            steps.prepare_timetable()
            steps.import_transit()
            steps.obtain_tiles()
            steps.import_search()
        steps.record()
        steps.finish()
    except BaseException:
        shutil.rmtree(folder, ignore_errors=True)
        if not steps.reused:
            subprocess.run(["docker", "volume", "rm", "-f", steps.volume], capture_output=True)
        raise
    timetable = steps.timetable
    print(
        f"Built release {release_id}: timetable {timetable['firstDay']} to {timetable['lastDay']}, OSM {steps.osm['replicationTimestamp']}"
    )
    return release_id
