# -*- coding: utf-8 -*-
"""Map of the capsule tours of a Kapsel-Tausch (1d) run and the tour duration rule on its tab."""
import sys
import types
from pathlib import Path

import pandas as pd
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import build_kpis  # noqa: E402
import geometry  # noqa: E402
import maps  # noqa: E402
import modular_tours  # noqa: E402
import render  # noqa: E402
import render_maps  # noqa: E402
import render_modular  # noqa: E402


def _tour(t, phase, tour, veh, parcels=0):
    return ('<event time="%.1f" type="modularTour" tourId="%s" phase="%s" vehicle="%s" '
            'parcels="%d" deadheadMeters="0.0" serviceMeters="0.0" plannedDurationS="0.0" '
            'routedDurationS="0.0"  />' % (t, tour, phase, veh, parcels))


def _stop_start(t, veh, link):
    return ('<event time="%.1f" type="dvrpTaskStarted" person="%s" link="%s" dvrpVehicle="%s" '
            'taskType="MODULAR_FREIGHT_STOP" taskIndex="3" dvrpMode="drt"  />' % (t, veh, link, veh))


#: One tour on drt_1: dispatched 07:00, capsule aboard 07:15, two stops, back 08:20.
LINES = [
    _tour(25200, "DISPATCHED", "hoy_nord_t0", "drt_1", 30),
    _tour(26100, "SWAP_DONE", "hoy_nord_t0", "drt_1"),
    _stop_start(26400, "drt_1", "k2"),
    _tour(26520, "STOP_SERVED", "hoy_nord_t0", "drt_1", 10),
    _stop_start(28700, "drt_1", "k3"),
    _tour(28900, "STOP_SERVED", "hoy_nord_t0", "drt_1", 20),
    _tour(30000, "SWAP_DONE", "hoy_nord_t0", "drt_1"),
    _tour(30000, "COMPLETED", "hoy_nord_t0", "drt_1"),
]


def _tours(tmp_path, lines=LINES):
    f = tmp_path / "X.drt_events_filtered.txt"
    f.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return modular_tours.read_tours(f)


def _link_geo(n=6):
    """Links k0..k5 in a row, 500 m each, heading east from Hoyerswerda."""
    out = {}
    for i in range(n):
        fx, tx, y = 460000.0 + 500.0 * i, 460000.0 + 500.0 * (i + 1), 5700000.0
        flon, flat = geometry.TF.transform(fx, y)
        tlon, tlat = geometry.TF.transform(tx, y)
        out["k%d" % i] = geometry.LinkGeo(round(flon, 5), round(flat, 5), round(tlon, 5),
                                           round(tlat, 5), 500.0)
    return out


#: drt_1 enters k0 before the tour (passenger work), k1 on the approach, k2 and k3 while
#: delivering, k4 on the way back and k5 after the tour.
PATH_TS = {"drt_1": [("k0", 1, 0, 25000.0), ("k1", 0, 0, 25300.0), ("k2", 0, 0, 26200.0),
                     ("k3", 0, 0, 28600.0), ("k4", 0, 0, 29500.0), ("k5", 1, 0, 30500.0)]}


# ------------------------------------------------------------------ tours carry their stops

def test_every_served_stop_keeps_its_link_and_start(tmp_path):
    tour = _tours(tmp_path)[0]
    assert tour["stop_points"] == [
        {"link": "k2", "start_s": 26400.0, "served_s": 26520.0, "parcels": 10},
        {"link": "k3", "start_s": 28700.0, "served_s": 28900.0, "parcels": 20}]
    assert tour["stop_hours"] == [(7, 10), (7, 20)]            # unchanged


def test_a_served_stop_without_a_recorded_start_has_no_link(tmp_path):
    tour = _tours(tmp_path, [ln for ln in LINES if "dvrpTaskStarted" not in ln])[0]
    assert tour["stop_points"][0] == {"link": None, "start_s": None, "served_s": 26520.0,
                                      "parcels": 10}


# ------------------------------------------------------------------ map data

def test_the_tour_path_is_cut_into_approach_delivery_and_return(tmp_path):
    md = maps.build_modular(_tours(tmp_path), PATH_TS, _link_geo())
    (tour,) = md["tours"]
    assert (tour["id"], tour["district"], tour["veh"]) == ("hoy_nord_t0", "hoy_nord", "drt_1")
    assert (tour["t0"], tour["t1"], tour["parcels"]) == (25200.0, 30000.0, 30)
    geo = _link_geo()

    def span(section):
        lons = [p[1] for run in tour["segs"][section] for p in run]
        return pytest.approx((min(lons), max(lons)), abs=1e-5)

    # approach = k1 only (k0 was entered before the dispatch), return = k4 only (k5 after);
    # the links lie in one line, so each section is one straight run from its first to its last
    assert span("approach") == (geo["k1"].flon, geo["k1"].tlon)
    assert span("delivery") == (geo["k2"].flon, geo["k3"].tlon)
    assert span("return") == (geo["k4"].flon, geo["k4"].tlon)


def test_stops_sit_on_their_link_in_serving_order(tmp_path):
    md = maps.build_modular(_tours(tmp_path), PATH_TS, _link_geo())
    stops = md["tours"][0]["stops"]
    assert [(s["n"], s["p"], s["t"]) for s in stops] == [(1, 10, 26400.0), (2, 20, 28700.0)]
    geo = _link_geo()
    assert stops[0]["lon"] == pytest.approx((geo["k2"].flon + geo["k2"].tlon) / 2, abs=1e-5)
    assert stops[0]["lat"] == pytest.approx((geo["k2"].flat + geo["k2"].tlat) / 2, abs=1e-5)


def test_a_stop_on_an_unknown_link_is_counted_but_not_drawn(tmp_path):
    geo = _link_geo()
    del geo["k3"]
    md = maps.build_modular(_tours(tmp_path), PATH_TS, geo)
    tour = md["tours"][0]
    assert [s["n"] for s in tour["stops"]] == [1]
    assert tour["stops_missing"] == 1


def test_a_tour_that_never_came_back_is_drawn_to_the_end_of_its_path(tmp_path):
    md = maps.build_modular(_tours(tmp_path, LINES[:6]), PATH_TS, _link_geo())
    tour = md["tours"][0]
    assert tour["t1"] is None
    assert tour["segs"]["return"]                               # k4, k5 after the last stop
    assert maps.build_modular([], PATH_TS, _link_geo()) == {}


def test_build_map_data_adds_the_capsule_tours_only_when_given(tmp_path):
    md = maps.build_map_data(tmp_path, "X", veh_path_ts=PATH_TS, link_geo=_link_geo(),
                             capsule_tours=_tours(tmp_path))
    assert [t["id"] for t in md["modular"]["tours"]] == ["hoy_nord_t0"]
    assert "modular" not in maps.build_map_data(tmp_path, "X", veh_path_ts=PATH_TS,
                                                link_geo=_link_geo())


# ------------------------------------------------------------------ map block

def _map_data(tmp_path):
    return {"center": [51.44, 14.24], "drt": {"vehicles": {}}, "lmd": {},
            "modular": maps.build_modular(_tours(tmp_path), PATH_TS, _link_geo())}


def test_the_block_offers_depots_and_tours_and_names_the_three_sections(tmp_path):
    block = render_maps.build_blocks(_map_data(tmp_path), "m0")["modular"]
    assert 'id="map_mod_m0"' in block["html"]
    assert '<select id="mod_depot_m0">' in block["html"] and '<option value="hoy_nord">' in block["html"]
    assert '<select id="mod_tour_m0">' in block["html"] and '<option value="hoy_nord_t0">' in block["html"]
    for label in ("Anfahrt", "Zustellung", "Rückfahrt"):
        assert label in block["html"]
    assert "L.map('map_mod_m0'" in block["js"] and "MAP_DATA_m0" in block["js"]
    assert "__UID__" not in block["js"] and "__TILE__" not in block["js"]


def test_a_run_without_capsule_tours_has_no_block():
    blocks = render_maps.build_blocks({"center": [51.44, 14.24], "drt": {}, "lmd": {}}, "m0")
    assert "modular" not in blocks


def _run(scenario):
    kpis = pd.DataFrame([{"kpi_group": "freight", "kpi_name": "delivery_rate", "value": 1.0,
                          "unit": "share", "source": "x", "scenario": scenario}])
    empty = pd.DataFrame()
    return render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=empty, vehicles=empty)


def test_the_kapsel_tausch_tab_shows_the_capsule_map_and_no_van_map():
    maps_ = {"lmd": {"html": "<div>VANMAP</div>", "js": "/*van*/"},
             "modular": {"html": "<div>CAPSULEMAP</div>", "js": "/*capsule*/"}, "head": ""}
    page = render.render_run_page(_run("DRT_MODULAR"), "t", maps=maps_)
    assert "CAPSULEMAP" in page and "/*capsule*/" in page
    assert "VANMAP" not in page
    page = render.render_run_page(_run("DRT_BASELINE"), "t", maps=maps_)
    assert "VANMAP" in page and "CAPSULEMAP" not in page
    page = render.render_run_page(_run("DRT_SHAREDUSE"), "t", maps=maps_)
    assert "VANMAP" not in page and "CAPSULEMAP" not in page


# ------------------------------------------------------------------ tour duration rule

def _meta(raw, scenario="DRT_MODULAR"):
    return types.SimpleNamespace(drt_off=False, fleet_size=130, raw=raw, scenario=scenario,
                                 study_area="lausitz_hoyerswerda")


def _rows(raw, scenario="DRT_MODULAR"):
    return {r["kpi_name"]: r for r in build_kpis._run_provenance_rows(_meta(raw, scenario))}


def test_a_1d_run_says_which_tour_duration_rule_planned_its_tours():
    rows = _rows({"code_commit": "x", "max_tour_duration_s": 10800, "tour_fold_ceiling_s": 14400,
                  "tour_fold_budget_s": 3600})
    assert rows["tour_duration_target_s"]["value"] == 10800
    assert rows["tour_fold_ceiling_s"]["value"] == 14400
    assert rows["tour_duration_target_s"]["kpi_group"] == "meta"
    # folding off is a statement (0), a run from before the key cannot say (no row)
    assert _rows({"code_commit": "x", "max_tour_duration_s": 10800,
                  "tour_fold_ceiling_s": 0})["tour_fold_ceiling_s"]["value"] == 0
    assert "tour_fold_ceiling_s" not in _rows({"code_commit": "x", "max_tour_duration_s": 10800})
    assert "tour_duration_target_s" not in _rows({"code_commit": "x", "max_tour_duration_s": 12600},
                                                 scenario="DRT_SHAREDUSE")


def _tab(pairs):
    kpis = pd.DataFrame([{"kpi_group": "meta", "kpi_name": n, "value": v, "unit": "s",
                          "source": "x", "scenario": "DRT_MODULAR"} for n, v in pairs])
    empty = pd.DataFrame()
    data = render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=empty, vehicles=empty)
    return render_modular.build_tab(data, "s")[0]


def test_the_tab_shows_the_rule_as_a_tile():
    html = _tab([("tour_duration_target_s", 10800), ("tour_fold_ceiling_s", 14400)])
    assert '<div class="v">3,0 h</div><div class="l">Tourdauer im Plan</div>' in html
    assert "Ziel; gefaltet bis 4,0 h" in html
    html = _tab([("tour_duration_target_s", 10800), ("tour_fold_ceiling_s", 0)])
    assert "harte Grenze, kein Falten" in html
    html = _tab([("tour_duration_target_s", 10800)])
    assert '<div class="v">3,0 h</div><div class="l">Tourdauer im Plan</div>' in html
    # a run from before the folding key: the tile makes no statement about folding
    assert '<div class="l">Tourdauer im Plan</div><div class="s"></div>' in html
    assert "Tourdauer im Plan" not in _tab([("delivery_rate", 1.0)])
