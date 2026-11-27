# tests/test_render_drt.py
import json
import sys
from pathlib import Path
import pandas as pd
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import render, render_drt


def _data(rows):
    kpis = pd.DataFrame(rows)
    empty = pd.DataFrame()
    return render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=empty, vehicles=empty)


def _data_ts(ts):
    """Like `_data` but with a caller-supplied `ts` (timeseries) frame and
    empty (column-less) kpis -- for hourly-chart-only fixtures."""
    kpis = pd.DataFrame(columns=["kpi_group", "kpi_name", "value", "unit", "source"])
    empty = pd.DataFrame()
    return render.RunData(kpis=kpis, ts=ts, provider=empty, iterations=empty,
                          distributions=empty, vehicles=empty)


def _cfg_from_line(line):
    """Recover the JSON `cfg` dict from one `mk(id, resolveColors(cfg));`
    line (the fixed shape emitted by render.chart_js)."""
    marker = "resolveColors("
    start = line.index(marker) + len(marker)
    assert line.endswith("));")
    return json.loads(line[start:-3])


def test_tiles_full_set():
    rows = [{"kpi_group": "passenger", "kpi_name": n, "value": v, "unit": "", "source": ""}
            for n, v in [("drt_rides", 9171), ("wait_median", 600), ("wait_p95", 1173),
                         ("detour_factor", 1.43), ("pooling_rate", 0.25)]]
    rows.append({"kpi_group": "system", "kpi_name": "drt_vehicles", "value": 250,
                 "unit": "vehicles", "source": ""})
    html, js = render_drt.build_tab(_data(rows), uid="drt")
    assert "9.171" in html            # German-formatted rides tile
    assert "Umwegfaktor" in html and "1,43" in html
    assert 'title="' in html          # tooltips present


def test_events_only_tiles_skip_gracefully():
    html, js = render_drt.build_tab(_data([{"kpi_group": "passenger", "kpi_name": "drt_rides",
                                            "value": 10, "unit": "", "source": ""}]), uid="drt")
    assert "Service-Zeit" not in html   # no service_ratio_* rows -> tiles absent


def test_map_block_inserted():
    html, js = render_drt.build_tab(_data([{"kpi_group": "passenger", "kpi_name": "drt_rides",
                                            "value": 10, "unit": "", "source": ""}]),
                                    uid="drt", map_block={"html": "<div id='MAPX'></div>", "js": "//mapjs"})
    assert "MAPX" in html and "//mapjs" in js


def _full_data():
    kpis = pd.DataFrame([
        {"kpi_group": "passenger", "kpi_name": "drt_rides", "value": 100, "unit": "", "source": ""},
        {"kpi_group": "passenger", "kpi_name": "wait_median", "value": 600, "unit": "s", "source": ""},
        {"kpi_group": "passenger", "kpi_name": "modal_share_drt", "value": 0.1, "unit": "share", "source": ""},
        {"kpi_group": "passenger", "kpi_name": "modal_share_car", "value": 0.5, "unit": "share", "source": ""},
    ])
    ts = pd.DataFrame([
        {"series": "drt_rides", "hour": 8, "value": 12},
        {"series": "drt_rides", "hour": 9, "value": 15},
        {"series": "drt_feeder_trips", "hour": 8, "value": 3},
        {"series": "drt_feeder_trips", "hour": 9, "value": 5},
    ])
    distributions = pd.DataFrame([
        {"series": "drt_wait", "bin_lo": 0, "bin_hi": 60, "value": 40, "unit": "s"},
        {"series": "drt_wait", "bin_lo": 60, "bin_hi": 120, "value": 20, "unit": "s"},
        {"series": "occ_time", "bin_lo": 0, "bin_hi": 0, "value": 0.3, "unit": "share"},
        {"series": "occ_time", "bin_lo": 1, "bin_hi": 1, "value": 0.7, "unit": "share"},
    ])
    iterations = pd.DataFrame([
        {"series": "drt_rides", "iteration": 0, "value": 50},
        {"series": "drt_rides", "iteration": 1, "value": 60},
        {"series": "modal_share_drt", "iteration": 0, "value": 0.08},
        {"series": "modal_share_drt", "iteration": 1, "value": 0.1},
        {"series": "modal_share_car", "iteration": 0, "value": 0.6},   # >=2 series -> legend
        {"series": "modal_share_car", "iteration": 1, "value": 0.55},
    ])
    vehicles = pd.DataFrame([
        {"role": "drt", "vehicle_id": "veh1", "occupied_h": 5.5},
        {"role": "drt", "vehicle_id": "veh2", "occupied_h": 3.2},
    ])
    return render.RunData(kpis=kpis, ts=ts, provider=pd.DataFrame(), iterations=iterations,
                          distributions=distributions, vehicles=vehicles)


def test_charts_full_set():
    data = _full_data()
    html, js = render_drt.build_tab(data, uid="drt")
    assert "mkToggle" in js               # feeder absolute/share toggle
    assert "vlines" in js                 # wait-distribution Median/Ø/P95 markers
    assert "__ramp" in js                 # occupancy-decomposition dataset markers
    assert "c_it_rides_drt" in html       # convergence canvas present
    assert "veh1" in (html + js) and "veh2" in (html + js)  # per-vehicle labels
    # chart 14 (modal shares over iterations) has >=2 series -> legend enabled
    modal_line = next(l for l in js.splitlines() if "c_it_modal_drt" in l)
    assert '"legend": {"display": true}' in modal_line


def test_charts_compact_excludes_distributions_and_convergence():
    data = _full_data()
    html, js = render_drt.build_tab(data, uid="drt", compact=True)
    assert "c_it_" not in html            # no convergence canvases in compact mode
    assert "c_wdist" not in html          # no distribution canvases in compact mode


def test_modal_split_is_donut():
    data = _full_data()
    html, js = render_drt.build_tab(data, uid="drt")
    modal_line = next(l for l in js.splitlines() if "c_modal_drt" in l)
    cfg = _cfg_from_line(modal_line)
    assert cfg["type"] == "doughnut"
    ds = cfg["data"]["datasets"][0]
    assert "__slots" in ds
    # the fixture carries drt 10 % + car 50 %: the hole states the sum of what is
    # drawn, it does not certify an incomplete set as "100 %"
    assert ds["data"] == [10.0, 50.0]
    assert cfg["options"]["plugins"]["centerTotal"]["text"] == "60 %"


def _modal_cfg(shares):
    rows = [{"kpi_group": "system", "kpi_name": n, "value": v, "unit": "share", "source": ""}
            for n, v in shares]
    html, js = render_drt.build_tab(_data(rows), uid="drt")
    return _cfg_from_line(next(l for l in js.splitlines() if "c_modal_drt" in l))


# d1c_f140_c900_i250_s1337 (kpis_long.csv): the pax-only shares under the canonical
# names, the parcel-contaminated modestats shares as *_incl_parcels twins.
_SHAREDUSE_MODAL = [
    ("modal_share_bike_incl_parcels", 0.0400789), ("modal_share_car_incl_parcels", 0.495203),
    ("modal_share_drt_incl_parcels", 0.0672361), ("modal_share_pt_incl_parcels", 0.00510958),
    ("modal_share_ride_incl_parcels", 0.231437), ("modal_share_walk_incl_parcels", 0.160935),
    ("modal_share_car", 0.498722), ("modal_share_ride", 0.233054),
    ("modal_share_walk", 0.161871), ("modal_share_drt", 0.0608573),
    ("modal_share_bike", 0.0403499), ("modal_share_pt", 0.00514589),
]


def test_modal_split_leaves_out_the_incl_parcels_twins():
    """A Shared-Use run carries every mode twice. Drawn together they were twelve
    segments adding up to 200 % under a hole text of "100 %"."""
    cfg = _modal_cfg(_SHAREDUSE_MODAL)
    data = cfg["data"]["datasets"][0]["data"]
    assert len(data) == 6
    assert len(cfg["data"]["labels"]) == 6
    assert len(cfg["data"]["datasets"][0]["__slots"]) == 6
    assert not any("incl_parcels" in str(lab) for lab in cfg["data"]["labels"])
    assert abs(sum(data) - 100.0) < 0.05
    assert data[0] == 49.87                     # the pax-only car share, not 49.52
    assert cfg["options"]["plugins"]["centerTotal"]["text"] == "100 %"


def test_modal_split_hole_shows_a_sum_that_is_not_100():
    cfg = _modal_cfg([("modal_share_car", 0.5), ("modal_share_drt", 0.066),
                      ("modal_share_walk", 0.161)])
    assert cfg["options"]["plugins"]["centerTotal"]["text"] == "72,7 %"


def _wait_marker_x(bins, wait_s):
    kpis = pd.DataFrame([
        {"kpi_group": "passenger", "kpi_name": "wait_median", "value": wait_s, "unit": "s",
         "source": ""}])
    dist = pd.DataFrame([{"series": "drt_wait", "bin_lo": lo, "bin_hi": hi, "value": n,
                          "unit": "s"} for lo, hi, n in bins])
    empty = pd.DataFrame()
    data = render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=dist, vehicles=empty)
    html, js = render_drt.build_tab(data, uid="drt")
    cfg = _cfg_from_line(next(l for l in js.splitlines() if "c_wdist_drt" in l))
    (line,) = cfg["options"]["plugins"]["vlines"]["lines"]
    return cfg["data"]["labels"], line["x"]


def test_wait_marker_sits_in_its_own_bin_when_the_lowest_bin_is_missing():
    """Only populated bins are written, so a histogram need not start at 0. The
    marker used to be placed at minute - 0.5, i.e. as if category i were minute i:
    with [0, 60) missing every marker sat one bar too far right."""
    labels, x = _wait_marker_x([(60, 120, 5), (120, 180, 7), (180, 240, 2)], 150)
    assert labels == ["1-2", "2-3", "3-4"]
    # 150 s is the middle of [120, 180) = the middle of bar 1
    assert x == 1.0
    labels, x = _wait_marker_x([(60, 120, 5), (120, 180, 7), (180, 240, 2)], 60)
    assert x == -0.5                            # left edge of the first bar


def test_wait_marker_on_a_gap_free_histogram_is_minute_minus_half():
    labels, x = _wait_marker_x([(0, 60, 4), (60, 120, 5), (120, 180, 7)], 150)
    assert x == 2.0


def test_wait_marker_in_a_hole_sits_on_the_boundary_after_the_bin_below():
    # [120, 180) and [180, 240) are empty and not drawn; 200 s lies in that hole
    labels, x = _wait_marker_x([(0, 60, 4), (60, 120, 5), (240, 300, 1)], 200)
    assert labels == ["0-1", "1-2", "4-5"]
    assert x == 1.5


def test_combined_requests_chart_single_axis_bar_and_line():
    ts = pd.DataFrame([
        {"series": "drt_rides", "hour": 8, "value": 12},
        {"series": "drt_rides", "hour": 9, "value": 15},
        {"series": "drt_requests_submitted", "hour": 8, "value": 14},
        {"series": "drt_requests_submitted", "hour": 9, "value": 18},
    ])
    html, js = render_drt.build_tab(_data_ts(ts), uid="drt")
    req_line = next(l for l in js.splitlines() if "c_req_drt" in l)
    cfg = _cfg_from_line(req_line)
    types = [ds["type"] for ds in cfg["data"]["datasets"]]
    assert types.count("bar") == 1 and types.count("line") == 1
    labels = [ds["label"] for ds in cfg["data"]["datasets"]]
    assert "bediente Abfahrten" in labels
    assert "Anfragen" in labels
    # single shared y-axis: no second yAxisID / y1 scale anywhere in the cfg
    assert "yAxisID" not in json.dumps(cfg)
    assert cfg["options"].get("scales", {}).get("y1") is None
    assert "eingereicht" not in html
    assert "eingereicht" not in js


def test_combined_requests_chart_renders_with_only_one_series_present():
    # drt_requests_submitted entirely absent -- chart still renders (rides
    # present), submitted series 0-filled across all 24 hours.
    ts = pd.DataFrame([
        {"series": "drt_rides", "hour": 8, "value": 12},
    ])
    html, js = render_drt.build_tab(_data_ts(ts), uid="drt")
    req_line = next(l for l in js.splitlines() if "c_req_drt" in l)
    cfg = _cfg_from_line(req_line)
    submitted_ds = next(ds for ds in cfg["data"]["datasets"] if ds["type"] == "line")
    assert submitted_ds["data"] == [0.0] * 24


def test_hourly_charts_span_0_23_with_gap_fill():
    ts = pd.DataFrame([
        {"series": "drt_rejections", "hour": 0, "value": 1},
        {"series": "drt_rejections", "hour": 5, "value": 2},
        {"series": "drt_rejections", "hour": 21, "value": 3},
        # note: hour 22 and 23 are absent -- must 0-fill, not be dropped.
    ])
    html, js = render_drt.build_tab(_data_ts(ts), uid="drt")
    rej_line = next(l for l in js.splitlines() if "c_rej_drt" in l)
    cfg = _cfg_from_line(rej_line)
    assert cfg["data"]["labels"] == list(range(24))
    vals = cfg["data"]["datasets"][0]["data"]
    assert len(vals) == 24
    assert vals[0] == 1.0 and vals[5] == 2.0 and vals[21] == 3.0
    assert vals[22] == 0.0 and vals[23] == 0.0


def test_hourly_mean_wait_leaves_hours_without_a_ride_empty():
    """A count is 0 in an hour without a row; a mean does not exist there. Drawn as
    0 min the line said "nobody waited" for every hour in which nobody rode."""
    ts = pd.DataFrame([
        {"series": "drt_wait_mean", "hour": 1, "value": 133.0},
        {"series": "drt_wait_mean", "hour": 2, "value": 336.0},
        {"series": "drt_wait_mean", "hour": 5, "value": 534.0},
        {"series": "drt_rides", "hour": 1, "value": 1},
        {"series": "drt_rejections", "hour": 2, "value": 4},
    ])
    html, js = render_drt.build_tab(_data_ts(ts), uid="drt")
    wait = _cfg_from_line(next(l for l in js.splitlines() if "c_wait_drt" in l))
    ds = wait["data"]["datasets"][0]
    assert wait["data"]["labels"] == list(range(24))
    assert ds["data"][0] is None and ds["data"][3] is None and ds["data"][23] is None
    assert ds["data"][1] == 2.22 and ds["data"][2] == 5.6 and ds["data"][5] == 8.9
    assert ds.get("spanGaps") in (None, False)  # a null is a gap, not bridged
    # hour 5 has a gap on both sides: no line segment, so it needs a visible point
    assert ds["pointRadius"][5] == 3 and ds["pointRadius"][1] == 0
    # the count series next to it keep their zeros
    rej = _cfg_from_line(next(l for l in js.splitlines() if "c_rej_drt" in l))
    assert rej["data"]["datasets"][0]["data"][0] == 0.0
    req = _cfg_from_line(next(l for l in js.splitlines() if "c_req_drt" in l))
    assert all(v is not None for d in req["data"]["datasets"] for v in d["data"])


def test_feeder_toggle_spans_0_23():
    ts = pd.DataFrame([
        {"series": "drt_feeder_trips", "hour": 3, "value": 4},
        {"series": "drt_rides", "hour": 3, "value": 8},
    ])
    html, js = render_drt.build_tab(_data_ts(ts), uid="drt")
    toggle_line = next(l for l in js.splitlines() if "mkToggle" in l)
    # mkToggle(btnId, canvasId, cfgA, cfgB, "Absolut", "Anteil") -- pull cfgA's
    # labels out via the raw JSON args (positions 2/3 are the two configs).
    args_start = toggle_line.index("(") + 1
    assert toggle_line.endswith(");")
    parts = json.loads("[" + toggle_line[args_start:-2] + "]")
    cfg_a = parts[2]
    assert cfg_a["data"]["labels"] == list(range(24))
    assert len(cfg_a["data"]["datasets"][0]["data"]) == 24


def test_feeder_tile_is_labelled_rail_trips_with_drt_feeder():
    """Audit KPI-07/RND-13: the tile counts rail trips only, and says so."""
    rows = [{"kpi_group": "channel", "kpi_name": n, "value": v, "unit": "", "source": ""}
            for n, v in [("rail_trips_drt_fed", 12), ("rail_trips_drt_fed_share", 0.25)]]
    html, js = render_drt.build_tab(_data(rows), uid="drt")
    assert "Bahnwege mit DRT-Zubringer" in html
    assert "der Bahnwege" in html


def test_feeder_tile_with_nan_share_shows_no_nan():
    """A run with a schedule but no rail trips emits a nan share: no 'nan %' in the tile."""
    rows = [{"kpi_group": "channel", "kpi_name": "rail_trips_drt_fed", "value": 0, "unit": "", "source": ""},
            {"kpi_group": "channel", "kpi_name": "rail_trips_drt_fed_share", "value": float("nan"),
             "unit": "", "source": ""}]
    html, js = render_drt.build_tab(_data(rows), uid="drt")
    assert "Bahnwege mit DRT-Zubringer" in html
    assert "nan" not in html.lower().replace("financ", "")
    assert render._fmt_pct(float("nan")) == "–"


def _krows(pairs):
    return [{"kpi_group": "economic", "kpi_name": n, "value": v, "unit": "", "source": ""}
            for n, v in pairs]


def test_cost_tile_of_a_two_fleet_run_names_both_fleets():
    """L1 (2026-11-23) showed 81.288 EUR (DRT + vans) over "17,59 EUR/Fahrt", which is the DRT
    cost alone divided by the rides. One tile, two different sums, no hint."""
    html = "".join(render_drt._tiles(_data(_krows([
        ("cost_total", 81287.8), ("cost_drt_total", 72347.5), ("cost_lmd_total", 8940.28),
        ("cost_per_ride", 17.586)]))))
    assert "Direkte Betriebskosten (DRT + Vans)" in html
    assert "DRT 72.348 EUR" in html
    assert "17,59 EUR/Fahrt" in html


def test_cost_tile_of_an_integrated_run_is_unchanged():
    html = "".join(render_drt._tiles(_data(_krows([
        ("cost_total", 87496.9), ("cost_labour_share", 0.884)]))))
    assert '<div class="l">Direkte Betriebskosten</div>' in html
    assert "88,4 % Personalanteil" in html
