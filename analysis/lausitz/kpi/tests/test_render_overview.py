# -*- coding: utf-8 -*-
"""Run overview page (render_overview). The comparison itself is computed in the browser, so
its logic (LOGIC_JS, no DOM) is run under node here and held against the Python comparison
page it replaces; without node these tests skip."""
import json
import shutil
import subprocess
import sys
from pathlib import Path

import pandas as pd
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import render
import render_overview as ro

NODE = shutil.which("node")
needs_node = pytest.mark.skipif(NODE is None, reason="node not installed")


def _js(payload, expr):
    """Evaluate `expr` (JS, sees OV and the LOGIC_JS functions) and return it as JSON."""
    script = (ro.LOGIC_JS + "\nconst OV = " + json.dumps(payload) + ";\novIndex(OV);\n"
              + "process.stdout.write(JSON.stringify(" + expr + "));\n")
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True)
    assert out.returncode == 0, out.stderr.decode("utf-8", "replace")
    return json.loads(out.stdout.decode("utf-8"))


def _payload(runs, keys, **extra):
    p = {"headline": [list(h) for h in render.HEADLINE_KPIS],
         "series": [["drt_rides", "DRT-Fahrten je Stunde"]],
         "kpiKeys": keys, "runs": runs, "cfgKeys": [], "cfgVals": [], "cfgCommon": 0,
         "skipped": [], "generated": "2026-11-26 10:00", "root": "X"}
    p.update(extra)
    return p


def _r(rid, scenario, slot, k, **extra):
    r = {"id": rid, "label": rid, "scenario": scenario, "slot": slot, "k": k, "ts": {},
         "notes": [], "cfg": None, "v1": False, "drtOff": False, "date": "2026-11-20",
         "fleet": None, "seed": None, "iterations": 250, "href": None}
    r.update(extra)
    return r


# --- page -------------------------------------------------------------------------------------

def test_page_embeds_the_data_and_cannot_be_closed_by_a_source_text():
    p = _payload([_r("A", "DRT_BASELINE", 0, [], notes=[["n", "1", "", "x </script><b>"]])], [])
    html = ro.render(p)
    assert "const OV = " in html
    assert "</script><b>" not in html                 # a free-text source must not end the block
    assert 'id="ov-runs"' in html and 'id="ov-charts"' in html and 'id="ov-search"' in html


def test_page_says_when_it_was_built_and_what_it_skipped():
    p = _payload([], [], skipped=[{"id": "DRT_X_broken", "why": "KeyError"}])
    html = ro.render(p)
    assert "Stand 2026-11-26 10:00" in html
    assert "DRT_X_broken" in html


# --- logic (node) -----------------------------------------------------------------------------

KEYS = [["passenger", "drt_rides", "trips"], ["passenger", "drt_rides_final_iteration", "trips"],
        ["system", "drt_vehicle_km", "km"], ["system", "drt_vehicle_km_final_iteration", "km"],
        ["system", "drt_vehicle_km_incl_homing_residual", "km"],
        ["freight", "parcels_delivered", ""]]


def _two_arms():
    base = _r("BASE", "DRT_BASELINE", 0,
              [[0, 4100.0, "plateau", "Plateau It. 226-250"],
               [1, 4000.0, "final_iteration", "Iteration 250"],
               [2, 21000.0, "plateau", "Plateau It. 226-250"],
               [3, 20900.0, "final_iteration", "Iteration 250"],
               [4, 21050.0, "final_iteration", "Iteration 250"]])
    shared = _r("SHARED", "DRT_SHAREDUSE", 1,
                [[0, 3900.0, "final_iteration", "Iteration 250"],
                 [2, 24000.0, "plateau", "Plateau It. 226-250"],
                 [3, 23900.0, "final_iteration", "Iteration 250"],
                 [5, 5946.0, "final_iteration", "Iteration 250"]])
    return base, shared


@needs_node
def test_pick_keeps_the_chosen_order_and_drops_unknown_runs():
    p = _payload(list(_two_arms()), KEYS)
    assert _js(p, "ovPick(OV, ['SHARED', 'GONE', 'BASE']).map(r => r.id)") == ["SHARED", "BASE"]


@needs_node
def test_headline_puts_runs_of_mixed_coverage_on_the_final_iteration():
    """Baseline reports rides as a plateau mean, 1c (pax-only) for the final iteration: the bar
    chart then shows every run on the final iteration and each label names its basis."""
    p = _payload(list(_two_arms()), KEYS)
    h = {c["name"]: c for c in _js(p, "ovHeadline(OV, ovPick(OV, ['BASE', 'SHARED']))")}
    assert h["drt_rides"]["labels"] == ["BASE · Iteration 250", "SHARED · Iteration 250"]
    assert h["drt_rides"]["values"] == [4000.0, 3900.0]
    assert h["drt_rides"]["slots"] == [0, 1]
    assert h["drt_rides"]["title"] == "DRT-Fahrten"
    # the axis shows the run only; a basis all bars share stands once under the title
    assert h["drt_rides"]["ticks"] == [["BASE"], ["SHARED"]]
    assert h["drt_rides"]["sub"] == "Iteration 250"
    # a KPI only one run has: one bar; a KPI no run has: no chart
    assert h["parcels_delivered"]["labels"] == ["SHARED · Iteration 250"]
    assert "swaps_completed" not in h


@needs_node
def test_headline_keeps_the_plateau_when_every_run_reports_one():
    base, _ = _two_arms()
    other = dict(base, id="BASE2", label="BASE2")
    p = _payload([base, other], KEYS)
    h = {c["name"]: c for c in _js(p, "ovHeadline(OV, ovPick(OV, ['BASE', 'BASE2']))")}
    assert h["drt_rides"]["values"] == [4100.0, 4100.0]
    assert h["drt_rides"]["labels"][0] == "BASE · Plateau It. 226-250"


@needs_node
def test_headline_vehicle_km_includes_the_homing_residual_where_a_run_has_it():
    p = _payload(list(_two_arms()), KEYS)
    h = {c["name"]: c for c in _js(p, "ovHeadline(OV, ovPick(OV, ['BASE', 'SHARED']))")}
    km = h["drt_vehicle_km"]
    assert km["title"] == "DRT-Fahrzeug-km inkl. Restweg [km]"
    assert km["values"] == [21050.0, 23900.0]
    assert km["labels"] == ["BASE · Iteration 250",
                            "SHARED (Restweg nicht verfügbar) · Iteration 250"]
    assert km["ticks"] == [["BASE"], ["SHARED *"]]
    assert km["sub"] == "Iteration 250 \u00b7 * Restweg nicht verf\u00fcgbar"
    only = {c["name"]: c for c in _js(p, "ovHeadline(OV, ovPick(OV, ['SHARED']))")}
    assert only["drt_vehicle_km"]["title"] == "DRT-Fahrzeug-km [km]"


@needs_node
def test_headline_matches_the_python_comparison_page_value_for_value():
    """The overview replaces render_comparison_page's headline bars; both must agree."""
    base, shared = _two_arms()

    def frame(run):
        return pd.DataFrame([{"kpi_group": KEYS[i][0], "kpi_name": KEYS[i][1], "value": v,
                              "unit": KEYS[i][2], "source": "", "coverage": cov,
                              "coverage_window": lab.split(" ")[-1]}
                             for i, v, cov, lab in run["k"]])

    frames = [frame(base), frame(shared)]
    p = _payload([base, shared], KEYS)
    h = {c["name"]: c for c in _js(p, "ovHeadline(OV, ovPick(OV, ['BASE', 'SHARED']))")}
    for name, _label, scale, _unit in render.HEADLINE_KPIS:
        if name == "drt_vehicle_km":
            want = [render.vehicle_km_headline(f)[0] for f in frames]
        else:
            covs = {render._coverage_of_row(f, name) for f in frames
                    if render._kpi(f, name) is not None}
            final = len(covs - {""}) > 1
            want = [render.headline_value(f, name, final)[0] for f in frames]
        want = [round(v * scale, 3) for v in want if v is not None]
        assert h.get(name, {"values": []})["values"] == want, name


@needs_node
def test_scale_turns_shares_into_percent():
    keys = [["passenger", "modal_share_drt", "share"]]
    p = _payload([_r("A", "DRT_BASELINE", 0, [[0, 0.0123456, "", ""]])], keys)
    h = _js(p, "ovHeadline(OV, ovPick(OV, ['A']))")
    assert h[0]["values"] == [1.235] and h[0]["title"] == "DRT-Modal-Share [%]"
    assert h[0]["labels"] == ["A"] and h[0]["ticks"] == [["A"]] and h[0]["sub"] == ""


@needs_node
def test_style_colours_by_scenario_and_tells_same_scenario_runs_apart_by_dash():
    """Colour is the scenario (it does not change when the selection does); a second run of
    the same scenario keeps the colour and gets a dash pattern in the line charts."""
    a, b = _two_arms()
    c = dict(a, id="BASE2", label="BASE2")
    p = _payload([a, b, c], KEYS)
    st = _js(p, "ovStyle(ovPick(OV, ['BASE', 'SHARED', 'BASE2']))")
    assert [s["slot"] for s in st] == [0, 1, 0]
    assert st[0]["dash"] == [] and st[1]["dash"] == [] and st[2]["dash"] != []


@needs_node
def test_series_overlays_one_line_per_run():
    a, b = _two_arms()
    a["ts"] = {"drt_rides": [[7, 120.0], [8, 300.0]]}
    p = _payload([a, b], KEYS)
    s = _js(p, "ovSeries(OV, ovPick(OV, ['BASE', 'SHARED']))")
    assert len(s) == 1 and s[0]["title"] == "DRT-Fahrten je Stunde"
    assert [d["label"] for d in s[0]["datasets"]] == ["BASE"]
    assert s[0]["datasets"][0]["data"] == [{"x": 7, "y": 120.0}, {"x": 8, "y": 300.0}]
    assert _js(p, "ovSeries(OV, ovPick(OV, ['SHARED']))") == []


@needs_node
def test_table_is_the_union_of_the_chosen_runs_kpis():
    a, b = _two_arms()
    off = _r("OFF", "DRT_BASELINE", 7, [], drtOff=True)
    p = _payload([a, b, off], KEYS)
    t = _js(p, "ovTable(OV, ovPick(OV, ['SHARED', 'BASE', 'OFF']))")
    assert t["header"] == ["SHARED", "BASE", "OFF"]
    rows = {r["name"]: r for r in t["rows"]}
    assert [r["name"] for r in t["rows"]][:2] == ["drt_rides", "drt_vehicle_km"]   # first seen
    assert rows["drt_rides"]["group"] == "passenger" and rows["drt_rides"]["unit"] == "trips"
    assert rows["drt_rides"]["cells"] == [[3900.0, "Iteration 250"],
                                          [4100.0, "Plateau It. 226-250"], ["n/a", ""]]
    assert rows["parcels_delivered"]["cells"][1] == ["-", ""]


@needs_node
def test_notes_carry_the_run_label():
    a, b = _two_arms()
    b["notes"] = [["parcel_contaminated_kpis", "3.0", "count", "src"]]
    p = _payload([a, b], KEYS)
    assert _js(p, "ovNotes(ovPick(OV, ['BASE', 'SHARED']))") == [
        ["SHARED: parcel_contaminated_kpis", "3.0", "count", "src"]]


@needs_node
def test_config_check_diffs_every_run_against_the_first_chosen():
    a, b = _two_arms()
    c = _r("NOCFG", "LMD_BASELINE", 3, [])
    a["cfg"], b["cfg"] = [0, -1, 2], [1, 3, 2]
    p = _payload([a, b, c], KEYS, cfgKeys=["m/fleet", "m/chi", "m/x"],
                 cfgVals=["120", "140", "same", "900"], cfgCommon=10)
    chk = _js(p, "ovConfig(OV, ovPick(OV, ['BASE', 'SHARED', 'NOCFG']))")
    assert chk[0] == {"base": "BASE", "other": "SHARED", "missing": [], "compared": 13,
                      "diffs": [["m/fleet", "120", "140"], ["m/chi", "(fehlt)", "900"]]}
    assert chk[1]["missing"] == ["NOCFG"] and chk[1]["diffs"] == []
    assert _js(p, "ovConfig(OV, ovPick(OV, ['BASE']))") == []


@needs_node
def test_filter_narrows_the_run_list_by_text_scenario_and_model():
    a, b = _two_arms()
    old = _r("b120rgs", "DRT_BASELINE", 0, [], v1=True)
    p = _payload([a, b, old], KEYS)
    assert _js(p, "ovFilter(OV, {text: 'sha', scenarios: null, hideV1: false}).map(r => r.id)") \
        == ["SHARED"]
    assert _js(p, "ovFilter(OV, {text: '', scenarios: ['DRT_BASELINE'], hideV1: true})"
                  ".map(r => r.id)") == ["BASE"]
    assert len(_js(p, "ovFilter(OV, {text: '', scenarios: null, hideV1: false})")) == 3


@needs_node
def test_warning_when_v1_and_v2_runs_are_mixed():
    a, b = _two_arms()
    old = _r("b120rgs", "DRT_BASELINE", 0, [], v1=True)
    p = _payload([a, b, old], KEYS)
    w = _js(p, "ovWarnings(ovPick(OV, ['BASE', 'b120rgs']))")
    assert len(w) == 1 and w[0][0] == "v1- und v2-L\u00e4ufe gemischt"
    assert _js(p, "ovWarnings(ovPick(OV, ['BASE', 'SHARED']))") == []
    assert _js(p, "ovWarnings(ovPick(OV, ['b120rgs']))") == []


@needs_node
def test_table_marks_the_channel_shares_as_a_config_echo():
    """door == 1 / locker == 0 in every run that has the rows: no lockers staged, so the
    shares echo the config (render.CHANNEL_CONFIG_NOTE)."""
    keys = [["channel", "share_channel_door", "share"], ["channel", "share_channel_locker", "share"],
            ["passenger", "drt_rides", "trips"]]
    a = _r("A", "DRT_BASELINE", 0, [[0, 1.0, "", ""], [1, 0.0, "", ""], [2, 5.0, "", ""]])
    b = _r("B", "DRT_SHAREDUSE", 1, [[2, 6.0, "", ""]])
    c = _r("C", "DRT_MODULAR", 2, [[0, 0.8, "", ""], [1, 0.2, "", ""]])
    p = _payload([a, b, c], keys)
    rows = {r["name"]: r for r in _js(p, "ovTable(OV, ovPick(OV, ['A', 'B']))")["rows"]}
    assert rows["share_channel_door"]["note"] == render.CHANNEL_CONFIG_NOTE
    assert rows["drt_rides"]["note"] == ""
    rows = {r["name"]: r for r in _js(p, "ovTable(OV, ovPick(OV, ['A', 'C']))")["rows"]}
    assert rows["share_channel_door"]["note"] == ""


@needs_node
def test_headline_names_the_basis_per_bar_when_the_runs_differ_in_it():
    """Two plateau means over different windows (a 150- and a 250-iteration run): one basis
    kind, but not one window -- each bar says its own on a second line."""
    keys = [["passenger", "drt_rides", "trips"]]
    a = _r("A", "DRT_BASELINE", 0, [[0, 4100.0, "plateau", "Plateau It. 226-250"]])
    b = _r("B", "DRT_BASELINE", 0, [[0, 4000.0, "plateau", "Plateau It. 126-150"]])
    h = _js(_payload([a, b], keys), "ovHeadline(OV, ovPick(OV, ['A', 'B']))")[0]
    assert h["ticks"] == [["A", "Plateau It. 226-250"], ["B", "Plateau It. 126-150"]]
    assert h["sub"] == ""


# Review 2026-11-27 (I1, I3) ---------------------------------------------------------------------

@needs_node
def test_headline_names_a_run_that_has_no_final_iteration_twin():
    """Mixed bases put the chart on the final iteration. A run whose KPI file has the plateau
    mean but no twin has no value there: its bar is missing, and the chart must say so
    (render.NO_TWIN_NOTE on the Python page) instead of dropping it without a word."""
    keys = [["passenger", "drt_rides", "trips"]]
    old = _r("OLDBASE", "DRT_BASELINE", 0, [[0, 4100.0, "plateau", "Plateau It. 226-250"]])
    new = _r("SHARED", "DRT_SHAREDUSE", 1, [[0, 4000.0, "final_iteration", "Iteration 250"]])
    h = _js(_payload([old, new], keys), "ovHeadline(OV, ovPick(OV, ['OLDBASE', 'SHARED']))")[0]
    assert h["values"] == [4000.0]
    assert h["noTwin"] == ["OLDBASE"]
    assert "Ohne Balken" in h["sub"] and "OLDBASE" in h["sub"]
    # same basis everywhere: nothing is missing, nothing is said
    both = _js(_payload([old, _r("B", "DRT_BASELINE", 0, [[0, 1.0, "plateau", "Plateau It. 226-250"]])],
                        keys), "ovHeadline(OV, ovPick(OV, ['OLDBASE', 'B']))")[0]
    assert both["noTwin"] == [] and "Ohne Balken" not in both["sub"]


@needs_node
def test_warning_when_old_and_current_kpi_files_are_mixed():
    a, b = _two_arms()
    stale = _r("stale", "DRT_BASELINE", 0, [], oldKpi=True)
    p = _payload([a, b, stale], KEYS)
    w = _js(p, "ovWarnings(ovPick(OV, ['BASE', 'stale']))")
    assert [x[0] for x in w] == ["KPI-Dateien verschiedenen Stands gemischt"]
    assert _js(p, "ovWarnings(ovPick(OV, ['BASE', 'SHARED']))") == []
    assert _js(p, "ovWarnings(ovPick(OV, ['stale']))") == []


def test_page_tags_runs_with_an_old_kpi_file():
    import render_overview
    assert "KPI alt" in render_overview.UI_JS and "oldKpi" in render_overview.UI_JS
