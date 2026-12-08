"""Runs inside the gateway container (stdlib only). Records MOTIS stoptimes/map-stops and GraphHopper bike routes with path
details, and measures timings. Prints one JSON object {name: {"request","status","ms","body"}, "_timings": {...}}."""
import json, time, urllib.parse, urllib.request, urllib.error, statistics
from datetime import datetime, timedelta, timezone
from zoneinfo import ZoneInfo

MOTIS = "http://transit:8080"
GH = "http://bicycle:8989"
BERLIN = ZoneInfo("Europe/Berlin")
out = {}
timings = {}

def get(url):
    t = time.monotonic()
    try:
        with urllib.request.urlopen(url, timeout=60) as r:
            status, body = r.status, json.load(r)
    except urllib.error.HTTPError as e:
        status = e.code
        try:
            body = json.load(e)
        except ValueError:
            body = {}
    return status, body, round((time.monotonic() - t) * 1000)

def ask(name, base, path, params):
    status, body, ms = get(f"{base}{path}?{urllib.parse.urlencode(params, doseq=True)}")
    if name:
        out[name] = {"request": {"path": path, "params": params}, "status": status, "ms": ms, "body": body}
    return status, body, ms

def box(lat, lon, m=250):
    import math
    dlat = m / 110574; dlon = m / (111320 * math.cos(math.radians(lat)))
    return {"min": f"{lat-dlat},{lon-dlon}", "max": f"{lat+dlat},{lon+dlon}"}

def utc(dt):
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

now = datetime.now(BERLIN)
night = (now + timedelta(days=1)).replace(hour=1, minute=0, second=0, microsecond=0)

STOPS = {
    "koeln_hbf": (50.9430, 6.9589),
    "bonn_poppelsdorfer_allee": (50.7304, 7.0997),
    "waldbroel": (50.877, 7.615),
}
for name, (lat, lon) in STOPS.items():
    s, stops, _ = ask(f"stops_{name}", MOTIS, "/api/v6/map/stops", box(lat, lon))
    if not isinstance(stops, list) or not stops:
        continue
    import math
    stops.sort(key=lambda x: math.hypot(x["lat"] - lat, (x["lon"] - lon) * 0.63))
    sid = stops[0]["stopId"]
    ask(f"stoptimes_{name}", MOTIS, "/api/v6/stoptimes", {"stopId": sid, "n": "20", "time": utc(now)})
    ask(f"stoptimes_{name}_window", MOTIS, "/api/v6/stoptimes", {"stopId": sid, "n": "3", "window": "7200", "time": utc(now), "withAlerts": "false"})
    ask(f"stoptimes_{name}_night", MOTIS, "/api/v6/stoptimes", {"stopId": sid, "n": "3", "window": "7200", "time": utc(night), "withAlerts": "false"})
    ask(f"stoptimes_{name}_off", MOTIS, "/api/v6/stoptimes", {"stopId": sid, "n": "20", "time": utc(now), "realtimeMode": "OFF"})
    for label, params in {
        "n3": {"stopId": sid, "n": "3"},
        "n20": {"stopId": sid, "n": "20"},
        "w1h": {"stopId": sid, "n": "3", "window": "3600", "withAlerts": "false"},
        "w2h": {"stopId": sid, "n": "3", "window": "7200", "withAlerts": "false"},
        "w3h": {"stopId": sid, "n": "3", "window": "10800", "withAlerts": "false"},
    }.items():
        ms = [ask(None, MOTIS, "/api/v6/stoptimes", params)[2] for _ in range(20)]
        timings[f"motis_{name}_{label}"] = {"median": statistics.median(ms), "max": max(ms)}

# A cancelled departure somewhere big.
for name, (lat, lon) in {
    "koeln_hbf": (50.9430, 6.9589), "frankfurt_hbf": (50.1071, 8.6638), "muenchen_hbf": (48.1402, 11.5600),
    "berlin_alexanderplatz": (52.5219, 13.4132), "hamburg_hbf": (53.5530, 10.0067), "stuttgart_hbf": (48.7840, 9.1815),
    "duesseldorf_hbf": (51.2199, 6.7942), "koeln_neumarkt": (50.9363, 6.9469),
}.items():
    s, stops, _ = ask(None, MOTIS, "/api/v6/map/stops", box(lat, lon, 150))
    if not isinstance(stops, list) or not stops:
        continue
    s, body, _ = ask(None, MOTIS, "/api/v6/stoptimes", {"stopId": stops[0]["stopId"], "n": "80", "time": utc(now)})
    hits = [t for t in (body or {}).get("stopTimes", []) if t.get("cancelled")]
    timings[f"cancelled_{name}"] = len(hits)
    if hits and "stoptimes_cancelled" not in out:
        ask("stoptimes_cancelled", MOTIS, "/api/v6/stoptimes", {"stopId": stops[0]["stopId"], "n": "20", "time": utc(datetime.fromisoformat(hits[0]["place"]["scheduledDeparture"].replace("Z", "+00:00")) - timedelta(minutes=5))})

# Bicycle routes with path details.
ROUTES = {
    "koeln_city": ((50.9413, 6.9583), (50.9280, 6.9370)),   # Dom -> Uni
    "bonn_city": ((50.7317, 7.0969), (50.7198, 7.1220)),    # Hbf -> UN Campus
    "eifel_country": ((50.5500, 6.6000), (50.4950, 6.7100)),  # Kall area
    "koeln_bonn_mixed": ((50.9413, 6.9583), (50.7317, 7.0969)),
    "berlin_city": ((52.5251, 13.3694), (52.5163, 13.3777)),  # Hbf -> Brandenburger Tor
    "muensterland_country": ((51.9625, 7.6256), (52.0300, 7.4800)),
    "hamburg_city": ((53.5530, 10.0067), (53.5455, 9.9671)),
}
for name, ((a, b), (c, d)) in ROUTES.items():
    base = [("point", f"{a},{b}"), ("point", f"{c},{d}"), ("profile", "bike"), ("locale", "de"), ("instructions", "true"), ("points_encoded", "false")]
    ask(f"gh_{name}", GH, "/route", base + [("details", "road_class"), ("details", "bike_road_access"), ("details", "street_name")])
    plain = [ask(None, GH, "/route", base)[2] for _ in range(20)]
    detail = [ask(None, GH, "/route", base + [("details", "road_class")])[2] for _ in range(20)]
    timings[f"gh_{name}"] = {"plain_median": statistics.median(plain), "detail_median": statistics.median(detail), "plain_max": max(plain), "detail_max": max(detail)}
ask("gh_info", GH, "/info", {})

out["_timings"] = timings
out["_recorded"] = now.isoformat()
print(json.dumps(out, ensure_ascii=False))
