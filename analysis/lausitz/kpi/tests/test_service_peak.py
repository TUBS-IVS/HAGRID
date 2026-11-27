# -*- coding: utf-8 -*-
"""Bedienspitze (spec 4.9, Task A16): 5-min service profile from tasks and
passenger ids."""
import json
import shutil
import sys
from pathlib import Path

import pandas as pd
import pytest

KPI_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(KPI_DIR))
sys.path.insert(0, str(KPI_DIR.parent / "drt-headline"))

import service_peak as sp  # noqa: E402

CATS = ("passenger", "freight", "rebalancing", "homing", "idle", "off_duty")


def _recon(seqs, horizon, windows=None):
    """Synthetic reconstruct() result: only the keys service_profile reads."""
    vehs = sorted(set(seqs) | set(windows or {}))
    return {"per_veh": {v: {"task_seq": list(seqs.get(v, []))} for v in vehs},
            "fleet": {"windows": dict(windows or {}), "sim_end_s": float(horizon),
                      "sim_end_source": "argument", "n_vehicles": len(vehs)},
            "sim_horizon": float(horizon)}


def _cache(tmp_path, boardings):
    """DRT cache with PersonEnters/LeavesVehicle lines; boardings =
    [(vehicle, person, t_enter, t_leave)]. The driver's own enter/leave lines
    (person == vehicle) are added too: they must be ignored."""
    ev = []
    for v, p, t0, t1 in boardings:
        ev.append((t0, "PersonEntersVehicle", p, v))
        ev.append((t1, "PersonLeavesVehicle", p, v))
        ev.append((t0, "PersonEntersVehicle", v, v))
        ev.append((t1, "PersonLeavesVehicle", v, v))
    ev.sort()
    lines = ['\t<event time="%.1f" type="%s" person="%s" vehicle="%s"  />' % e for e in ev]
    path = tmp_path / "X.drt_events_filtered.txt"
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return path


def _slot(df, t):
    return df[df["slot_start_s"] == t].iloc[0]


# (a) fleet-size invariant ----------------------------------------------------

def test_six_categories_sum_to_fleet_times_horizon(tmp_path):
    seqs = {"drt_1": [(0.0, 400.0, "STAY"), (400.0, 1000.0, "DRIVE"),
                      (1000.0, 1060.0, "STOP"), (1060.0, 2000.0, "DRIVE"),
                      (2000.0, 2060.0, "STOP"), (2060.0, 2500.0, "REBALANCE"),
                      (2500.0, 3600.0, "STAY")],
            "drt_2": [(0.0, 1234.5, "STAY"), (1234.5, 1900.0, "FREIGHT_DRIVE"),
                      (1900.0, 2200.0, "HOMING")]}          # no task after 2200: inactive
    cache = _cache(tmp_path, [("drt_1", "p1", 1060.0, 2000.0)])
    df, tot = sp.profile_and_totals(_recon(seqs, 3600.0, {"drt_1": (0.0, 3000.0),
                                                           "drt_2": (600.0, 3600.0)}),
                                    cache)
    assert len(df) == 12
    slot_len = df["slot_end_s"] - df["slot_start_s"]
    total = sum((df[c] * slot_len).sum() for c in CATS)
    assert total == pytest.approx(2 * 3600.0, abs=1e-6)
    assert (df[list(CATS)].sum(axis=1)).tolist() == pytest.approx([2.0] * 12)
    assert sum(tot["vehicle_seconds"][c] for c in CATS) == pytest.approx(7200.0)


def test_partial_last_slot_keeps_the_invariant(tmp_path):
    seqs = {"drt_1": [(0.0, 1000.0, "DRIVE"), (1000.0, 1100.0, "STOP")]}
    cache = _cache(tmp_path, [("drt_1", "p1", 1100.0, 1150.0)])
    df, _ = sp.profile_and_totals(_recon(seqs, 1150.0), cache)
    assert df["slot_end_s"].iloc[-1] == 1150.0
    slot_len = df["slot_end_s"] - df["slot_start_s"]
    assert sum((df[c] * slot_len).sum() for c in CATS) == pytest.approx(1150.0)
    assert df.iloc[-1]["passenger"] == pytest.approx(1.0)


# (b) parcel and passenger aboard -> passenger, mixed_diag ---------------------

def test_parcel_and_passenger_aboard_is_passenger_with_mixed_diag(tmp_path):
    seqs = {"drt_1": [(0.0, 300.0, "STOP"), (300.0, 2400.0, "DRIVE"),
                      (2400.0, 3600.0, "STAY")]}
    cache = _cache(tmp_path, [("drt_1", "parcel_42", 300.0, 2400.0),
                              ("drt_1", "p1", 600.0, 1800.0)])
    df, tot = sp.profile_and_totals(_recon(seqs, 3600.0), cache)
    s = _slot(df, 600.0)
    assert s["passenger"] == pytest.approx(1.0)
    assert s["freight"] == pytest.approx(0.0)
    assert s["mixed_diag"] == pytest.approx(1.0)
    # parcel alone aboard: freight, not mixed
    s = _slot(df, 300.0)
    assert s["freight"] == pytest.approx(1.0) and s["mixed_diag"] == pytest.approx(0.0)
    # mixed is a diagnosis only: the six categories still sum to the fleet
    assert df[list(CATS)].sum(axis=1).tolist() == pytest.approx([1.0] * 12)
    assert tot["vehicle_seconds"]["mixed_diag"] == pytest.approx(1200.0)


# (c) approach to a passenger pickup -> passenger --------------------------------

def test_drive_to_passenger_pickup_is_passenger(tmp_path):
    seqs = {"drt_1": [(0.0, 600.0, "DRIVE"), (600.0, 660.0, "STOP"),
                      (660.0, 1200.0, "DRIVE"), (1200.0, 1260.0, "STOP"),
                      (1260.0, 3600.0, "STAY")]}
    # pickup at the END of the stop (MATSim boards at stop end), drop-off at stop start
    cache = _cache(tmp_path, [("drt_1", "p1", 660.0, 1200.0)])
    df, tot = sp.profile_and_totals(_recon(seqs, 3600.0), cache)
    assert _slot(df, 0.0)["passenger"] == pytest.approx(1.0)      # empty approach drive
    assert _slot(df, 300.0)["passenger"] == pytest.approx(1.0)
    # pickup stop (600-660) + ride (660-1200) + drop-off stop (1200-1260): all passenger
    assert tot["vehicle_seconds"]["passenger"] == pytest.approx(1260.0)
    # ... by the approach rule, not by the unattributed-service fallback
    assert tot["unattributed_service_s"] == pytest.approx(0.0)


def test_drive_to_parcel_pickup_is_freight_not_passenger(tmp_path):
    """Null model for (c): the same empty drive, but the stop picks up a parcel."""
    seqs = {"drt_1": [(0.0, 600.0, "DRIVE"), (600.0, 660.0, "STOP"),
                      (660.0, 1200.0, "DRIVE"), (1200.0, 1260.0, "STOP"),
                      (1260.0, 3600.0, "STAY")]}
    cache = _cache(tmp_path, [("drt_1", "parcel_7", 660.0, 1200.0)])
    df, tot = sp.profile_and_totals(_recon(seqs, 3600.0), cache)
    assert _slot(df, 0.0)["passenger"] == pytest.approx(0.0)
    assert _slot(df, 0.0)["freight"] == pytest.approx(1.0)
    assert tot["vehicle_seconds"]["passenger"] == pytest.approx(0.0)
    assert tot["vehicle_seconds"]["freight"] == pytest.approx(1260.0)


def test_only_the_drive_immediately_before_the_pickup_stop_is_approach(tmp_path):
    """A drive followed by a STAY (not a pickup stop) is not an approach. It is NOT
    passenger (ruling A16 fix round 1): booked as idle/off_duty by the window and
    exposed as unattributed service in the meta rows."""
    seqs = {"drt_1": [(0.0, 300.0, "DRIVE"), (300.0, 900.0, "STAY"),
                      (900.0, 1200.0, "DRIVE"), (1200.0, 1260.0, "STOP"),
                      (1260.0, 3600.0, "STAY")]}
    cache = _cache(tmp_path, [("drt_1", "p1", 1260.0, 1300.0)])
    df, tot = sp.profile_and_totals(_recon(seqs, 3600.0, {"drt_1": (150.0, 3600.0)}),
                                    cache)
    assert tot["unattributed_service_s"] == pytest.approx(300.0)     # only 0-300
    assert tot["unattributed_service_tasks"] == 1
    # 900-1260 approach and stop + 1260-1300 aboard; the 0-300 drive is not passenger
    assert tot["vehicle_seconds"]["passenger"] == pytest.approx(400.0)
    assert _slot(df, 0.0)["passenger"] == pytest.approx(0.0)
    # booked by the window: 0-150 off duty, 150-300 idle
    assert _slot(df, 0.0)["off_duty"] == pytest.approx(0.5)
    assert _slot(df, 0.0)["idle"] == pytest.approx(0.5)
    rows = {r["kpi_name"]: r for r in sp.kpi_rows(df, tot)}
    assert rows["service_profile_unattributed_hours"]["value"] == pytest.approx(300.0 / 3600.0)
    assert rows["service_profile_unattributed_tasks"]["value"] == 1
    assert rows["service_profile_unattributed_hours"]["kpi_group"] == "meta"
    assert "NOT passenger" in rows["service_profile_unattributed_hours"]["source"]


def test_back_to_back_stops_board_at_end_alight_at_start(tmp_path):
    """MATSim boards at the stop's END and alights at its START. At the shared
    boundary t=660 of two back-to-back STOPs, a boarding belongs to the stop
    ending at t (600-660), an alighting to the stop starting at t (660-720)."""
    seqs = {"drt_1": [(0.0, 600.0, "DRIVE"), (600.0, 660.0, "STOP"),
                      (660.0, 720.0, "STOP"), (720.0, 3600.0, "STAY")],
            "drt_2": [(0.0, 600.0, "DRIVE"), (600.0, 660.0, "STOP"),
                      (660.0, 720.0, "STOP"), (720.0, 3600.0, "STAY")]}
    # drt_1: parcel boards at 660 (end of stop 1) and leaves at 1000 -- stop 2 has a
    #        passenger alighting at its start (660): p0 aboard since 100.
    # drt_2: passenger boards at 660, i.e. at the end of stop 1 -> the 0-600 drive is
    #        the approach to stop 1; p2 alights at 720 (stop 2 runs 660-720).
    cache = _cache(tmp_path, [("drt_1", "parcel_1", 660.0, 1000.0),
                              ("drt_1", "p0", 100.0, 660.0),
                              ("drt_2", "p2", 660.0, 720.0)])
    df, tot = sp.profile_and_totals(_recon(seqs, 3600.0), cache)
    pv = tot["per_vehicle"]
    # drt_2: approach 0-600 + stop 1 + ride/stop 2 up to 720, all passenger. Under the
    #        old rule (boarding at t -> the stop STARTING at t) stop 1 had no pickup
    #        and the 0-600 drive fell to unattributed.
    assert pv["drt_2"]["passenger"] == pytest.approx(720.0)
    assert tot["unattributed_service_s"] == pytest.approx(0.0)
    # drt_1: stop 1 has the parcel pickup at its end, so the drive is a parcel
    #        approach (0-100 freight), overruled by p0 aboard from 100 on.
    #        Stop 2 (660-720) carries p0's alighting -> passenger.
    assert pv["drt_1"]["passenger"] == pytest.approx(720.0 - 100.0)
    assert pv["drt_1"]["freight"] == pytest.approx(100.0 + (1000.0 - 720.0))


# (d) RELOCATE after the homing start -> homing (through the real reconstruct) ----

def _events(tmp_path, tasks):
    lines = ['<?xml version="1.0" encoding="utf-8"?>', "<events>"]
    for v, t0, t1, tt in tasks:
        lines.append('<event time="%.1f" type="dvrpTaskStarted" person="%s" '
                     'dvrpVehicle="%s" taskType="%s" />' % (t0, v, v, tt))
        lines.append('<event time="%.1f" type="dvrpTaskEnded" person="%s" '
                     'dvrpVehicle="%s" taskType="%s" />' % (t1, v, v, tt))
    lines.append("</events>")
    p = tmp_path / "ev.xml"
    p.write_text("\n".join(lines), encoding="utf-8")
    return str(p)


def test_relocate_after_homing_start_is_homing(tmp_path):
    import drt_service_time as dst
    ev = _events(tmp_path, [("drt_1", 0.0, 1000.0, "STAY"),
                            ("drt_1", 1000.0, 1600.0, "RELOCATE"),
                            ("drt_1", 1600.0, 3000.0, "STAY"),
                            ("drt_1", 3000.0, 3300.0, "RELOCATE"),
                            ("drt_1", 3300.0, 3600.0, "STAY")])
    recon = dst.reconstruct(ev, homing_start_s=2900.0, sim_end_s=3600.0)
    df, tot = sp.profile_and_totals(recon, _cache(tmp_path, []))
    assert tot["vehicle_seconds"]["rebalancing"] == pytest.approx(600.0)
    assert tot["vehicle_seconds"]["homing"] == pytest.approx(300.0)
    assert _slot(df, 3000.0)["homing"] == pytest.approx(1.0)
    assert _slot(df, 3000.0)["rebalancing"] == pytest.approx(0.0)


# (e) per-vehicle service windows -------------------------------------------------

def test_idle_inside_window_off_duty_outside_per_vehicle(tmp_path):
    h = 30 * 3600.0
    seqs = {"drt_1": [(0.0, h, "STAY")], "drt_2": [(0.0, h, "STAY")]}
    windows = {"drt_1": (5 * 3600.0, 24 * 3600.0), "drt_2": (6 * 3600.0, 23.5 * 3600.0)}
    df, tot = sp.profile_and_totals(_recon(seqs, h, windows), _cache(tmp_path, []))
    pv = tot["per_vehicle"]
    assert pv["drt_1"]["idle"] == pytest.approx(19 * 3600.0)
    assert pv["drt_1"]["off_duty"] == pytest.approx(11 * 3600.0)
    assert pv["drt_2"]["idle"] == pytest.approx(17.5 * 3600.0)
    assert pv["drt_2"]["off_duty"] == pytest.approx(12.5 * 3600.0)
    assert _slot(df, 5 * 3600.0)["idle"] == pytest.approx(1.0)       # only drt_1 on duty
    assert _slot(df, 23.5 * 3600.0)["off_duty"] == pytest.approx(1.0)  # drt_2 already off
    assert _slot(df, 24 * 3600.0)["off_duty"] == pytest.approx(2.0)


# (f) activity past the window end -> stays passenger / homing, counted as overtime

def test_work_past_window_end_keeps_category_and_is_overtime(tmp_path):
    h = 30 * 3600.0
    seqs = {"drt_1": [(0.0, 85000.0, "STAY"), (85000.0, 85440.0, "DRIVE"),
                      (85440.0, 85500.0, "STOP"), (85500.0, 87000.0, "DRIVE"),
                      (87000.0, 87060.0, "STOP"), (87060.0, 88000.0, "HOMING"),
                      (88000.0, h, "STAY")]}
    windows = {"drt_1": (18000.0, 86400.0)}
    cache = _cache(tmp_path, [("drt_1", "p1", 85500.0, 87000.0)])
    df, tot = sp.profile_and_totals(_recon(seqs, h, windows), cache)
    assert _slot(df, 86400.0)["passenger"] == pytest.approx(1.0)
    assert _slot(df, 86400.0)["off_duty"] == pytest.approx(0.0)
    assert _slot(df, 87300.0)["homing"] == pytest.approx(1.0)
    # 86400-87060 passenger (ride + drop-off stop) + 87060-88000 homing
    assert tot["overtime_s"] == pytest.approx(660.0 + 940.0)
    rows = {r["kpi_name"]: r["value"] for r in sp.kpi_rows(df, tot)}
    assert rows["vehicle_hours_overtime"] == pytest.approx(1600.0 / 3600.0)
    assert tot["per_vehicle"]["drt_1"]["off_duty"] == pytest.approx(h - 88000.0 + 18000.0)


# peak KPIs, CSV ----------------------------------------------------------------

def test_service_peak_is_max_slot_mean_of_passenger(tmp_path):
    seqs = {"drt_1": [(0.0, 3600.0, "STAY")], "drt_2": [(0.0, 3600.0, "STAY")]}
    cache = _cache(tmp_path, [("drt_1", "p1", 900.0, 1200.0),   # full slot 900
                              ("drt_2", "p2", 900.0, 1050.0),   # half slot 900
                              ("drt_2", "p3", 0.0, 300.0)])
    df, tot = sp.profile_and_totals(_recon(seqs, 3600.0), cache)
    rows = {r["kpi_name"]: r for r in sp.kpi_rows(df, tot)}
    assert rows["service_peak_vehicles"]["value"] == pytest.approx(1.5)
    assert rows["service_peak_time_s"]["value"] == 900.0
    assert rows["vehicle_hours_passenger"]["value"] == pytest.approx(750.0 / 3600.0)
    for k in ("vehicle_hours_freight", "vehicle_hours_rebalancing", "vehicle_hours_homing"):
        assert rows[k]["value"] == 0.0
    assert all(rows[k]["kpi_group"] == "system" for k in (
        "service_peak_vehicles", "service_peak_time_s", "vehicle_hours_passenger",
        "vehicle_hours_freight", "vehicle_hours_rebalancing", "vehicle_hours_homing"))
    assert "service_profile_unattributed_hours" not in rows    # fallback did not fire
    assert rows["service_profile_no_windows"]["kpi_group"] == "meta"   # no fleet file


def test_service_profile_wrapper_has_the_brief_columns(tmp_path):
    df = sp.service_profile(_recon({"drt_1": [(0.0, 600.0, "STAY")]}, 600.0),
                            _cache(tmp_path, []))
    for c in ("slot_start_s",) + CATS + ("mixed_diag",):
        assert c in df.columns


def test_write_profile_is_semicolon_separated(tmp_path):
    df = sp.service_profile(_recon({"drt_1": [(0.0, 600.0, "STAY")]}, 600.0),
                            _cache(tmp_path, []))
    out = sp.write_profile(df, tmp_path)
    assert out.name == "service_profile_5min.csv"
    head = out.read_text(encoding="utf-8").splitlines()[0]
    assert head.split(";")[0] == "slot_start_s" and "," not in head


# build wiring -------------------------------------------------------------------

def test_build_writes_service_profile_and_peak_rows(tmp_path):
    from build_kpis import build
    src = Path(__file__).parent / "fixtures" / "mini_events"
    d = tmp_path / "run"
    shutil.copytree(src, d, ignore=shutil.ignore_patterns("_make_network_fixture.py",
                                                          "*_filtered.txt"))
    (d / "run_metadata.json").write_text(json.dumps({
        "run_id": "MINI", "run_dir_name": "run", "scenario": "DRT_TEST",
        "study_area": "lausitz_hoyerswerda", "operation_mode": "conventional",
        "tag": "", "matsim_iterations": 1, "jsprit_iterations": 1}), encoding="utf-8")
    out = build(d, no_events=False, out_dir=tmp_path / "out")
    prof = pd.read_csv(out / "service_profile_5min.csv", sep=";")
    assert prof["passenger"].max() == pytest.approx(1.0)     # p1 aboard drt_veh_1
    kpis = pd.read_csv(out / "kpis_long.csv", sep=";")
    names = set(kpis["kpi_name"])
    assert {"service_peak_vehicles", "service_peak_time_s"} <= names
    # the dashboard reloads what build wrote (render.load_run_data)
    import render
    assert render.load_run_data(out).service_profile["passenger"].max() == pytest.approx(1.0)


def test_build_without_events_flags_the_missing_peak(tmp_path):
    from build_kpis import build
    out = build(Path(__file__).parent / "fixtures" / "drtrun", no_events=True,
                out_dir=tmp_path)
    kpis = pd.read_csv(out / "kpis_long.csv", sep=";")
    assert "service_peak_missing" in set(kpis["kpi_name"])
    assert "service_peak_vehicles" not in set(kpis["kpi_name"])
    assert not (out / "service_profile_5min.csv").exists()


def test_fleet_in_use_peak_counts_passenger_freight_and_rebalancing(tmp_path):
    """1c (v2_L2r): the passenger peak is 65 vehicles in the afternoon, while 133 of 140 are out
    in the morning parcel wave. Homing does not count: at service end the whole fleet drives
    home at once (v2_L2r: 110 vehicles at 23:00), which is no peak of the service."""
    df = pd.DataFrame({"slot_start_s": [0.0, 300.0, 600.0], "slot_end_s": [300.0, 600.0, 900.0],
                       "passenger": [2.0, 1.0, 3.0], "freight": [0.0, 4.5, 0.0],
                       "rebalancing": [0.5, 1.0, 0.0], "homing": [0.0, 0.25, 9.0],
                       "idle": [7.5, 3.25, 0.0], "off_duty": [0.0, 0.0, 0.0],
                       "mixed_diag": [0.0, 0.0, 0.0]})
    totals = {"vehicle_seconds": {c: 0.0 for c in sp.CATEGORIES + ("mixed_diag",)},
              "overtime_s": 0.0, "unattributed_service_s": 0.0, "unattributed_service_tasks": 0,
              "unknown_task_s": 0.0, "windows_known": True}
    rows = {r["kpi_name"]: r for r in sp.kpi_rows(df, totals)}
    assert rows["service_peak_vehicles"]["value"] == pytest.approx(3.0)       # passenger only, slot 600
    assert rows["service_peak_time_s"]["value"] == 600.0
    assert rows["fleet_in_use_peak_vehicles"]["value"] == pytest.approx(6.5)   # 1 + 4.5 + 1
    assert rows["fleet_in_use_peak_time_s"]["value"] == 300.0
    assert rows["fleet_in_use_peak_vehicles"]["kpi_group"] == "system"


def test_render_shows_the_fleet_in_use_peak_next_to_the_passenger_peak():
    import render_drt
    data = _run_data(False)
    extra = pd.DataFrame([
        {"kpi_group": "system", "kpi_name": "fleet_in_use_peak_vehicles", "value": 133.5,
         "unit": "vehicles", "source": "events"},
        {"kpi_group": "system", "kpi_name": "fleet_in_use_peak_time_s", "value": 28800.0,
         "unit": "s", "source": "events"},
        {"kpi_group": "system", "kpi_name": "drt_vehicles", "value": 140.0,
         "unit": "vehicles", "source": "drt_vehicle_stats"}])
    data.kpis = pd.concat([data.kpis, extra], ignore_index=True)
    html, _ = render_drt.build_tab(data, "t")
    assert '<div class="l">Bedienspitze (Fahrgast)</div>' in html and "54,8 Fzg" in html
    assert '<div class="v">133,5 Fzg</div><div class="l">Fahrzeuge im Einsatz (Spitze)</div>' in html
    assert "08:00 Uhr \u00b7 von 140" in html


def test_a_board_without_the_new_row_shows_no_in_use_tile():
    import render_drt
    html, _ = render_drt.build_tab(_run_data(False), "t")
    assert "Fahrzeuge im Einsatz" not in html


# render ---------------------------------------------------------------------------

def _run_data(with_profile):
    import render
    kpis = pd.DataFrame([
        {"kpi_group": "system", "kpi_name": "service_peak_vehicles", "value": 54.8,
         "unit": "vehicles", "source": "events"},
        {"kpi_group": "system", "kpi_name": "service_peak_time_s", "value": 58500.0,
         "unit": "s", "source": "events"}])
    empty = pd.DataFrame()
    prof = pd.DataFrame({"slot_start_s": [58200.0, 58500.0], "slot_end_s": [58500.0, 58800.0],
                         "passenger": [50.0, 54.8], "freight": [0.0, 0.0],
                         "rebalancing": [1.0, 0.0], "homing": [0.0, 0.0],
                         "idle": [69.0, 65.2], "off_duty": [0.0, 0.0],
                         "mixed_diag": [0.0, 0.0]})
    extra = {"service_profile": prof} if with_profile else {}
    return render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=empty,
                          vehicles=empty, **extra)


def test_render_shows_peak_tile_and_profile_chart():
    import render_drt
    html, js = render_drt.build_tab(_run_data(True), "t")
    assert "Bedienspitze" in html and "54,8 Fzg" in html and "16:15 Uhr" in html
    assert "c_prof_t" in html and "Fahrgastbetrieb" in js and "Rebalancing" in js
    assert "Fracht" not in js            # an all-zero category is not drawn


def test_render_without_profile_has_no_profile_chart():
    import render_drt
    html, _ = render_drt.build_tab(_run_data(False), "t")
    assert "Bedienspitze" in html and "c_prof_t" not in html


# Step 5: minCountIdleVehicles is no KPI anywhere in the renderers -----------------

def test_min_count_idle_vehicles_is_not_rendered():
    hits = [p.name for p in KPI_DIR.glob("render*.py")
            if "minCountIdleVehicles" in p.read_text(encoding="utf-8")]
    assert hits == []
    assert list(KPI_DIR.glob("render*.py"))      # positive control: the glob sees files


# Vehicle-km by use class (dashboard package part 2, 2026-11-25) ------------------------------

from types import SimpleNamespace  # noqa: E402


def _geo(lengths_m):
    return {k: SimpleNamespace(length_m=float(v)) for k, v in lengths_m.items()}


_KM_SEQ = {"drt_1": [(0.0, 100.0, "DRIVE"), (100.0, 160.0, "STOP"),       # to the parcel pickup
                     (160.0, 400.0, "DRIVE"), (400.0, 460.0, "STOP"),     # parcel aboard, dropped
                     (460.0, 500.0, "STAY"),
                     (500.0, 700.0, "DRIVE"), (700.0, 760.0, "STOP"),     # to the passenger pickup
                     (760.0, 900.0, "DRIVE"), (900.0, 960.0, "STOP"),     # passenger aboard
                     (960.0, 1100.0, "REBALANCE"), (1100.0, 1200.0, "HOMING")]}
_KM_BOARD = [("drt_1", "parcel_7", 160.0, 400.0), ("drt_1", "p1", 760.0, 900.0)]
_KM_PATH = {"drt_1": [("l_a", 0, 0, 10.0), ("l_b", 0, 1, 200.0), ("l_c", 0, 0, 550.0),
                      ("l_d", 1, 0, 800.0), ("l_e", 0, 0, 1000.0), ("l_f", 0, 0, 1150.0),
                      ("l_unknown", 0, 0, 1160.0)]}
_KM_GEO = {"l_a": 1000, "l_b": 2000, "l_c": 500, "l_d": 1500, "l_e": 700, "l_f": 300}


def test_km_by_use_books_each_link_by_who_is_aboard_and_where_it_is_heading(tmp_path):
    """Loaded km by occupancy, empty km by the pickup they lead to. A link without
    geometry is skipped, like in veh_km."""
    km = sp.km_by_use(_recon(_KM_SEQ, 1200.0), _cache(tmp_path, _KM_BOARD),
                      _KM_PATH, _geo(_KM_GEO))
    assert km["empty_to_parcel"] == pytest.approx(1.0)
    assert km["parcel_only"] == pytest.approx(2.0)
    assert km["empty_to_passenger"] == pytest.approx(0.5)
    assert km["passenger"] == pytest.approx(1.5)
    assert km["rebalancing"] == pytest.approx(0.7)
    assert km["homing"] == pytest.approx(0.3)
    assert km["mixed"] + km["freight_task"] + km["empty_other"] == pytest.approx(0.0)
    assert sum(km.values()) == pytest.approx(6.0)        # classes are exclusive


def test_km_with_passenger_and_parcel_aboard_is_its_own_class(tmp_path):
    seq = {"drt_1": [(0.0, 100.0, "DRIVE"), (100.0, 160.0, "STOP"), (160.0, 600.0, "DRIVE"),
                     (600.0, 660.0, "STOP")]}
    board = [("drt_1", "parcel_1", 160.0, 600.0), ("drt_1", "p1", 160.0, 600.0)]
    km = sp.km_by_use(_recon(seq, 700.0), _cache(tmp_path, board),
                      {"drt_1": [("l_b", 1, 1, 300.0)]}, _geo({"l_b": 4000}))
    assert km["mixed"] == pytest.approx(4.0)
    assert km["passenger"] == km["parcel_only"] == 0.0


def test_parcel_km_on_the_way_to_a_passenger_stay_parcel_km(tmp_path):
    """The HOUR profile books this drive as `passenger` (approach to a passenger pickup
    wins). The km classes go by occupancy, as METHODS-LOG 2.100 does: the first cut by hour
    category read 4.9 % freight share on v1 1c s1337 where the log has 5.8 %."""
    seq = {"drt_1": [(0.0, 100.0, "DRIVE"), (100.0, 160.0, "STOP"),      # parcel boards at 160
                     (160.0, 500.0, "DRIVE"), (500.0, 560.0, "STOP")]}   # passenger boards at 560
    board = [("drt_1", "parcel_1", 160.0, 900.0), ("drt_1", "p1", 560.0, 900.0)]
    km = sp.km_by_use(_recon(seq, 1000.0), _cache(tmp_path, board),
                      {"drt_1": [("l_b", 0, 1, 300.0)]}, _geo({"l_b": 3000}))
    assert km["parcel_only"] == pytest.approx(3.0)
    assert km["passenger"] == km["empty_to_passenger"] == 0.0


def test_modular_freight_tasks_are_freight_km(tmp_path):
    """1d carries no parcel persons; its freight km are the Modular freight tasks (approach to
    the tour depot, loaded tour, return)."""
    seq = {"drt_1": [(0.0, 300.0, "FREIGHT_DRIVE"), (300.0, 400.0, "FREIGHT_STOP"),
                     (400.0, 700.0, "DRIVE"), (700.0, 760.0, "STOP")]}
    km = sp.km_by_use(_recon(seq, 1000.0), _cache(tmp_path, [("drt_1", "p1", 760.0, 900.0)]),
                      {"drt_1": [("l_a", 0, 0, 100.0), ("l_c", 0, 0, 500.0)]},
                      _geo({"l_a": 2500, "l_c": 800}))
    assert km["freight_task"] == pytest.approx(2.5)
    assert km["empty_to_passenger"] == pytest.approx(0.8)


def _by_name(rows):
    return {r["kpi_name"]: r for r in rows}


_KM = {"passenger": 20.0, "mixed": 2.0, "parcel_only": 3.0, "freight_task": 0.0,
       "empty_to_parcel": 1.0, "empty_to_passenger": 4.0, "rebalancing": 0.7, "homing": 0.3,
       "empty_other": 0.0}


def test_km_rows_scale_the_event_km_to_the_authoritative_drt_total():
    """The event reconstruction runs about 2 % below drt_vehicle_stats (v1 b120rgs: 49.190
    against 50.312 km). The class rows stay raw event km; the freight km and the share are
    scaled to the authoritative total, so a one-fleet share equals the event ratio."""
    r = _by_name(sp.km_rows(_KM, drt_total_km=40.0))          # event sum 31 km
    assert r["vehicle_km_parcel_only"]["value"] == pytest.approx(3.0)
    assert r["vehicle_km_empty_to_parcel"]["value"] == pytest.approx(1.0)
    assert r["fleet_km_freight"]["value"] == pytest.approx(4.0 * 40.0 / 31.0)
    assert r["fleet_km_freight_share"]["value"] == pytest.approx(4.0 / 31.0)
    assert r["fleet_km_freight_share_incl_mixed"]["value"] == pytest.approx(6.0 / 31.0)
    assert "1.2903" in r["fleet_km_freight"]["source"]         # the factor is on record


def test_km_rows_without_the_authoritative_total_fall_back_to_the_event_km():
    r = _by_name(sp.km_rows(_KM))
    assert r["fleet_km_freight"]["value"] == pytest.approx(4.0)
    assert r["fleet_km_freight_share"]["value"] == pytest.approx(4.0 / 31.0)
    assert "event km" in r["fleet_km_freight_share"]["source"]


def test_km_rows_two_fleet_arm_counts_the_vans_as_freight():
    """Baseline L1 (2026-11-23): 25.217,9 DRT km (drt_vehicle_stats) + 2.602,4 van km gives
    9,35 % (METHODS-LOG 2.100)."""
    km = dict(_KM, parcel_only=0.0, mixed=0.0, empty_to_parcel=0.0)
    r = _by_name(sp.km_rows(km, lmd_km=2602.4, drt_total_km=25217.9))
    assert r["fleet_km_freight"]["value"] == pytest.approx(2602.4)
    assert r["fleet_km_freight_share"]["value"] == pytest.approx(0.0935, abs=5e-5)
    assert "van" in r["fleet_km_freight_share"]["source"].lower()


# Vehicle hours by use class (2026-11-25) ----------------------------------------------------

def test_hours_by_use_split_like_the_km_and_close_to_fleet_times_horizon(tmp_path):
    """Same classes as km_by_use, plus the time a vehicle stands: the approach classes
    include the stop they lead to (loading at the depot, the delivery dwell, boarding and
    alighting), and idle / off_duty close the sum to vehicles x horizon."""
    h = sp.hours_by_use(_recon(_KM_SEQ, 1200.0), _cache(tmp_path, _KM_BOARD))
    s = {k: v * 3600.0 for k, v in h.items()}
    assert s["empty_to_parcel"] == pytest.approx(220.0)      # 0-160 approach + load, 400-460 dwell
    assert s["parcel_only"] == pytest.approx(240.0)          # 160-400
    assert s["empty_to_passenger"] == pytest.approx(320.0)   # 500-760 and 900-960
    assert s["passenger"] == pytest.approx(140.0)            # 760-900
    assert s["rebalancing"] == pytest.approx(140.0)
    assert s["homing"] == pytest.approx(100.0)
    assert s["idle"] == pytest.approx(40.0)                  # the STAY 460-500
    assert s["mixed"] == s["freight_task"] == s["off_duty"] == 0.0
    assert sum(s.values()) == pytest.approx(1200.0)


def test_hours_with_passenger_and_parcel_aboard_are_their_own_class(tmp_path):
    seq = {"drt_1": [(0.0, 100.0, "DRIVE"), (100.0, 160.0, "STOP"), (160.0, 600.0, "DRIVE"),
                     (600.0, 660.0, "STOP")]}
    board = [("drt_1", "parcel_1", 160.0, 600.0), ("drt_1", "p1", 160.0, 600.0)]
    h = sp.hours_by_use(_recon(seq, 700.0), _cache(tmp_path, board))
    assert h["mixed"] * 3600.0 == pytest.approx(440.0)
    assert h["passenger"] == 0.0


def test_hours_rows_are_named_apart_from_the_hour_profile_categories():
    h = {c: 1.0 for c in sp.HOUR_CLASSES}
    names = [r["kpi_name"] for r in sp.hours_rows(h)]
    assert "vehicle_hours_use_mixed" in names and "vehicle_hours_use_idle" in names
    assert "vehicle_hours_passenger" not in names      # that is the profile category
