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


# ======================================================= fix round 1 (B6b review)
import pandas as pd  # noqa: E402

import render  # noqa: E402
import render_drt  # noqa: E402

NETWORK_XML = """<?xml version="1.0" encoding="utf-8"?>
<network><nodes><node id="n1" x="0" y="0"/><node id="n2" x="1000" y="0"/></nodes>
<links><link id="l1" from="n1" to="n2" length="1200.0" freespeed="13.9" capacity="600" permlanes="1"/></links>
</network>
"""


def _emission_rows(tmp_path, recon_fleet):
    import gzip
    net = tmp_path / "TEST.output_network.xml.gz"
    with gzip.open(net, "wt", encoding="utf-8") as f:
        f.write(NETWORK_XML)
    recon = {"per_veh": {"drt_1": {"drive_s": 200.0, "task_seq": [], "homing_residual_km": 0.0}}}
    if recon_fleet is not None:
        recon["fleet"] = recon_fleet
    rows, _ = ee.extract(tmp_path, "TEST", recon=recon, veh_path={"drt_1": [("l1", 1, 0, 10.0)]},
                         network_gz=net)
    return _by_name(rows)


def test_m2_v1_emission_rows_carry_the_caveat_values_unchanged(tmp_path):
    v1 = _emission_rows(tmp_path, {"homing_residual_available": False})
    v2 = _emission_rows(tmp_path, {"homing_residual_available": True})
    for name in ("drt_co2e_wtw", "total_co2e_wtw", "drt_nox", "total_energy_final"):
        assert "homing residual nicht verfuegbar" in v1[name]["source"], name
        assert "homing residual" not in v2[name]["source"], name
        assert v1[name]["value"] == pytest.approx(v2[name]["value"]), name
    assert "homing residual" not in v1["emission_factor_set"]["source"]


def test_m2_no_caveat_when_the_recon_does_not_say(tmp_path):
    """A recon without the fleet flag (hand-built) is not a v1 verdict."""
    rows = _emission_rows(tmp_path, None)
    assert "homing residual" not in rows["drt_co2e_wtw"]["source"]


def _blocks(task_seq, residual_km):
    sup = ee.em.load_factors()["sup"]
    per_veh = {"v1": {"task_seq": task_seq, "homing_residual_km": residual_km}}
    veh_path = {"v1": [("L", 0, 0, 300.0), ("L", 0, 0, 8700.0)]}
    return {r["kpi_name"]: r["value"]
            for r in ee.drive_block_rows(veh_path, per_veh, {"L": 10000.0}, sup)}


def test_m3_residual_continues_the_last_driving_block():
    # two 10-km drives split by a 130-min STAY (splits at every window), sim ends while driving:
    # the 25 km home continue the LAST block -> 35 km
    rows = _blocks([(0, 600, "DRIVE"), (600, 8400, "STAY"), (8400, 9000, "DRIVE")], 25.0)
    for w in (20, 40, 60):
        assert rows["drive_block_max_km_%d" % w] == pytest.approx(10.0 + 25.0)


def test_m3_short_final_stay_still_continues_the_block():
    rows = _blocks([(0, 600, "DRIVE"), (600, 8400, "STAY"), (8400, 9000, "DRIVE"),
                    (9000, 9600, "STAY")], 25.0)          # 10 min < every window
    assert rows["drive_block_max_km_20"] == pytest.approx(35.0)


def test_m3_long_final_stay_makes_the_residual_its_own_block():
    rows = _blocks([(0, 600, "DRIVE"), (600, 8400, "STAY"), (8400, 9000, "DRIVE"),
                    (9000, 18000, "STAY")], 25.0)         # 150 min idle before the sim end
    assert rows["drive_block_max_km_60"] == pytest.approx(25.0)


def test_m3_without_residual_blocks_unchanged():
    rows = _blocks([(0, 600, "DRIVE"), (600, 8400, "STAY"), (8400, 9000, "DRIVE")], 0.0)
    assert rows["drive_block_max_km_60"] == pytest.approx(10.0)


def test_m1_incl_row_is_marked_like_drt_vehicle_km_on_1d():
    assert "drt_vehicle_km_incl_homing_residual" in extract_drt.MODULAR_NOT_CORRECTED
    assert "drt_vehicle_km_incl_homing_residual" in extract_drt._MARKER_SOURCE


def test_i1_m5_source_states_the_km_convention_and_the_lower_bound():
    src = extract_drt._RESIDUAL_SRC
    assert "not yet entered" in src
    assert "lower bound under congestion" in src


def _kpis(**values):
    return pd.DataFrame([{"kpi_group": "system", "kpi_name": k, "value": v, "unit": "km",
                          "source": "fixture"} for k, v in values.items()])


def _data(kpis):
    empty = pd.DataFrame()
    return render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=empty, vehicles=empty)


def test_i2_tile_shows_vehicle_km_incl_residual_on_v2():
    html = render_drt._tiles(_data(_kpis(drt_vehicle_km=1000.0, homing_residual_km=12.5,
                                         drt_vehicle_km_incl_homing_residual=1012.5)))
    assert '<div class="v">1.012,5 km</div><div class="l">Fahrzeug-km inkl. Restweg</div>' in html


def test_i2_tile_falls_back_on_v1_and_says_not_available():
    html = render_drt._tiles(_data(_kpis(drt_vehicle_km=1000.0, homing_residual_km=float("nan"))))
    assert '<div class="v">1.000,0 km</div><div class="l">Fahrzeug-km</div>' in html
    assert "Restweg nicht verfügbar" in html
    assert "inkl. Restweg" not in html


def test_i2_comparison_headline_uses_incl_on_v2_and_falls_back_on_v1():
    import json
    runs = [{"label": "v2run", "scenario": "DRT_BASELINE",
             "data": _data(_kpis(drt_vehicle_km=1000.0, homing_residual_km=12.5,
                                 drt_vehicle_km_incl_homing_residual=1012.5))},
            {"label": "v1run", "scenario": "DRT_BASELINE",
             "data": _data(_kpis(drt_vehicle_km=900.0, homing_residual_km=float("nan")))}]
    html = render.render_comparison_page(runs, title="Vergleich")
    names = [n for n, *_ in render.HEADLINE_KPIS]
    cid = "cmp_" + str(names.index("drt_vehicle_km"))
    start = html.index("mk(" + json.dumps(cid) + ", resolveColors(")
    cfg = json.loads(html[html.index("{", start):html.index("));", start)])
    assert cfg["data"]["datasets"][0]["data"] == [1012.5, 900.0]
    assert cfg["data"]["labels"] == ["v2run", "v1run (Restweg nicht verfügbar)"]
    assert "inkl. Restweg" in html


def test_comparison_title_says_incl_residual_only_when_a_run_has_it():
    # final review B6b: all-v1 comparison -> plain title, no "inkl. Restweg"
    v1 = [{"label": "a", "scenario": "DRT_BASELINE",
           "data": _data(_kpis(drt_vehicle_km=900.0, homing_residual_km=float("nan")))},
          {"label": "b", "scenario": "DRT_BASELINE", "data": _data(_kpis(drt_vehicle_km=800.0))}]
    html = render.render_comparison_page(v1, title="Vergleich")
    assert "inkl. Restweg" not in html
    assert "DRT-Fahrzeug-km [km]" in html
    assert "a (Restweg nicht verf" in html   # chart labels go through json.dumps (umlaut escaped)
