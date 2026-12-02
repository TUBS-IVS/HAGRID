"""Probes for tools/compare_dashboard.py (normalised legacy-dashboard comparison).

The synthetic pages mimic the layout DashboardGenerator writes: a header line with one
generation timestamp, a KPI line and the six map-data arrays as `var NAME=<json>;` lines.
"""
import importlib.util
import json
import random
from pathlib import Path

_spec = importlib.util.spec_from_file_location(
    "cdb", Path(__file__).resolve().parents[1] / "compare_dashboard.py")
cdb = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(cdb)

RUN = "BASECASE_13052025_160v2"


def _feature(geom, **props):
    return {"type": "Feature", "properties": props, "geometry": geom}


def _fc(features):
    return {"type": "FeatureCollection", "features": features}


def _heat(n, top="1.000", tail_weight="0.015", tail_count=0):
    """n heat points [lat,lon,w]: descending weights, the last `tail_count` share `tail_weight`."""
    pts = []
    for i in range(n - tail_count):
        w = top if i == 0 else "%.3f" % max(0.020, 0.999 - i * 0.0001)
        pts.append("[%.6f,%.6f,%s]" % (52.0 + i * 1e-5, 9.0 + i * 1e-5, w))
    for j in range(tail_count):
        pts.append("[%.6f,%.6f,%s]" % (53.0 + j * 1e-5, 10.0 + j * 1e-5, tail_weight))
    return pts


def _page(ts="2026-12-02 09:39", run=RUN, kpi_parcels=4711, tours=None, stops=None,
          heat_all=None, heat_lmd=None, heat_sup=None, link_vol=None, extra_ts=False):
    tours = tours if tours is not None else [
        _feature({"type": "LineString", "coordinates": [[9.1, 52.1], [9.2, 52.2]]},
                 vid="v%d" % i, provider="LSP A", km=12.5 + i) for i in range(4)]
    stops = stops if stops is not None else [
        _feature({"type": "Point", "coordinates": [9.0 + i / 100, 52.0]},
                 vid="v%d" % (i % 4), idx=i // 4, link="l%d" % i, demand=1) for i in range(12)]
    link_vol = link_vol if link_vol is not None else [
        _feature({"type": "LineString", "coordinates": [[9.0, 52.0], [9.01, 52.01]]},
                 total=t, delivery=t - 2, supply=2, cap=600) for t in (182, 40, 40, 7)]
    heat_all = heat_all if heat_all is not None else _heat(6)
    heat_lmd = heat_lmd if heat_lmd is not None else _heat(5)
    heat_sup = heat_sup if heat_sup is not None else _heat(3)

    def fc(feats):
        return json.dumps(_fc(feats), separators=(",", ":"))

    def arr(items):
        return "[" + ",".join(items) + "]"

    lines = [
        "<!DOCTYPE html><html><head><title>HAGRID Dashboard</title></head><body>",
        "<div class=\"hdr\">Run: %s &nbsp;|&nbsp; %s</div>" % (run, ts),
        "<div class=\"kpi\">Parcels delivered: %d</div>" % kpi_parcels,
    ]
    if extra_ts:
        lines.append("<div class=\"foot\">Generated %s</div>"
                     % (extra_ts if isinstance(extra_ts, str) else "2026-12-02 09:41"))
    lines += [
        "<script>",
        "// === DATA ===",
        "var KPI=  {\"parcels\":%d};" % kpi_parcels,
        "var TOURS=%s;" % fc(tours),
        "var STOPS=%s;" % fc(stops),
        "var HEAT_ALL=%s;" % arr(heat_all),
        "var HEAT_LMD=%s;" % arr(heat_lmd),
        "var HEAT_SUP=%s;" % arr(heat_sup),
        "var LINK_VOL=%s;" % fc(link_vol),
        "</script></body></html>",
    ]
    return "\n".join(lines) + "\n"


def _run(tmp_path, capsys, a_text, b_text, *extra):
    fa, fb = tmp_path / "a.html", tmp_path / "b.html"
    fa.write_text(a_text, encoding="utf-8", newline="")
    fb.write_text(b_text, encoding="utf-8", newline="")
    rc = cdb.main([str(fa), str(fb), *extra])
    return rc, capsys.readouterr().out


def test_equal_pages_with_different_timestamp(tmp_path, capsys):
    rc, out = _run(tmp_path, capsys, _page(ts="2026-12-02 09:39"), _page(ts="2026-12-02 09:50"))
    assert rc == 0 and "NORMALIZED EQUAL" in out and "RAW DIFFERENT" in out


def test_file_against_itself(tmp_path, capsys):
    fa = tmp_path / "a.html"
    fa.write_text(_page(), encoding="utf-8", newline="")
    rc = cdb.main([str(fa), str(fa)])
    out = capsys.readouterr().out
    assert rc == 0 and "NORMALIZED EQUAL" in out and "RAW EQUAL" in out


def test_stops_permuted_is_equal(tmp_path, capsys):
    base = _page()
    stops = [
        _feature({"type": "Point", "coordinates": [9.0 + i / 100, 52.0]},
                 vid="v%d" % (i % 4), idx=i // 4, link="l%d" % i, demand=1) for i in range(12)]
    random.Random(7).shuffle(stops)
    rc, out = _run(tmp_path, capsys, base, _page(stops=stops))
    assert rc == 0 and "NORMALIZED EQUAL" in out and "RAW DIFFERENT" in out


def test_all_six_arrays_permuted_is_equal(tmp_path, capsys):
    rnd = random.Random(11)
    base = _page()
    tours = [_feature({"type": "LineString", "coordinates": [[9.1, 52.1], [9.2, 52.2]]},
                      vid="v%d" % i, provider="LSP A", km=12.5 + i) for i in range(4)]
    stops = [_feature({"type": "Point", "coordinates": [9.0 + i / 100, 52.0]},
                      vid="v%d" % (i % 4), idx=i // 4, link="l%d" % i, demand=1) for i in range(12)]
    lv = [_feature({"type": "LineString", "coordinates": [[9.0, 52.0], [9.01, 52.01]]},
                   total=t, delivery=t - 2, supply=2, cap=600) for t in (182, 40, 40, 7)]
    ha, hl, hs = _heat(6), _heat(5), _heat(3)
    for x in (tours, stops, lv, ha, hl, hs):
        rnd.shuffle(x)
    rc, out = _run(tmp_path, capsys, base, _page(tours=tours, stops=stops, link_vol=lv,
                                                 heat_all=ha, heat_lmd=hl, heat_sup=hs))
    assert rc == 0 and "NORMALIZED EQUAL" in out


def test_link_vol_total_changed_is_different(tmp_path, capsys):
    lv = [_feature({"type": "LineString", "coordinates": [[9.0, 52.0], [9.01, 52.01]]},
                   total=t, delivery=t - 2, supply=2, cap=600) for t in (183, 40, 40, 7)]
    lv[0]["properties"]["delivery"] = 180  # only `total` moves 182 -> 183
    rc, out = _run(tmp_path, capsys, _page(), _page(link_vol=lv))
    assert rc == 1 and "DIFFERENT" in out and "LINK_VOL" in out


def test_duplicate_element_multiplicity_is_different(tmp_path, capsys):
    # same SET of LINK_VOL features, but one feature occurs twice in B and once in A
    def lv(totals):
        return [_feature({"type": "LineString", "coordinates": [[9.0, 52.0], [9.01, 52.01]]},
                         total=t, delivery=t - 2, supply=2, cap=600) for t in totals]
    rc, out = _run(tmp_path, capsys, _page(link_vol=lv((182, 40, 7))),
                   _page(link_vol=lv((182, 40, 40, 7))))
    assert rc == 1 and "DIFFERENT" in out and "LINK_VOL" in out


def test_heat_cut_non_tie_element_changed_is_different(tmp_path, capsys):
    # 5000 entries with a tie class at the cut; an element ABOVE the minimal weight moves
    a_pts = _heat(5000, tail_count=300)
    b_pts = list(a_pts)
    assert not b_pts[100].endswith(",0.015]")
    b_pts[100] = "[60.000000,20.000000,%s]" % a_pts[100].rsplit(",", 1)[1][:-1]
    rc, out = _run(tmp_path, capsys, _page(heat_all=a_pts), _page(heat_all=b_pts))
    assert rc == 1 and "DIFFERENT" in out and "HEAT_ALL" in out


def test_heat_all_top_weight_changed_is_different(tmp_path, capsys):
    rc, out = _run(tmp_path, capsys, _page(), _page(heat_all=_heat(6, top="0.999")))
    assert rc == 1 and "DIFFERENT" in out and "HEAT_ALL" in out


def test_one_digit_in_kpi_line_is_different(tmp_path, capsys):
    a = _page()
    b = a.replace("Parcels delivered: 4711", "Parcels delivered: 4712")
    assert a != b
    rc, out = _run(tmp_path, capsys, a, b)
    assert rc == 1 and "DIFFERENT" in out and "4712" in out


def test_additional_timestamp_is_different(tmp_path, capsys):
    rc, out = _run(tmp_path, capsys, _page(), _page(extra_ts=True))
    assert rc == 1 and "DIFFERENT" in out


def test_only_first_timestamp_is_released(tmp_path, capsys):
    # both pages carry a second timestamp; it differs and must not be normalised away
    rc, out = _run(tmp_path, capsys, _page(extra_ts="2026-12-02 09:41"),
                   _page(extra_ts="2026-12-02 09:42"))
    assert rc == 1 and "DIFFERENT" in out and "09:42" in out


def test_heat_cut_tie_class_weight_changed_is_different(tmp_path, capsys):
    a_pts = _heat(5000, tail_count=300, tail_weight="0.015")
    b_pts = _heat(5000, tail_count=300, tail_weight="0.014")
    rc, out = _run(tmp_path, capsys, _page(heat_all=a_pts), _page(heat_all=b_pts))
    assert rc == 1 and "HEAT_ALL" in out


def test_heat_cut_at_5000_with_swapped_tie_class_is_equal(tmp_path, capsys):
    # 5000 entries, 300 of them share the minimal weight; B keeps other members of that class
    a_pts = _heat(5000, tail_count=300)
    b_pts = a_pts[:4700] + ["[%.6f,%.6f,0.015]" % (54.0 + j * 1e-5, 11.0 + j * 1e-5)
                            for j in range(300)]
    rc, out = _run(tmp_path, capsys, _page(heat_all=a_pts, heat_lmd=a_pts),
                   _page(heat_all=b_pts, heat_lmd=b_pts))
    assert rc == 0 and "NORMALIZED EQUAL" in out


def test_heat_cut_tie_class_count_changed_is_different(tmp_path, capsys):
    a_pts = _heat(5000, tail_count=300)
    b_pts = _heat(5000, tail_count=301)
    rc, out = _run(tmp_path, capsys, _page(heat_all=a_pts), _page(heat_all=b_pts))
    assert rc == 1 and "HEAT_ALL" in out


def test_heat_below_5000_swapped_tie_class_is_different(tmp_path, capsys):
    # the tie-class rule applies only to a cut list (exactly 5000 entries)
    a_pts = _heat(4999, tail_count=300)
    b_pts = a_pts[:4699] + ["[%.6f,%.6f,0.015]" % (54.0 + j * 1e-5, 11.0 + j * 1e-5)
                            for j in range(300)]
    rc, out = _run(tmp_path, capsys, _page(heat_all=a_pts), _page(heat_all=b_pts))
    assert rc == 1 and "HEAT_ALL" in out


def test_heat_sup_is_never_tie_reduced(tmp_path, capsys):
    a_pts = _heat(5000, tail_count=300)
    b_pts = a_pts[:4700] + ["[%.6f,%.6f,0.015]" % (54.0 + j * 1e-5, 11.0 + j * 1e-5)
                            for j in range(300)]
    rc, out = _run(tmp_path, capsys, _page(heat_sup=a_pts), _page(heat_sup=b_pts))
    assert rc == 1 and "HEAT_SUP" in out


def test_number_text_is_kept(tmp_path, capsys):
    # 1.000 and 1.0 are the same float but different generator output
    a = _page()
    b = a.replace("[52.000000,9.000000,1.000]", "[52.000000,9.000000,1.0]")
    assert a != b
    rc, out = _run(tmp_path, capsys, a, b)
    assert rc == 1 and "DIFFERENT" in out


def test_run_id_only_with_flags(tmp_path, capsys):
    a, b = _page(run=RUN), _page(run="BASECASE_13052025_999v9")
    rc, out = _run(tmp_path, capsys, a, b)
    assert rc == 1 and "DIFFERENT" in out
    rc, out = _run(tmp_path, capsys, a, b, "--run-id-a", RUN, "--run-id-b", "BASECASE_13052025_999v9")
    assert rc == 0 and "NORMALIZED EQUAL" in out


def test_missing_array_is_an_error(tmp_path, capsys):
    a = _page()
    b = "\n".join(l for l in a.split("\n") if not l.startswith("var HEAT_SUP="))
    rc, out = _run(tmp_path, capsys, a, b)
    assert rc == 2 and "HEAT_SUP" in out


def test_missing_input_file_exits_2(tmp_path, capsys):
    fa = tmp_path / "a.html"
    fa.write_text(_page(), encoding="utf-8", newline="")
    rc = cdb.main([str(fa), str(tmp_path / "missing.html")])
    out = capsys.readouterr().out
    assert rc == 2 and "ERROR" in out
