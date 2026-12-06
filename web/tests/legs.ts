import type { Leg } from "../src/api";

// Connections in the gateway's shape (backend/server.py) for the unit and the browser tests alike.

// 14:00 in Köln.
export const NOW = Date.parse("2026-11-26T13:00:00Z");
export const at = (minutes: number) => NOW + minutes * 60_000;

/** A leg from [from] to [to] minutes after [NOW], with every field the gateway sends; [extra] sets the rest. */
export function leg(mode: string, from: number, to: number, extra: Partial<Leg> = {}): Leg {
  return {
    mode,
    line: null,
    lineName: null,
    tripName: null,
    headsign: null,
    from: null,
    to: null,
    departure: at(from),
    arrival: at(to),
    departureDelay: null,
    arrivalDelay: null,
    cancelled: false,
    meters: 300,
    coordinates: [
      [6.97, 50.955],
      [6.968, 50.953],
    ],
    steps: [],
    trip: null,
    serviceDate: null,
    rental: null,
    color: null,
    textColor: null,
    service: null,
    stops: [],
    ...extra,
  };
}

export const walk = (from: number, to: number, extra: Partial<Leg> = {}) => leg("WALK", from, to, extra);
