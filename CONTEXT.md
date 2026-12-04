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

### Data (backend)

**Release** (`release.Release`):
One versioned build of everything the services plan with (timetables, streets, search index, map tiles), described by its manifest. `data_release.py` builds, validates and activates releases; the gateway plans each request with exactly one, the active release, and asks it what it can plan.
_Avoid_: dataset, data version, manifest (the manifest is the file, not the release)

**Connection** (`transit.Connection`):
One way by public transport from start to destination as the app shows it: its legs (walks, rides, bicycle), when it leaves and arrives, whether a ride in it is cancelled.
_Avoid_: itinerary (MOTIS' word for its raw answer), trip (one ride of one vehicle)

**Router** (`transit.py`'s port, `motis.MotisRouter`):
What finds connections for the transit planner: places a start or destination, plans a query in the timetable as planned or as it runs, tells how one trip runs. In production the own MOTIS.
_Avoid_: backend, engine
