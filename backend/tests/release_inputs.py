"""Small public-looking inputs for the pipeline tests: GTFS feeds, an OSM header, a PMTiles archive."""

import gzip
import io
import json
import struct
import sys
import zipfile
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from pipeline import tiles


def saved(*attributes):
    """The current values of (module, name) pairs, for restore() in tearDown."""
    return [(module, name, getattr(module, name)) for module, name in attributes]


def restore(values):
    for module, name, value in values:
        setattr(module, name, value)


def gtfs(files):
    """The same files give the same bytes: tests compare a feed built now with one built earlier, and a stamp of the current time
    (zip stores it in 2-second steps) made them differ by one byte when a 2-second boundary lay between the two."""
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as feed:
        for name, text in files.items():
            feed.writestr(zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0)), text)
    return buffer.getvalue()


COMPLETE = {
    "agency.txt": "agency_id,agency_name\n1,KVB\n",
    "stops.txt": "stop_id,stop_name\n1,Dom\n",
    "routes.txt": "route_id\n1\n",
    "trips.txt": "trip_id,route_id,service_id\n1,1,a\n",
    "stop_times.txt": "trip_id,stop_id\n1,1\n",
    "calendar.txt": "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
    "a,1,1,1,1,1,0,0,20260902,20261130\nb,0,0,0,0,0,0,0,20260801,20270101\n",
    "calendar_dates.txt": "service_id,date,exception_type\na,20261212,1\na,20260903,2\n",
    "feed_info.txt": "feed_start_date,feed_end_date,feed_version\n20260801,20270101,V1\n",
}


def varint(value):
    out = bytearray()
    while value >= 0x80:
        out.append(value & 0x7F | 0x80)
        value >>= 7
    return bytes(out + bytes([value]))


def field(number, value):
    if isinstance(value, int):
        return varint(number << 3) + varint(value)
    return varint(number << 3 | 2) + varint(len(value)) + value


def sint(value):
    return (value << 1) ^ (value >> 63)


def pbf(timestamp, padding=1_100_000, bounds=(5.52, 50.23, 7.79, 51.25)):
    west, south, east, north = (sint(round(value * 1e9)) for value in bounds)
    block = field(1, field(1, west) + field(2, east) + field(3, north) + field(4, south)) + field(16, b"osmium/1.16") + field(32, timestamp)
    blob = field(2, len(block)) + field(3, zlib.compress(block))
    header = field(1, b"OSMHeader") + field(3, len(blob))
    return len(header).to_bytes(4, "big") + header + blob + bytes(padding)


def pmtiles(bounds=(-180, -85.0511, 180, 85.0511), layers=tiles.WORLD_LAYERS, addressed=276_000_000, magic=b"PMTiles", maxzoom=14):
    metadata = gzip.compress(json.dumps({"osm_date": "2026-11-09", "vector_layers": [{"id": layer} for layer in sorted(layers)]}).encode())
    header = struct.pack(
        "<7sBQQQQQQQQQQQBBBBBBiiiiBii",
        magic,
        3,
        127,
        0,
        127,
        len(metadata),
        0,
        0,
        0,
        0,
        addressed,
        0,
        0,
        1,
        2,
        2,
        1,
        0,
        maxzoom,
        *(round(value * 1e7) for value in bounds),
        0,
        0,
        0,
    )
    return header + metadata + bytes(1_100_000)


AREA_FEED = {
    "agency.txt": "agency_id,agency_name\n1,KVB\n",
    "stops.txt": "stop_id,stop_name,stop_lat,stop_lon\n1,Dom,50.94,6.95\n2,Bonn,50.73,7.10\n",
    "routes.txt": "route_id,agency_id\nr1,1\n",
    "trips.txt": "route_id,service_id,trip_id\nr1,s1,t1\n",
    "stop_times.txt": "trip_id,stop_id\nt1,1\nt1,2\n",
    "calendar.txt": "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\ns1,1,1,1,1,1,0,0,20261121,20261220\n",
}


DELFI_AGENCIES = {
    "12681": "DB Fernverkehr AG",
    "13557": "DB Fernverkehr AG",
    "10918": "DB Fernverkehr (Codesharing)",
    "13796": "FlixTrain-de",
    "7": "Österreichische Bundesbahnen",
    "8": "SÜWEX",
    "9": "DB Regio AG NRW",
    "10": "KVB",
    "11": "EUROSTAR",
}
# As DELFI's routes carried them on 28.11.2026 (counted 5.12.): extended route types, DB Fernverkehr under two agency ids and as
# codesharing, a regional train typed as long distance.
DELFI_ROUTES = [
    ("f1", "12681", "21", "101"),
    ("f2", "13557", "96", "102"),
    ("f3", "10918", "IC", "102"),
    ("x1", "13796", "FLX20", "102"),
    ("o1", "7", "RJ", "101"),
    ("o2", "7", "NJ", "100"),
    ("s1", "8", "RE1", "102"),
    ("r1", "9", "RE5", "106"),
    ("b1", "10", "16", "0"),
    ("e1", "11", "THA", "101"),
]
DELFI_SHAPES = {"r1": "sh1", "s1": "sh2", "e1": "sh3", "x1": "sh4"}
DELFI_FEED = {
    "agency.txt": "agency_id,agency_name\r\n" + "".join(f"{key},{name}\r\n" for key, name in DELFI_AGENCIES.items()),
    "stops.txt": "stop_id,stop_name,stop_lat,stop_lon\r\nde:05315:11201,Köln Hbf,50.94,6.95\r\nde:05314:61101,Bonn Hbf,50.73,7.10\r\n",
    "routes.txt": "route_id,agency_id,route_short_name,route_long_name,route_type\r\n"
    + "".join(f"{route},{agency},{name},,{kind}\r\n" for route, agency, name, kind in DELFI_ROUTES),
    # RE 5's shape has its points at the stops, THA's only two-point stretches between stations, RE 1's follows its tracks and
    # FLX 20's points are out of sequence.
    "trips.txt": "route_id,service_id,trip_id,shape_id\r\n"
    + "".join(f"{route},s1,t{route},{DELFI_SHAPES.get(route, '')}\r\n" for route, *_ in DELFI_ROUTES),
    "stop_times.txt": "trip_id,stop_id,stop_sequence,pickup_type,drop_off_type,stop_headsign,arrival_time,departure_time\r\n"
    + "".join(f'tb1,de:05315:11201,{n},0,0,"Bonn, Hbf",08:0{n}:00,08:0{n}:00\r\n' for n in (1, 2))
    + "".join(f"t{route},de:05315:11201,1,0,0,,09:00:00,09:00:00\r\n" for route, *_ in DELFI_ROUTES if route != "b1"),
    "transfers.txt": '"from_stop_id","to_stop_id","transfer_type","min_transfer_time","from_route_id","to_route_id","from_trip_id","to_trip_id"\r\n'
    '"de:05315:11201","de:05315:11201","2","300","","","tf1","tb1"\r\n'
    '"de:05315:11201","de:05315:11201","2","300","r1","f2","",""\r\n'
    '"de:05315:11201","de:05314:61101","2","480","","","",""\r\n'
    '"de:05315:11201","de:05315:11201","1","","","","ts1","tb1"\r\n',
    "frequencies.txt": "trip_id,start_time,end_time,headway_secs\r\ntf3,06:00:00,20:00:00,3600\r\ntb1,06:00:00,20:00:00,600\r\n",
    "shapes.txt": "shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence\r\n"
    "sh1,50.94,6.95,1\r\nsh1,50.94005,6.95005,2\r\nsh1,50.73,7.10,3\r\nsh1,50.73,7.10,4\r\n"
    "sh2,50.94,6.95,1\r\nsh2,50.85,7.00,2\r\nsh2,50.73,7.10,3\r\n"
    "sh3,50.90,6.90,1\r\nsh3,50.85,6.95,2\r\nsh3,50.85,6.95,3\r\nsh3,50.80,7.00,4\r\n"
    "sh4,50.90,6.90,2\r\nsh4,50.85,6.95,1\r\n",
    "calendar.txt": "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\r\ns1,1,1,1,1,1,0,0,20261121,20261220\r\n",
    "Beschreibung_DELFI-Datensatz_GTFS.pdf": "%PDF-1.4",
}
