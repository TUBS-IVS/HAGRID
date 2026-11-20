#!/usr/bin/env python
"""Count the non-resident persons of the VSP Lausitz run that would join the DRT model
if the clip rule were "has a real activity in the service area" instead of
"first activity (home anchor) lies in the service area" (read-only analysis, spec 4.10).

Usage (Windows, ASCII only):
  python -u count_external_demand.py ^
      --vsp-plans C:\\vspbg\\lausitz-v2024.2-100pct-base-case.output_plans.xml.gz ^
      --our-plans <hagrid>\\simulation\\input\\lausitz\\population\\lausitz-100pct.plans.xml.gz ^
      --area-shp  <hagrid>\\simulation\\input\\lausitz\\drt\\drt-service-area.shp ^
      --out-dir   C:\\vspbg\\work\\c7

Definitions
  * area      = shapely union of ALL features of the shapefile (not just one).
  * resident  = person of subpopulation "person" whose FIRST activity with a coordinate lies
                inside the area (same rule as PopulationClipper.java); the ID set is taken from
                --our-plans (the un-clipped input of our model) and cross-checked against the
                same rule applied to the VSP plans.
  * real act. = activity whose type does not end in " interaction".
  * trip      = consecutive pair of real activities of the selected plan (selected="yes").
                Classes: in (outside -> inside), out (inside -> outside), within, other
                (outside -> outside, not DRT relevant). Main mode = routingMode of the
                first leg between the two activities (fallback: its mode).
Streams the XML (selected plan only), never loads the file into memory.
"""
import argparse
import collections
import gzip
import json
import sys
import time
import xml.etree.ElementTree as ET

import geopandas as gpd
import shapely
from shapely.ops import unary_union


def load_area(shp):
    gdf = gpd.read_file(shp)
    geom = unary_union(list(gdf.geometry))
    shapely.prepare(geom)
    info = {"crs": str(gdf.crs), "features": len(gdf), "area_m2": geom.area,
            "feature_areas_m2": [g.area for g in gdf.geometry], "bounds": list(geom.bounds)}
    return geom, info


class Area:
    def __init__(self, geom):
        self.geom = geom
        self.minx, self.miny, self.maxx, self.maxy = geom.bounds

    def inside(self, x, y):
        if x < self.minx or x > self.maxx or y < self.miny or y > self.maxy:
            return False
        # "contains" like PopulationClipper (boundary points count as outside; measure zero)
        return bool(shapely.contains_xy(self.geom, x, y))


def iter_persons(path):
    """Yield (id, subpopulation, selected plan element or None); frees memory per person."""
    with gzip.open(path, "rb") as f:
        ctx = ET.iterparse(f, events=("start", "end"))
        root = None
        for ev, el in ctx:
            if ev == "start":
                if root is None:
                    root = el
                continue
            if el.tag != "person":
                continue
            subpop = None
            attrs = el.find("attributes")
            if attrs is not None:
                for a in attrs.findall("attribute"):
                    if a.get("name") == "subpopulation":
                        subpop = (a.text or "").strip()
                        break
            sel = None
            for p in el.findall("plan"):
                if p.get("selected") == "yes":
                    sel = p
                    break
            yield el.get("id"), subpop, sel
            el.clear()
            root.clear()


def parse_plan(plan):
    """Return list of (is_real, x, y, type) and list of leg modes between consecutive elements."""
    acts = []  # (type, x, y, real, first_leg_mode_after)
    pending_mode = None
    seq = []
    for pe in plan:
        if pe.tag == "activity":
            t = pe.get("type") or ""
            x, y = pe.get("x"), pe.get("y")
            seq.append(("a", t, float(x) if x is not None else None,
                        float(y) if y is not None else None))
        elif pe.tag == "leg":
            rm = None
            at = pe.find("attributes")
            if at is not None:
                for a in at.findall("attribute"):
                    if a.get("name") == "routingMode":
                        rm = (a.text or "").strip()
                        break
            seq.append(("l", rm or pe.get("mode") or "unknown"))
    return seq


def real_trips(seq):
    """Yield (act_from, act_to, mode) for consecutive REAL activities."""
    prev = None
    mode = None
    for el in seq:
        if el[0] == "l":
            if mode is None:
                mode = el[1]
            continue
        _, t, x, y = el
        if t.endswith(" interaction"):
            continue
        cur = (t, x, y)
        if prev is not None:
            yield prev, cur, (mode or "unknown")
        prev = cur
        mode = None


def new_counter():
    return {"persons": 0, "trips": collections.Counter(), "by_mode": collections.defaultdict(collections.Counter)}


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--vsp-plans", required=True)
    ap.add_argument("--our-plans", required=True)
    ap.add_argument("--area-shp", required=True)
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--limit", type=int, default=0, help="stop after N VSP persons (smoke test)")
    args = ap.parse_args()

    geom, ainfo = load_area(args.area_shp)
    area = Area(geom)
    print("area:", ainfo, flush=True)

    # --- our resident ID set (raw input of our model, same rule as PopulationClipper)
    t0 = time.time()
    residents, our_nocoord, our_persons, our_subpop = set(), 0, 0, collections.Counter()
    for pid, subpop, sel in iter_persons(args.our_plans):
        our_persons += 1
        our_subpop[subpop] += 1
        if subpop != "person" or sel is None:
            continue
        anchor = None
        for pe in sel:
            if pe.tag == "activity" and pe.get("x") is not None:
                anchor = (float(pe.get("x")), float(pe.get("y")))
                break
        if anchor is None:
            our_nocoord += 1
        elif area.inside(*anchor):
            residents.add(pid)
    print("our plans: persons=%d residents=%d nocoord=%d (%.0fs)" %
          (our_persons, len(residents), our_nocoord, time.time() - t0), flush=True)

    # --- VSP stream
    res = new_counter()     # residents (by ID set)
    add = new_counter()     # additional persons (not resident, >=1 real act inside)
    stats = collections.Counter()
    stats_res_home = collections.Counter()
    add_nocoord_all = 0     # non-resident persons with real activities but none with coordinates
    add_partial_nocoord = 0
    vsp_res_by_rule = set()
    vsp_subpop = collections.Counter()
    resident_found = 0
    add_acts_inside = collections.Counter()  # number of real acts inside -> persons
    add_has_home_inside = 0
    t0 = time.time()
    for n, (pid, subpop, sel) in enumerate(iter_persons(args.vsp_plans), 1):
        vsp_subpop[subpop] += 1
        if args.limit and n > args.limit:
            break
        if n % 100000 == 0:
            print("  %d persons, %.0fs, additional so far %d" % (n, time.time() - t0, add["persons"]), flush=True)
        if subpop != "person":
            continue
        if sel is None:
            stats["person_without_selected_plan"] += 1
            continue
        seq = parse_plan(sel)
        real = [(e[1], e[2], e[3]) for e in seq if e[0] == "a" and not e[1].endswith(" interaction")]
        is_res = pid in residents
        if is_res:
            resident_found += 1
        # first activity with coordinate (VSP-side clip rule, for the cross-check)
        first = next(((x, y) for (_, x, y) in [(e[1], e[2], e[3]) for e in seq if e[0] == "a"] if x is not None), None)
        if first is not None and area.inside(*first):
            vsp_res_by_rule.add(pid)
        if is_res:
            for (t, x, y) in real:
                if t.startswith("home") and x is not None:
                    stats_res_home["home_acts"] += 1
                    stats_res_home["home_acts_inside"] += area.inside(x, y)
        coords_real = [(t, x, y) for (t, x, y) in real if x is not None]
        if real and not coords_real:
            stats["real_acts_but_no_coords_" + ("resident" if is_res else "other")] += 1
            if not is_res:
                add_nocoord_all += 1
            continue
        if len(coords_real) != len(real):
            stats["partial_missing_coords_" + ("resident" if is_res else "other")] += 1
            if not is_res:
                add_partial_nocoord += 1
        inside_flags = [(area.inside(x, y) if x is not None else None) for (_, x, y) in real]
        n_in = sum(1 for f in inside_flags if f)
        if is_res:
            tgt = res
        elif n_in >= 1:
            tgt = add
            add_acts_inside[min(n_in, 10)] += 1
            if any(t.startswith("home") and f for (t, _, _), f in zip(real, inside_flags)):
                add_has_home_inside += 1
        else:
            continue
        tgt["persons"] += 1
        # trips
        idx = 0
        prev_i = None
        # recompute trips with flags: walk seq, track real activity index
        prev = None
        mode = None
        ri = -1
        for el in seq:
            if el[0] == "l":
                if mode is None:
                    mode = el[1]
                continue
            if el[1].endswith(" interaction"):
                continue
            ri += 1
            if prev is not None:
                a_in, b_in = inside_flags[prev], inside_flags[ri]
                if a_in is None or b_in is None:
                    tgt["trips"]["skipped_no_coord"] += 1
                else:
                    cls = ("within" if a_in and b_in else "in" if b_in else "out" if a_in else "other")
                    tgt["trips"][cls] += 1
                    tgt["by_mode"][mode or "unknown"][cls] += 1
            prev = ri
            mode = None

    out = {
        "area": ainfo,
        "our_plans": {"persons": our_persons, "subpop": dict(our_subpop), "residents": len(residents),
                      "no_coord": our_nocoord},
        "vsp_subpop": dict(vsp_subpop),
        "resident_ids_found_in_vsp": resident_found,
        "vsp_side_resident_rule_count": len(vsp_res_by_rule),
        "vsp_side_rule_vs_our_ids_symdiff": len(vsp_res_by_rule ^ residents),
        "vsp_resident_home_check": dict(stats_res_home),
        "residents": {"persons": res["persons"], "trips": dict(res["trips"]),
                      "by_mode": {m: dict(c) for m, c in res["by_mode"].items()}},
        "additional": {"persons": add["persons"], "trips": dict(add["trips"]),
                       "by_mode": {m: dict(c) for m, c in add["by_mode"].items()},
                       "n_real_acts_inside_hist(10=10+)": dict(sorted(add_acts_inside.items())),
                       "with_home_activity_inside": add_has_home_inside},
        "nonresident_all_real_acts_without_coords": add_nocoord_all,
        "nonresident_partial_missing_coords": add_partial_nocoord,
        "other_stats": dict(stats),
        "runtime_s": time.time() - t0,
    }
    import os
    os.makedirs(args.out_dir, exist_ok=True)
    with open(os.path.join(args.out_dir, "count_external_demand.json" if not args.limit else "smoke.json"),
              "w", encoding="ascii") as f:
        json.dump(out, f, indent=1, sort_keys=True)
    print(json.dumps(out, indent=1, sort_keys=True))


if __name__ == "__main__":
    sys.exit(main())
