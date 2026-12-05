"""Public quality samples against the running own service, with latency (first and repeated call) and container memory.

Prints a Markdown report for the evidence. The samples are fixed public places and routes; the judgement is written by
a person, this script only records what the service answers. Usage: python3 backend/quality_samples.py [YYYY-MM-DD]
"""

import json
import subprocess
import sys
import time
import urllib.error
import urllib.request
from datetime import date, timedelta

GATEWAY = "http://127.0.0.1:18750"
SEARCHES = {
    "Bahnhof/Bahnsteig": ["Köln Hbf", "Bonn Hauptbahnhof", "Köln Messe/Deutz"],
    "Adresse mehrdeutig": ["Hauptstraße 1", "Am Hof 1", "Bahnhofstraße 10, Siegburg"],
    "Randgebiet": ["Aachen Dom", "Gummersbach Bahnhof", "Bad Honnef Markt", "Leverkusen Mitte", "Euskirchen Bahnhof"],
    "Deutschland": [
        "Berlin Hauptbahnhof",
        "Hamburg Hauptbahnhof",
        "München Marienplatz",
        "Dresden Frauenkirche",
        "Freiburg Münster",
        "Unter den Linden 1, Berlin",
        "Düsseldorf Hauptbahnhof",
        "Koblenz Hauptbahnhof",
    ],
    "Außerhalb": ["Wien Stephansplatz", "Amsterdam Centraal"],
}
POINTS = {
    "Köln Dom": (50.9413, 6.9583),
    "Köln Messe/Deutz": (50.9409, 6.9752),
    "Bonn Hbf": (50.7317, 7.0969),
    "Bonn-Beuel Bf": (50.7383, 7.1273),
    "Bonn UN Campus": (50.7200, 7.1150),
    "Köln Zoo": (50.9580, 6.9730),
    "Siegburg Bf": (50.7935, 7.2027),
    "Euskirchen Bf": (50.6596, 6.7909),
    "Gummersbach Bf": (51.0270, 7.5640),
    "Aachen Hbf": (50.7678, 6.0911),
    "Bad Honnef Markt": (50.6440, 7.2270),
    "Köln Neumarkt": (50.9364, 6.9469),
    "Berlin Alexanderplatz": (52.5219, 13.4132),
    "Berlin Brandenburger Tor": (52.5163, 13.3777),
    "Hamburg Hbf": (53.5526, 10.0067),
    "Hamburg Landungsbrücken": (53.5457, 9.9701),
    "München Hbf": (48.1402, 11.5600),
    "München Marienplatz": (48.1374, 11.5755),
    "Mainz Hbf": (50.0013, 8.2589),
    "Wiesbaden Hbf": (50.0706, 8.2436),
    "Frankfurt Hbf": (50.1071, 8.6638),
    "Köln Agnesviertel": (50.9520, 6.9580),
    "Bonn Poppelsdorf": (50.7240, 7.0870),
    "Köln Ehrenfeld Neptunplatz": (50.9470, 6.9140),
    "Troisdorf Sieglar": (50.8150, 7.1220),
    "Bonn-Beuel Rathaus": (50.7350, 7.1200),
    "Köln Sülz Berrenrather Str.": (50.9210, 6.9200),
}
BICYCLE = [
    ("Köln Dom", "Köln Messe/Deutz", "Rheinquerung"),
    ("Bonn Hbf", "Bonn-Beuel Bf", "Rheinquerung"),
    ("Bonn Hbf", "Bad Honnef Markt", "Randgebiet"),
    ("Aachen Hbf", "Köln Dom", "lange Strecke"),
    ("Berlin Alexanderplatz", "Berlin Brandenburger Tor", "Berlin"),
    ("Hamburg Hbf", "Hamburg Landungsbrücken", "Hamburg"),
    ("München Hbf", "München Marienplatz", "München"),
    ("Mainz Hbf", "Wiesbaden Hbf", "Ländergrenze"),
    ("Köln Neumarkt", "Frankfurt Hbf", "sehr lange Strecke"),
]
# Bike & Ride: starts a short ride from an important stop; the sample shows which stop MOTIS cycles to (the bicycle stays
# there, MOTIS knows no parkings) and which rides follow.
BIKE_AND_RIDE = [
    ("Köln Agnesviertel", "Bonn Hbf", "Köln Hbf"),
    ("Bonn Poppelsdorf", "Köln Dom", "Bonn Hbf"),
    ("Köln Ehrenfeld Neptunplatz", "Siegburg Bf", "S-Bahn Köln-Ehrenfeld"),
    ("Troisdorf Sieglar", "Köln Messe/Deutz", "S-Bahn Troisdorf"),
    ("Bonn-Beuel Rathaus", "Köln Dom", "S-Bahn Bonn-Beuel"),
    ("Köln Sülz Berrenrather Str.", "Euskirchen Bf", "Köln Süd"),
]
TRANSIT = [
    ("Bonn UN Campus", "Köln Zoo", "Umstieg, Rheinquerung"),
    ("Bonn-Beuel Bf", "Bonn Hbf", "Rheinquerung"),
    ("Euskirchen Bf", "Köln Dom", "Randgebiet"),
    ("Gummersbach Bf", "Siegburg Bf", "Randgebiet"),
    ("Aachen Hbf", "Köln Dom", "Randgebiet West"),
]


def post(path, body):
    request = urllib.request.Request(GATEWAY + path, json.dumps(body).encode(), {"Content-Type": "application/json"})
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            status, answer = response.status, json.load(response)
    except urllib.error.HTTPError as error:
        with error:
            status, answer = error.code, json.load(error)
    return status, answer, round((time.perf_counter() - started) * 1000)


def twice(path, body):
    status, answer, first = post(path, body)
    _, _, repeated = post(path, body)
    return status, answer, f"{first} / {repeated}"


def point(name):
    lat, lon = POINTS[name]
    return {"lat": lat, "lon": lon}


def minutes(milliseconds):
    return round(milliseconds / 60000)


def main():
    day = date.fromisoformat(sys.argv[1]) if len(sys.argv) > 1 else date.today() + timedelta(days=(2 - date.today().weekday()) % 7 or 7)
    status = json.load(urllib.request.urlopen(GATEWAY + "/status", timeout=10))
    print(
        f"Datenstand {status['release']['id'] if status.get('release') else 'unbekannt'}, ÖPNV-Tag {day.isoformat()} 08:00; Zeiten in ms (erster / wiederholter Aufruf).\n"
    )
    print("| Fall | Anfrage | Antwort | ms |\n| --- | --- | --- | --- |")
    for case, queries in SEARCHES.items():
        for query in queries:
            code, answer, timing = twice("/search", {"query": query})
            places = answer.get("places", []) if code == 200 else []
            shown = "; ".join(f"{p['name']} ({p.get('type') or p.get('category')}, {p.get('locality') or '–'})" for p in places[:4])
            print(f"| Suche · {case} | {query} | {len(places)} Treffer: {shown or code} | {timing} |")
    for start, destination, case in BICYCLE:
        code, answer, timing = twice("/route", {"start": point(start), "destination": point(destination)})
        result = (
            f"{answer['meters'] / 1000:.1f} km, {round(answer['seconds'] / 60)} min" if code == 200 else f"{code} {answer.get('error')}"
        )
        print(f"| Fahrrad · {case} | {start} → {destination} | {result} | {timing} |")
    for start, destination, case in TRANSIT:
        code, answer, timing = twice(
            "/transit", {"start": point(start), "destination": point(destination), "date": day.isoformat(), "time": "08:00"}
        )
        if code == 200:
            summaries = []
            for connection in answer["connections"]:
                rides = [leg for leg in connection["legs"] if leg["mode"] != "WALK"]
                lines = " → ".join(leg["line"] or leg["tripName"] or leg["mode"] for leg in rides) or "nur Fußweg"
                summaries.append(f"{minutes(connection['arrival'] - connection['departure'])} min, {max(0, len(rides) - 1)} Umst., {lines}")
            result = "; ".join(summaries)
        else:
            result = f"{code} {answer.get('error')}"
        print(f"| ÖPNV · {case} | {start} → {destination} | {result} | {timing} |")
    for start, destination, case in BIKE_AND_RIDE:
        body = {"start": point(start), "destination": point(destination), "date": day.isoformat(), "time": "08:00", "bicycle": "park"}
        code, answer, timing = twice("/transit", body)
        if code == 200:
            summaries = []
            for connection in answer["connections"]:
                legs = connection["legs"]
                cycled = sum(leg["meters"] for leg in legs if leg["mode"] == "BICYCLE")
                rides = [leg for leg in legs if leg["mode"] not in ("WALK", "BICYCLE")]
                boarding = (rides[0]["from"] or {}).get("name") if rides else None
                lines = " → ".join(leg["line"] or leg["tripName"] or leg["mode"] for leg in rides) or "kein ÖPNV"
                summaries.append(
                    f"{minutes(connection['arrival'] - connection['departure'])} min, {cycled / 1000:.1f} km Rad bis {boarding or '–'}, {lines}"
                )
            result = "; ".join(summaries) or "keine Verbindung"
        else:
            result = f"{code} {answer.get('error')}"
        print(f"| Bike & Ride · {case} | {start} → {destination} | {result} | {timing} |")
    stats = subprocess.run(
        ["docker", "stats", "--no-stream", "--format", "{{.Name}} {{.MemUsage}} {{.CPUPerc}}"], capture_output=True, text=True
    ).stdout
    print("\nSpeicher der Dienste nach den Stichproben:\n")
    for line in stats.splitlines():
        if line.startswith("open-maps-app-"):
            print(f"- {line.removeprefix('open-maps-app-')}")


if __name__ == "__main__":
    main()
