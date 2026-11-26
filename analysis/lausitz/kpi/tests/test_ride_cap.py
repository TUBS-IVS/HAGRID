# -*- coding: utf-8 -*-
"""ride_cap.py (task DC): passenger rides over their own maxRideDuration, at
scheduling and realized, from the drt event stream. The lines below have the
exact format MATSim 2025.0 writes (copied from RideCapEndToEndTest output)."""
import sys
from pathlib import Path

KPI_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(KPI_DIR))

import coverage  # noqa: E402
import ride_cap  # noqa: E402


def _sub(req, person, cap, t=1000.0):
    cap_attr = "" if cap is None else ' maxRideDuration="%s"' % cap
    return ('<event time="%s" type="DrtRequest submitted" mode="drt" request="%s" person="%s" '
            'fromLink="a_in" toLink="h1" load="1" unsharedRideTime="702.0"%s  />\n'
            % (t, req, person, cap_attr))


def _sched(req, person, pickup, dropoff):
    return ('<event time="1001.0" type="PassengerRequest scheduled" mode="drt" request="%s" '
            'person="%s" vehicle="drt_0" pickupTime="%s" dropoffTime="%s"  />\n'
            % (req, person, pickup, dropoff))


def _pick(req, person, t):
    return ('<event time="%s" type="passenger picked up" person="%s" mode="drt" request="%s" '
            'vehicle="drt_0"  />\n' % (t, person, req))


def _drop(req, person, t):
    return ('<event time="%s" type="passenger dropped off" person="%s" mode="drt" request="%s" '
            'vehicle="drt_0"  />\n' % (t, person, req))


def _cache(tmp_path, lines):
    p = tmp_path / "RUN.drt_events_filtered.txt"
    p.write_text("".join(lines), encoding="utf-8")
    return p


def _rows(path):
    return {r["kpi_name"]: r["value"] for r in ride_cap.kpi_rows(str(path))}


def test_shares_at_scheduling_and_realized(tmp_path):
    lines = [
        # A: planned 702 <= 1404, performed 1565 > 1404 (stretched by a later insertion)
        _sub("drt_0", "pax_a", 1404.0), _sched("drt_0", "pax_a", 1124.0, 1826.0),
        _pick("drt_0", "pax_a", 1124.0), _drop("drt_0", "pax_a", 2689.0),
        # B: within its cap both ways
        _sub("drt_1", "pax_b", 802.0), _sched("drt_1", "pax_b", 1124.0, 1526.0),
        _pick("drt_1", "pax_b", 1124.0), _drop("drt_1", "pax_b", 1526.0),
        # C: over at scheduling (by 10 s) and realized by 30 s
        _sub("drt_2", "pax_c", 500.0), _sched("drt_2", "pax_c", 2000.0, 2510.0),
        _pick("drt_2", "pax_c", 2000.0), _drop("drt_2", "pax_c", 2530.0),
        # parcel stretched far beyond its cap: not capped, not counted
        _sub("drt_3", "parcel_x_B2C", 500.0), _sched("drt_3", "parcel_x_B2C", 0.0, 100.0),
        _pick("drt_3", "parcel_x_B2C", 0.0), _drop("drt_3", "parcel_x_B2C", 5000.0),
        # no cap (v1 / detour keys off): not counted
        _sub("drt_4", "pax_d", "Infinity"), _pick("drt_4", "pax_d", 0.0), _drop("drt_4", "pax_d", 9000.0),
        # rejected passenger: no ride, not counted
        _sub("drt_5", "pax_e", 600.0),
    ]
    k = _rows(_cache(tmp_path, lines))
    assert k["ride_cap_rides"] == 3
    assert abs(k["ride_over_cap_share_realized"] - 2 / 3) < 1e-12
    assert abs(k["ride_over_cap_share_scheduled"] - 1 / 3) < 1e-12
    assert abs(k["ride_over_cap_over_60s_share_realized"] - 1 / 3) < 1e-12
    assert k["ride_over_cap_over_300s_share_realized"] == 0.0
    assert k["ride_over_cap_max_excess_s_realized"] == 161.0


def test_over_300s_and_strictly_greater(tmp_path):
    lines = [
        # exactly at the cap: not over
        _sub("drt_0", "pax_a", 1000.0), _sched("drt_0", "pax_a", 0.0, 1000.0),
        _pick("drt_0", "pax_a", 0.0), _drop("drt_0", "pax_a", 1000.0),
        # 301 s over realized
        _sub("drt_1", "pax_b", 1000.0), _sched("drt_1", "pax_b", 0.0, 900.0),
        _pick("drt_1", "pax_b", 0.0), _drop("drt_1", "pax_b", 1301.0),
    ]
    k = _rows(_cache(tmp_path, lines))
    assert k["ride_cap_rides"] == 2
    assert k["ride_over_cap_share_realized"] == 0.5
    assert k["ride_over_cap_over_300s_share_realized"] == 0.5
    assert k["ride_over_cap_share_scheduled"] == 0.0


def test_no_capped_ride_gives_no_rows(tmp_path):
    lines = [_sub("drt_0", "pax_a", "Infinity"), _pick("drt_0", "pax_a", 0.0), _drop("drt_0", "pax_a", 10.0),
             _sub("drt_1", "pax_b", None), _pick("drt_1", "pax_b", 0.0), _drop("drt_1", "pax_b", 10.0)]
    assert ride_cap.kpi_rows(str(_cache(tmp_path, lines))) == []


def test_rows_are_passenger_final_iteration_ascii(tmp_path):
    lines = [_sub("drt_0", "pax_a", 100.0), _sched("drt_0", "pax_a", 0.0, 90.0),
             _pick("drt_0", "pax_a", 0.0), _drop("drt_0", "pax_a", 120.0)]
    rows = ride_cap.kpi_rows(str(_cache(tmp_path, lines)))
    assert len(rows) == 6
    for r in rows:
        assert r["kpi_group"] == "passenger"
        assert coverage.coverage_of(r["kpi_name"], r["kpi_group"]) == coverage.FINAL_ITERATION
        r["source"].encode("ascii")
