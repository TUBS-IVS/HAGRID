# -*- coding: utf-8 -*-
"""
Rebalancing diagnosis (lausitz-v2 task B8, spec 2026-11-17 section 4.5 step 1).
================================================================================
Why do idle DRT vehicles stand in the periphery while the core waits? This tool lays out, per
rebalancing tick and per 2 km rebalancing cell, what MinCostFlow was asked to do and what the
fleet did:

  targets    per tick and cell: raw target, scaled target floor(alpha*target+beta), eligible
             supply (idle / rebalancable / soon idle), surplus and the relocations decided.
             Source: ITERS/it.N/<prefix>N.drt_rebalancing_ticks.csv written by the Java
             RebalancingTickRecorder (v2). A v1 run has no such file: the targets are then
             "nicht verfügbar" -- never rebuilt, because PreviousIterationDrtDemandEstimator
             answers with the PREVIOUS iteration's departures, which no output keeps.
  relocations  RELOCATE task starts per tick (dvrpTaskStarted/Ended): count, from- and to-cell,
             core or periphery.
  idle hours   vehicle-hours of STAY tasks (vehicle stands empty) per cell and hour of day.
  waits        passenger waiting time (pickup minus request submission) by origin in the core
             polygon or outside it; rejections per area.
  boardings    pickups per cell (origin link of the request).
  demand       requests submitted per cell and tick bin in THIS iteration -- the observable
             counterpart of PreviousIterationDemand, explicitly not the target.

Zones: MATSim's SquareGridZoneSystem (common 2025.0), rebuilt exactly -- bounding box of the DRT
network's nodes, 2,000 m cells, index r * cols + c, a link belongs to the cell of its TO node, a
cell exists only if it intersects the service area (serviceAreaBased filter of RebalancingModule). With
rebalancing_depot_zones=true in the run's run_metadata.json (runner key rebalancingDepotZones, task B8b) the
cells of the fleet's start links exist, too. The zones of the ticks file are checked against the rebuilt grid.
Core = the polygon named `hoyerswerda` of the service-area shapefile; a link is "core" when its
to-node lies inside it, a cell is "core" when at least half of its DRT links are.

Events: `*.drt_events_filtered.txt` (preferred, smaller) or `*.output_events.xml.gz`; both hold
the LAST iteration only. Run:

    python -u rebalancing_diagnosis.py <run_dir> <drt-service-area.shp> [<out_dir>]
"""
import glob
import math
import os
import re
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import drt_service_time as dst  # noqa: E402

TICKS_FILE = "drt_rebalancing_ticks.csv"
#: Mirrors hagrid.lausitz.drt.RebalancingTickRecorder.HEADER.
TICKS_HEADER = ("row;time;zone;raw_target;scaled_target;idle;rebalancable;soon_idle;surplus;"
                "vehicle;from_link;from_zone;to_link;to_zone")
NOT_AVAILABLE = dst.NOT_AVAILABLE
TICK_S = 1800
CELL_M = 2000.0
CORE_NAME = "hoyerswerda"
OUTSIDE = "outside"
PARCEL_PREFIX = "parcel"

RE_TYPE = re.compile(r'\btype="([^"]+)"')
RE_TIME = re.compile(r'\btime="([^"]+)"')
RE_ATTR = {k: re.compile(r'\b%s="([^"]*)"' % k) for k in
           ("dvrpVehicle", "taskType", "taskIndex", "link", "request", "person", "fromLink", "vehicle")}


# ------------------------------------------------------------------------------- ticks file
def _opt(cast, s):
    return None if s == "" else cast(s)


def read_ticks(path):
    """{"TICK": [...], "ZONE": [...], "RELOCATION": [...]} from a ticks file, or None when `path` is
    None or absent (v1 run). Empty cells stay None ("not computed at this tick"), never 0. A foreign
    header or row kind raises: a shifted column would put supply into the target."""
    if path is None or not os.path.exists(path):
        return None
    out = {"TICK": [], "ZONE": [], "RELOCATION": []}
    with open(path, "r", encoding="utf-8") as f:
        header = f.readline().rstrip("\r\n")
        if header != TICKS_HEADER:
            raise ValueError("%s: header %r, expected %r" % (path, header, TICKS_HEADER))
        for n, line in enumerate(f, start=2):
            line = line.rstrip("\r\n")
            if not line:
                continue
            c = line.split(";")
            if len(c) != 14:
                raise ValueError("%s:%d: %d columns, expected 14" % (path, n, len(c)))
            kind, t = c[0], float(c[1])
            if kind == "TICK":
                out["TICK"].append({"time": t, "idle": int(c[5]), "rebalancable": _opt(int, c[6]),
                                    "soon_idle": _opt(int, c[7])})
            elif kind == "ZONE":
                out["ZONE"].append({"time": t, "zone": c[2], "raw_target": _opt(float, c[3]),
                                    "scaled_target": _opt(int, c[4]), "idle": int(c[5]),
                                    "rebalancable": _opt(int, c[6]), "soon_idle": _opt(int, c[7]),
                                    "surplus": _opt(int, c[8])})
            elif kind == "RELOCATION":
                out["RELOCATION"].append({"time": t, "vehicle": c[9], "from_link": c[10], "from_zone": c[11],
                                          "to_link": c[12], "to_zone": c[13]})
            else:
                raise ValueError("%s:%d: unknown row kind %r" % (path, n, kind))
    return out


def find_ticks(run_dir, iteration=None):
    """Path of the ticks file of `iteration` (default: the highest ITERS/it.N holding one), or None."""
    found = {}
    for p in glob.glob(os.path.join(str(run_dir), "ITERS", "it.*", "*" + TICKS_FILE)):
        m = re.search(r"it\.(\d+)$", os.path.dirname(p))
        if m and os.path.basename(p).endswith("%s.%s" % (m.group(1), TICKS_FILE)):
            found[int(m.group(1))] = p
    if not found:
        return None
    if iteration is None:
        return found[max(found)]
    return found.get(int(iteration))


# ------------------------------------------------------------------------------- zone system
class SquareGrid:
    """MATSim's SquareGridZoneSystem (contribs/common 2025.0) over the given node coordinates.

    `area` (a shapely geometry or None): cells not intersecting it do not exist (RebalancingModule's
    serviceAreaBased filter); None keeps every cell (door2door). `extra_cells` (cell indices): kept although
    outside the area -- the depot cells of runner key rebalancingDepotZones (Java RebalancingDepotZones:
    filter = area OR index in the depot cells)."""

    def __init__(self, xs, ys, cell=CELL_M, area=None, extra_cells=()):
        self.minx, self.maxx = float(min(xs)), float(max(xs))
        self.miny, self.maxy = float(min(ys)), float(max(ys))
        self.cell = float(cell)
        self.rows = max(1, int(math.ceil((self.maxy - self.miny) / self.cell)))
        self.cols = max(1, int(math.ceil((self.maxx - self.minx) / self.cell)))
        self.area = area
        self.extra_cells = set(extra_cells)
        self._zones = set()   # MATSim's internalZones: only CREATED zones are kept
        self._geom_ok = {}    # filter result per cell geometry (depends on the plain bins only)

    def _bin(self, v, lo):
        return int((v - lo) / self.cell)

    def index(self, x, y):
        if not (self.minx <= x <= self.maxx and self.miny <= y <= self.maxy):
            raise ValueError("coordinate (%s, %s) outside the network bounds" % (x, y))
        r = max(0, self.rows - 1) if y == self.maxy else self._bin(y, self.miny)
        c = max(0, self.cols - 1) if x == self.maxx else self._bin(x, self.minx)
        return r * self.cols + c

    def square(self, x, y):
        """The cell polygon MATSim builds for (x, y): from the plain bins (no max-edge clamp)."""
        r, c = self._bin(y, self.miny), self._bin(x, self.minx)
        return (self.minx + c * self.cell, self.miny + r * self.cell,
                self.minx + (c + 1) * self.cell, self.miny + (r + 1) * self.cell)

    def zone(self, x, y):
        """Zone id (str) of a coordinate, or None when its cell is filtered out.

        Mirrors `getOrCreateZone`: a created zone is kept and answers every later coordinate of its index;
        a REJECTED one is not kept, so the next coordinate of the same index is tested again with its own
        geometry (which differs only on the max edge, where the index is clamped but the geometry is not).
        The result is therefore order-dependent exactly as in MATSim; `Geography` primes the grid in the
        order MATSim's constructor does (every link's to-node, network order)."""
        idx = self.index(x, y)
        if self.area is None:
            return str(idx)
        if idx in self._zones:
            return str(idx)
        if idx in self.extra_cells:
            self._zones.add(idx)
            return str(idx)
        rc = (self._bin(y, self.miny), self._bin(x, self.minx))
        if rc not in self._geom_ok:
            import shapely
            self._geom_ok[rc] = bool(shapely.box(*self.square(x, y)).intersects(self.area))
        if self._geom_ok[rc]:
            self._zones.add(idx)
            return str(idx)
        return None


def read_drt_network(path, mode="drt"):
    """(nodes {id: (x, y)}, links {id: (from, to)}) of the links allowing `mode`; nodes restricted to
    those links (the DVRP mode-filtered network, whose node bounding box spans the grid)."""
    all_nodes, links = {}, {}
    with dst._open(path) as f:
        for _, el in ET.iterparse(f, events=("end",)):
            if el.tag == "node":
                all_nodes[el.get("id")] = (float(el.get("x")), float(el.get("y")))
                el.clear()
            elif el.tag == "link":
                if mode in (el.get("modes") or "").split(","):
                    links[el.get("id")] = (el.get("from"), el.get("to"))
                el.clear()
    used = {n for ft in links.values() for n in ft}
    return {n: all_nodes[n] for n in used}, links


class Geography:
    """Link -> cell and link -> core, from the DRT network, the service area and its core polygon.

    `depot_links`: the fleet's start links when the run had rebalancingDepotZones=true (task B8b); the cells of
    their to-nodes are zones even outside the area. Empty (default) = MATSim's zones without the key."""

    def __init__(self, nodes, links, area=None, core=None, cell=CELL_M, depot_links=()):
        xs = [xy[0] for xy in nodes.values()]
        ys = [xy[1] for xy in nodes.values()]
        self.grid = SquareGrid(xs, ys, cell, area)
        self.nodes, self.links, self.core = nodes, links, core
        missing = [l for l in depot_links if l not in links]
        if missing:
            raise ValueError("depot links not in the DRT network: %s" % missing)
        self.grid.extra_cells = {self.grid.index(*self.to_xy(l)) for l in depot_links}
        self._zone, self._core = {}, {}
        for link in links:  # SquareGridZoneSystem(filterByNetwork): create the zones in network link order
            self.grid.zone(*self.to_xy(link))

    def to_xy(self, link):
        return self.nodes[self.links[link][1]]

    def zone(self, link):
        if link not in self._zone:
            z = self.grid.zone(*self.to_xy(link)) if link in self.links else None
            self._zone[link] = z if z is not None else OUTSIDE
        return self._zone[link]

    def is_core(self, link):
        if link not in self._core:
            if self.core is None or link not in self.links:
                self._core[link] = False
            else:
                import shapely
                x, y = self.to_xy(link)
                self._core[link] = bool(shapely.contains_xy(self.core, x, y))
        return self._core[link]

    def zone_core_share(self):
        """{zone: share of its DRT links whose to-node lies in the core}."""
        n, k = defaultdict(int), defaultdict(int)
        for link in self.links:
            z = self.zone(link)
            n[z] += 1
            k[z] += self.is_core(link)
        return {z: k[z] / n[z] for z in n}


def read_service_area(shp):
    """(area = union of all polygons, core = the `hoyerswerda` polygon) of the service-area shapefile."""
    import pyogrio
    import shapely
    meta, _, geo, fields = pyogrio.raw.read(shp)
    columns = list(meta["fields"])
    names = list(fields[columns.index("name")]) if "name" in columns else []
    geoms = list(shapely.from_wkb(geo))
    core = geoms[names.index(CORE_NAME)] if CORE_NAME in names else None
    return shapely.union_all(geoms), core


# ------------------------------------------------------------------------------- events
def parse_events(path):
    """Task, request and pickup stream of one iteration.

    -> {"stays": [(veh, t0, t1, link)], "relocates": [(veh, t0, t1, from_link, to_link)],
        "requests": {req: (t, person, from_link)}, "pickups": {req: (t, vehicle)},
        "rejected": set(req), "t_end": last event time}
    A task still open at the end is closed at `t_end`."""
    open_tasks = {}
    out = {"stays": [], "relocates": [], "requests": {}, "pickups": {}, "rejected": set(), "t_end": 0.0}

    def attr(k, line):
        m = RE_ATTR[k].search(line)
        return m.group(1) if m else None

    with dst._open(path) as f:
        for line in f:
            m = RE_TYPE.search(line)
            if not m:
                continue
            typ = m.group(1)
            t = float(RE_TIME.search(line).group(1))
            out["t_end"] = max(out["t_end"], t)
            if typ in ("dvrpTaskStarted", "dvrpTaskEnded"):
                tt = attr("taskType", line)
                if tt not in ("STAY", "RELOCATE"):
                    continue
                key = (attr("dvrpVehicle", line), attr("taskIndex", line))
                if typ == "dvrpTaskStarted":
                    open_tasks[key] = (tt, t, attr("link", line))
                elif key in open_tasks:
                    _close(out, key, open_tasks.pop(key), t, attr("link", line))
            elif typ == "DrtRequest submitted":
                out["requests"][attr("request", line)] = (t, attr("person", line), attr("fromLink", line))
            elif typ == "passenger picked up":
                out["pickups"].setdefault(attr("request", line), (t, attr("vehicle", line)))
            elif typ == "PassengerRequest rejected":
                out["rejected"].add(attr("request", line))
    for key, task in open_tasks.items():
        _close(out, key, task, out["t_end"], task[2])
    return out


def _close(out, key, task, t1, end_link):
    tt, t0, start_link = task
    if tt == "STAY":
        out["stays"].append((key[0], t0, t1, start_link))
    else:
        out["relocates"].append((key[0], t0, t1, start_link, end_link))


# ------------------------------------------------------------------------------- tables
def _tick(t, tick_s=TICK_S):
    return int(t // tick_s) * tick_s


def relocations_per_tick(relocates, geo, tick_s=TICK_S):
    """[{tick, n, to_core, to_periphery, from_core, to_zones {zone: n}}] sorted by tick."""
    rows = {}
    for veh, t0, t1, a, b in relocates:
        r = rows.setdefault(_tick(t0, tick_s), {"tick": _tick(t0, tick_s), "n": 0, "to_core": 0,
                                                "to_periphery": 0, "from_core": 0, "to_zones": defaultdict(int)})
        r["n"] += 1
        r["to_core" if geo.is_core(b) else "to_periphery"] += 1
        r["from_core"] += geo.is_core(a)
        r["to_zones"][geo.zone(b)] += 1
    return [rows[k] for k in sorted(rows)]


def idle_hours(stays, geo, t_max=None):
    """{(zone, hour): vehicle-hours standing idle (STAY)} and {(area, hour): ...}, area core/periphery.
    `t_max` clips the stays (e.g. the fleet's service end)."""
    by_zone, by_area = defaultdict(float), defaultdict(float)
    for veh, t0, t1, link in stays:
        if t_max is not None:
            t1 = min(t1, t_max)
        z, area = geo.zone(link), ("core" if geo.is_core(link) else "periphery")
        t = t0
        while t < t1:
            h = int(t // 3600)
            seg = min(t1, (h + 1) * 3600.0) - t
            by_zone[(z, h)] += seg / 3600.0
            by_area[(area, h)] += seg / 3600.0
            t += seg
    return by_zone, by_area


def idle_by_link(stays, t_from, t_to):
    """{link: vehicle-hours idle between t_from and t_to}."""
    out = defaultdict(float)
    for veh, t0, t1, link in stays:
        s = max(0.0, min(t1, t_to) - max(t0, t_from))
        if s > 0:
            out[link] += s / 3600.0
    return out


#: RebalancingParams of the Lausitz runs (b120rgs output_config; v2 DrtConfigComposer keeps the defaults).
MIN_SERVICE_TIME_S = 3600.0
MAX_TIME_BEFORE_IDLE_S = 900.0


def idle_at_ticks(ev, geo, ticks, windows, min_service_time=MIN_SERVICE_TIME_S):
    """{(tick, zone): {"idle", "rebalancable"}} -- the supply MinCostFlow sees at each rebalancing tick ("Ist").

    Boundary convention (DefaultDrtOptimizer: the tick runs in notifyMobsimBeforeSimStep, after the request
    insertion and before the agents move; DrtScheduleInquiry.isIdle: current task = last task and a STAY,
    and time < service end), checked against a ticks file MATSim wrote (test fixture rebal_ticks):
      * a STAY that starts AT the tick is not yet the current task -> not idle (t0 < t);
      * a STAY that ends AT the tick is idle only when the vehicle's next task is a RELOCATE starting at the
        tick (moved by this very tick); otherwise it ended because a request was inserted -> not idle;
      * t >= the vehicle's service end (fleet t_1) -> not idle.
    rebalancable = idle and service end > t + minServiceTime (RebalancingUtils.groupRebalancableVehicles).
    Zone `outside`: links in no cell; MinCostFlow ignores those vehicles (per-vehicle dummy zones)."""
    reloc_starts = {(veh, t0) for veh, t0, t1, a, b in ev["relocates"]}
    by_veh = defaultdict(list)
    for veh, t0, t1, link in ev["stays"]:
        by_veh[veh].append((t0, t1, link))
    out = defaultdict(lambda: {"idle": 0, "rebalancable": 0})
    for t in ticks:
        for veh, stays in by_veh.items():
            end = windows.get(veh, (0.0, float("inf")))[1]
            if t >= end:
                continue
            for t0, t1, link in stays:
                if t0 < t < t1 or (t1 == t and t0 < t and (veh, t) in reloc_starts):
                    row = out[(t, geo.zone(link))]
                    row["idle"] += 1
                    row["rebalancable"] += end > t + min_service_time
                    break
    return dict(out)


def proxy_surplus(ev, geo, idle, windows, min_service_time=MIN_SERVICE_TIME_S,
                  max_time_before_idle=MAX_TIME_BEFORE_IDLE_S, tick_s=TICK_S):
    """PROXY of MinCostFlow's per-cell balance -- NOT the targets (those are "nicht verfügbar" on v1).

    Per tick and cell (never `outside`): target_proxy = passenger requests submitted in the cell in
    [tick, tick + 1800) of THIS iteration (PreviousIterationDemand uses the PREVIOUS iteration's departures;
    alpha 1, beta 0 assumed); idle / rebalancable from `idle_at_ticks`; soon_idle_proxy = vehicles not idle at
    the tick whose next STAY starts within (tick, tick + maxTimeBeforeIdle] in the cell, service end >
    tick + minServiceTime (MATSim counts the PLANNED last STAY at the tick; later insertions that postpone it
    are not visible in the events, so this undercounts nothing it can see but can include vehicles MATSim
    would have seen as busier); surplus_proxy = min(rebalancable + soon_idle_proxy - target_proxy,
    rebalancable)."""
    demand = demand_per_zone_bin(ev, geo, tick_s)
    ticks = sorted({t for t, _ in idle} | {b for _, b in demand})
    reloc_starts = {(veh, t0) for veh, t0, t1, a, b in ev["relocates"]}
    idle_now = defaultdict(set)  # idle at the tick, same convention as idle_at_ticks (incl. moved by it)
    for veh, t0, t1, link in ev["stays"]:
        for t in ticks:
            if t0 < t < t1 or (t1 == t and t0 < t and (veh, t) in reloc_starts):
                idle_now[t].add(veh)
    soon = defaultdict(int)
    for veh, t0, t1, link in ev["stays"]:
        end = windows.get(veh, (0.0, float("inf")))[1]
        for t in ticks:
            if t < t0 <= t + max_time_before_idle and veh not in idle_now[t] and end > t + min_service_time:
                soon[(t, geo.zone(link))] += 1
    rows = []
    keys = {k for k in idle} | set(soon) | {(b, z) for z, b in demand}
    for t, z in sorted(keys, key=lambda k: (k[0], _zk(k[1]))):
        if z == OUTSIDE:
            continue
        i = idle.get((t, z), {"idle": 0, "rebalancable": 0})
        target = demand.get((z, t), 0)
        s = soon.get((t, z), 0)
        rows.append({"tick": t, "zone": z, "target_proxy": target, "idle": i["idle"],
                     "rebalancable": i["rebalancable"], "soon_idle_proxy": s,
                     "surplus_proxy": min(i["rebalancable"] + s - target, i["rebalancable"])})
    return rows


def proxy_day_sums(rows, idle, core_share, hours=(8, 18), core_threshold=0.5):
    """Sums over the ticks in [hours[0], hours[1]) h: ticks, target_proxy, surplus_positive (all cells and
    periphery cells), core_deficit = sum over core cells of max(0, target - rebalancable - soon_idle), idle
    vehicle-ticks in cells and in `outside`. Units: vehicle-ticks (one vehicle at one tick)."""
    lo, hi = hours[0] * 3600.0, hours[1] * 3600.0
    sel = [r for r in rows if lo <= r["tick"] < hi]
    core = lambda z: core_share.get(z, 0.0) >= core_threshold  # noqa: E731
    return {
        "ticks": len({r["tick"] for r in sel}),
        "target_proxy": sum(r["target_proxy"] for r in sel),
        "surplus_positive": sum(max(0, r["surplus_proxy"]) for r in sel),
        "surplus_positive_periphery": sum(max(0, r["surplus_proxy"]) for r in sel if not core(r["zone"])),
        "core_deficit": sum(max(0, r["target_proxy"] - r["rebalancable"] - r["soon_idle_proxy"])
                            for r in sel if core(r["zone"])),
        "idle_in_cells": sum(v["idle"] for (t, z), v in idle.items() if lo <= t < hi and z != OUTSIDE),
        "idle_outside": sum(v["idle"] for (t, z), v in idle.items() if lo <= t < hi and z == OUTSIDE),
    }


def _stats(values):
    v = sorted(values)
    if not v:
        return {"n": 0, "mean": float("nan"), "median": float("nan"), "p90": float("nan")}
    def pct(p):
        k = (len(v) - 1) * p
        lo, hi = int(math.floor(k)), int(math.ceil(k))
        return v[lo] + (v[hi] - v[lo]) * (k - lo)
    return {"n": len(v), "mean": sum(v) / len(v), "median": pct(0.5), "p90": pct(0.9)}


def waits_by_area(ev, geo):
    """{area: {n, mean, median, p90 (minutes), rejected, requests}} for core / periphery / all.
    Wait = pickup minus submission (MATSim drt legs: pickup minus departure); parcel agents excluded."""
    waits, req, rej = defaultdict(list), defaultdict(int), defaultdict(int)
    for r, (t, person, link) in ev["requests"].items():
        if person is not None and person.startswith(PARCEL_PREFIX):
            continue
        area = "core" if geo.is_core(link) else "periphery"
        for a in (area, "all"):
            req[a] += 1
            if r in ev["rejected"]:
                rej[a] += 1
            if r in ev["pickups"]:
                waits[a].append((ev["pickups"][r][0] - t) / 60.0)
    out = {}
    for a in ("core", "periphery", "all"):
        s = _stats(waits[a])
        s.update(requests=req[a], rejected=rej[a])
        out[a] = s
    return out


def boardings_per_zone(ev, geo):
    """{zone: pickups} by the request's origin link (passengers only)."""
    out = defaultdict(int)
    for r, (t, person, link) in ev["requests"].items():
        if r in ev["pickups"] and not (person or "").startswith(PARCEL_PREFIX):
            out[geo.zone(link)] += 1
    return dict(out)


def demand_per_zone_bin(ev, geo, tick_s=TICK_S):
    """{(zone, bin start): requests submitted} of this iteration (incl. later rejected ones). The
    rebalancing target of tick t in the NEXT iteration is this count in the bin [t, t + 1800)
    (PreviousIterationDemand, alpha 1, beta 0) -- here it is demand, not a target."""
    out = defaultdict(int)
    for r, (t, person, link) in ev["requests"].items():
        if not (person or "").startswith(PARCEL_PREFIX):
            out[(geo.zone(link), _tick(t, tick_s))] += 1
    return dict(out)


def target_rows(ticks):
    """Per tick and zone from the ticks file, with the relocations out of / into the zone; None for a
    v1 run (targets not available)."""
    if ticks is None:
        return None
    out_n, in_n = defaultdict(int), defaultdict(int)
    for r in ticks["RELOCATION"]:
        if r["from_link"] != r["to_link"]:
            out_n[(r["time"], r["from_zone"])] += 1
            in_n[(r["time"], r["to_zone"])] += 1
    rows = []
    for z in ticks["ZONE"]:
        k = (z["time"], z["zone"])
        rows.append(dict(z, relocations_out=out_n.get(k, 0), relocations_in=in_n.get(k, 0)))
    return rows


def diagnose(run_dir, service_area_shp, events=None, network=None, iteration=None, fleet=None):
    """All tables of the diagnosis for one run directory (see module docstring)."""
    run_dir = str(run_dir)
    if events is None:
        events = _one(run_dir, "*drt_events_filtered.txt") or _one(run_dir, "*output_events.xml.gz")
    if network is None:
        network = _one(run_dir, "*output_network.xml.gz")
    if fleet is None:
        fleet = _one(run_dir, "*drt_vehicles.xml.gz")
    if events is None or network is None:
        raise FileNotFoundError("%s: events or network file missing" % run_dir)
    # The fleet's service ends (t_1) decide idle (t < t_1) and rebalancable (t_1 > t + minServiceTime).
    # Without them every vehicle would silently get t_1 = inf and both would be overstated.
    if fleet is None or not os.path.exists(str(fleet)):
        raise FileNotFoundError("%s: fleet file (*drt_vehicles.xml.gz) missing - the vehicles' service ends"
                                " (t_1) are needed for idle / rebalancable at the ticks; pass fleet=..." % run_dir)
    area, core = read_service_area(service_area_shp) if service_area_shp else (None, None)
    nodes, links = read_drt_network(network)
    depot_zones = depot_zones_on(run_dir)
    geo = Geography(nodes, links, area, core, depot_links=read_start_links(fleet) if depot_zones else ())
    ev = parse_events(events)
    ticks_path = find_ticks(run_dir, iteration)
    ticks = read_ticks(ticks_path)
    check_ticks_zones(ticks, geo, ticks_path)
    by_zone, by_area = idle_hours(ev["stays"], geo)
    windows = dst.read_shift_windows(fleet)
    if not windows:
        raise ValueError("%s: no vehicle with t_0/t_1 in the fleet file %s - service ends unknown" % (run_dir, fleet))
    t_last = max([ev["t_end"]] + [w[1] for w in windows.values() if w[1] != float("inf")])
    tick_times = [float(t) for t in range(0, int(t_last) + 1, TICK_S)]
    idle_ticks = idle_at_ticks(ev, geo, tick_times, windows)
    proxy = proxy_surplus(ev, geo, idle_ticks, windows)
    return {
        "events": events, "ticks_file": ticks_path, "targets": target_rows(ticks),
        "targets_status": "aus " + os.path.basename(ticks_path) if ticks is not None else NOT_AVAILABLE,
        "relocations": relocations_per_tick(ev["relocates"], geo), "n_relocates": len(ev["relocates"]),
        "idle_by_zone_hour": by_zone, "idle_by_area_hour": by_area,
        "waits": waits_by_area(ev, geo), "boardings": boardings_per_zone(ev, geo),
        "demand": demand_per_zone_bin(ev, geo), "zone_core_share": geo.zone_core_share(),
        "idle_at_ticks": idle_ticks, "proxy": proxy, "fleet": fleet,
        "proxy_day": proxy_day_sums(proxy, idle_ticks, geo.zone_core_share()),
        "grid": geo.grid, "geo": geo, "ev": ev,
    }


RUN_METADATA = "run_metadata.json"
RE_START_LINK = re.compile(r'\bstart_link="([^"]*)"')


def depot_zones_on(run_dir):
    """True when the run's run_metadata.json says rebalancing_depot_zones=true (task B8b); absent file or key
    (every run before the key) = False."""
    path = os.path.join(str(run_dir), RUN_METADATA)
    if not os.path.exists(path):
        return False
    import json
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f).get("rebalancing_depot_zones") is True


def read_start_links(fleet):
    """The fleet's start links (= depot links), in file order, without duplicates."""
    with dst._open(str(fleet)) as f:
        return list(dict.fromkeys(RE_START_LINK.findall(f.read())))


def check_ticks_zones(ticks, geo, ticks_path=None):
    """Every zone the Java recorder wrote must be a zone of the rebuilt grid (or `outside`): a mismatch means the
    grid was rebuilt for the wrong zone system (e.g. rebalancingDepotZones not detected), and every per-zone table
    would silently mix the two."""
    if ticks is None:
        return
    known = {geo.zone(link) for link in geo.links} - {OUTSIDE}
    seen = {z["zone"] for z in ticks["ZONE"]}
    seen |= {r[k] for r in ticks["RELOCATION"] for k in ("from_zone", "to_zone")}
    foreign = sorted(z for z in seen - {OUTSIDE, ""} if z not in known)
    if foreign:
        raise ValueError("%s: zones %s are not zones of the rebuilt grid - check rebalancing_depot_zones in %s"
                         % (ticks_path, foreign, RUN_METADATA))


def _one(run_dir, pattern):
    hits = sorted(glob.glob(os.path.join(run_dir, pattern)))
    return hits[0] if hits else None


# ------------------------------------------------------------------------------- output
def write_tables(d, out_dir):
    """The diagnosis as ';'-separated CSVs in `out_dir` (names rebalancing_*.csv)."""
    os.makedirs(out_dir, exist_ok=True)

    def w(name, header, rows):
        with open(os.path.join(out_dir, name), "w", encoding="utf-8", newline="\n") as f:
            f.write(";".join(header) + "\n")
            for r in rows:
                f.write(";".join("" if v is None else ("%.3f" % v if isinstance(v, float) else str(v))
                                 for v in r) + "\n")

    share = d["zone_core_share"]
    w("rebalancing_relocations_per_tick.csv", ["tick_s", "hhmm", "relocate_starts", "to_core", "to_periphery",
                                               "from_core", "to_zones"],
      [(r["tick"], _hhmm(r["tick"]), r["n"], r["to_core"], r["to_periphery"], r["from_core"],
        " ".join("%s:%d" % kv for kv in sorted(r["to_zones"].items()))) for r in d["relocations"]])
    w("rebalancing_idle_hours_zone_hour.csv", ["zone", "core_share", "hour", "idle_veh_h"],
      [(z, share.get(z), h, v) for (z, h), v in sorted(d["idle_by_zone_hour"].items(), key=lambda kv: (_zk(kv[0][0]), kv[0][1]))])
    w("rebalancing_idle_hours_area_hour.csv", ["hour", "core_veh_h", "periphery_veh_h"],
      [(h, d["idle_by_area_hour"].get(("core", h), 0.0), d["idle_by_area_hour"].get(("periphery", h), 0.0))
       for h in sorted({h for _, h in d["idle_by_area_hour"]})])
    w("rebalancing_waits.csv", ["area", "requests", "rejected", "served", "mean_min", "median_min", "p90_min"],
      [(a, s["requests"], s["rejected"], s["n"], s["mean"], s["median"], s["p90"]) for a, s in d["waits"].items()])
    w("rebalancing_boardings_zone.csv", ["zone", "core_share", "boardings"],
      [(z, share.get(z), n) for z, n in sorted(d["boardings"].items(), key=lambda kv: _zk(kv[0]))])
    w("rebalancing_demand_zone_bin.csv", ["zone", "bin_s", "hhmm", "requests"],
      [(z, b, _hhmm(b), n) for (z, b), n in sorted(d["demand"].items(), key=lambda kv: (_zk(kv[0][0]), kv[0][1]))])
    w("rebalancing_idle_at_ticks.csv", ["tick_s", "hhmm", "zone", "core_share", "idle", "rebalancable"],
      [(int(t), _hhmm(t), z, share.get(z), v["idle"], v["rebalancable"])
       for (t, z), v in sorted(d["idle_at_ticks"].items(), key=lambda kv: (kv[0][0], _zk(kv[0][1])))])
    w("rebalancing_proxy_surplus.csv", ["tick_s", "hhmm", "zone", "core_share", "target_proxy", "idle",
                                        "rebalancable", "soon_idle_proxy", "surplus_proxy"],
      [(int(r["tick"]), _hhmm(r["tick"]), r["zone"], share.get(r["zone"]), r["target_proxy"], r["idle"],
        r["rebalancable"], r["soon_idle_proxy"], r["surplus_proxy"]) for r in d["proxy"]])
    w("rebalancing_proxy_day_sums.csv", ["metric", "value"], sorted(d["proxy_day"].items()))
    if d["targets"] is None:
        w("rebalancing_targets.csv", ["status"], [(NOT_AVAILABLE + " (keine " + TICKS_FILE + "; v1-Lauf)",)])
    else:
        w("rebalancing_targets.csv", ["tick_s", "zone", "core_share", "raw_target", "scaled_target", "idle",
                                      "rebalancable", "soon_idle", "surplus", "relocations_out", "relocations_in"],
          [(int(r["time"]), r["zone"], share.get(r["zone"]), r["raw_target"], r["scaled_target"], r["idle"],
            r["rebalancable"], r["soon_idle"], r["surplus"], r["relocations_out"], r["relocations_in"])
           for r in d["targets"]])


def _zk(z):
    return (z == OUTSIDE, int(z) if z.isdigit() else 0, z)


def _hhmm(t):
    return "%02d:%02d" % (int(t) // 3600, (int(t) % 3600) // 60)


def summary(d, day=(8, 18)):
    """Short text summary (ASCII) for the console."""
    a, b = day
    core = sum(v for (ar, h), v in d["idle_by_area_hour"].items() if ar == "core" and a <= h < b)
    peri = sum(v for (ar, h), v in d["idle_by_area_hour"].items() if ar == "periphery" and a <= h < b)
    w = d["waits"]
    lines = [
        "events: %s" % d["events"],
        "targets: %s" % ("nicht verfuegbar (no %s, v1 run)" % TICKS_FILE if d["targets"] is None
                         else d["targets_status"]),
        "grid: %d x %d cells of %.0f m" % (d["grid"].rows, d["grid"].cols, d["grid"].cell),
        "RELOCATE starts: %d" % d["n_relocates"],
        "idle vehicle-hours %02d-%02d: core %.1f, periphery %.1f" % (a, b, core, peri),
        "wait (min) core mean %.2f / median %.2f (n=%d); periphery mean %.2f / median %.2f (n=%d)"
        % (w["core"]["mean"], w["core"]["median"], w["core"]["n"],
           w["periphery"]["mean"], w["periphery"]["median"], w["periphery"]["n"]),
        "PROXY %02d-%02d (this iteration's demand as target, not the target): %s"
        % (a, b, ", ".join("%s=%s" % kv for kv in sorted(d["proxy_day"].items()))),
    ]
    return "\n".join(lines)


def main(argv):
    if len(argv) < 3:
        print(__doc__)
        return 2
    d = diagnose(argv[1], argv[2])
    out = argv[3] if len(argv) > 3 else os.path.join(argv[1], "analysis", "rebalancing")
    write_tables(d, out)
    print(summary(d))
    print("tables -> %s" % out)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
