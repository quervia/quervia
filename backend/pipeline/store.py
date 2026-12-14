"""Where releases and the graphs and tiles they share live on the host, and the registry of the active and previous release."""

import json
import shutil
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "data"
RELEASES = DATA / "releases"
REGISTRY = DATA / "releases.json"
MAINTENANCE = DATA / "state" / "maintenance"
ENV = ROOT / ".env"
WORLD = DATA / "world"
BICYCLE = DATA / "bicycle"
# Height tiles for bicycle graphs, with buildings and trees filtered out, kept across builds.
ELEVATION = DATA / "ground-heights"
CAR = DATA / "car"
LEGACY_SEARCH_VOLUME = "open-maps-app_search-data"


def registry():
    return json.loads(REGISTRY.read_text()) if REGISTRY.exists() else {"active": None, "previous": None}


def write_atomically(path, text):
    """The gateway reads the manifest at any time; it must never see a half-written file."""
    temporary = path.with_name(path.name + ".tmp")
    temporary.write_text(text)
    temporary.replace(path)


def save_registry(value):
    write_atomically(REGISTRY, json.dumps(value, indent=2))


def manifest(release):
    return json.loads((RELEASES / release / "manifest.json").read_text())


def save_manifest(release, value):
    write_atomically(RELEASES / release / "manifest.json", json.dumps(value, indent=2, ensure_ascii=False))


def manifests():
    """Every release folder's manifest by folder, without folders that have none (a build that never finished)."""
    folders = sorted(RELEASES.iterdir()) if RELEASES.exists() else []
    return {folder: json.loads((folder / "manifest.json").read_text()) for folder in folders if (folder / "manifest.json").exists()}


def graph_folder(kind):
    return {"bicycle": BICYCLE, "car": CAR}[kind]


def graph_info(kind, graph_id):
    return json.loads((graph_folder(kind) / graph_id / "info.json").read_text())


def prune():
    """Removes releases that are neither active nor previous, with their search volumes, and the world tiles and graphs no
    release uses any more."""
    state = registry()
    keep = {state.get("active"), state.get("previous")}
    volumes = {folder: value.get("searchVolume") for folder, value in manifests().items()}
    in_use = {volume for folder, volume in volumes.items() if folder.name in keep}
    for folder in list(RELEASES.iterdir()) if RELEASES.exists() else []:
        if folder.name in keep:
            continue
        volume = volumes.get(folder)
        shutil.rmtree(folder)
        if volume and volume != LEGACY_SEARCH_VOLUME and volume not in in_use:
            subprocess.run(["docker", "volume", "rm", "-f", volume], capture_output=True)
        print(f"Removed release {folder.name}")
    for tiles in WORLD.glob("*.pmtiles") if WORLD.exists() else []:
        # Releases link the tiles they use, so a file with one link belongs to none.
        if tiles.stat().st_nlink == 1:
            tiles.unlink()
            print(f"Removed world tiles {tiles.name}")
    kept = manifests().values()
    for kind in ("bicycle", "car"):
        graphs = {value.get(kind, {}).get("graph") for value in kept}
        for graph in graph_folder(kind).iterdir() if graph_folder(kind).exists() else []:
            # A graph still being built ends in .partial and belongs to that build.
            if graph.name not in graphs and not graph.name.endswith(".partial"):
                shutil.rmtree(graph)
                print(f"Removed {kind} graph {graph.name}")
