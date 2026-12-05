"""Records real MOTIS answers for the gateway tests and looks into the Leverkusen case.

Builds and serves MOTIS Köln–Bonn in the measure container (see compare_transit.py), asks a fixed set of public places
and writes each answer unchanged to WORK/fixtures/<name>.json as {"request": ..., "status": ..., "body": ...}.

Usage on the server (as root, next to measure_transit.py and compare_transit.py):
    python3 motis_fixtures.py
"""

import json
import sys
import urllib.parse
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import compare_transit as c
import measure_transit as m

FIXTURES = m.WORK / "fixtures"
BASE = f"http://127.0.0.1:{m.PORT}"
WEDNESDAY, SATURDAY, SUNDAY = "2026-12-02", "2026-12-05", "2026-12-06"
# Detailed walking steps and geometry like the app shows them today.
DETAIL = {"detailedTransfers": "true", "detailedLegs": "true", "numItineraries": "5", "language": "de"}


def at(day, clock):
    hours, minutes = map(int, clock.split(":"))
    return f"{day}T{hours - 1:02d}:{minutes:02d}:00Z"  # December: Berlin is UTC+1


def place(name):
    places = {**m.POINTS, **c.PLACES}
    return "{},{}".format(*places[name]) if name in places else name


def ask(name, path, params):
    url = f"{BASE}{path}?{urllib.parse.urlencode(params, doseq=True)}"
    status, body, ms = m.get(url)
    FIXTURES.mkdir(parents=True, exist_ok=True)
    (FIXTURES / f"{name}.json").write_text(
        json.dumps({"request": {"path": path, "params": params}, "status": status, "ms": ms, "body": body}, ensure_ascii=False, indent=1)
    )
    m.log(name, status, ms)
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
    name, guard, run = c.start_motis("kb")
    try:
        # What the gateway needs: departure, arrival by, several modes, walking steps, the trip of a leg.
        _status, body = plan("plan_depart_bonn_zoo", "Bonn UN Campus", "Köln Zoo", WEDNESDAY, "08:00")
        plan("plan_arrive_by_bonn_koeln", "Bonn Hbf", "Köln Hbf", WEDNESDAY, "18:00", arriveBy="true")
        plan("plan_rhine_beuel", "Bonn-Beuel Bf", "Bonn Hbf", WEDNESDAY, "08:00")
        plan("plan_rural_gummersbach", "Gummersbach Bf", "Siegburg Bf", WEDNESDAY, "08:00")
        plan("plan_night_waldbroel", "Waldbröl", "Bonn Hbf", WEDNESDAY, "22:30")
        trip = next((leg.get("tripId") for item in (body or {}).get("itineraries", []) for leg in item["legs"] if leg.get("tripId")), None)
        if trip:
            ask("trip", "/api/v6/trip", {"tripId": trip, "language": "de"})
        # Failure cases: outside the streets, far outside, outside the timetable, nonsense input.
        plan("error_outside_berlin", "52.5219,13.4132", "Köln Dom", WEDNESDAY, "08:00")
        plan("error_outside_sea", "54.5,4.0", "Köln Dom", WEDNESDAY, "08:00")
        plan("error_outside_schedule", "Bonn Hbf", "Köln Hbf", "2027-03-03", "08:00")
        plan("error_past_schedule", "Bonn Hbf", "Köln Hbf", "2026-10-01", "08:00")
        ask("error_bad_place", "/api/v6/plan", {"fromPlace": "abc", "toPlace": place("Köln Dom"), "time": at(WEDNESDAY, "08:00")})
        ask("error_bad_trip", "/api/v6/trip", {"tripId": "does-not-exist"})
        plan("plan_same_place", "Köln Dom", "50.9414,6.9584", WEDNESDAY, "08:00")
        # Bike & Ride: bicycle to the stop. MOTIS 2.11 has no bicycle parking mode; see what BIKE before transit gives.
        plan("bike_pre_transit_lindenthal_bonn", "50.9300,6.9100", "Bonn Hbf", WEDNESDAY, "08:00", preTransitModes="BIKE")
        plan(
            "bike_carry_lindenthal_bonn",
            "50.9300,6.9100",
            "Bonn Hbf",
            WEDNESDAY,
            "08:00",
            preTransitModes="BIKE",
            requireBikeTransport="true",
        )

        # Leverkusen Mitte -> Köln Hbf, Sunday 07:00: OTP takes S6 directly (07:20-07:54), MOTIS bus 152 -> S6 until 08:25.
        report = ["# Leverkusen Mitte → Köln Hbf, So 06.12.2026 07:00", ""]
        for label, extra in [
            ("Standard wie im Vergleich", {"numItineraries": "3", "detailedTransfers": "false", "detailedLegs": "false"}),
            ("mit Details", {}),
            ("Zugang bis 30 min", {"maxPreTransitTime": "1800"}),
            ("Suchfenster 60 min", {"searchWindow": "3600"}),
            ("langsame Direktfahrten", {"slowDirect": "true"}),
            ("ohne Fahrplanansicht", {"timetableView": "false"}),
        ]:
            _, answer = plan(f"leverkusen_{len(report)}", "Leverkusen Mitte", "Köln Hbf", SUNDAY, "07:00", **extra)
            report += [f"## {label}", "```", summary(answer), "```", ""]
        lat, lon = c.PLACES["Leverkusen Mitte"]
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
                f"leverkusen_stoptimes_{len(report)}", "/api/v6/stoptimes", {"stopId": sid, "time": at(SUNDAY, "07:00"), "n": "8"}
            )
            deps = [
                f"{t.get('routeShortName')} {t['place'].get('departure', '')[11:16]} → {t.get('headsign')}"
                for t in (times or {}).get("stopTimes", [])
            ]
            report += [f"- {stop.get('name')} ({sid}): " + "; ".join(deps)]
            _, answer = plan(f"leverkusen_from_stop_{len(report)}", sid, "Köln Hbf", SUNDAY, "07:00")
            report += ["  ```", "  " + summary(answer).replace("\n", "\n  "), "  ```"]
        (FIXTURES / "leverkusen.md").write_text("\n".join(report) + "\n")
        print("\n".join(report))
    finally:
        c.stop_motis(name, guard, run)


if __name__ == "__main__":
    main()
