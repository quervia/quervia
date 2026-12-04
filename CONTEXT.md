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
