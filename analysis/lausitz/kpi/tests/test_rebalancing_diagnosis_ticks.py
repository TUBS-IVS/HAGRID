# -*- coding: utf-8 -*-
"""Rebalancing diagnosis, B8 fix round 1: idle vehicles per tick and cell ("Ist") from events,
the PROXY surplus table and its day sums, MATSim's zone-filter caching, the shapefile name column,
and the zone/idle reconstruction checked against a ticks file MATSim actually wrote.

Fixture `fixtures/rebal_ticks/` = iteration 1 of the Java E2E
RebalancingTickRecorderEndToEndTest#serviceAreaBasedOutsideBucket (serviceAreaBased, 3 km square service
area from the origin, DrtE2eFixtures.writeSquareShapefile): network, fleet, events and the ticks file the
RebalancingTickRecorder wrote. drt_1 stands on `cd` (cell 2, outside the area -> "outside") all day;
drt_0 is relocated at 08:00 from the depot cell 0 to cell 1.
"""
import sys
from pathlib import Path

import pytest
import shapely

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "drt-headline"))

import drt_service_time as dst  # noqa: E402
import rebalancing_diagnosis as rd  # noqa: E402

FIX = Path(__file__).resolve().parent / "fixtures" / "rebal_ticks"
AREA = shapely.box(0, 0, 3000, 3000)  # the Java fixture's square service area
H = 3600.0


def _fixture_geo():
    nodes, links = rd.read_drt_network(str(FIX / "drt_network.xml.gz"))
    return rd.Geography(nodes, links, area=AREA, core=None)


def _fixture_idle():
    geo = _fixture_geo()
    ev = rd.parse_events(str(FIX / "1.events.xml.gz"))
    windows = dst.read_shift_windows(str(FIX / "fleet.xml.gz"))
    ticks = [t * 1800.0 for t in range(49)]
    return geo, ev, windows, rd.idle_at_ticks(ev, geo, ticks, windows, min_service_time=3600.0)


# ---------------------------------------------------------------- against MATSim's own ticks file (M5)
def test_zone_ids_equal_the_ones_matsim_wrote():
    geo = _fixture_geo()
    t = rd.read_ticks(str(FIX / "1.drt_rebalancing_ticks.csv"))
    assert t["RELOCATION"], "fixture must contain a relocation"
    for r in t["RELOCATION"]:
        assert geo.zone(r["from_link"]) == r["from_zone"]
        assert geo.zone(r["to_link"]) == r["to_zone"]
    assert geo.zone("cd") == rd.OUTSIDE and geo.zone("dc") == rd.OUTSIDE


def test_idle_at_ticks_reproduces_the_recorded_idle_and_rebalancable_counts():
    geo, ev, windows, idle = _fixture_idle()
    t = rd.read_ticks(str(FIX / "1.drt_rebalancing_ticks.csv"))
    recorded = {(z["time"], z["zone"]): (z["idle"], z["rebalancable"]) for z in t["ZONE"] if z["idle"] > 0}
    ours = {k: (v["idle"], v["rebalancable"]) for k, v in idle.items() if v["idle"] > 0}
    # the recorder leaves rebalancable empty when MinCostFlow was not asked; compare idle there only
    for k, (i, r) in recorded.items():
        assert k in ours, k
        assert ours[k][0] == i, k
        if r is not None:
            assert ours[k][1] == r, k
    assert set(ours) == set(recorded)
    totals = {tk["time"]: tk["idle"] for tk in t["TICK"]}
    for tick, n in totals.items():
        assert sum(v["idle"] for (tt, _), v in idle.items() if tt == tick) == n, tick


def test_idle_boundary_convention():
    geo, ev, windows, idle = _fixture_idle()
    # 00:00: the STAY starting at 0 is not yet the current task when the optimizer runs
    assert all(v["idle"] == 0 for (t, _), v in idle.items() if t == 0.0)
    # 08:00: drt_0's STAY ends at 28800 because it is relocated at this tick -> still idle at it
    assert idle[(8 * H, "0")]["idle"] == 1
    # 24:00: time >= service end -> nobody idle (DrtScheduleInquiry.isIdle)
    assert all(v["idle"] == 0 for (t, _), v in idle.items() if t == 24 * H)
    # 23:00: idle but not rebalancable (service end 86400 <= 82800 + minServiceTime 3600)
    assert idle[(23 * H, rd.OUTSIDE)] == {"idle": 1, "rebalancable": 0}


def test_insertion_at_the_tick_is_not_idle():
    # STAY ends at the tick because a request was inserted (next task a DRIVE, not a RELOCATE)
    geo = rd.Geography({"S": (0.0, 0.0), "A": (100.0, 0.0)}, {"l": ("S", "A")})
    ev = {"stays": [("v", 0.0, 1800.0, "l"), ("w", 0.0, 1800.0, "l")],
          "relocates": [("w", 1800.0, 1900.0, "l", "l")]}
    idle = rd.idle_at_ticks(ev, geo, [1800.0], {"v": (0.0, 86400.0), "w": (0.0, 86400.0)})
    assert idle[(1800.0, "0")] == {"idle": 1, "rebalancable": 1}


# ---------------------------------------------------------------- proxy surplus
def test_proxy_surplus_rows_and_soon_idle_approximation():
    geo, ev, windows, idle = _fixture_idle()
    rows = rd.proxy_surplus(ev, geo, idle, windows, min_service_time=3600.0, max_time_before_idle=900.0)
    by = {(r["tick"], r["zone"]): r for r in rows}
    # 08:00, cell 1: target proxy = this iteration's three requests at B in 08:00-08:30
    r = by[(8 * H, "1")]
    assert (r["target_proxy"], r["rebalancable"], r["soon_idle_proxy"], r["surplus_proxy"]) == (3, 0, 0, -3)
    r = by[(8 * H, "0")]
    assert (r["target_proxy"], r["rebalancable"], r["surplus_proxy"]) == (0, 1, 1)
    # 08:30: drt_0 drives, its next STAY starts 30679 <= 30600 + 900 -> soon idle in cell 0 (recorder: 1)
    assert by[(30600.0, "0")]["soon_idle_proxy"] == 1
    t = rd.read_ticks(str(FIX / "1.drt_rebalancing_ticks.csv"))
    rec = {(z["time"], z["zone"]): z for z in t["ZONE"]}
    assert rec[(30600.0, "0")]["soon_idle"] == 1
    # "outside" is never part of MinCostFlow's surplus
    assert all(r["zone"] != rd.OUTSIDE for r in rows)


def test_proxy_day_sums():
    rows = [
        {"tick": 8 * H, "zone": "1", "target_proxy": 5, "idle": 1, "rebalancable": 1, "soon_idle_proxy": 1,
         "surplus_proxy": -3},
        {"tick": 8 * H, "zone": "2", "target_proxy": 0, "idle": 2, "rebalancable": 2, "soon_idle_proxy": 0,
         "surplus_proxy": 2},
        {"tick": 9 * H, "zone": "1", "target_proxy": 1, "idle": 0, "rebalancable": 0, "soon_idle_proxy": 0,
         "surplus_proxy": -1},
        {"tick": 20 * H, "zone": "2", "target_proxy": 0, "idle": 4, "rebalancable": 4, "soon_idle_proxy": 0,
         "surplus_proxy": 4},  # outside the 08-18 window
    ]
    idle = {(8 * H, rd.OUTSIDE): {"idle": 3, "rebalancable": 3}, (9 * H, rd.OUTSIDE): {"idle": 2, "rebalancable": 2},
            (8 * H, "2"): {"idle": 2, "rebalancable": 2}, (8 * H, "1"): {"idle": 1, "rebalancable": 1}}
    s = rd.proxy_day_sums(rows, idle, core_share={"1": 1.0, "2": 0.0}, hours=(8, 18))
    assert s["ticks"] == 2
    assert s["surplus_positive"] == 2 and s["surplus_positive_periphery"] == 2
    assert s["core_deficit"] == 3 + 1  # max(0, target - rebalancable - soon) over core cells
    assert s["target_proxy"] == 6
    assert s["idle_in_cells"] == 3 and s["idle_outside"] == 5


# ---------------------------------------------------------------- M3 / M4
def test_rejected_zone_is_not_cached_like_matsim():
    # cols = 2; x = 4000 is maxX: index clamps into column 1, but the geometry MATSim builds comes from the
    # plain bin (column 2, [4000, 6000]) and misses the area; the next coordinate of the same index tests its
    # own geometry ([2000, 4000]) and creates the zone, which then also serves x = 4000.
    g = rd.SquareGrid([0, 4000], [0, 100], 2000, area=shapely.box(2500, 0, 3500, 100))
    assert [g.zone(4000, 0), g.zone(3000, 0), g.zone(4000, 0)] == [None, "1", "1"]


def test_core_polygon_found_by_field_name(tmp_path):
    import numpy as np
    import pyogrio
    shp = tmp_path / "area.shp"
    geoms = np.array([shapely.to_wkb(shapely.box(0, 0, 10, 10)), shapely.to_wkb(shapely.box(2, 2, 4, 4))],
                     dtype=object)
    # "name" deliberately NOT the second field (the v1 shapefile has id, name, typ_wt, area_type)
    pyogrio.raw.write(str(shp), geoms, [np.array(["10min", "hoyerswerda"], dtype=object),
                                        np.array(["main", "main"], dtype=object)],
                      fields=["name", "area_type"], geometry_type="Polygon", crs="EPSG:25832")
    area, core = rd.read_service_area(str(shp))
    assert core is not None and core.equals(shapely.box(2, 2, 4, 4))
    assert area.equals(shapely.box(0, 0, 10, 10))


# ---------------------------------------------------------------- task B8b: rebalancingDepotZones
# Fixture `fixtures/rebal_ticks_depot/` = iteration 1 of the Java E2E
# RebalancingTickRecorderEndToEndTest#depotZonesMakeTheOutsideDepotRebalancable: the scenario above with the key
# on. drt_1 starts on `cd` in cell 2 (outside the area), which is now a zone; MinCostFlow relocates it at 08:00.
FIX_DEPOT = Path(__file__).resolve().parent / "fixtures" / "rebal_ticks_depot"


def _depot_geo(depot_links):
    nodes, links = rd.read_drt_network(str(FIX_DEPOT / "drt_network.xml.gz"))
    return rd.Geography(nodes, links, area=AREA, core=None, depot_links=depot_links)


def _square_shp(tmp_path):
    import numpy as np
    import pyogrio
    shp = tmp_path / "area.shp"
    pyogrio.raw.write(str(shp), np.array([shapely.to_wkb(AREA)], dtype=object), [np.array(["a"], dtype=object)],
                      fields=["name"], geometry_type="Polygon", crs="EPSG:25832")
    return str(shp)


def test_depot_cells_reproduce_the_zones_matsim_wrote_with_the_key():
    links = rd.read_start_links(str(FIX_DEPOT / "fleet.xml.gz"))
    assert links == ["dep", "cd"]
    geo = _depot_geo(links)
    assert geo.zone("cd") == "2" and geo.zone("dc") == "2"
    t = rd.read_ticks(str(FIX_DEPOT / "1.drt_rebalancing_ticks.csv"))
    assert any(r["from_zone"] == "2" for r in t["RELOCATION"]), "fixture: a relocation out of the depot cell"
    for r in t["RELOCATION"]:
        assert geo.zone(r["from_link"]) == r["from_zone"]
        assert geo.zone(r["to_link"]) == r["to_zone"]
    # positive control: without the depot links the same network has no cell 2
    assert _depot_geo(()).zone("cd") == rd.OUTSIDE


def test_idle_at_ticks_with_depot_cells_matches_the_recorder_and_has_no_outside():
    geo = _depot_geo(rd.read_start_links(str(FIX_DEPOT / "fleet.xml.gz")))
    ev = rd.parse_events(str(FIX_DEPOT / "1.events.xml.gz"))
    windows = dst.read_shift_windows(str(FIX_DEPOT / "fleet.xml.gz"))
    idle = rd.idle_at_ticks(ev, geo, [t * 1800.0 for t in range(49)], windows, min_service_time=3600.0)
    t = rd.read_ticks(str(FIX_DEPOT / "1.drt_rebalancing_ticks.csv"))
    recorded = {(z["time"], z["zone"]): z["idle"] for z in t["ZONE"] if z["idle"] > 0}
    ours = {k: v["idle"] for k, v in idle.items() if v["idle"] > 0}
    assert ours == recorded
    assert all(z != rd.OUTSIDE for (_, z) in ours)
    assert ours[(1800.0, "2")] == 1


def test_diagnose_reads_the_key_from_run_metadata_and_checks_the_ticks_zones(tmp_path):
    import json
    import shutil
    it = tmp_path / "ITERS" / "it.1"
    it.mkdir(parents=True)
    shutil.copyfile(FIX_DEPOT / "1.drt_rebalancing_ticks.csv", it / "RUN.1.drt_rebalancing_ticks.csv")
    args = dict(events=str(FIX_DEPOT / "1.events.xml.gz"), network=str(FIX_DEPOT / "drt_network.xml.gz"),
                fleet=str(FIX_DEPOT / "fleet.xml.gz"))
    shp = _square_shp(tmp_path)
    # no run_metadata.json (every run before the key): the grid lacks cell 2 -> the recorded zone 2 is foreign
    with pytest.raises(ValueError, match="rebalancing_depot_zones"):
        rd.diagnose(tmp_path, shp, **args)
    (tmp_path / rd.RUN_METADATA).write_text(json.dumps({"rebalancing_depot_zones": False}), encoding="utf-8")
    with pytest.raises(ValueError, match=r"\['2'\]"):
        rd.diagnose(tmp_path, shp, **args)
    (tmp_path / rd.RUN_METADATA).write_text(json.dumps({"rebalancing_depot_zones": True}), encoding="utf-8")
    d = rd.diagnose(tmp_path, shp, **args)
    assert all(z != rd.OUTSIDE for (_, z) in d["idle_at_ticks"])
    assert any(r["zone"] == "2" for r in d["targets"])


def test_diagnose_without_the_key_keeps_the_outside_bucket(tmp_path):
    import shutil
    it = tmp_path / "ITERS" / "it.1"
    it.mkdir(parents=True)
    shutil.copyfile(FIX / "1.drt_rebalancing_ticks.csv", it / "RUN.1.drt_rebalancing_ticks.csv")
    d = rd.diagnose(tmp_path, _square_shp(tmp_path), events=str(FIX / "1.events.xml.gz"),
                    network=str(FIX / "drt_network.xml.gz"), fleet=str(FIX / "fleet.xml.gz"))
    assert any(z == rd.OUTSIDE for (_, z) in d["idle_at_ticks"])
