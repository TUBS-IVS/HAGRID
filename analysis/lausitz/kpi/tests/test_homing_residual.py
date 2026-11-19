# -*- coding: utf-8 -*-
"""Homing residual (lausitz-v2 task B6b): drt_homing_residual.csv -> driving time, tour span,
vehicle-km, emissions and cost; a missing file (v1 run) is "nicht verfuegbar", never 0.

Fixture: one vehicle drt_1 with DRIVE 09:00-10:00 and STOP 10:00-10:10, which at the simulation
end still stands two links before its depot (the Java E2E case: 12.2 km, 2424 s home); drt_2 is
at its depot (0 / 0).
"""
import math
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "drt-headline"))

import drt_service_time as dst  # noqa: E402
import extract_drt  # noqa: E402
import extract_emissions as ee  # noqa: E402
import cost_model  # noqa: E402
from common import row  # noqa: E402
from economics import extract as econ  # noqa: E402

H = 3600.0
RES_KM, RES_S = 12.2, 2424.0
CSV = "vehicle;link;km;s\ndrt_1;go;12.200;2424.0\ndrt_2;dep;0.000;0.0\n"


def _events(tmp_path, residual=True):
    lines = ['<events>']
    for t0, t1, tt in ((9 * H, 10 * H, "DRIVE"), (10 * H, 10 * H + 600, "STOP")):
        lines.append('<event time="%.1f" type="dvrpTaskStarted" dvrpVehicle="drt_1" taskType="%s" />' % (t0, tt))
        lines.append('<event time="%.1f" type="dvrpTaskEnded" dvrpVehicle="drt_1" taskType="%s" />' % (t1, tt))
    lines.append('</events>')
    p = tmp_path / "drt_events.xml"
    p.write_text("\n".join(lines), encoding="utf-8")
    if residual:
        (tmp_path / dst.HOMING_RESIDUAL_FILE).write_text(CSV, encoding="utf-8")
    return str(p)


# ---------------------------------------------------------------- reader
def test_reader_reads_the_java_format(tmp_path):
    (tmp_path / "drt_homing_residual.csv").write_text(CSV, encoding="utf-8")
    res = dst.read_homing_residual(tmp_path)
    assert res == {"drt_1": {"link": "go", "km": 12.2, "s": 2424.0},
                   "drt_2": {"link": "dep", "km": 0.0, "s": 0.0}}


def test_reader_missing_file_is_none_not_zero(tmp_path):
    assert dst.read_homing_residual(tmp_path) is None


def test_reader_rejects_a_foreign_header(tmp_path):
    (tmp_path / "drt_homing_residual.csv").write_text("vehicle;link;s;km\ndrt_1;go;2424;12.2\n",
                                                      encoding="utf-8")
    with pytest.raises(ValueError, match="header"):
        dst.read_homing_residual(tmp_path)


# ------------------------------------------------- driving time / tour span
def test_residual_seconds_are_driving_time_and_extend_the_tour(tmp_path):
    r = dst.reconstruct(_events(tmp_path))
    pv, fl = r["per_veh"]["drt_1"], r["fleet"]
    assert pv["homing_residual_km"] == pytest.approx(RES_KM)
    assert pv["homing_residual_s"] == pytest.approx(RES_S)
    assert pv["drive_s"] == pytest.approx(H + RES_S)
    assert pv["active_s"] == pytest.approx(H + 600 + RES_S)
    assert fl["drive_s"] == pytest.approx(H + RES_S)
    assert fl["tour_s"] == pytest.approx(H + 600 + RES_S)
    assert fl["waiting_s"] == pytest.approx(0.0)
    assert fl["drive_s"] + fl["stop_s"] + fl["freight_s"] + fl["waiting_s"] == pytest.approx(fl["tour_s"])
    assert fl["homing_residual_available"] is True
    assert fl["homing_residual_km"] == pytest.approx(RES_KM)
    assert fl["homing_residual_s"] == pytest.approx(RES_S)


def test_without_the_file_nothing_is_added_and_the_sums_are_none(tmp_path):
    fl = dst.reconstruct(_events(tmp_path, residual=False))["fleet"]
    assert fl["drive_s"] == pytest.approx(H)
    assert fl["tour_s"] == pytest.approx(H + 600)
    assert fl["homing_residual_available"] is False
    assert fl["homing_residual_km"] is None
    assert fl["homing_residual_s"] is None


# ------------------------------------------------------------- emissions
def _drt_km(recon):
    fac = ee.em.load_factors()
    _, detail = ee.drt_arm({"drt_1": [("L1", 1, 0, 9 * H)]}, recon, {"L1": 1000.0}, fac)
    return {d["entity"]: d for d in detail if d["powertrain"] == "diesel"}


def test_emissions_add_the_residual_km(tmp_path):
    with_res = _drt_km(dst.reconstruct(_events(tmp_path)))["drt_1"]
    v1_dir = tmp_path / "v1"
    v1_dir.mkdir()
    without = _drt_km(dst.reconstruct(_events(v1_dir, residual=False)))["drt_1"]
    assert without["km"] == pytest.approx(1.0)
    assert with_res["km"] == pytest.approx(1.0 + RES_KM)
    # mean speed = km / driving time, both including the residual
    assert with_res["v_kmh"] == pytest.approx((1.0 + RES_KM) / ((H + RES_S) / H))
    assert with_res["CO2E_WTW"] > without["CO2E_WTW"]


def test_emissions_cover_a_vehicle_with_residual_but_no_driven_link(tmp_path):
    recon = {"per_veh": {"drt_9": {"drive_s": RES_S, "homing_residual_km": RES_KM,
                                   "homing_residual_s": RES_S, "task_seq": []}}}
    _, detail = ee.drt_arm({}, recon, {}, ee.em.load_factors())
    assert [d["km"] for d in detail if d["powertrain"] == "diesel"] == [pytest.approx(RES_KM)]


# --------------------------------------------------------- KPI rows (km)
def _by_name(rows):
    return {r["kpi_name"]: r for r in rows}


def test_kpi_rows_with_the_file(tmp_path):
    (tmp_path / "drt_homing_residual.csv").write_text(CSV, encoding="utf-8")
    k = _by_name(extract_drt._homing_residual_rows(tmp_path, 100.0))
    assert k["homing_residual_km"]["value"] == pytest.approx(RES_KM)
    assert k["homing_residual_km"]["unit"] == "km"
    assert k["homing_residual_hours"]["value"] == pytest.approx(RES_S / H)
    assert k["drt_vehicle_km_incl_homing_residual"]["value"] == pytest.approx(100.0 + RES_KM)


def test_kpi_row_without_the_file_says_not_available_not_zero(tmp_path):
    k = _by_name(extract_drt._homing_residual_rows(tmp_path, 100.0))
    assert set(k) == {"homing_residual_km"}
    assert math.isnan(k["homing_residual_km"]["value"])
    assert k["homing_residual_km"]["source"].startswith("nicht verfügbar")


# ------------------------------------------------------------------ cost
class _Meta:
    study_area = "lausitz_hoyerswerda"
    scenario = "DRT_BASELINE"


def _cost(**kw):
    base = {"drt_vehicles": 10, "drt_tour_hours_total": 100.0, "drt_vehicle_km": 1000.0,
            "total_energy_final": 3565.0, "drt_rides": 500}
    base.update(kw)
    return _by_name(econ([row("system", n, v, "x", "fixture") for n, v in base.items()], meta=_Meta()))


def test_cost_adds_the_residual_km_to_maintenance():
    c_maint = cost_model.build().c_maint_per_km
    plain = _cost()
    folded = _cost(homing_residual_km=50.0)
    assert folded["cost_maintenance"]["value"] - plain["cost_maintenance"]["value"] == pytest.approx(50.0 * c_maint)
    assert folded["cost_total"]["value"] - plain["cost_total"]["value"] == pytest.approx(50.0 * c_maint)
    assert "CAVEAT" not in folded["cost_total"]["source"]


def test_cost_on_a_v1_run_carries_the_not_available_caveat():
    plain = _cost()
    v1 = _cost(homing_residual_km=float("nan"))
    assert v1["cost_total"]["value"] == pytest.approx(plain["cost_total"]["value"])
    assert "homing residual nicht verfuegbar" in v1["cost_total"]["source"]
    assert "CAVEAT" not in plain["cost_total"]["source"]
