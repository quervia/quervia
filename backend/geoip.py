"""Rough place of an IP address for the map's first view, from a table on the own server.

The table comes from DB-IP's free "IP to City Lite" database (CC BY 4.0, https://db-ip.com), cut down to Germany, where
Quervia plans. `build` downloads it on the host, never with anything from a user request; the gateway only reads the
result. A looked-up address is neither stored nor sent anywhere.

    python3 backend/geoip.py build          # download this month's database (or last month's) and write the table
    python3 backend/geoip.py lookup ADDRESS # what the gateway would answer for ADDRESS
"""

import argparse
import bisect
import csv
import gzip
import ipaddress
import json
import os
import struct
import sys
import threading
import urllib.error
import urllib.request
from array import array
from collections.abc import Callable, Iterable, Iterator
from datetime import UTC, date, datetime
from pathlib import Path
from typing import Any

URL = "https://download.db-ip.com/free/dbip-city-lite-{month}.csv.gz"
ATTRIBUTION = "IP Geolocation by DB-IP (db-ip.com), CC BY 4.0"
COUNTRY = "DE"
MAGIC = b"QGEO1\n"
# While this month's database is not out yet, the table built from last month's is tried again after a day.
RETRY_SECONDS = 86400
# City centres; two decimals are about a kilometre, finer than the data is right anyway.
DECIMALS = 2
# Germany with a margin: a row whose point lies outside is broken and skipped.
BOUNDS = (5.5, 47.0, 15.5, 55.2)
USER_AGENT = "quervia-geoip"
# Per IP version: first and last address of each range (IPv6 by its /64), and the latitude and longitude of its city.
Parts = dict[int, tuple["array[int]", "array[int]", "array[float]", "array[float]"]]
# first, last, lat, lon
Range = tuple[int, int, float, float]
TABLE = Path(os.environ.get("GEOIP_TABLE", "/geoip/de.bin"))


def months(today: date) -> list[str]:
    """This month and the one before: DB-IP publishes at the start of a month, not always on the first."""
    previous = date(today.year - (today.month == 1), (today.month - 2) % 12 + 1, 1)
    return [today.strftime("%Y-%m"), previous.strftime("%Y-%m")]


def ranges(lines: Iterable[str]) -> Iterator[tuple[int, int, int, float, float]]:
    """(version, first, last, lat, lon) for every German row; IPv6 keeps the upper 64 bits, the network part DB-IP maps."""
    for row in csv.reader(lines):
        if len(row) < 8 or row[3] != COUNTRY:
            continue
        try:
            first, last = ipaddress.ip_address(row[0]), ipaddress.ip_address(row[1])
            lat, lon = round(float(row[6]), DECIMALS), round(float(row[7]), DECIMALS)
        except ValueError:
            continue
        if first.version != last.version or int(first) > int(last):
            continue
        if not (BOUNDS[0] <= lon <= BOUNDS[2] and BOUNDS[1] <= lat <= BOUNDS[3]):
            continue
        shift = 64 if first.version == 6 else 0
        yield first.version, int(first) >> shift, int(last) >> shift, lat, lon


def merged(rows: Iterable[Range]) -> list[Range]:
    """Sorted, without overlaps (the earlier row of the file wins); neighbours with the same place become one range."""
    result: list[Range] = []
    for first, last, lat, lon in sorted(rows, key=lambda row: row[0]):
        if result and first <= result[-1][1]:
            # Two IPv6 rows inside the same /64 collapse onto one key; the first keeps it.
            first = result[-1][1] + 1
            if first > last:
                continue
        if result and result[-1][1] + 1 == first and result[-1][2:] == (lat, lon):
            result[-1] = (result[-1][0], last, lat, lon)
        else:
            result.append((first, last, lat, lon))
    return result


def encode(v4: list[Range], v6: list[Range]) -> bytes:
    def part(rows: list[Range], kind: str) -> bytes:
        firsts, lasts = array(kind, (row[0] for row in rows)), array(kind, (row[1] for row in rows))
        lats, lons = array("f", (row[2] for row in rows)), array("f", (row[3] for row in rows))
        if sys.byteorder == "big":
            for values in (firsts, lasts, lats, lons):
                values.byteswap()
        return firsts.tobytes() + lasts.tobytes() + lats.tobytes() + lons.tobytes()

    return MAGIC + struct.pack("<II", len(v4), len(v6)) + part(v4, "I") + part(v6, "Q")


def build_table(lines: Iterable[str]) -> tuple[list[Range], list[Range]]:
    v4: list[Range] = []
    v6: list[Range] = []
    for version, first, last, lat, lon in ranges(lines):
        (v4 if version == 4 else v6).append((first, last, lat, lon))
    return merged(v4), merged(v6)


def download(month: str, target: Path) -> None:
    request = urllib.request.Request(URL.format(month=month), headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=600) as response, open(target, "wb") as stream:
        while chunk := response.read(1 << 20):
            stream.write(chunk)


def build(
    target: str | os.PathLike[str] | None = None, today: date | None = None, fetch: Callable[[str, Path], None] = download
) -> dict[str, Any]:
    """Writes the table and its source next to it, each in one step; the old table stays if anything fails."""
    target = Path(target or Path(__file__).resolve().parent / "data" / "geoip" / "de.bin")
    target.parent.mkdir(parents=True, exist_ok=True)
    archive = target.with_name("dbip-city-lite.csv.gz.download")
    last_error: Exception | None = None
    for month in months(today or date.today()):
        try:
            fetch(month, archive)
        except (OSError, urllib.error.URLError) as error:
            last_error = error
            continue
        with gzip.open(archive, "rt", encoding="utf-8", newline="") as stream:
            v4, v6 = build_table(stream)
        archive.unlink()
        if len(v4) < 1000:
            raise ValueError(f"only {len(v4)} German IPv4 ranges in DB-IP {month}")
        partial = target.with_name(target.name + ".partial")
        partial.write_bytes(encode(v4, v6))
        partial.replace(target)
        source = {
            "source": URL.format(month=month),
            "month": month,
            "license": ATTRIBUTION,
            "ipv4Ranges": len(v4),
            "ipv6Ranges": len(v6),
            "built": datetime.now(UTC).isoformat(timespec="seconds"),
        }
        partial = target.with_name("source.json.partial")
        partial.write_text(json.dumps(source, indent=2) + "\n")
        partial.replace(target.with_name("source.json"))
        return source
    if archive.exists():
        archive.unlink()
    raise last_error or OSError("no DB-IP month to download")


def refresh(target: str | os.PathLike[str] | None = None, now: datetime | None = None) -> dict[str, Any] | None:
    """Builds the table when it is missing or not from this month's database; tries at most once a day. Never raises, so
    a failure leaves the timetable update alone."""
    target = Path(target or Path(__file__).resolve().parent / "data" / "geoip" / "de.bin")
    now = now or datetime.now(UTC)
    try:
        if target.exists():
            try:
                month = json.loads(target.with_name("source.json").read_text()).get("month")
            except (OSError, ValueError, AttributeError):
                month = None
            if month == now.strftime("%Y-%m") or now.timestamp() - target.stat().st_mtime < RETRY_SECONDS:
                return None
        source = build(target, now.date())
        print(f"GeoIP table from DB-IP {source['month']}: {source['ipv4Ranges']} IPv4 and {source['ipv6Ranges']} IPv6 ranges")
        return source
    except Exception as error:
        print(f"GeoIP table not renewed: {error}")
        return None


class Table:
    """Reads the table on first use and again whenever its file changed; without a table every lookup finds nothing."""

    def __init__(self, path: str | os.PathLike[str] = TABLE) -> None:
        self.path, self.lock = Path(path), threading.Lock()
        self.loaded: int | None = None
        self.parts: Parts | None = None

    def load(self) -> Parts | None:
        try:
            stamp = self.path.stat().st_mtime_ns
        except OSError:
            self.loaded, self.parts = None, None
            return None
        if stamp == self.loaded:
            return self.parts
        with self.lock:
            if stamp != self.loaded:
                try:
                    self.parts = decode(self.path.read_bytes())
                except (OSError, ValueError, struct.error):
                    self.parts = None
                self.loaded = stamp
        return self.parts

    def lookup(self, address: str) -> tuple[float, float] | None:
        """(lat, lon) of the city the address belongs to, or None."""
        parts = self.load()
        if parts is None:
            return None
        try:
            ip = ipaddress.ip_address(address.strip())
        except ValueError:
            return None
        if ip.version == 6 and ip.ipv4_mapped:
            ip = ip.ipv4_mapped
        if not ip.is_global:
            return None
        firsts, lasts, lats, lons = parts[ip.version]
        key = int(ip) >> (64 if ip.version == 6 else 0)
        index = bisect.bisect_right(firsts, key) - 1
        if index < 0 or key > lasts[index]:
            return None
        return round(lats[index], DECIMALS), round(lons[index], DECIMALS)


def decode(data: bytes) -> Parts:
    if not data.startswith(MAGIC):
        raise ValueError("not a GeoIP table")
    count4, count6 = struct.unpack_from("<II", data, len(MAGIC))
    offset = len(MAGIC) + 8
    parts: Parts = {}
    for version, count, kind, size in ((4, count4, "I", 4), (6, count6, "Q", 8)):
        values: list[array[Any]] = []
        for item_kind, item_size in ((kind, size), (kind, size), ("f", 4), ("f", 4)):
            values.append(array(item_kind, data[offset : offset + count * item_size]))
            if len(values[-1]) != count:
                raise ValueError("truncated GeoIP table")
            if sys.byteorder == "big":
                values[-1].byteswap()
            offset += count * item_size
        parts[version] = (values[0], values[1], values[2], values[3])
    if offset != len(data):
        raise ValueError("GeoIP table has trailing bytes")
    return parts


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("build").add_argument("--target")
    commands.add_parser("lookup").add_argument("address")
    arguments = parser.parse_args()
    if arguments.command == "build":
        print(json.dumps(build(arguments.target), indent=2))
    else:
        print(Table(Path(__file__).resolve().parent / "data" / "geoip" / "de.bin").lookup(arguments.address))


if __name__ == "__main__":
    main()
