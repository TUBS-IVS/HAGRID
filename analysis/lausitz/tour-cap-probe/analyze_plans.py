# -*- coding: utf-8 -*-
"""Compare planned capsule tours (1d) across tour-duration rules.

Reads the routed carrier plans jsprit wrote for each variant
(<root>/hagrid-output/DRT_MODULAR_<date>_<tag>/carriers/*_lmd_carriers_routed.xml) and prints,
per variant: tours, planned hours, longest and shortest tour, seconds beyond the target, km,
and an estimate of the fleet's freight vehicle hours (planned hours plus a fixed overhead per
tour for the approach to the depot and the two capsule swaps, METHODS-LOG 2.109).

A tour's planned duration is the plan's own: from the departure of its first leg to the
arrival of its last (depot to depot), as jsprit timed it. Its length is the sum of the link
lengths of its routes; a leg lists the links between its start and end link, the end link is
added.

    python analyze_plans.py --root C:/hjs --network <network.xml.gz> --tags tp_h30 tp_fold ...
"""
import argparse
import csv
import gzip
import io
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

OVERHEAD_H = 0.535      # measured: actual minus planned duration per tour (METHODS-LOG 2.109)
RUNNING_NUMBER = re.compile(r"#\d+$")


def _tag(el):
    return el.tag.rsplit("}", 1)[-1]


def _seconds(text):
    h, m, s = text.split(":")
    return int(h) * 3600 + int(m) * 60 + float(s)


def link_lengths(network_file):
    """{link id: length [m]} of a MATSim network (.xml or .xml.gz)."""
    opener = gzip.open if str(network_file).endswith(".gz") else open
    lengths = {}
    with opener(network_file, "rb") as f:
        for _, el in ET.iterparse(f, events=("end",)):
            if _tag(el) == "link":
                lengths[el.get("id")] = float(el.get("length"))
                el.clear()
    return lengths


def read_tours(carriers_file, lengths):
    """One dict per tour of the SELECTED plans: depot, stops, parcels, duration_s, km."""
    tours = []
    tree = ET.parse(carriers_file)
    for carrier in tree.getroot():
        if _tag(carrier) != "carrier":
            continue
        depot = RUNNING_NUMBER.sub("", carrier.get("id"))
        demand, at_link, depot_link, unassigned = {}, {}, {}, 0
        for el in carrier.iter():
            if _tag(el) == "service":
                demand[el.get("id")] = int(float(el.get("capacityDemand")))
                at_link[el.get("id")] = el.get("to")
            elif _tag(el) == "vehicle":
                depot_link[el.get("id")] = el.get("depotLinkId")
            elif _tag(el) == "attribute" and el.get("name") == "unassignedParcels":
                unassigned = int(float(el.text))
        plans = [p for p in carrier.iter() if _tag(p) == "plan"]
        selected = [p for p in plans if p.get("selected") == "true"] or plans[:1]
        for plan in selected:
            for tour in plan:
                if _tag(tour) != "tour":
                    continue
                start = end = None
                stops = parcels = 0
                meters = 0.0
                missing = 0
                elements = list(tour)
                for i, el in enumerate(elements):
                    kind = _tag(el)
                    if kind == "leg":
                        # where the leg ends: the link of the stop after it, or the depot
                        nxt = elements[i + 1] if i + 1 < len(elements) else None
                        to_link = None
                        if nxt is not None and _tag(nxt) == "act":
                            to_link = (at_link.get(nxt.get("serviceId")) if nxt.get("type") == "service"
                                       else depot_link.get(tour.get("vehicleId")))
                        dep = _seconds(el.get("expected_dep_time"))
                        if start is None:
                            start = dep
                        end = dep + _seconds(el.get("expected_transp_time"))
                        route = next((r for r in el if _tag(r) == "route"), None)
                        ids = (route.text or "").split() if route is not None else []
                        if to_link is not None:
                            ids = ids + [to_link]
                        for link in ids:
                            if link in lengths:
                                meters += lengths[link]
                            else:
                                missing += 1
                    elif kind == "act" and el.get("type") == "service":
                        stops += 1
                        parcels += demand.get(el.get("serviceId"), 0)
                tours.append({"depot": depot, "carrier": carrier.get("id"),
                              "tour": tour.get("tourId"), "vehicle": tour.get("vehicleId"),
                              "stops": stops, "parcels": parcels,
                              "duration_s": (end - start) if start is not None else 0.0,
                              "km": meters / 1000.0, "links_without_length": missing,
                              "unassigned_parcels_of_carrier": unassigned})
    return tours


def summarize(tours, target_s):
    n = len(tours)
    dur = [t["duration_s"] for t in tours]
    planned_h = sum(dur) / 3600.0
    shortest = min(tours, key=lambda t: t["duration_s"])
    carriers = {t["carrier"]: t["unassigned_parcels_of_carrier"] for t in tours}
    return {
        "tours": n,
        "planned_h": planned_h,
        "mean_h": planned_h / n,
        "longest_h": max(dur) / 3600.0,
        "shortest_h": shortest["duration_s"] / 3600.0,
        "shortest_parcels": shortest["parcels"],
        "over_target": sum(1 for d in dur if d > target_s + 1.0),
        "excess_h": sum(max(0.0, d - target_s) for d in dur) / 3600.0,
        "km": sum(t["km"] for t in tours),
        "parcels": sum(t["parcels"] for t in tours),
        "unassigned_parcels": sum(carriers.values()),
        "vehicle_h_est": planned_h + OVERHEAD_H * n,
        "links_without_length": sum(t["links_without_length"] for t in tours),
    }


def per_depot(tours):
    out = {}
    for t in tours:
        d = out.setdefault(t["depot"], {"tours": 0, "h": 0.0, "max_h": 0.0})
        d["tours"] += 1
        d["h"] += t["duration_s"] / 3600.0
        d["max_h"] = max(d["max_h"], t["duration_s"] / 3600.0)
    return out


def routed_file(root, tag):
    hits = sorted(Path(root, "hagrid-output").glob("*_" + tag + "/carriers/*_lmd_carriers_routed.xml"))
    if len(hits) != 1:
        raise SystemExit("expected one routed carriers file for tag %s, found %d" % (tag, len(hits)))
    return hits[0]


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--root", required=True)
    ap.add_argument("--network", required=True)
    ap.add_argument("--tags", nargs="+", required=True)
    ap.add_argument("--target", type=float, default=10800.0, help="target duration [s]")
    ap.add_argument("--csv", default=None, help="write one row per tour here")
    a = ap.parse_args()
    out = io.open(sys.stdout.fileno(), "w", encoding="utf-8", closefd=False)
    lengths = link_lengths(a.network)
    rows, summaries, depots = [], {}, {}
    for tag in a.tags:
        tours = read_tours(routed_file(a.root, tag), lengths)
        for t in tours:
            rows.append(dict(t, variant=tag))
        summaries[tag] = summarize(tours, a.target)
        depots[tag] = per_depot(tours)
    cols = [("tours", "%d"), ("planned_h", "%.1f"), ("mean_h", "%.2f"), ("longest_h", "%.2f"),
            ("shortest_h", "%.2f"), ("shortest_parcels", "%d"), ("over_target", "%d"),
            ("excess_h", "%.2f"), ("km", "%.1f"), ("vehicle_h_est", "%.1f"), ("parcels", "%d"),
            ("unassigned_parcels", "%d"), ("links_without_length", "%d")]
    out.write("%-22s" % "" + "".join("%12s" % t for t in a.tags) + "\n")
    for name, fmt in cols:
        out.write("%-22s" % name + "".join("%12s" % (fmt % summaries[t][name]) for t in a.tags) + "\n")
    out.write("\ntours per depot (longest tour [h])\n")
    for depot in sorted({d for t in a.tags for d in depots[t]}):
        out.write("%-22s" % depot + "".join(
            "%12s" % ("%d (%.2f)" % (depots[t][depot]["tours"], depots[t][depot]["max_h"])
                      if depot in depots[t] else "-") for t in a.tags) + "\n")
    if a.csv:
        with open(a.csv, "w", encoding="utf-8", newline="") as f:
            w = csv.DictWriter(f, delimiter=";", fieldnames=["variant"] + [k for k in rows[0] if k != "variant"])
            w.writeheader()
            w.writerows(rows)


if __name__ == "__main__":
    main()
