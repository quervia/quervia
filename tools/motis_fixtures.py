"""Records real MOTIS answers for the gateway tests and looks into the Leverkusen case.

Serves the active release's MOTIS in a second container (motis_container.py), asks a fixed set of public places around
Köln and Bonn on the next Wednesday and Sunday of its timetable and writes each answer unchanged to
WORK/fixtures/<name>.json as {"request": ..., "status": ..., "body": ...}.

Usage on the server (as root, next to motis_container.py):
    python3 motis_fixtures.py
"""

import json
import sys
import urllib.parse
from datetime import UTC, date, datetime, time, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

sys.path.insert(0, str(Path(__file__).resolve().parent))
import motis_container as motis

FIXTURES = motis.WORK / "fixtures"
BASE = f"http://127.0.0.1:{motis.PORT}"
PLACES = {
    "Bonn Hbf": (50.7317, 7.0969),
    "Bonn UN Campus": (50.72, 7.115),
    "Bonn-Beuel Bf": (50.7383, 7.1273),
    "Gummersbach Bf": (51.027, 7.564),
    "Köln Dom": (50.9413, 6.9583),
    "Köln Hbf": (50.943, 6.9589),
    "Köln Zoo": (50.958, 6.973),
    "Leverkusen Mitte": (51.019, 6.993),
    "Siegburg Bf": (50.7935, 7.2027),
    "Waldbröl": (50.877, 7.615),
}
# Detailed walking steps and geometry like the app shows them today.
DETAIL = {"detailedTransfers": "true", "detailedLegs": "true", "numItineraries": "5", "language": "de"}


def at(day, clock):
    berlin = datetime.combine(day, time.fromisoformat(clock), tzinfo=ZoneInfo("Europe/Berlin"))
    return berlin.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def days(timetable, today):
    """The next Wednesday and the Sunday after it inside the timetable, and a day a month before and one a month after it."""
    first, last = date.fromisoformat(timetable["firstDay"]), date.fromisoformat(timetable["lastDay"])
    start = max(today, first)
    wednesday = start + timedelta(days=(2 - start.weekday()) % 7)
    sunday = wednesday + timedelta(days=4)
    if sunday > last:
        raise SystemExit(f"the timetable ends on {last}, before the Sunday {sunday}")
    return wednesday, sunday, first - timedelta(days=30), last + timedelta(days=30)


def place(name):
    return "{},{}".format(*PLACES[name]) if name in PLACES else name


def ask(name, path, params):
    url = f"{BASE}{path}?{urllib.parse.urlencode(params, doseq=True)}"
    status, body, ms = motis.get(url)
    FIXTURES.mkdir(parents=True, exist_ok=True)
    (FIXTURES / f"{name}.json").write_text(
        json.dumps({"request": {"path": path, "params": params}, "status": status, "ms": ms, "body": body}, ensure_ascii=False, indent=1)
    )
    motis.log(name, status, ms)
    return status, body


def plan(name, start, end, day, clock, **extra):
    return ask(name, "/api/v6/plan", {"fromPlace": place(start), "toPlace": place(end), "time": at(day, clock), **DETAIL, **extra})


def summary(body):
    if not isinstance(body, dict):
        return str(body)[:200]
    lines = []
    for item in body.get("itineraries", []):
        legs = [
            f"{leg['mode']} {leg.get('routeShortName') or ''} {leg['from'].get('name')} {leg['startTime'][11:16]}→{leg['to'].get('name')} {leg['endTime'][11:16]}"
            for leg in item["legs"]
        ]
        lines.append(f"{item['startTime'][11:16]}–{item['endTime'][11:16]} UTC, {item['transfers']} Umst.: " + " | ".join(legs))
    return "\n".join(lines) or json.dumps(body)[:300]


def main():
    release, manifest = motis.active_release()
    wednesday, sunday, before, after = days(manifest["timetable"], date.today())
    motis.log(f"release {release.name}, Wednesday {wednesday}, Sunday {sunday}")
    with motis.running(release):
        # What the gateway needs: departure, arrival by, several modes, walking steps, the trip of a leg.
        _status, body = plan("plan_depart_bonn_zoo", "Bonn UN Campus", "Köln Zoo", wednesday, "08:00")
        plan("plan_arrive_by_bonn_koeln", "Bonn Hbf", "Köln Hbf", wednesday, "18:00", arriveBy="true")
        plan("plan_rhine_beuel", "Bonn-Beuel Bf", "Bonn Hbf", wednesday, "08:00")
        plan("plan_rural_gummersbach", "Gummersbach Bf", "Siegburg Bf", wednesday, "08:00")
        plan("plan_night_waldbroel", "Waldbröl", "Bonn Hbf", wednesday, "22:30")
        trip = next((leg.get("tripId") for item in (body or {}).get("itineraries", []) for leg in item["legs"] if leg.get("tripId")), None)
        if trip:
            ask("trip", "/api/v6/trip", {"tripId": trip, "language": "de"})
        # Failure cases: outside the streets, far outside, outside the timetable, nonsense input.
        plan("error_outside_streets", "48.8566,2.3522", "Köln Dom", wednesday, "08:00")
        plan("error_outside_sea", "54.5,4.0", "Köln Dom", wednesday, "08:00")
        plan("error_outside_schedule", "Bonn Hbf", "Köln Hbf", after, "08:00")
        plan("error_past_schedule", "Bonn Hbf", "Köln Hbf", before, "08:00")
        ask("error_bad_place", "/api/v6/plan", {"fromPlace": "abc", "toPlace": place("Köln Dom"), "time": at(wednesday, "08:00")})
        ask("error_bad_trip", "/api/v6/trip", {"tripId": "does-not-exist"})
        plan("plan_same_place", "Köln Dom", "50.9414,6.9584", wednesday, "08:00")
        # Bike & Ride: bicycle to the stop. MOTIS 2.11 has no bicycle parking mode; see what BIKE before transit gives.
        plan("bike_pre_transit_lindenthal_bonn", "50.9300,6.9100", "Bonn Hbf", wednesday, "08:00", preTransitModes="BIKE")
        plan(
            "bike_carry_lindenthal_bonn",
            "50.9300,6.9100",
            "Bonn Hbf",
            wednesday,
            "08:00",
            preTransitModes="BIKE",
            requireBikeTransport="true",
        )

        # Leverkusen Mitte -> Köln Hbf, Sunday 07:00: the S6 runs directly (07:20-07:54), MOTIS takes bus 152 -> S6 until 08:25.
        report = [f"# Leverkusen Mitte → Köln Hbf, So {sunday:%d.%m.%Y} 07:00, Datenstand {release.name}", ""]
        for label, extra in [
            ("Standard wie im Vergleich", {"numItineraries": "3", "detailedTransfers": "false", "detailedLegs": "false"}),
            ("mit Details", {}),
            ("Zugang bis 30 min", {"maxPreTransitTime": "1800"}),
            ("Suchfenster 60 min", {"searchWindow": "3600"}),
            ("langsame Direktfahrten", {"slowDirect": "true"}),
            ("ohne Fahrplanansicht", {"timetableView": "false"}),
        ]:
            _, answer = plan(f"leverkusen_{len(report)}", "Leverkusen Mitte", "Köln Hbf", sunday, "07:00", **extra)
            report += [f"## {label}", "```", summary(answer), "```", ""]
        lat, lon = PLACES["Leverkusen Mitte"]
        _, stops = ask(
            "leverkusen_stops", "/api/v6/map/stops", {"min": f"{lat - 0.008},{lon - 0.012}", "max": f"{lat + 0.008},{lon + 0.012}"}
        )
        report += ["## Halte im Umkreis von etwa 900 m", "```"]
        for stop in stops if isinstance(stops, list) else []:
            report.append(f"{stop.get('stopId')}  {stop.get('name')}  {stop.get('lat')},{stop.get('lon')}")
        report.append("```")
        for stop in (stops if isinstance(stops, list) else [])[:8]:
            sid = stop.get("stopId")
            _, times = ask(
                f"leverkusen_stoptimes_{len(report)}", "/api/v6/stoptimes", {"stopId": sid, "time": at(sunday, "07:00"), "n": "8"}
            )
            deps = [
                f"{t.get('routeShortName')} {t['place'].get('departure', '')[11:16]} → {t.get('headsign')}"
                for t in (times or {}).get("stopTimes", [])
            ]
            report += [f"- {stop.get('name')} ({sid}): " + "; ".join(deps)]
            _, answer = plan(f"leverkusen_from_stop_{len(report)}", sid, "Köln Hbf", sunday, "07:00")
            report += ["  ```", "  " + summary(answer).replace("\n", "\n  "), "  ```"]
        (FIXTURES / "leverkusen.md").write_text("\n".join(report) + "\n")
        print("\n".join(report))


if __name__ == "__main__":
    main()
