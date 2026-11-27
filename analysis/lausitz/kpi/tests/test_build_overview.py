# -*- coding: utf-8 -*-
"""Run overview (build_overview): one page that carries the KPI values of every run under an
output root, so the comparison is put together in the browser (user 2026-11-26)."""
import json
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import build_overview as bo

_HEAD = "run_id;study_area;scenario;operation_mode;kpi_group;kpi_name;value;unit;source"
_COV = ";coverage;coverage_window"


def _run(root, name, scenario, rows, meta=None, ts=None, config=None, board=True, cov=True):
    """rows: (group, kpi_name, value, unit, source[, coverage, window])."""
    d = Path(root) / name
    a = d / "analysis"
    a.mkdir(parents=True)
    lines = [_HEAD + (_COV if cov else "")]
    for r in rows:
        r = tuple(r) + ("", "")[len(r) - 5:] if len(r) < 7 else tuple(r)
        cells = ["RID", "lausitz_hoyerswerda", scenario, "conventional"] + [str(x) for x in r[:5]]
        if cov:
            cells += [str(r[5]), str(r[6])]
        lines.append(";".join(cells))
    (a / "kpis_long.csv").write_text("\n".join(lines) + "\n", encoding="utf-8")
    if ts is not None:
        (a / "kpi_timeseries.csv").write_text(
            "run_id;series;hour;value;unit\n"
            + "".join("RID;%s;%d;%s;x\n" % t for t in ts), encoding="utf-8")
    if board:
        (a / "kpi_dashboard.html").write_text("<p>board</p>", encoding="utf-8")
    if meta is not None:
        (d / "run_metadata.json").write_text(json.dumps(meta), encoding="utf-8")
    if config is not None:
        (d / "RID.output_config.xml").write_text(
            '<config><module name="m">'
            + "".join('<param name="%s" value="%s" />' % kv for kv in config)
            + "</module></config>", encoding="utf-8")
    return d


def _meta(name, scenario, tag, **extra):
    m = {"run_id": name.split("_iter")[0], "run_dir_name": name, "scenario": scenario,
         "study_area": "lausitz_hoyerswerda", "operation_mode": "conventional", "tag": tag,
         "matsim_iterations": 250, "jsprit_iterations": 100, "fleet_size": 140}
    m.update(extra)
    return m


BASE = "DRT_BASELINE_13052025_v2_L1_base_f120_iter250_jsprit100"
SHARED = "DRT_SHAREDUSE_13052025_v2_L2_1c_f140_iter250_jsprit100"


def test_find_runs_lists_every_run_dir_with_a_kpi_file(tmp_path):
    _run(tmp_path, SHARED, "DRT_SHAREDUSE", [])
    _run(tmp_path, BASE, "DRT_BASELINE", [])
    (tmp_path / "logs").mkdir()
    (tmp_path / "DRT_MODULAR_13052025_x_iter250_jsprit100").mkdir()      # no analysis yet
    assert [p.name for p in bo.find_runs(tmp_path)] == [BASE, SHARED]


def test_run_entry_identifies_the_run(tmp_path):
    d = _run(tmp_path, SHARED, "DRT_SHAREDUSE", [("passenger", "drt_rides", 4000.0, "trips", "s")],
             meta=_meta(SHARED, "DRT_SHAREDUSE", "v2_L2_1c_f140", matsim_seed=1337,
                        created="2026-11-20T04:05:43.5595437", code_commit="d76d766"))
    keys = bo.Keys()
    e = bo.run_entry(d, tmp_path, keys)
    assert e["id"] == SHARED
    assert e["label"] == "v2_L2_1c_f140"
    assert e["scenario"] == "DRT_SHAREDUSE" and e["slot"] == 1
    assert e["date"] == "2026-11-20"
    assert e["fleet"] == 140 and e["seed"] == 1337 and e["iterations"] == 250
    assert e["model"] == "v2" and e["v1"] is False and e["drtOff"] is False
    assert e["href"] == SHARED + "/analysis/kpi_dashboard.html"


def test_run_entry_without_metadata_falls_back_to_the_dir_name_and_the_file_date(tmp_path):
    d = _run(tmp_path, "DRT_BASELINE_13052025_b120rgs_iter250_jsprit100", "DRT_BASELINE",
             [("passenger", "drt_rides", 1.0, "trips", "s")], board=False)
    os.utime(d / "analysis" / "kpis_long.csv", (1764000000, 1764000000))   # 2025-11-24 UTC
    e = bo.run_entry(d, tmp_path, bo.Keys())
    assert e["label"] == "b120rgs"
    assert e["date"].startswith("2025-11-2")
    assert e["fleet"] is None and e["seed"] is None
    assert e["model"] == "v1" and e["v1"] is True
    assert e["href"] is None            # no board next to the KPI file: no dead link


def test_model_is_read_from_the_run_metadata_not_from_the_board(tmp_path):
    """A Lausitz run is v1 when its run_metadata.json has no code_commit (build_kpis.
    is_v1_model). The board's own `model_v1` row exists only on boards built since C11, so
    it cannot be the source: most v1 boards predate it. Hannover runs are neither."""
    v1 = _run(tmp_path, BASE, "DRT_BASELINE", [], meta=_meta(BASE, "DRT_BASELINE", "old"))
    han = _run(tmp_path, "BASECASE_13052025_170v2_iter100_jsprit100", "BASECASE", [],
               meta=dict(_meta("BASECASE_13052025_170v2_iter100_jsprit100", "BASECASE", "170v2"),
                         study_area="hannover"))
    assert bo.run_entry(v1, tmp_path, bo.Keys())["model"] == "v1"
    e = bo.run_entry(han, tmp_path, bo.Keys())
    assert e["model"] == "" and e["v1"] is False


def test_run_entry_codes_the_kpi_rows_against_one_shared_key_list(tmp_path):
    rows = [("passenger", "drt_rides", 4000.5, "trips", "s", "plateau", "226-250"),
            ("passenger", "wait_median", "nan", "s", "s", "final_iteration", "250")]
    a = _run(tmp_path, BASE, "DRT_BASELINE", rows)
    b = _run(tmp_path, SHARED, "DRT_SHAREDUSE", [rows[1], ("freight", "parcels", 6037, "", "s")])
    keys = bo.Keys()
    ea, eb = bo.run_entry(a, tmp_path, keys), bo.run_entry(b, tmp_path, keys)
    assert keys.items == [["passenger", "drt_rides", "trips"], ["passenger", "wait_median", "s"],
                          ["freight", "parcels", ""]]
    # [key index, value, coverage, coverage label]; nan is null, never a JSON NaN
    assert ea["k"] == [[0, 4000.5, "plateau", "Plateau It. 226-250"],
                       [1, None, "final_iteration", "Iteration 250"]]
    assert eb["k"] == [[1, None, "final_iteration", "Iteration 250"], [2, 6037.0, "", ""]]
    json.dumps([ea, eb], allow_nan=False)


def test_run_entry_reads_a_kpi_file_written_before_the_coverage_columns(tmp_path):
    d = _run(tmp_path, BASE, "DRT_BASELINE", [("passenger", "drt_rides", 4000.0, "trips", "s")],
             cov=False)
    assert bo.run_entry(d, tmp_path, bo.Keys())["k"] == [[0, 4000.0, "", ""]]


def test_drt_off_control_run_is_labelled_and_gets_its_own_colour(tmp_path):
    d = _run(tmp_path, BASE, "DRT_BASELINE", [("meta", "drt_off_control", 1, "flag", "C9")],
             meta=_meta(BASE, "DRT_BASELINE", "v2_drtoff"))
    e = bo.run_entry(d, tmp_path, bo.Keys())
    assert e["drtOff"] is True and e["slot"] == 7
    assert e["label"] == "v2_drtoff (ohne DRT)"


def test_an_unknown_scenario_gets_one_fixed_colour_not_a_rank(tmp_path):
    d = _run(tmp_path, "BASECASE_13052025_170v2_iter100_jsprit100", "BASECASE", [])
    assert bo.run_entry(d, tmp_path, bo.Keys())["slot"] == 4


def test_run_entry_carries_only_the_compared_hourly_series(tmp_path):
    d = _run(tmp_path, BASE, "DRT_BASELINE", [],
             ts=[("drt_rides", 7, "120.0"), ("drt_rides", 8, "300.5"),
                 ("drt_wait_mean", 7, "250.0"), ("mode_car_departures", 7, "9000")])
    e = bo.run_entry(d, tmp_path, bo.Keys())
    assert e["ts"] == {"drt_rides": [[7, 120.0], [8, 300.5]], "drt_wait_mean": [[7, 250.0]]}


def test_run_entry_carries_the_meta_rows_as_notes(tmp_path):
    d = _run(tmp_path, BASE, "DRT_BASELINE",
             [("meta", "parcel_contaminated_kpis", 3, "count", "see <METHODS-LOG>"),
              ("passenger", "drt_rides", 1.0, "trips", "s")])
    e = bo.run_entry(d, tmp_path, bo.Keys())
    assert e["notes"] == [["parcel_contaminated_kpis", "3.0", "count", "see <METHODS-LOG>"]]


def test_payload_keeps_only_the_config_parameters_that_differ_somewhere(tmp_path):
    _run(tmp_path, BASE, "DRT_BASELINE", [],
         config=[("threads", "12"), ("fleet", "120"), ("outputDirectory", "a")])
    _run(tmp_path, SHARED, "DRT_SHAREDUSE", [],
         config=[("threads", "12"), ("fleet", "140"), ("chi", "900")])
    _run(tmp_path, "LMD_BASELINE_13052025_x_iter0_jsprit1", "LMD_BASELINE", [])   # no config
    p = bo.payload(tmp_path)
    assert p["cfgCommon"] == 1                           # m/threads, identical everywhere
    assert sorted(p["cfgKeys"]) == ["m/chi", "m/fleet", "m/outputDirectory"]
    by = {r["id"]: r for r in p["runs"]}

    def val(run, key):
        i = by[run]["cfg"][p["cfgKeys"].index(key)]
        return None if i < 0 else p["cfgVals"][i]

    assert val(BASE, "m/fleet") == "120" and val(SHARED, "m/fleet") == "140"
    assert val(BASE, "m/chi") is None and val(SHARED, "m/chi") == "900"
    assert by["LMD_BASELINE_13052025_x_iter0_jsprit1"]["cfg"] is None


def test_payload_names_the_headline_kpis_and_survives_a_broken_run(tmp_path, capsys):
    _run(tmp_path, BASE, "DRT_BASELINE", [("passenger", "drt_rides", 4000.0, "trips", "s")])
    bad = tmp_path / "DRT_MODULAR_13052025_broken_iter250_jsprit100" / "analysis"
    bad.mkdir(parents=True)
    (bad / "kpis_long.csv").write_text("not;a;kpi;file\n1;2;3;4\n", encoding="utf-8")
    p = bo.payload(tmp_path)
    assert [r["id"] for r in p["runs"]] == [BASE]
    assert [s["id"] for s in p["skipped"]] == ["DRT_MODULAR_13052025_broken_iter250_jsprit100"]
    assert "skipped" in capsys.readouterr().out
    assert ["drt_rides", "DRT-Fahrten", 1.0, ""] in p["headline"]
    assert ["drt_rides", "DRT-Fahrten je Stunde"] in p["series"]
    json.dumps(p, allow_nan=False)


def test_build_overview_writes_one_page_into_the_output_root(tmp_path):
    _run(tmp_path, BASE, "DRT_BASELINE", [("passenger", "drt_rides", 4000.0, "trips", "s")],
         meta=_meta(BASE, "DRT_BASELINE", "v2_L1_base_f120"))
    out = bo.build_overview(tmp_path)
    assert out == tmp_path / "kpi_overview.html"
    html = out.read_text(encoding="utf-8")
    assert "v2_L1_base_f120" in html and "<title>HAGRID-Läufe: Übersicht und Vergleich</title>" in html


# Review 2026-11-27 (I3) -------------------------------------------------------------------------

def test_run_entry_says_when_the_kpi_file_predates_the_basis_columns(tmp_path):
    """A kpis_long.csv without coverage columns was written before the plateau / final
    iteration basis existed (and before several KPI redefinitions). The overview never
    rebuilds a board, so it has to mark such a file."""
    old = _run(tmp_path, BASE, "DRT_BASELINE", [("passenger", "drt_rides", 1.0, "trips", "s")],
               cov=False)
    new = _run(tmp_path, SHARED, "DRT_SHAREDUSE",
               [("passenger", "drt_rides", 1.0, "trips", "s", "final_iteration", "250")], cov=True)
    assert bo.run_entry(old, tmp_path, bo.Keys())["oldKpi"] is True
    assert bo.run_entry(new, tmp_path, bo.Keys())["oldKpi"] is False
