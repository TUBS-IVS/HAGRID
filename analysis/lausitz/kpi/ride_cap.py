# -*- coding: utf-8 -*-
"""Ride-time cap of DRT passengers (task DC): how many performed rides exceed
their own maxRideDuration, at scheduling and as performed.

Source: the drt events stream (events_cache, final iteration):
- `DrtRequest submitted`: person, maxRideDuration (the cap; +Inf/absent = no cap)
- `PassengerRequest scheduled`: pickupTime, dropoffTime the optimizer planned
  when it inserted the request ("at scheduling")
- `passenger picked up` / `passenger dropped off`: the performed ride

Population: served passenger rides with a finite cap. parcel_ persons (1c) are
not capped (runner key drtEnforceRideCap leaves them alone), runs without the
detour cap (v1, drtMaxDetourAlpha/drtMaxAbsoluteDetourS off) have no capped
ride and get no rows.

Why both: drt 2025.0 checks the cap only for the request being inserted, so
"at scheduling" stays near 0 while later insertions stretch accepted rides
(L1: 22 vs 1,119 of 4,114). drtEnforceRideCap closes that gap; what remains
realized comes from travel times that differ from the planned ones.

Convention: the event times include the boarding/alighting durations, the
insertion check uses stop departure/arrival. A ride can therefore sit up to
about one alighting duration above its cap without a violation of the check,
which is why the over_60s share is reported too.

All rows are ASCII, kpi_group "passenger", coverage final_iteration."""
from common import row
from events_cache import parse_attrs
from pax_only import PARCEL_PREFIX

SUBMITTED = 'type="DrtRequest submitted"'
SCHEDULED = 'type="PassengerRequest scheduled"'
PICKED_UP = 'type="passenger picked up"'
DROPPED_OFF = 'type="passenger dropped off"'

_SRC = ("computed: drt event stream of the final iteration; served passenger rides "
        "(parcel_ persons excluded) with a finite maxRideDuration (DrtRequest "
        "submitted). realized = dropped off - picked up event time; at scheduling "
        "= dropoffTime - pickupTime of PassengerRequest scheduled. Event times "
        "include boarding/alighting, the insertion check uses stop departure/"
        "arrival (drtEnforceRideCap)")


def read_rides(drt_cache):
    """{request: dict(person, cap, sched_pickup, sched_dropoff, pickup, dropoff)}
    for every drt request of the stream (values may be None)."""
    rides = {}
    with open(drt_cache, "r", encoding="utf-8") as f:
        for line in f:
            if SUBMITTED in line:
                a = parse_attrs(line)
                cap = a.get("maxRideDuration")
                rides[a["request"]] = {
                    "person": a.get("person", ""),
                    "cap": float(cap) if cap not in (None, "") else float("inf"),
                    "sched_pickup": None, "sched_dropoff": None,
                    "pickup": None, "dropoff": None}
            elif SCHEDULED in line:
                a = parse_attrs(line)
                r = rides.get(a.get("request"))
                if r is not None:
                    r["sched_pickup"] = float(a["pickupTime"])
                    r["sched_dropoff"] = float(a["dropoffTime"])
            elif PICKED_UP in line:
                a = parse_attrs(line)
                r = rides.get(a.get("request"))
                if r is not None:
                    r["pickup"] = float(a["time"])
            elif DROPPED_OFF in line:
                a = parse_attrs(line)
                r = rides.get(a.get("request"))
                if r is not None:
                    r["dropoff"] = float(a["time"])
    return rides


def summarize(rides):
    """Counts over the served, capped passenger rides (None when there is none)."""
    n = over_real = over_real_60 = over_real_300 = over_sched = 0
    max_excess = 0.0
    for r in rides.values():
        if r["person"].startswith(PARCEL_PREFIX) or r["cap"] == float("inf"):
            continue
        if r["pickup"] is None or r["dropoff"] is None:
            continue
        n += 1
        excess = (r["dropoff"] - r["pickup"]) - r["cap"]
        if excess > 0:
            over_real += 1
            max_excess = max(max_excess, excess)
        if excess > 60:
            over_real_60 += 1
        if excess > 300:
            over_real_300 += 1
        if r["sched_pickup"] is not None and r["sched_dropoff"] - r["sched_pickup"] > r["cap"]:
            over_sched += 1
    if n == 0:
        return None
    return {"n": n, "over_realized": over_real, "over_realized_60s": over_real_60,
            "over_realized_300s": over_real_300, "over_scheduled": over_sched,
            "max_excess_s": max_excess}


def kpi_rows(drt_cache):
    """KPI rows; [] when the run has no capped passenger ride (no detour cap)."""
    s = summarize(read_rides(drt_cache))
    if s is None:
        return []
    n = float(s["n"])
    return [
        row("passenger", "ride_cap_rides", s["n"], "count", _SRC),
        row("passenger", "ride_over_cap_share_scheduled", s["over_scheduled"] / n, "share", _SRC),
        row("passenger", "ride_over_cap_share_realized", s["over_realized"] / n, "share", _SRC),
        row("passenger", "ride_over_cap_over_60s_share_realized", s["over_realized_60s"] / n, "share", _SRC),
        row("passenger", "ride_over_cap_over_300s_share_realized", s["over_realized_300s"] / n, "share", _SRC),
        row("passenger", "ride_over_cap_max_excess_s_realized", s["max_excess_s"], "s", _SRC),
    ]
