"""Docker for the build steps: every import runs in a container without network and with fixed limits."""

import subprocess
import threading

from pipeline import store

UNPRIVILEGED = 65534
# Compose projects and loopback ports of the live stack and of the stack a new release is validated on; here rather than in
# stack.py because the probes need them too.
LIVE_PROJECT, VALIDATION_PROJECT = "open-maps-app", "open-maps-validate"
LIVE_PORT, VALIDATION_PORT = 18750, 18751
MEMORY_UNITS = {"KiB": 2**10, "MiB": 2**20, "GiB": 2**30, "B": 1}


def run(command, **options):
    return subprocess.run(command, check=True, **options)


def build_image(tag, dockerfile):
    """The image the live stack runs as well; compose builds the same tag from the same Dockerfile."""
    run(["docker", "build", "-q", "-t", tag, "-f", str(store.ROOT / dockerfile), str(store.ROOT)], capture_output=True)


def offline(name, memory, cpus, stdin=False):
    """The start of docker run for an import: removed when done, no network, no logs."""
    attach = ["-i"] if stdin else []
    return [
        "docker",
        "run",
        *attach,
        "--rm",
        "--name",
        name,
        "--network",
        "none",
        "--log-driver",
        "none",
        "--memory",
        memory,
        "--cpus",
        cpus,
    ]


def folder_bytes(folder):
    return sum(f.stat().st_size for f in folder.rglob("*") if f.is_file())


class Peaks:
    """Samples memory of named containers and the size of a folder while a build step runs."""

    def __init__(self, folder):
        self.folder, self.memory, self.disk, self.names = folder, {}, 0, set()
        self.stopped = threading.Event()
        self.thread = threading.Thread(target=self.sample, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *_):
        self.stopped.set()
        self.thread.join()

    def sample(self):
        while not self.stopped.wait(5):
            self.disk = max(self.disk, folder_bytes(self.folder))
            for name in list(self.names):
                result = subprocess.run(
                    ["docker", "stats", "--no-stream", "--format", "{{.MemUsage}}", name], capture_output=True, text=True
                )
                used = result.stdout.split("/")[0].strip()
                for unit, factor in MEMORY_UNITS.items():
                    if used.endswith(unit):
                        self.memory[name] = max(self.memory.get(name, 0), int(float(used[: -len(unit)]) * factor))
                        break
