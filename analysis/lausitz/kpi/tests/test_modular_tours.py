# -*- coding: utf-8 -*-
"""Per-tour view of a Kapsel-Tausch run (modular_tours), read from its modularTour events."""
import csv
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import modular_tours  # noqa: E402


def _tour(t, phase, tour, veh, parcels=0, dead=0.0, serv=0.0, planned=0.0, routed=0.0):
    return ('<event time="%.1f" type="modularTour" tourId="%s" phase="%s" vehicle="%s" '
            'parcels="%d" deadheadMeters="%.1f" serviceMeters="%.1f" plannedDurationS="%.1f" '
            'routedDurationS="%.1f"  />' % (t, tour, phase, veh, parcels, dead, serv,
                                             planned, routed))


def _stop_start(t, veh):
    return ('<event time="%.1f" type="dvrpTaskStarted" person="%s" link="l" dvrpVehicle="%s" '
            'taskType="MODULAR_FREIGHT_STOP" taskIndex="3" dvrpMode="drt"  />' % (t, veh, veh))


#: Two tours.
#:   hoy_nord_t0 on drt_1 -- complete:
#:     07:00:00 DISPATCHED (30 parcels, 4 km approach+return, 6 km round)
#:     07:15:00 SWAP_DONE   capsule aboard
#:     07:20:00 stop starts, 07:22:00 STOP_SERVED 10 parcels
#:     07:58:20 stop starts, 08:01:40 STOP_SERVED 20 parcels   <- starts in hour 7, ends in 8
#:     08:20:00 SWAP_DONE + COMPLETED
#:   lauta_t1 on drt_2 -- dispatched, one stop, never back before the events end:
#:     08:00:00 DISPATCHED (5 parcels, 10 km approach+return, 2 km round)
#:     08:15:00 SWAP_DONE
#:     08:30:00 stop starts, 08:31:00 STOP_SERVED 5 parcels
LINES = [
    _tour(25200, "DISPATCHED", "hoy_nord_t0", "drt_1", 30, 4000, 6000, 3000, 3600),
    _tour(26100, "SWAP_DONE", "hoy_nord_t0", "drt_1"),
    _stop_start(26400, "drt_1"),
    _tour(26520, "STOP_SERVED", "hoy_nord_t0", "drt_1", 10),
    _stop_start(28700, "drt_1"),
    _tour(28800, "DISPATCHED", "lauta_t1", "drt_2", 5, 10000, 2000, 1000, 1500),
    _tour(28900, "STOP_SERVED", "hoy_nord_t0", "drt_1", 20),
    _tour(29700, "SWAP_DONE", "lauta_t1", "drt_2"),
    _tour(30000, "SWAP_DONE", "hoy_nord_t0", "drt_1"),
    _tour(30000, "COMPLETED", "hoy_nord_t0", "drt_1"),
    _stop_start(30600, "drt_2"),
    _tour(30660, "STOP_SERVED", "lauta_t1", "drt_2", 5),
]


def _cache(tmp_path, lines=LINES):
    f = tmp_path / "X.drt_events_filtered.txt"
    f.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return f


def _by_name(rows):
    return {r["kpi_name"]: r for r in rows}


def test_tours_are_read_in_dispatch_order_with_their_depot(tmp_path):
    a, b = modular_tours.read_tours(_cache(tmp_path))
    assert (a["tour"], a["district"], a["vehicle"]) == ("hoy_nord_t0", "hoy_nord", "drt_1")
    assert (b["tour"], b["district"], b["vehicle"]) == ("lauta_t1", "lauta", "drt_2")
    assert a["dispatched_s"] == 25200 and a["capsule_on_s"] == 26100
    assert a["last_stop_s"] == 28900 and a["completed_s"] == 30000
    assert (a["stops"], a["parcels_planned"], a["parcels_served"]) == (2, 30, 30)
    assert (a["deadhead_km"], a["service_km"]) == (4.0, 6.0)
    assert (a["planned_duration_s"], a["routed_duration_s"]) == (3000, 3600)


def test_a_tour_that_never_came_back_has_no_end(tmp_path):
    _, b = modular_tours.read_tours(_cache(tmp_path))
    assert b["completed_s"] is None
    assert b["capsule_on_s"] == 29700 and b["last_stop_s"] == 30660
    assert (b["stops"], b["parcels_served"]) == (1, 5)


def test_events_of_a_tour_without_dispatch_are_ignored(tmp_path):
    lines = [_tour(100, "STOP_SERVED", "ghost_t0", "drt_9", 3),
             _tour(200, "COMPLETED", "ghost_t0", "drt_9")] + LINES
    assert [t["tour"] for t in modular_tours.read_tours(_cache(tmp_path, lines))] \
        == ["hoy_nord_t0", "lauta_t1"]


def test_a_cache_without_tour_events_yields_nothing(tmp_path):
    f = _cache(tmp_path, [_stop_start(100, "drt_1")])
    tours = modular_tours.read_tours(f)
    assert tours == []
    assert modular_tours.kpi_rows(tours) == []
    assert modular_tours.hourly_series(tours) == []


def test_hourly_series_count_a_stop_in_the_hour_it_starts(tmp_path):
    """The arm-wide convention (parcel_counts): a stop is judged by its START. The second
    stop of hoy_nord_t0 starts 07:58 and is served 08:01 -- it belongs to hour 7."""
    ts = modular_tours.hourly_series(modular_tours.read_tours(_cache(tmp_path)))
    got = {}
    for r in ts:
        got.setdefault(r["series"], {})[r["hour"]] = (r["value"], r["unit"])
    assert got["modular_tours_dispatched"] == {7: (1, "tours/h"), 8: (1, "tours/h")}
    assert got["modular_tours_completed"] == {8: (1, "tours/h")}
    assert got["parcels_delivered"] == {7: (30, "parcels/h"), 8: (5, "parcels/h")}
    assert got["freight_service_stops"] == {7: (2, "stops/h"), 8: (1, "stops/h")}


def test_a_stop_without_a_recorded_start_counts_when_it_is_served(tmp_path):
    lines = [ln for ln in LINES if "MODULAR_FREIGHT_STOP" not in ln]
    ts = modular_tours.hourly_series(modular_tours.read_tours(_cache(tmp_path, lines)))
    parcels = {r["hour"]: r["value"] for r in ts if r["series"] == "parcels_delivered"}
    assert parcels == {7: 10, 8: 25}


def test_tour_kpis_describe_completed_tours_and_their_three_sections(tmp_path):
    k = _by_name(modular_tours.kpi_rows(modular_tours.read_tours(_cache(tmp_path))))
    # only hoy_nord_t0 came back: 07:00 -> 08:20
    assert k["tour_duration_mean_h"]["value"] == pytest.approx(4800 / 3600)
    assert k["tour_duration_max_h"]["value"] == pytest.approx(4800 / 3600)
    assert k["tour_approach_h_mean"]["value"] == pytest.approx(900 / 3600)    # to capsule aboard
    assert k["tour_delivery_h_mean"]["value"] == pytest.approx(2800 / 3600)   # to last stop
    assert k["tour_return_h_mean"]["value"] == pytest.approx(1100 / 3600)     # to capsule off
    assert (k["tour_approach_h_mean"]["value"] + k["tour_delivery_h_mean"]["value"]
            + k["tour_return_h_mean"]["value"]) == pytest.approx(k["tour_duration_mean_h"]["value"])
    # over all dispatched tours
    assert k["parcels_per_tour_mean"]["value"] == pytest.approx(17.5)
    assert k["stops_served"]["value"] == 3
    assert k["tour_first_dispatch_s"]["value"] == 25200
    assert k["tour_last_completion_s"]["value"] == 30000
    assert {r["kpi_group"] for r in k.values()} == {"modular"}
    assert "1 of 2 dispatched tours completed" in k["tour_duration_mean_h"]["source"]


def test_without_a_completed_tour_the_duration_rows_are_left_out(tmp_path):
    lines = [ln for ln in LINES if "hoy_nord_t0" not in ln and "drt_1" not in ln]
    k = _by_name(modular_tours.kpi_rows(modular_tours.read_tours(_cache(tmp_path, lines))))
    assert "tour_duration_mean_h" not in k and "tour_last_completion_s" not in k
    assert k["parcels_per_tour_mean"]["value"] == 5
    assert k["tour_first_dispatch_s"]["value"] == 28800


def test_tour_table_is_written_one_row_per_tour(tmp_path):
    class Meta:
        run_id = "RUN"
    tours = modular_tours.read_tours(_cache(tmp_path))
    out = tmp_path / modular_tours.FILE
    modular_tours.write(tours, Meta, out)
    with open(out, encoding="utf-8", newline="") as f:
        rows = list(csv.DictReader(f, delimiter=";"))
    assert list(rows[0].keys()) == ["run_id"] + list(modular_tours.COLUMNS)
    assert [r["tour"] for r in rows] == ["hoy_nord_t0", "lauta_t1"]
    assert rows[0]["run_id"] == "RUN" and rows[0]["completed_s"] == "30000"
    assert rows[1]["completed_s"] == ""                 # never came back: empty, not 0
    assert rows[0]["deadhead_km"] == "4" and rows[1]["parcels_served"] == "5"


def test_every_tour_kpi_has_a_coverage():
    import coverage
    for name in ("tour_duration_mean_h", "tour_duration_max_h", "tour_approach_h_mean",
                 "tour_delivery_h_mean", "tour_return_h_mean", "parcels_per_tour_mean",
                 "stops_served", "tour_first_dispatch_s", "tour_last_completion_s"):
        assert coverage.coverage_of(name, "modular") == coverage.FINAL_ITERATION


def test_a_completed_tour_without_swap_marks_has_a_duration_but_no_sections(tmp_path):
    """Sections need the capsule mark; the duration needs only DISPATCHED and COMPLETED."""
    lines = [_tour(1000, "DISPATCHED", "a_t0", "drt_1", 12, 2500, 4200, 1120, 1220),
             _tour(2220, "COMPLETED", "a_t0", "drt_1")]
    k = _by_name(modular_tours.kpi_rows(modular_tours.read_tours(_cache(tmp_path, lines))))
    assert k["tour_duration_mean_h"]["value"] == pytest.approx(1220 / 3600)
    assert "tour_approach_h_mean" not in k and "tour_return_h_mean" not in k


def test_sections_are_left_out_unless_every_completed_tour_has_them(tmp_path):
    """One completed tour with its capsule mark, one without: three means over one tour
    would not add up to the duration mean over two."""
    lines = LINES + [_tour(40000, "DISPATCHED", "b_t0", "drt_7", 8, 1000, 1000, 500, 600),
                     _tour(41000, "COMPLETED", "b_t0", "drt_7")]
    k = _by_name(modular_tours.kpi_rows(modular_tours.read_tours(_cache(tmp_path, lines))))
    assert k["tour_duration_mean_h"]["value"] == pytest.approx((4800 + 1000) / 2 / 3600)
    assert "tour_approach_h_mean" not in k and "tour_delivery_h_mean" not in k


# ----------------------------------------------------------------- wiring in build_kpis

def _build_fixture(tmp_path, name, **kw):
    import shutil
    from build_kpis import build
    d = tmp_path / (name + "_copy")
    shutil.copytree(Path(__file__).parent / "fixtures" / name, d)
    return build(d, out_dir=tmp_path / "out", **kw)


def test_build_writes_the_tour_table_rows_and_series_of_a_modular_run(tmp_path):
    out = _build_fixture(tmp_path, "modularrun", no_events=False)
    with open(out / modular_tours.FILE, encoding="utf-8", newline="") as f:
        tours = list(csv.DictReader(f, delimiter=";"))
    assert [(t["tour"], t["vehicle"], t["completed_s"]) for t in tours] \
        == [("dhl_t0", "drt_veh_1", "2220")]
    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    assert ";modular;tour_duration_mean_h;0.338889;h;" in long_txt
    ts = (out / "kpi_timeseries.csv").read_text(encoding="utf-8")
    assert ";modular_tours_dispatched;0;1;tours/h" in ts
    # and the board reads the table back
    import render
    assert list(render.load_run_data(out).tours["tour"]) == ["dhl_t0"]


def test_build_without_events_writes_no_tour_table(tmp_path):
    out = _build_fixture(tmp_path, "modularrun", no_events=True)
    assert not (out / modular_tours.FILE).exists()
    assert "tour_duration_mean_h" not in (out / "kpis_long.csv").read_text(encoding="utf-8")
    import render
    assert render.load_run_data(out).tours.empty


def test_a_rebuild_without_events_removes_the_tour_table_of_the_build_before(tmp_path):
    """Otherwise the board would show yesterday's tours next to today's totals."""
    import shutil
    from build_kpis import build
    d = tmp_path / "modularrun_copy"
    shutil.copytree(Path(__file__).parent / "fixtures" / "modularrun", d)
    out = build(d, no_events=False, out_dir=tmp_path / "out")
    assert (out / modular_tours.FILE).exists()
    build(d, no_events=True, out_dir=tmp_path / "out")
    assert not (out / modular_tours.FILE).exists()


# Review 2026-11-27 (I5): sum of the tour durations against the day total -------------------------

def test_no_gap_row_when_the_tours_add_up_to_the_day_total(tmp_path):
    tours = modular_tours.read_tours(_cache(tmp_path))
    done_h = (30000 - 25200) / 3600.0                       # hoy_nord_t0, the one completed tour
    assert modular_tours.identity_rows(tours, done_h) == []
    assert modular_tours.identity_rows(tours, done_h + 0.0004) == []     # rounding of the stats file
    assert modular_tours.identity_rows(tours, None) == []                 # no day total: nothing to compare
    (row,) = modular_tours.identity_rows(tours, done_h + 2.0)
    assert (row["kpi_group"], row["kpi_name"]) == ("meta", "modular_tour_hours_gap_h")
    assert row["value"] == pytest.approx(-2.0)
