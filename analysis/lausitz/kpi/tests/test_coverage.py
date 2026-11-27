# -*- coding: utf-8 -*-
"""Lausitz v2 C10a: coverage column (plateau mean vs final-iteration diagnosis) in
kpis_long.csv, the KPI -> coverage table, and the carried KPI rows/labels."""
import ast
import csv
import gzip
import json
import shutil
import sys
from pathlib import Path

import pandas as pd
import pytest

KPI_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(KPI_DIR))

import coverage  # noqa: E402
import extract_drt  # noqa: E402
import kpi_writer  # noqa: E402
import pax_only  # noqa: E402
import render  # noqa: E402
import revenue  # noqa: E402
from build_kpis import build  # noqa: E402
from common import row  # noqa: E402
from run_meta import load_run_meta  # noqa: E402

FIX = Path(__file__).parent / "fixtures"
DRT_FIX = FIX / "drtrun"
MODULAR_FIX = FIX / "modularrun"
MINI_FIX = FIX / "mini_lmd"

CS_HEADER = ("runId;iteration;rides;rides_pax;groupSize_mean;wait_average;wait_max;wait_p95;"
             "wait_p75;wait_median;percentage_WT_below_10;percentage_WT_below_15;"
             "inVehicleTravelTime_mean;distance_m_mean;directDistance_m_mean;"
             "totalTravelTime_mean;fareAllReferences_mean;rejections;rejectionRate")
VS_HEADER = ("runId;iteration;vehicles;totalServiceDuration;totalDistance;totalEmptyDistance;"
             "emptyRatio;totalPassengerDistanceTraveled;averageDrivenDistance;"
             "averageEmptyDistance;averagePassengerDistanceTraveled;d_p/d_t;l_det;"
             "minShareIdleVehicles;minCountIdleVehicles")
SH_HEADER = "runId;iteration;poolingRate;sharingFactor;nPooled;nTotal"


def _long_rows(out):
    with open(Path(out) / "kpis_long.csv", encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f, delimiter=";"))


def _by_name(rows):
    return {r["kpi_name"]: r for r in rows}


def _drt_run(tmp_path, iterations, rides_of=lambda it: 1000 + it, prefix="DRT_TEST"):
    """drtrun copy whose three per-iteration DRT statistics hold one row per iteration."""
    d = tmp_path / "run"
    shutil.copytree(DRT_FIX, d)
    cs = [CS_HEADER] + ["%s;%d;%d;%d;1;%s;1322;%s;1036;%s;40;60;1200;%s;7500;1900;-0;%d;0"
                        % (prefix, it, rides_of(it), rides_of(it), 600 + it, 1100 + it, 700 + it,
                           10000 + it, it - 200) for it in iterations]
    (d / (prefix + ".drt_customer_stats_drt.csv")).write_text("\n".join(cs) + "\n",
                                                            encoding="utf-8")
    vs = [VS_HEADER] + ["%s;%d;120;10368000;%d;5000000;0.1;100000000;400000;47000;838000;2.0;0.7;"
                        "0.07;8.16" % (prefix, it, 48000000 + 1000 * it) for it in iterations]
    (d / (prefix + ".drt_vehicle_stats_drt.csv")).write_text("\n".join(vs) + "\n", encoding="utf-8")
    sh = [SH_HEADER] + ["%s;%d;0.9;%s;9000;9171" % (prefix, it, 2.0 + it / 1000.0)
                        for it in iterations]
    (d / (prefix + ".drt_sharing_metrics_drt.csv")).write_text("\n".join(sh) + "\n",
                                                             encoding="utf-8")
    meta = json.loads((d / "run_metadata.json").read_text(encoding="utf-8"))
    meta["matsim_iterations"] = max(iterations)
    (d / "run_metadata.json").write_text(json.dumps(meta), encoding="utf-8")
    return d


# --------------------------------------------------------------------------- Part A: column

def _mini_lmd_run(tmp_path):
    """mini_lmd as a freight-only LMD run (same preparation as test_build_kpis)."""
    d = tmp_path / "mini_lmd_copy"
    shutil.copytree(MINI_FIX, d)
    (d / "MINI.drt_customer_stats_drt.csv").unlink()
    (d / "run_metadata.json").write_text(json.dumps({
        "run_id": "MINI", "run_dir_name": "mini_lmd_copy", "scenario": "LMD_TEST",
        "study_area": "lausitz_hoyerswerda", "operation_mode": "conventional",
        "tag": "", "matsim_iterations": 1, "jsprit_iterations": 1,
    }), encoding="utf-8")
    return d


def test_every_row_of_a_fixture_build_carries_a_valid_coverage(tmp_path):
    rows = _long_rows(build(DRT_FIX, no_events=True, out_dir=tmp_path / "drt"))
    rows += _long_rows(build(_mini_lmd_run(tmp_path), no_events=True, out_dir=tmp_path / "mini"))
    assert rows
    for r in rows:
        assert r["coverage"] in coverage.VALUES, r
        if r["coverage"] == coverage.PLATEAU:
            a, b = r["coverage_window"].split("-")
            assert int(a) <= int(b), r
        else:
            # the final iteration, or a whole-run range for a diagnostic sum
            assert r["coverage_window"].replace("-", "").isdigit(), r


def test_modular_build_with_events_carries_a_valid_coverage_on_every_row(tmp_path):
    d = tmp_path / "run"
    shutil.copytree(MODULAR_FIX, d)
    rows = _long_rows(build(d, no_events=False, out_dir=tmp_path / "out"))
    groups = {r["kpi_group"] for r in rows}
    assert {"passenger", "system", "freight", "modular", "meta"} <= groups
    assert all(r["coverage"] in coverage.VALUES for r in rows)


def test_long_csv_header_appends_the_two_coverage_columns(tmp_path):
    out = build(DRT_FIX, no_events=True, out_dir=tmp_path)
    header = (out / "kpis_long.csv").read_text(encoding="utf-8").splitlines()[0]
    assert header == ("run_id;study_area;scenario;operation_mode;kpi_group;kpi_name;value;"
                      "unit;source;coverage;coverage_window")


def test_per_iteration_drt_kpis_are_the_plateau_mean_over_226_to_250(tmp_path):
    d = _drt_run(tmp_path, range(220, 251))
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    # rides = 1000 + it -> mean over 226..250 = 1238, NOT the last row (1250)
    assert float(k["drt_rides"]["value"]) == pytest.approx(1238.0)
    assert k["drt_rides"]["coverage"] == "plateau"
    assert k["drt_rides"]["coverage_window"] == "226-250"
    assert float(k["wait_mean"]["value"]) == pytest.approx(600 + 238.0)
    assert float(k["drt_rejections"]["value"]) == pytest.approx(38.0)
    # ratio of the plateau means, not the last row's ratio
    assert float(k["drt_rejection_rate"]["value"]) == pytest.approx(38.0 / (1238.0 + 38.0),
                                                                    rel=1e-5)
    assert float(k["drt_vehicle_km"]["value"]) == pytest.approx((48000000 + 1000 * 238) / 1000.0)
    assert k["drt_vehicle_km"]["coverage_window"] == "226-250"
    assert float(k["sharing_factor"]["value"]) == pytest.approx(2.238)
    # output_trips-based and event-based rows stay a diagnosis of the final iteration
    assert k["modal_share_drt"]["coverage"] == "final_iteration"
    assert k["modal_share_drt"]["coverage_window"] == "250"
    assert k["drt_feeder_trips"]["coverage"] == "final_iteration"
    assert "plateau_window" not in k      # the requested window is fully present


def test_final_iteration_twins_sit_next_to_the_plateau_means(tmp_path):
    """Review I1: the last row of each switched statistic, coverage final_iteration."""
    d = _drt_run(tmp_path, range(220, 251))
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    assert k["drt_rides_final_iteration"]["value"] == "1250"
    assert k["drt_rejections_final_iteration"]["value"] == "50"
    assert float(k["drt_vehicle_km_final_iteration"]["value"]) == pytest.approx(48250.0)
    assert float(k["wait_median_final_iteration"]["value"]) == pytest.approx(950.0)
    for n in ("drt_rides_final_iteration", "drt_vehicle_km_final_iteration"):
        assert k[n]["coverage"] == "final_iteration" and k[n]["coverage_window"] == "250"


def test_incl_residual_vehicle_km_is_on_the_final_iteration_basis(tmp_path):
    d = _drt_run(tmp_path, range(220, 251))
    (d / "drt_homing_residual.csv").write_text("vehicle;link;km;s\nv1;l1;2.5;100\n",
                                               encoding="utf-8")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    incl = k["drt_vehicle_km_incl_homing_residual"]
    assert float(incl["value"]) == pytest.approx(48250.0 + 2.5)    # last row + residual
    assert incl["coverage"] == "final_iteration" and incl["coverage_window"] == "250"
    html = (tmp_path / "out" / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "48.252,5 km" in html


def _cost_rows(km, rides, km_twin=None, rides_twin=None):
    import economics  # noqa: F401
    rows = [row("system", "drt_vehicles", 120, "vehicles", "s"),
            row("system", "drt_vehicle_km", km, "km", "s"),
            row("passenger", "drt_rides", rides, "trips", "s"),
            row("system", "drt_tour_hours_total", 1900.0, "h", "events"),
            row("environment", "total_energy_final", 500000.0, "MJ", "e")]
    if km_twin is not None:
        rows += [row("system", "drt_vehicles_final_iteration", 120, "vehicles", "s"),
                 row("system", "drt_vehicle_km_final_iteration", km_twin, "km", "s"),
                 row("passenger", "drt_rides_final_iteration", rides_twin, "trips", "s")]
        for r in rows[:3]:
            r["coverage"] = "plateau"
    return rows


def test_cost_model_reads_the_final_iteration_twins_not_the_plateau_means():
    import economics
    meta = load_run_meta(DRT_FIX)
    one_basis = {r["kpi_name"]: r["value"]
                 for r in economics.extract(_cost_rows(48000.0, 9000), 120, meta)}
    with_twins = {r["kpi_name"]: r["value"]
                  for r in economics.extract(_cost_rows(50000.0, 9500, 48000.0, 9000), 120, meta)}
    assert one_basis["cost_total"] == pytest.approx(with_twins["cost_total"])
    assert one_basis["cost_per_ride"] == pytest.approx(with_twins["cost_per_ride"])
    assert one_basis["cost_maintenance"] == pytest.approx(with_twins["cost_maintenance"])
    # and a canonical row that already is final (no twin) is used as it is
    rows = _cost_rows(48000.0, 9000)
    rows[1]["coverage"] = "final_iteration"
    same = {r["kpi_name"]: r["value"] for r in economics.extract(rows, 120, meta)}
    assert same["cost_total"] == pytest.approx(one_basis["cost_total"])


def test_window_parameters_are_honoured(tmp_path):
    d = _drt_run(tmp_path, range(220, 251))
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out",
                                  plateau_first=241, plateau_last=250)))
    assert float(k["drt_rides"]["value"]) == pytest.approx(1245.5)
    assert k["drt_rides"]["coverage_window"] == "241-250"


def test_a_run_ending_before_the_window_has_no_plateau(tmp_path):
    """Review M2: a smoke (maxIter=3) has no plateau -- its per-iteration KPIs are the last
    row, labelled final_iteration (no "Plateau It. 3-3")."""
    d = _drt_run(tmp_path, range(0, 4))
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    assert k["drt_rides"]["value"] == "1003"      # the last row, unchanged (int stays int)
    assert k["drt_rides"]["coverage"] == "final_iteration"
    assert k["drt_rides"]["coverage_window"] == "3"
    assert "drt_rides_final_iteration" not in k   # no twin: the canonical row IS final
    pw = k["plateau_window"]
    assert pw["kpi_group"] == "meta" and pw["coverage"] == "final_iteration"
    assert "226-250" in pw["source"] and "no plateau" in pw["source"]
    html = (tmp_path / "out" / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "Plateau It. 3-3" not in html


def test_window_clips_to_the_iterations_present():
    df = pd.DataFrame({"iteration": range(200, 241), "x": range(200, 241)})
    vals, win = coverage.plateau_mean(df)
    assert (win.a, win.b, win.n) == (226, 240, 15)
    assert vals["x"] == pytest.approx(sum(range(226, 241)) / 15.0)


def test_window_deviations_are_flagged_runs_longer_gaps_and_duplicates():
    """Review M3."""
    longer = pd.DataFrame({"iteration": range(200, 301), "x": range(200, 301)})
    _, win = coverage.plateau_mean(longer)
    assert win.text == "226-250" and any("continues to iteration 300" in w
                                         for w in win.deviations())
    gap = pd.DataFrame({"iteration": [i for i in range(220, 251) if i != 240], "x": 1})
    _, win = coverage.plateau_mean(gap)
    assert win.gaps and any("24 of 25" in w for w in win.deviations())
    # a resumed run appended iterations 240-250 again: the LAST row per iteration counts
    its = list(range(220, 251)) + list(range(240, 251))
    xs = [1.0] * 31 + [3.0] * 11
    vals, win = coverage.plateau_mean(pd.DataFrame({"iteration": its, "x": xs}))
    assert win.duplicates == 11 and win.n == 25
    assert vals["x"] == pytest.approx((14 * 1.0 + 11 * 3.0) / 25)
    assert any("duplicate" in w for w in win.deviations())
    exact = pd.DataFrame({"iteration": range(220, 251), "x": 1})
    assert coverage.plateau_mean(exact)[1].deviations() == []


def test_plateau_window_meta_row_for_a_run_longer_than_the_window(tmp_path):
    d = _drt_run(tmp_path, range(220, 261))
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    assert k["drt_rides"]["coverage_window"] == "226-250"
    assert "continues to iteration 260" in k["plateau_window"]["source"]


def test_modestats_fallback_modal_share_is_a_plateau_mean(tmp_path):
    ms = tmp_path / "modestats.csv"
    ms.write_text("iteration;car;drt\n225;0.5;0.5\n226;0.4;0.6\n250;0.6;0.4\n", encoding="utf-8")
    rows = extract_drt._modal_share_rows(pd.DataFrame({"modes": []}), ms)
    k = {r["kpi_name"]: r for r in rows}
    assert k["modal_share_drt"]["value"] == pytest.approx(0.5)
    assert k["modal_share_drt"]["coverage"] == "plateau"
    assert k["modal_share_drt"]["coverage_window"] == "226-250"


def test_pax_only_override_keeps_the_coverage_of_where_the_value_comes_from():
    rows = [row("passenger", "drt_rides", 100, "trips", "drt_customer_stats"),
            row("passenger", "drt_rides_pax_only", 90, "trips", "legs")]
    rows[0]["coverage_window"] = "226-250"
    coverage.annotate(rows)
    pax_only.apply_overrides(rows)
    k = {r["kpi_name"]: r for r in rows}
    assert k["drt_rides"]["value"] == 90 and k["drt_rides"]["coverage"] == "final_iteration"
    assert k["drt_rides_incl_parcels"]["coverage"] == "plateau"


def test_build_fixes_coverage_before_the_shared_use_renames(tmp_path):
    """Through build(): on a Shared-Use run `drt_rides` is the pax-only value from the last
    iteration's legs CSV, `drt_rides_incl_parcels` the stock plateau mean."""
    d = _drt_run(tmp_path, range(220, 251))
    shutil.copy(FIX / "shareduse" / "SHAREDUSE_TEST.shareduse_channel_stats.csv",
                d / "DRT_TEST.shareduse_channel_stats.csv")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    assert k["drt_rides"]["coverage"] == "final_iteration"
    assert k["drt_rides"]["coverage_window"] == "250"
    assert "pax-filter" in k["drt_rides"]["source"]
    assert k["drt_rides_incl_parcels"]["coverage"] == "plateau"
    assert k["drt_rides_incl_parcels"]["coverage_window"] == "226-250"


def test_derived_drt_passengers_pax_only_is_a_final_iteration_value():
    rows = [row("passenger", "drt_rides", 100, "trips", "cs"),
            row("passenger", "drt_passengers", 100, "pax", "cs"),
            row("passenger", "drt_rides_pax_only", 90, "trips", "legs")]
    coverage.annotate(rows)
    pax_only.apply_overrides(rows)
    k = {r["kpi_name"]: r for r in rows}
    assert k["drt_passengers"]["value"] == 90
    assert k["drt_passengers"]["coverage"] == "final_iteration"


# --------------------------------------------------------------------------- Part A: table

def test_an_unmapped_kpi_fails(tmp_path):
    with pytest.raises(KeyError):
        coverage.coverage_of("a_kpi_nobody_mapped", "system")
    rows = [row("system", "a_kpi_nobody_mapped", 1, "x", "y")]
    meta = load_run_meta(DRT_FIX)
    target = tmp_path / "kpis_long.csv"
    with pytest.raises(KeyError):
        kpi_writer.write_long(rows, meta, target)
    assert not target.exists()      # refused before the file is opened


def _call_name(fn):
    if isinstance(fn, ast.Name):
        return fn.id
    return fn.attr if isinstance(fn, ast.Attribute) else None


#: Call sites whose KPI name is a runtime variable. Each entry names the module constant or
#: the place the names come from; a NEW variable call site is not in here and fails the
#: static test below until someone looks at it (and maps its names).
_VARIABLE_SITES = {
    ("economics.py", "name"),          # add(): its callers pass literal names (scanned)
    ("extract_shareduse.py", "name"),  # stat(): literal names (scanned); provenance key loop
    ("parcel_counts.py", "name"),      # kpi_rows: parcels_offered/assigned/delivered/_on_time
    ("revenue.py", "k"),               # revenue.REVENUE_KPIS
    ("revenue.py", "missing"),         # revenue.MISSING_OLD_CACHE / MISSING_NO_EVENTS
    ("extract_modular.py", "_name"),   # peak_concurrent_swaps_<site>
    ("extract_shareduse.py", "key"),   # B7 provenance key loop (literal tuple, mapped)
    ("extract_drt.py", "name"),        # walk-fallback diagnostic loop (literal tuple, mapped)
    ("build_kpis.py", "key"),          # N1 switch rows: build_kpis._SWITCH_KEYS (mapped)
}

_KPI_FUNCS = ("row", "common_row", "add", "stat")
_SKIP_FILES = ("extract_freight_provider.py",)   # kpis_provider.csv, not kpis_long.csv


def _kpi_calls():
    files = sorted(KPI_DIR.glob("*.py"))
    for f in files:
        if f.name in _SKIP_FILES or f.name.startswith("test_"):
            continue
        mod = ast.parse(f.read_text(encoding="utf-8"))
        consts = {t.id: n.value.value for n in mod.body if isinstance(n, ast.Assign)
                  and isinstance(n.value, ast.Constant) and isinstance(n.value.value, str)
                  for t in n.targets if isinstance(t, ast.Name)}
        for n in ast.walk(mod):
            if not isinstance(n, ast.Call) or _call_name(n.func) not in _KPI_FUNCS:
                continue
            if len(n.args) < 2:
                continue
            if _call_name(n.func) == "add":
                group, name = "economic", n.args[0]
            else:
                g = n.args[0]
                group = g.value if isinstance(g, ast.Constant) else None
                name = n.args[1]
            yield f.name, n.lineno, group, name, consts


def _leftmost(node):
    while isinstance(node, ast.BinOp):
        node = node.left
    return node


def test_every_kpi_name_in_the_extractor_sources_is_mapped():
    unmapped, unknown_sites = [], []
    for fname, line, group, name, consts in _kpi_calls():
        if isinstance(name, ast.Constant) and isinstance(name.value, str):
            if group is None and fname == "extract_shareduse.py":
                continue      # stat()'s inner row(kpi_group, name, ...)
            try:
                coverage.coverage_of(name.value, group)
            except KeyError:
                unmapped.append("%s:%d %s/%s" % (fname, line, group, name.value))
        elif isinstance(name, ast.BinOp) and isinstance(_leftmost(name), ast.Constant):
            # literal prefix + runtime part: the prefix family must be mapped
            probe = _leftmost(name).value + "zz_probe"
            try:
                coverage.coverage_of(probe, group)
            except KeyError:
                unmapped.append("%s:%d %s/%s..." % (fname, line, group, _leftmost(name).value))
        elif isinstance(name, ast.BinOp) or isinstance(name, ast.Name) and name.id in consts:
            if isinstance(name, ast.Name):
                try:
                    coverage.coverage_of(consts[name.id], group)
                except KeyError:
                    unmapped.append("%s:%d %s/%s" % (fname, line, group, consts[name.id]))
            elif group in coverage.GROUP_COVERAGE:
                continue      # environment: fleet + metric products
            else:
                unknown_sites.append("%s:%d %s" % (fname, line, ast.unparse(name)))
        elif isinstance(name, ast.Name):
            if (fname, name.id) not in _VARIABLE_SITES and group not in coverage.GROUP_COVERAGE:
                unknown_sites.append("%s:%d %s" % (fname, line, name.id))
        elif group not in coverage.GROUP_COVERAGE:
            unknown_sites.append("%s:%d %s" % (fname, line, ast.unparse(name)))
    assert not unmapped, unmapped
    assert not unknown_sites, unknown_sites


def test_the_names_behind_the_variable_call_sites_are_mapped():
    names = list(revenue.REVENUE_KPIS) + [revenue.MISSING_OLD_CACHE, revenue.MISSING_NO_EVENTS,
                                          revenue.TARIFF_NOT_IN_RUN, revenue.UNKNOWN_PURPOSE]
    import parcel_counts
    names += list(parcel_counts.COUNT_KPIS) + ["peak_concurrent_swaps_hoy_nord",
              "pax_walk_fallback_routings_beyond_radius", "pax_walk_fallback_routings_same_stop",
              extract_drt.MODULAR_CONTAMINATION_KPI, pax_only.CONTAMINATION_KPI]
    import build_kpis
    names += [k for k, _what in build_kpis._SWITCH_KEYS]
    for n in names:
        assert coverage.coverage_of(n) in coverage.VALUES, n


def test_plateau_is_only_given_to_per_iteration_statistics():
    """The table's plateau set is exactly what the per-iteration CSVs feed."""
    plateau = {n for n, c in coverage.COVERAGE.items() if c == coverage.PLATEAU}
    assert plateau == {
        "drt_rides", "drt_rejections", "drt_rejection_rate", "wait_mean", "wait_median",
        "wait_p95", "wait_below_10min", "wait_below_15min", "in_vehicle_time_mean",
        "detour_factor", "drt_passengers", "drt_trip_distance_mean",
        "drt_rejections_outside_window", "drt_rejections_excl_window",
        "drt_rejection_rate_excl_window", "drt_vehicles", "drt_vehicle_km", "drt_empty_ratio",
        "drt_passenger_km", "drt_dp_over_dt", "pooling_rate", "sharing_factor",
        "plateau_window"}


# --------------------------------------------------------------------------- Part A: board

def test_board_table_shows_a_coverage_marker_per_kpi(tmp_path):
    d = _drt_run(tmp_path, range(220, 251))
    out = build(d, no_events=True, out_dir=tmp_path / "out")
    html = (out / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "<th>Abdeckung</th>" in html
    assert "Plateau It. 226-250" in html
    assert "Iteration 250" in html
    data = render.load_run_data(out)
    table = render.render_kpi_table(data.kpis)
    n_rows = table.count("<tr><td>")
    assert n_rows == table.count("<td>Plateau It. ") + table.count("<td>Iteration ")


def test_comparison_headline_bars_carry_the_basis_and_compare_like_for_like(tmp_path):
    """Review I3: when one arm's drt_rides is final-iteration (1c pax-only), every arm is
    shown on the final-iteration basis (twins) and every bar label names it."""
    base = build(_drt_run(tmp_path / "a", range(220, 251)), no_events=True,
                 out_dir=tmp_path / "out_a")
    d = _drt_run(tmp_path / "b", range(220, 251))
    shutil.copy(FIX / "shareduse" / "SHAREDUSE_TEST.shareduse_channel_stats.csv",
                d / "DRT_TEST.shareduse_channel_stats.csv")
    su = build(d, no_events=True, out_dir=tmp_path / "out_b")
    runs = [{"label": "base", "scenario": "DRT_BASELINE", "data": render.load_run_data(base)},
            {"label": "su", "scenario": "DRT_SHAREDUSE", "data": render.load_run_data(su)}]
    html = render.render_comparison_page(runs, title="t")
    i = html.index('"label": "DRT-Fahrten"')
    chart = html[html.rindex("mk(", 0, i):html.index("));", i)]
    assert "base \\u00b7 Iteration 250" in chart and "su \\u00b7 Iteration 250" in chart
    assert "1250" in chart                      # base on its final-iteration twin, not 1238
    assert "Plateau" not in chart
    # a chart whose rows share a basis keeps it and still names it
    i = html.index('"label": "DRT-Fahrzeug-km')
    chart = html[html.rindex("mk(", 0, i):html.index("));", i)]
    assert "\\u00b7 Iteration 250" in chart and "48250" in chart


def test_comparison_headline_names_a_run_whose_old_csv_has_no_twin(tmp_path):
    """C10a re-review R1: on the final-iteration basis a run whose kpis_long predates the
    twins gets no bar -- and a note under the chart names it instead of dropping it silently."""
    base = build(_drt_run(tmp_path / "a", range(220, 251)), no_events=True,
                 out_dir=tmp_path / "out_a")
    long_csv = base / "kpis_long.csv"
    df = pd.read_csv(long_csv, sep=";")
    df = df[~df["kpi_name"].astype(str).str.endswith(render.FINAL_TWIN_SUFFIX)]
    df.to_csv(long_csv, sep=";", index=False)
    d = _drt_run(tmp_path / "b", range(220, 251))
    shutil.copy(FIX / "shareduse" / "SHAREDUSE_TEST.shareduse_channel_stats.csv",
                d / "DRT_TEST.shareduse_channel_stats.csv")
    su = build(d, no_events=True, out_dir=tmp_path / "out_b")
    runs = [{"label": "oldbase", "scenario": "DRT_BASELINE", "data": render.load_run_data(base)},
            {"label": "su", "scenario": "DRT_SHAREDUSE", "data": render.load_run_data(su)}]
    html = render.render_comparison_page(runs, title="t")
    i = html.index('"label": "DRT-Fahrten"')
    chart = html[html.rindex("mk(", 0, i):html.index("));", i)]
    assert "oldbase" not in chart and "su \\u00b7 Iteration 250" in chart
    assert (render.NO_TWIN_NOTE + "oldbase</p>") in html


def test_board_tolerates_a_kpis_long_without_coverage_columns():
    kpis = pd.DataFrame([{"run_id": "r", "kpi_group": "passenger", "kpi_name": "drt_rides",
                          "value": 1, "unit": "trips", "source": "s"}])
    assert "<td>drt_rides</td>" in render.render_kpi_table(kpis)


# --------------------------------------------------------------------------- Part B

def _window_stats(d, prefix, rows):
    lines = ["iteration;innovations_withdrawn;requests_rejected_outside_window;"
             "pickups_after_last_pickup;max_pickup_delay_after_last_pickup_s"]
    lines += ["%d;0;%d;0;0.0" % (it, n) for it, n in rows]
    (d / (prefix + ".drt_service_window_stats.csv")).write_text("\n".join(lines) + "\n",
                                                                 encoding="utf-8")


def test_window_rejections_are_reported_apart_from_the_others(tmp_path):
    d = _drt_run(tmp_path, range(220, 251))
    _window_stats(d, "DRT_TEST", [(it, 10) for it in range(220, 251)])
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    assert float(k["drt_rejections_outside_window"]["value"]) == pytest.approx(10.0)
    assert float(k["drt_rejections_excl_window"]["value"]) == pytest.approx(28.0)
    assert float(k["drt_rejection_rate_excl_window"]["value"]) == pytest.approx(
        28.0 / (1238.0 + 28.0), rel=1e-5)
    for n in ("drt_rejections_outside_window", "drt_rejections_excl_window"):
        assert k[n]["coverage"] == "plateau" and k[n]["coverage_window"] == "226-250"
    # the headline label says which rejections it includes
    assert "incl. outside_drt_service_window" in k["drt_rejection_rate"]["source"]
    html = (tmp_path / "out" / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "Ablehnungsquote (alle Ablehnungen)" in html
    assert "außerhalb Betriebsfenster" in html


def test_window_split_is_withheld_when_the_files_cover_different_iterations(tmp_path):
    """Review M5."""
    d = _drt_run(tmp_path, range(220, 251))
    _window_stats(d, "DRT_TEST", [(it, 10) for it in range(220, 249)])
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    assert "drt_rejections_excl_window" not in k
    assert "not the same iterations" in k["window_rejection_split_unavailable"]["source"]


def test_negative_window_split_is_withheld(tmp_path):
    d = _drt_run(tmp_path, range(220, 251))
    _window_stats(d, "DRT_TEST", [(it, 500) for it in range(220, 251)])
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    assert "drt_rejections_excl_window" not in k
    assert "drt_rejection_rate_excl_window" not in k
    assert k["window_rejection_split_unavailable"]["value"] == "1"
    assert float(k["drt_rejections_outside_window"]["value"]) == pytest.approx(500.0)


def test_rejection_tile_sub_line_names_its_basis_on_shared_use(tmp_path):
    d = _drt_run(tmp_path, range(220, 251))
    _window_stats(d, "DRT_TEST", [(it, 10) for it in range(220, 251)])
    shutil.copy(FIX / "shareduse" / "SHAREDUSE_TEST.shareduse_channel_stats.csv",
                d / "DRT_TEST.shareduse_channel_stats.csv")
    build(d, no_events=True, out_dir=tmp_path / "out")
    html = (tmp_path / "out" / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "außerhalb Betriebsfenster (Plateau It. 226-250, inkl. Paketanfragen)" in html


def test_without_the_window_file_no_split_rows_and_the_label_still_says_all(tmp_path):
    k = _by_name(_long_rows(build(DRT_FIX, no_events=True, out_dir=tmp_path)))
    assert "drt_rejections_outside_window" not in k
    assert "all rejections" in k["drt_rejection_rate"]["source"]


def _write_trips(d, rows):
    with gzip.open(d / "DRT_TEST.output_trips.csv.gz", "wt", encoding="utf-8", newline="") as f:
        f.write("trip_id;person;main_mode;modes\n")
        for i, (person, mm, modes) in enumerate(rows):
            f.write("t%d;%s;%s;%s\n" % (i, person, mm, modes))


def _leg(mode, routing="drt"):
    return ('<leg mode="%s" dep_time="08:00:00"><attributes><attribute name="routingMode" '
            'class="java.lang.String">%s</attribute></attributes></leg>' % (mode, routing))


def _act(t="home"):
    return '<activity type="%s" x="0" y="0"/>' % t


_ACCESS_DRT_EGRESS = (_act() + _leg("walk") + _act("drt interaction") + _leg("drt")
                      + _act("drt interaction") + _leg("walk") + _act("work"))
_FALLBACK = _act() + _leg("walk") + _act("work")


def _write_plans(d, persons):
    """persons: list of (id, [(selected, body), ...]) -- a synthetic output_plans."""
    xml = ['<?xml version="1.0" encoding="utf-8"?><plans>']
    for pid, plans in persons:
        xml.append('<person id="%s">' % pid)
        for sel, body in plans:
            xml.append('<plan score="1" selected="%s">%s</plan>' % (sel, body))
        xml.append("</person>")
    xml.append("</plans>")
    with gzip.open(d / "DRT_TEST.output_plans.xml.gz", "wt", encoding="utf-8") as f:
        f.write("".join(xml))


def test_walk_fallback_trips_are_counted_from_the_selected_plans(tmp_path):
    """C10a r2: output_trips labels fallbacks main_mode walk, so the KPI reads the selected
    plans (routingMode drt, no drt leg); the Java routing counter stays a whole-run sum."""
    d = _drt_run(tmp_path, range(220, 251))
    _write_trips(d, [("p1", "drt", "walk-drt-walk"), ("p2", "walk", "walk")])
    _write_plans(d, [
        ("p1", [("yes", _ACCESS_DRT_EGRESS)]),                      # (b) normal drt: no
        ("p2", [("yes", _FALLBACK)]),                               # (a) fallback: yes
        ("p3", [("yes", _FALLBACK + _leg("walk") + _act("home"))]), # (a) two trips? one more
        ("parcel_9", [("yes", _FALLBACK)]),                         # (c) parcel: no
        ("p4", [("no", _FALLBACK), ("yes", _act() + _leg("car", "car") + _act("work"))]),  # (d)
    ])
    lines = ["iteration;beyond_radius;same_stop"] + ["%d;%d;%d" % (it, 1 if it < 226 else 0, 0)
                                                     for it in range(220, 251)]
    (d / "DRT_TEST.drt_stop_access_fallbacks.csv").write_text("\n".join(lines) + "\n",
                                                               encoding="utf-8")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    fb = k["pax_walk_fallback_trips"]
    assert fb["value"] == "3"
    assert fb["coverage"] == "final_iteration" and fb["coverage_window"] == "250"
    assert "pax_walk_fallback_trips_unavailable" not in k
    diag = k["pax_walk_fallback_routings_beyond_radius"]
    assert diag["value"] == "6"                     # summed over the whole run, not ~0
    assert diag["coverage"] == "final_iteration" and diag["coverage_window"] == "220-250"
    assert "WHOLE-RUN DIAGNOSTIC" in diag["source"]
    assert "pax_walk_fallback_beyond_radius" not in k
    assert "pax_walk_fallback_trips" in k["modal_share_drt"]["source"]
    assert "count as walk" in k["modal_share_drt"]["source"]


def test_walk_fallback_trips_without_output_plans_emit_a_flag_not_zero(tmp_path):
    d = _drt_run(tmp_path, range(220, 251))
    _write_trips(d, [("p1", "drt", "walk-drt-walk")])
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    assert "pax_walk_fallback_trips" not in k
    assert k["pax_walk_fallback_trips_unavailable"]["value"] == "1"


def test_planned_mode_share_is_a_plateau_family_next_to_modal_share(tmp_path):
    """Controller ruling M1: modal_share_* (output_trips, pax only) stays primary."""
    d = _drt_run(tmp_path, range(220, 251))
    ms = ["iteration;car;drt"] + ["%d;%s;%s" % (it, 0.9 if it < 226 else 0.8,
                                                0.1 if it < 226 else 0.2) for it in range(220, 251)]
    (d / "DRT_TEST.modestats.csv").write_text("\n".join(ms) + "\n", encoding="utf-8")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    p = k["planned_mode_share_drt"]
    assert float(p["value"]) == pytest.approx(0.2)
    assert p["coverage"] == "plateau" and p["coverage_window"] == "226-250"
    assert "geplante Fahrten inkl. Paketpersonen (1c/1d)" in p["source"]
    assert k["modal_share_drt"]["coverage"] == "final_iteration"
    assert "output_trips" in k["modal_share_drt"]["source"]


def test_detour_factor_label_says_the_cap_is_an_insertion_constraint(tmp_path):
    k = _by_name(_long_rows(build(DRT_FIX, no_events=True, out_dir=tmp_path)))
    src = k["detour_factor"]["source"]
    assert "insertion constraint" in src and "can exceed" in src
    html = (tmp_path / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "Einfüge-Bedingung" in html


def test_chain_ratio_rows_say_v1_and_v2_are_not_comparable(tmp_path):
    d = tmp_path / "run"
    shutil.copytree(MODULAR_FIX, d)
    stats = d / "MODULAR_TEST.modular_tour_stats.csv"
    txt = stats.read_text(encoding="utf-8").rstrip("\n")
    if "chain_ratio_samples" not in txt:
        txt += "\nchain_ratio_samples;3\nchain_ratio_p90;1.05\nchain_ratio_max;1.1"
    stats.write_text(txt + "\n", encoding="utf-8")
    meta = json.loads((d / "run_metadata.json").read_text(encoding="utf-8"))
    meta["modular_dispatch"] = "v2"
    (d / "run_metadata.json").write_text(json.dumps(meta), encoding="utf-8")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    for n in ("chain_ratio_samples", "chain_ratio_p90", "chain_ratio_max"):
        assert "not comparable between v1 and v2" in k[n]["source"], n
    assert "core" in k["chain_ratio_p90"]["source"]


def test_b7_provenance_rows_are_read(tmp_path):
    import extract_shareduse
    d = tmp_path / "run"
    d.mkdir()
    sib = tmp_path / "hagrid-output" / "SU"
    sib.mkdir(parents=True)
    (d / "run_metadata.json").write_text(json.dumps({"hagrid_output_dir": str(sib)}),
                                         encoding="utf-8")
    (sib / "SU_parcel_demand_provenance.csv").write_text(
        "metric;value\nparcels_offered;100\nparcels_injected_preprocessing;93\n"
        "parcels_dropped_at_depot_link;7\nparcels_clipped_outside_area;0\n"
        "stops_dropped_at_depot_link;1\nstops_clipped_outside_area;0\n"
        "parcel_persons_injected;20\nparcels_shifted_from_depot_link;42\n"
        "stops_shifted_from_depot_link;1\n", encoding="utf-8")
    rows = extract_shareduse._delivery_rate_rows(d, "SU", {})
    k = {r["kpi_name"]: r for r in rows}
    assert k["parcels_shifted_from_depot_link"]["value"] == 42
    assert k["stops_shifted_from_depot_link"]["value"] == 1
    assert k["stops_dropped_at_depot_link"]["value"] == 1
    assert k["stops_clipped_outside_area"]["value"] == 0
    assert k["parcels_dropped_at_depot_link"]["value"] == 7


def _routed_carriers(path, repairs):
    carriers = "".join(
        '<carrier id="c%d"><attributes>%s</attributes></carrier>' % (
            i, ('<attribute name="retimerRepairs" class="java.lang.Integer">%d</attribute>' % n)
            if n is not None else "")
        for i, n in enumerate(repairs))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text('<?xml version="1.0"?><carriers>' + carriers + "</carriers>", encoding="utf-8")


def test_retimer_repairs_sum_the_carrier_attribute_absent_is_zero(tmp_path):
    import extract_freight
    d = tmp_path / "run"
    shutil.copytree(DRT_FIX, d)
    sib = tmp_path / "hagrid-output" / "DRT_TEST"
    meta = json.loads((d / "run_metadata.json").read_text(encoding="utf-8"))
    meta["hagrid_output_dir"] = str(sib)
    (d / "run_metadata.json").write_text(json.dumps(meta), encoding="utf-8")
    _routed_carriers(sib / "carriers" / "DRT_TEST_lmd_carriers_routed.xml", [2, None, 3])
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "out")))
    assert k["retimer_repairs"]["value"] == "5"
    assert k["retimer_repairs"]["kpi_group"] == "freight"
    assert "_lmd_carriers_routed.xml" in k["retimer_repairs"]["source"]
    _routed_carriers(sib / "carriers" / "DRT_TEST_lmd_carriers_routed.xml", [None, None])
    rows = extract_freight._retimer_rows(d, "DRT_TEST")
    assert rows[0]["value"] == 0


def _git_ok():
    import subprocess
    try:
        return subprocess.run(["git", "cat-file", "-e", "687f15d^{commit}"], cwd=str(KPI_DIR),
                              capture_output=True).returncode == 0
    except Exception:  # noqa: BLE001
        return False


@pytest.mark.skipif(not _git_ok(), reason="needs the lausitz-v2 git history")
def test_retimer_repairs_are_n_a_for_runs_routed_before_c6(tmp_path):
    """Review M4: 687f15d predates the repair check (5b1171a), 05a563e contains it."""
    import extract_freight
    d = tmp_path / "run"
    shutil.copytree(DRT_FIX, d)
    _set_meta(d, code_commit="687f15d5a4581da3dcd602c10addecdce144cf7c")
    r = extract_freight._retimer_rows(d, "DRT_TEST")[0]
    assert r["kpi_name"] == "retimer_repairs" and r["value"] != r["value"]   # nan
    assert r["source"].startswith("n/a: routed before the repair check")
    _set_meta(d, code_commit="05a563e0ca990c38329b12a48310c4e693a9c9b0")
    r = extract_freight._retimer_rows(d, "DRT_TEST")[0]
    assert r["value"] == 0 and "vor C6" not in r["source"]


def test_retimer_repairs_without_a_commit_say_0_may_mean_before_c6(tmp_path):
    import extract_freight
    r = extract_freight._retimer_rows(DRT_FIX, "DRT_TEST")[0]
    assert r["value"] == 0
    assert "0 = keine Reparatur oder vor C6 geroutet" in r["source"]


def test_retimer_repairs_without_a_routed_file_fall_back_to_output_carriers(tmp_path):
    import extract_freight
    rows = extract_freight._retimer_rows(DRT_FIX, "DRT_TEST")
    assert rows and rows[0]["kpi_name"] == "retimer_repairs"
    assert rows[0]["value"] == 0
    assert "output_carriers" in rows[0]["source"]


def _set_meta(d, **kv):
    meta = json.loads((d / "run_metadata.json").read_text(encoding="utf-8"))
    meta.update(kv)
    (d / "run_metadata.json").write_text(json.dumps(meta), encoding="utf-8")


def test_background_traffic_provenance_row(tmp_path):
    d = tmp_path / "run"
    shutil.copytree(DRT_FIX, d)
    _set_meta(d, background_traffic=r"C:\vspbg\bg-run", background_traffic_nce_sha256="ca4502c7ab",
              background_traffic_bg_version="bg-v1")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "on")))
    bg = k["background_traffic"]
    assert bg["kpi_group"] == "meta" and bg["value"] == "1"
    assert "ca4502c7ab" in bg["source"] and "bg-v1" in bg["source"] and "bg-run" in bg["source"]
    html = (tmp_path / "on" / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "Hintergrundverkehr: an" in html
    _set_meta(d, background_traffic=None, background_traffic_nce_sha256=None,
              background_traffic_bg_version=None)
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "off")))
    assert k["background_traffic"]["value"] == "0"
    assert "Hintergrundverkehr: aus" in (tmp_path / "off" / "kpi_dashboard.html").read_text(
        encoding="utf-8")


_SWITCHES = ("fix_freeze_links", "rebalancing_depot_zones", "drt_enforce_ride_cap")


def test_v2_switches_get_on_off_provenance_rows(tmp_path):
    """Final review N1: the three boolean v2 switches label the run 1/0 (final_iteration),
    and a null (non-DRT) or absent (older metadata) key gives no row instead of a 0."""
    d = tmp_path / "run"
    shutil.copytree(DRT_FIX, d)
    _set_meta(d, fix_freeze_links=True, rebalancing_depot_zones=False, drt_enforce_ride_cap=True)
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "on")))
    for name, want in zip(_SWITCHES, ("1", "0", "1")):
        assert k[name]["kpi_group"] == "meta" and k[name]["value"] == want, name
        assert ("=" + ("true" if want == "1" else "false")) in k[name]["source"], name
        assert coverage.COVERAGE[name] == coverage.FINAL_ITERATION, name
    _set_meta(d, fix_freeze_links=None, rebalancing_depot_zones=None, drt_enforce_ride_cap=None)
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "null")))
    for name in _SWITCHES:
        assert name not in k, name
    k = _by_name(_long_rows(build(DRT_FIX, no_events=True, out_dir=tmp_path / "absent")))
    for name in _SWITCHES:
        assert name not in k, name


def test_submit_order_and_path_search_rows(tmp_path):
    """parcel_submit_order (2.114) labels a 1c run with parcel agents only; drt_path_search
    (2.115) labels every DRT run; null or absent keys give no row instead of a 0."""
    d = tmp_path / "run"
    shutil.copytree(DRT_FIX, d)
    _set_meta(d, scenario="DRT_SHAREDUSE", no_parcels=False, parcel_submit_order="sweep",
              drt_path_search="sparse")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "on")))
    assert k["parcel_submit_order_sweep"]["value"] == "1"
    assert "parcel_submit_order=sweep" in k["parcel_submit_order_sweep"]["source"]
    assert k["drt_path_search_sparse"]["value"] == "1"
    for name in ("parcel_submit_order_sweep", "drt_path_search_sparse"):
        assert k[name]["kpi_group"] == "meta", name
        assert coverage.COVERAGE[name] == coverage.FINAL_ITERATION, name
    _set_meta(d, parcel_submit_order="random", drt_path_search="native")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "off")))
    assert k["parcel_submit_order_sweep"]["value"] == "0"
    assert k["drt_path_search_sparse"]["value"] == "0"
    _set_meta(d, no_parcels=True, drt_path_search=None)
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "noparcels")))
    assert "parcel_submit_order_sweep" not in k and "drt_path_search_sparse" not in k
    # the key is written for every scenario; on a baseline run it says nothing
    k = _by_name(_long_rows(build(DRT_FIX, no_events=True, out_dir=tmp_path / "absent")))
    assert "parcel_submit_order_sweep" not in k and "drt_path_search_sparse" not in k


def test_v1_metadata_without_the_key_gets_no_background_row(tmp_path):
    k = _by_name(_long_rows(build(DRT_FIX, no_events=True, out_dir=tmp_path)))
    assert "background_traffic" not in k


def _meta_without_commit(d, **kv):
    meta = json.loads((d / "run_metadata.json").read_text(encoding="utf-8"))
    meta.pop("code_commit", None)
    meta.update(kv)
    (d / "run_metadata.json").write_text(json.dumps(meta), encoding="utf-8")


def test_lausitz_run_without_code_commit_is_marked_v1_model(tmp_path):
    """C11 (plan C Step 2): boards of runs made before the Lausitz v2 update carry the
    marker "v1-Modell". run_metadata.json has `code_commit` only since A4 (v2 code)."""
    d = tmp_path / "run"
    shutil.copytree(DRT_FIX, d)
    _meta_without_commit(d)
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "v1")))
    assert k["model_v1"]["kpi_group"] == "meta" and k["model_v1"]["value"] == "1"
    assert "v1-Modell" in (tmp_path / "v1" / "kpi_dashboard.html").read_text(encoding="utf-8")
    _set_meta(d, code_commit="412f31bf7eca1abaea43c4f92ed80c0b3b14cab1")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "v2")))
    assert "model_v1" not in k
    assert "v1-Modell" not in (tmp_path / "v2" / "kpi_dashboard.html").read_text(encoding="utf-8")


def test_hannover_run_gets_no_v1_model_marker(tmp_path):
    d = tmp_path / "run"
    shutil.copytree(DRT_FIX, d)
    _meta_without_commit(d, study_area="hannover")
    k = _by_name(_long_rows(build(d, no_events=True, out_dir=tmp_path / "h")))
    assert "model_v1" not in k


def _drt_off_run(tmp_path):
    d = tmp_path / "nodrt"
    shutil.copytree(DRT_FIX, d)
    for f in d.glob("DRT_TEST.*drt*.csv"):
        f.unlink()
    trips = pd.read_csv(d / "DRT_TEST.output_trips.csv.gz", sep=";")
    if "main_mode" in trips.columns:
        trips = trips[trips["main_mode"] != "drt"]
    trips = trips[~trips["modes"].astype(str).str.contains("drt")]
    with gzip.open(d / "DRT_TEST.output_trips.csv.gz", "wt", encoding="utf-8", newline="") as f:
        trips.to_csv(f, sep=";", index=False)
    _set_meta(d, drt_off=True, fleet_size=0, tag="cC_nodrt")
    return d


def test_drt_off_run_is_labelled_as_the_no_drt_control(tmp_path):
    d = _drt_off_run(tmp_path)
    assert load_run_meta(d).drt_off is True
    rows = _long_rows(build(d, no_events=True, out_dir=tmp_path / "out"))
    k = _by_name(rows)
    assert k["drt_off_control"]["kpi_group"] == "meta"
    assert k["drt_off_control"]["value"] == "1"
    # no DRT KPI at all (absent = n/a, never a 0)
    assert not [r for r in rows if r["kpi_group"] == "passenger"]
    for n in ("drt_vehicles", "drt_vehicle_km", "drt_rides", "drt_rejection_rate",
              "modal_share_drt", "rail_trips_drt_fed"):
        assert n not in k, n
    # the modal split of the control run is still published (L3 option "Baseline ohne DRT")
    assert "modal_share_car" in k
    html = (tmp_path / "out" / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "Kontrolllauf ohne DRT" in html


def test_drt_off_run_shows_n_a_for_drt_kpis_on_the_comparison_page(tmp_path):
    off = _drt_off_run(tmp_path)
    out_off = build(off, no_events=True, out_dir=tmp_path / "out_off")
    out_on = build(DRT_FIX, no_events=True, out_dir=tmp_path / "out_on")
    runs = [{"label": "base", "scenario": "DRT_BASELINE", "data": render.load_run_data(out_on)},
            {"label": "cC_nodrt", "scenario": "DRT_BASELINE",
             "data": render.load_run_data(out_off)}]
    html = render.render_comparison_page(runs, title="t")
    assert "cC_nodrt (ohne DRT)" in html
    rides_row = [ln for ln in html.split("<tr>") if "<td>drt_rides</td>" in ln][0]
    assert "n/a" in rides_row
    assert ">0<" not in rides_row
