# 0001: Public transport only with MOTIS, OTP is removed

Date: 4.12.2026 · Decision: maintainer · Ticket: #325 in the archive repository, from the architecture check (now #11)

## Decision

Quervia plans public transport only with MOTIS and bike routes only with GraphHopper. The gateway no longer knows OpenTripPlanner (OTP), `data_release.py` builds only data releases for MOTIS with a Germany-wide bike graph, and the Compose service `otp` is removed.

## Background

Since 26.11.2026 all data releases run on MOTIS. The OTP path stayed only so that a `rollback` to an old release remained possible. It cost a good 300 lines in the gateway, a second way of building the trip response next to the MOTIS one, and its own tests. On 4.12.2026 the maintainer decided to remove it right away instead of after two weeks.

## Consequences

- `activate` and `rollback` refuse a release that does not have `"transitRouter": "motis"` and a bike graph. Rolling back to an OTP release is no longer possible.
- If such a release is ever active, the gateway answers plans with `routing_unavailable` instead of guessing.
- Old OTP releases on the server are deleted only by the maintainer, or by an agent with their explicit OK; `prune` keeps the active and the previous release as before.
- Future architecture reviews do not propose a second public-transport router as a fallback unless something new speaks for it.
