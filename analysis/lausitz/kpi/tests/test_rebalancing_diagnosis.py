# -*- coding: utf-8 -*-
"""Rebalancing diagnosis (lausitz-v2 task B8): ticks-file reader (the Java RebalancingTickRecorder
format), MATSim's square grid, relocations per tick, idle vehicle-hours, waits core vs periphery,
boardings and demand per cell; a v1 run without ticks file has its targets "nicht verfuegbar".

Fixture geography = the Java E2E row (RebalancingTickRecorderEndToEndTest): nodes S(-100) A(0)
B(2500) C(5000) D(5100) on y=0 -> three 2 km cells 0 / 1 / 2; the "core" is a box around A.
"""
import math
import sys
from pathlib import Path

import pytest
import shapely

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "drt-headline"))

import rebalancing_diagnosis as rd  # noqa: E402

NODES = {"S": (-100.0, 0.0), "A": (0.0, 0.0), "B": (2500.0, 0.0), "C": (5000.0, 0.0), "D": (5100.0, 0.0)}
LINKS = {"dep": ("S", "A"), "dep_r": ("A", "S"), "ab": ("A", "B"), "ba": ("B", "A"),
         "bc": ("B", "C"), "cb": ("C", "B"), "cd": ("C", "D"), "dc": ("D", "C")}
CORE = shapely.box(-200, -100, 100, 100)  # contains S and A only

# verbatim rows of the Java E2E ticks file (iteration 1, 08:00 tick)
TICKS = "\n".join([
    rd.TICKS_HEADER,
    "TICK;28800;;;;2;2;0;;;;;;",
    "ZONE;28800;0;0;0;2;2;0;2;;;;;",
    "ZONE;28800;2;3;3;0;0;0;-3;;;;;",
    "RELOCATION;28800;;;;;;;;drt_0;dep;0;dc;2",
    "RELOCATION;28800;;;;;;;;drt_1;dep;0;dc;2",
    "TICK;82800;;;;2;;;;;;;;",
    "ZONE;82800;1;;;2;;;;;;;;",
    "RELOCATION;82800;;;;;;;;drt_0;ab;1;dep;0",
]) + "\n"


def _geo(area=None):
    return rd.Geography(NODES, LINKS, area=area, core=CORE)


# ---------------------------------------------------------------- ticks file
def test_header_mirrors_the_java_recorder():
    java = (Path(__file__).resolve().parents[4] / "hagrid" / "simulation" / "src" / "main" / "java" / "hagrid"
            / "lausitz" / "drt" / "RebalancingTickRecorder.java").read_text(encoding="utf-8")
    assert '"row;time;zone;raw_target;scaled_target;idle;rebalancable;soon_idle;surplus;"' in java
    assert '"vehicle;from_link;from_zone;to_link;to_zone"' in java
    assert rd.TICKS_HEADER == ("row;time;zone;raw_target;scaled_target;idle;rebalancable;soon_idle;surplus;"
                               "vehicle;from_link;from_zone;to_link;to_zone")


def test_reader_reads_the_java_format(tmp_path):
    p = tmp_path / "1.drt_rebalancing_ticks.csv"
    p.write_text(TICKS, encoding="utf-8")
    t = rd.read_ticks(str(p))
    assert t["TICK"][0] == {"time": 28800.0, "idle": 2, "rebalancable": 2, "soon_idle": 0}
    assert t["ZONE"][1] == {"time": 28800.0, "zone": "2", "raw_target": 3.0, "scaled_target": 3, "idle": 0,
                            "rebalancable": 0, "soon_idle": 0, "surplus": -3}
    assert t["RELOCATION"][0] == {"time": 28800.0, "vehicle": "drt_0", "from_link": "dep", "from_zone": "0",
                                  "to_link": "dc", "to_zone": "2"}


def test_empty_cells_are_none_not_zero(tmp_path):
    p = tmp_path / "t.csv"
    p.write_text(TICKS, encoding="utf-8")
    t = rd.read_ticks(str(p))
    assert t["TICK"][1]["rebalancable"] is None
    homing_zone = t["ZONE"][2]
    assert homing_zone["raw_target"] is None and homing_zone["scaled_target"] is None
    assert homing_zone["surplus"] is None and homing_zone["idle"] == 2


def test_missing_file_is_none(tmp_path):
    assert rd.read_ticks(str(tmp_path / "nope.csv")) is None
    assert rd.read_ticks(None) is None
    assert rd.find_ticks(tmp_path) is None


def test_foreign_header_and_row_kind_raise(tmp_path):
    p = tmp_path / "t.csv"
    p.write_text("row;time;zone\nTICK;0;\n", encoding="utf-8")
    with pytest.raises(ValueError, match="header"):
        rd.read_ticks(str(p))
    p.write_text(rd.TICKS_HEADER + "\nFOO;0;;;;0;;;;;;;;\n", encoding="utf-8")
    with pytest.raises(ValueError, match="row kind"):
        rd.read_ticks(str(p))


def test_find_ticks_takes_the_last_iteration(tmp_path):
    for it in (0, 1, 10):
        d = tmp_path / "ITERS" / ("it.%d" % it)
        d.mkdir(parents=True)
        (d / ("RUN.%d.drt_rebalancing_ticks.csv" % it)).write_text(rd.TICKS_HEADER + "\n", encoding="utf-8")
    assert rd.find_ticks(tmp_path).endswith("RUN.10.drt_rebalancing_ticks.csv")
    assert rd.find_ticks(tmp_path, 1).endswith("RUN.1.drt_rebalancing_ticks.csv")
    assert rd.find_ticks(tmp_path, 5) is None


def test_target_rows_join_relocations_and_v1_is_not_available(tmp_path):
    p = tmp_path / "t.csv"
    p.write_text(TICKS, encoding="utf-8")
    rows = rd.target_rows(rd.read_ticks(str(p)))
    z2 = [r for r in rows if r["time"] == 28800 and r["zone"] == "2"][0]
    z0 = [r for r in rows if r["time"] == 28800 and r["zone"] == "0"][0]
    assert (z2["relocations_in"], z2["relocations_out"]) == (2, 0)
    assert (z0["relocations_in"], z0["relocations_out"]) == (0, 2)
    assert rd.target_rows(None) is None
    assert rd.NOT_AVAILABLE == "nicht verfügbar"


# ---------------------------------------------------------------- grid
def test_grid_matches_the_java_e2e_cells():
    g = _geo()
    assert (g.grid.rows, g.grid.cols) == (1, 3)
    # cell of the TO node; D lies on maxX -> clamped into the last column (MATSim getIndex)
    assert [g.zone(l) for l in ("dep", "dep_r", "ab", "bc", "cd", "dc")] == ["0", "0", "1", "2", "2", "2"]


def test_grid_index_is_row_major_with_max_edge_clamp():
    g = rd.SquareGrid([0, 4000], [0, 4000], 2000)
    assert (g.rows, g.cols) == (2, 2)
    assert g.index(100, 100) == 0
    assert g.index(2100, 100) == 1
    assert g.index(100, 2100) == 2
    assert g.index(4000, 4000) == 3  # maxX/maxY clamp
    with pytest.raises(ValueError):
        g.index(4001, 0)


def test_cells_outside_the_service_area_do_not_exist():
    g = _geo(area=shapely.box(-200, -100, 1000, 100))  # covers cell 0 only
    assert g.zone("dep") == "0"
    assert g.zone("bc") == rd.OUTSIDE


def test_core_is_the_to_node_inside_the_core_polygon():
    g = _geo()
    assert g.is_core("dep") and g.is_core("ba")
    assert not g.is_core("ab") and not g.is_core("cd")
    assert g.zone_core_share()["0"] == 1.0 and g.zone_core_share()["2"] == 0.0


# ---------------------------------------------------------------- events
def _events(tmp_path):
    ev = ['<events>']

    def task(t, kind, veh, tt, idx, link):
        ev.append('<event time="%.1f" type="%s" person="%s" link="%s" dvrpVehicle="%s" taskType="%s" '
                  'taskIndex="%d" dvrpMode="drt" />' % (t, kind, veh, link, veh, tt, idx))
    # drt_0: idle at the depot 00:00-08:00, relocates at the 08:00 tick to dc, idles there 08:10-10:15
    task(0, "dvrpTaskStarted", "drt_0", "STAY", 0, "dep")
    task(28800, "dvrpTaskEnded", "drt_0", "STAY", 0, "dep")
    task(28800, "dvrpTaskStarted", "drt_0", "RELOCATE", 1, "dep")
    task(29400, "dvrpTaskEnded", "drt_0", "RELOCATE", 1, "dc")
    task(29400, "dvrpTaskStarted", "drt_0", "STAY", 2, "dc")
    task(36900, "dvrpTaskEnded", "drt_0", "STAY", 2, "dc")
    # drt_1: relocates at 08:31 (the 08:30 tick) home, its STAY stays open until the end
    task(30660, "dvrpTaskStarted", "drt_1", "RELOCATE", 0, "ab")
    task(31000, "dvrpTaskEnded", "drt_1", "RELOCATE", 0, "dep")
    task(31000, "dvrpTaskStarted", "drt_1", "STAY", 1, "dep")
    # requests: core (dep) waits 10 min, periphery (cd) 4 and 6 min, one periphery rejected, one parcel
    for t, req, person, link in ((30000, "r1", "p1", "dep"), (30100, "r2", "p2", "cd"),
                                 (30200, "r3", "p3", "cd"), (30300, "r4", "p4", "cd"),
                                 (30400, "r5", "parcel_dhl_1", "dep")):
        ev.append('<event time="%.1f" type="DrtRequest submitted" mode="drt" request="%s" person="%s" '
                  'fromLink="%s" toLink="ab" />' % (t, req, person, link))
    for t, req in ((30600, "r1"), (30340, "r2"), (30560, "r3"), (30500, "r5")):
        ev.append('<event time="%.1f" type="passenger picked up" person="x" mode="drt" request="%s" '
                  'vehicle="drt_0" />' % (t, req))
    ev.append('<event time="30301.0" type="PassengerRequest rejected" mode="drt" request="r4" person="p4" '
              'cause="no_insertion_found" />')
    ev.append('<event time="36000.0" type="actend" person="p1" link="ab" actType="x" />')
    ev.append('</events>')
    p = tmp_path / "RUN.drt_events_filtered.txt"
    p.write_text("\n".join(ev), encoding="utf-8")
    return str(p)


def test_relocations_per_tick(tmp_path):
    ev = rd.parse_events(_events(tmp_path))
    rows = rd.relocations_per_tick(ev["relocates"], _geo())
    assert [(r["tick"], r["n"], r["to_core"], r["to_periphery"], r["from_core"]) for r in rows] == [
        (28800, 1, 0, 1, 1), (30600, 1, 1, 0, 0)]
    assert dict(rows[0]["to_zones"]) == {"2": 1}


def test_idle_hours_split_by_hour_zone_and_area(tmp_path):
    ev = rd.parse_events(_events(tmp_path))
    by_zone, by_area = rd.idle_hours(ev["stays"], _geo())
    # drt_0 at dc (cell 2) 08:10-10:15 -> 8: 50 min, 9: 60 min, 10: 15 min
    assert by_zone[("2", 8)] == pytest.approx(50 / 60)
    assert by_zone[("2", 9)] == pytest.approx(1.0)
    assert by_zone[("2", 10)] == pytest.approx(0.25)
    # drt_0 at the depot 0-8 h, every hour 1.0, core
    assert by_area[("core", 3)] == pytest.approx(1.0)
    # drt_1's open STAY closes at the last event (36000 s = 10:00): 08:36:40-10:00 at dep (core)
    assert by_area[("core", 9)] == pytest.approx(1.0)
    assert by_area[("periphery", 9)] == pytest.approx(1.0)
    by_link = rd.idle_by_link(ev["stays"], 8 * 3600, 10 * 3600)
    assert by_link["dc"] == pytest.approx(110 / 60)


def test_waits_core_vs_periphery_without_parcels(tmp_path):
    w = rd.waits_by_area(rd.parse_events(_events(tmp_path)), _geo())
    assert w["core"]["n"] == 1 and w["core"]["mean"] == pytest.approx(10.0)
    assert w["periphery"]["n"] == 2 and w["periphery"]["mean"] == pytest.approx(5.0)
    assert w["periphery"]["requests"] == 3 and w["periphery"]["rejected"] == 1
    assert w["all"]["requests"] == 4  # the parcel agent is not a passenger


def test_boardings_and_demand_per_cell(tmp_path):
    ev = rd.parse_events(_events(tmp_path))
    assert rd.boardings_per_zone(ev, _geo()) == {"0": 1, "2": 2}
    assert rd.demand_per_zone_bin(ev, _geo()) == {("0", 28800): 1, ("2", 28800): 3}


def _network(tmp_path):
    net = tmp_path / "RUN.output_network.xml.gz"
    import gzip
    with gzip.open(net, "wt", encoding="utf-8") as f:
        f.write('<network><nodes>%s</nodes><links>%s<link id="car_only" from="A" to="B" modes="car" /></links>'
                '</network>' % (
                    "".join('<node id="%s" x="%s" y="%s" />' % (n, x, y) for n, (x, y) in NODES.items()),
                    "".join('<link id="%s" from="%s" to="%s" modes="car,drt" />' % (l, a, b)
                            for l, (a, b) in LINKS.items())))
    return net


def _fleet(tmp_path, name="RUN.output_drt_vehicles.xml.gz"):
    import gzip
    p = tmp_path / name
    with gzip.open(p, "wt", encoding="utf-8") as f:
        f.write('<vehicles>\n<vehicle id="drt_0" start_link="dep" t_0="0.0" t_1="86400.0" capacity="8"/>\n'
                '<vehicle id="drt_1" start_link="dep" t_0="0.0" t_1="86400.0" capacity="8"/>\n</vehicles>\n')
    return p


def test_diagnose_without_fleet_file_fails_instead_of_assuming_no_service_end(tmp_path):
    # final review B8: without the fleet file every vehicle would get t_1 = inf, which overstates
    # idle (after the service end) and rebalancable (end > t + minServiceTime) without any warning
    events, net = _events(tmp_path), _network(tmp_path)
    with pytest.raises(FileNotFoundError, match="drt_vehicles"):
        rd.diagnose(tmp_path, None, events=events, network=str(net))
    # a fleet file without any t_0/t_1 vehicle is no better
    empty = tmp_path / "empty_drt_vehicles.xml"
    empty.write_text("<vehicles/>\n", encoding="utf-8")
    with pytest.raises(ValueError, match="t_1"):
        rd.diagnose(tmp_path, None, events=events, network=str(net), fleet=str(empty))


def test_diagnose_v1_run_has_targets_not_available(tmp_path):
    events = _events(tmp_path)
    net = _network(tmp_path)
    fleet = _fleet(tmp_path)
    d = rd.diagnose(tmp_path, None, events=events, network=str(net))
    assert d["fleet"] == str(fleet)  # found by the glob in the run directory
    assert d["targets"] is None and d["targets_status"] == "nicht verfügbar"
    assert d["n_relocates"] == 2
    out = tmp_path / "out"
    rd.write_tables(d, str(out))
    assert (out / "rebalancing_targets.csv").read_text(encoding="utf-8").splitlines()[1].startswith(
        "nicht verfügbar")
    assert "targets: nicht verfuegbar" in rd.summary(d)
    # with a ticks file in ITERS/it.N the targets come from it
    it = tmp_path / "ITERS" / "it.3"
    it.mkdir(parents=True)
    (it / "RUN.3.drt_rebalancing_ticks.csv").write_text(TICKS, encoding="utf-8")
    d = rd.diagnose(tmp_path, None, events=events, network=str(net))
    assert len(d["targets"]) == 3
    rd.write_tables(d, str(out))
    lines = (out / "rebalancing_targets.csv").read_text(encoding="utf-8").splitlines()
    assert lines[0].startswith("tick_s;zone;core_share;raw_target;scaled_target")
    assert "28800;2;0.000;3.000;3;0;0;0;-3;0;2" in lines
