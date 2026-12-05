# Quervia

Route planning for bicycle, car and public transport in Germany: an Android app, a website and a self-hosted backend.

## Language

### Planning (app)

**Planner view** (`PlannerView`):
What the planning screen shows now: start, search, place, choosing, route, connections or trip. Derived from the planner state; the screen only lays it out.
_Avoid_: screen mode, page

**Back** (`PlannerBack`):
What the system back and the arrows do in the planning, in one order: trip, place, search, fields, route. Held by `PlannerViewModel.back()`.
_Avoid_: back stack, navigation stack

**Choosing**:
Start and destination as fields, while one is missing or while the user changes them from the header.
_Avoid_: editing mode

**Location request** (`LocationAction`, `PlannerViewModel.request`):
An ask for the own position: as start, to center the map, or to guide. Carried out at once with the grants it needs, else it waits for the permission dialog's answer. The app never asks for a grant by itself.
_Avoid_: permission flag, location prompt

**Grant** (`Grant`):
What Android asks the user for: the location (precise or approximate), and for a guidance its notification.
_Avoid_: permission (for the Android string itself)

### Guidance (app)

**Guidance view** (`GuidanceView`, `guidanceView()`):
What the guidance says at one moment: head, message, rows, foot, the running notification's lines and the status chip. The phone, the notification and Android Auto only draw it; one clock for all.
_Avoid_: navigation texts, screen state

### Data (backend)

**Release** (`release.Release`):
One versioned build of everything the services plan with (timetables, streets, search index, map tiles), described by its manifest. `data_release.py` builds, validates and activates releases, step by step in `backend/pipeline/`; the gateway plans each request with exactly one, the active release, and asks it what it can plan.
_Avoid_: dataset, data version, manifest (the manifest is the file, not the release)

**Connection** (`transit.Connection`):
One way by public transport from start to destination as the app shows it: its legs (walks, rides, bicycle), when it leaves and arrives, whether a ride in it is cancelled.
_Avoid_: itinerary (MOTIS' word for its raw answer), trip (one ride of one vehicle)

**Router** (`transit.py`'s port, `motis.MotisRouter`):
What finds connections for the transit planner: places a start or destination, plans a query in the timetable as planned or as it runs, tells how one trip runs. In production the own MOTIS.
_Avoid_: backend, engine

### Website

**Failure** (`Failure` in `web/src/failures.ts`):
Why a request to the own services failed, as a fixed kind (`maintenance`, `rate_limited`, `outside_area`, `nothing_found`, …) with what its explanation needs. `web/src/api.ts` reads the gateway's answers into one; the page decides by the kind, never by the wording.
_Avoid_: error message, error text

**Explanation** (`explain(failure)`):
The sentence a person reads for a failure and the next step that can help (**Recovery**: retry, another time, another start or destination, nothing). Worded as the app's `PlanningService`.
_Avoid_: error string

**Nothing found** (`nothing_found`):
The service planned and found no route or connection for the points and time. Not a failure of the service: when paging for earlier or later connections it only means there are no more.
_Avoid_: no result, empty answer

**Transit search** (`TransitSearch` in `web/src/transitSearch.ts`):
Everything transit on the website asks and keeps for one query: the connections, the Bike & Ride and rental **suggestions**, earlier and later **pages**, the open **trip** and its **live state**. It owns every request and drops answers that came too late; the page only draws its state.
_Avoid_: transit controller, planner (the app's `PlannerViewModel` is the planner)

**Suggestion**:
Bike & Ride or a rental bicycle beside the transit connections, asked once after them and shown only while it is at least a minute faster than every connection. A suggestion that stops being faster, or whose ride is cancelled, is **retired**: it leaves the list and, if it was open, the trip closes.
_Avoid_: alternative, extra connection

**Live state**:
What `/trips` says about the rides of the open trip (delay, cancelled), asked once a minute while the page is visible. Applied by `withLiveStates`, which gives a new connection.
_Avoid_: refresh, update

**Column view** (`columnView`, `modeFields`, `answerView` in `web/src/view.ts`):
What the website's column shows for a state of the planning: which parts are visible, the header, each mode field's duration and the line above the answer. Derived, never set by hand; `render()` in `main.ts` applies it after every change.
_Avoid_: show calls, screen state

**Scene** (`sceneOf` in `web/src/scene.ts`):
What the website's map draws above its own layers: start and destination, the open place, the route or the shown connection with the stops where rides begin and end and its transfers, and the own position with its accuracy. Built from the state; the **map adapter** (`MapScene`) owns the sources and layers, makes them again after a style change, shows the last scene and frames it.
_Avoid_: overlays
