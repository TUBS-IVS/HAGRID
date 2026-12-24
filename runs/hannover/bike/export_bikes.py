"""Audit SUMO lane and turn output before writing HAGRID's MATSim bicycle graph."""

import argparse
from collections import defaultdict
import gzip
import json
import math
from pathlib import Path
import time
from xml.etree import ElementTree as ET

import numpy as np
from scipy.sparse.csgraph import dijkstra
import shapely

import region
import sumo_region


def elements(path):
    """Keep only one top-level XML element in memory, including its lanes."""
    with (gzip.open(path, "rb") if path.suffix == ".gz" else path.open("rb")) as source:
        events = ET.iterparse(source, events=("start", "end"))
        _, root = next(events)
        depth = 0
        for event, elem in events:
            if event == "start":
                depth += 1
            else:
                if depth == 1:
                    yield elem
                    root.clear()
                depth -= 1


def xy(elem):
    return float(elem.attrib["x"]), float(elem.attrib["y"])


def verify_edge(elem, expected):
    key = elem.attrib["id"]
    u, v, length = expected[key]
    lanes = elem.findall("lane")
    if (len(lanes) != 1 or lanes[0].get("index") != "0" or
            lanes[0].get("allow") != "bicycle" or lanes[0].get("disallow") or
            u != int(elem.attrib["from"]) or v != int(elem.attrib["to"]) or
            not math.isclose(length, float(lanes[0].attrib["length"]), abs_tol=0.001)):
        raise ValueError(f"SUMO changed direction, length or lane access on {key}")


def read_graph(folder, manifest):
    for name in ("bike.edg.xml", "bike.nod.xml", "bike.con.xml", "bike.net.xml.gz"):
        if region.digest(folder / name) != manifest["sha256"][name]:
            raise ValueError(f"Modified SUMO input or output {name}")
    coords = {int(n.attrib["id"]): xy(n) for n in elements(folder / "bike.nod.xml")}
    edges = {e.attrib["id"]: (int(e.attrib["from"]), int(e.attrib["to"]), float(e.attrib["length"]))
             for e in elements(folder / "bike.edg.xml")}
    if len(coords) != manifest["nodes"] or len(edges) != manifest["links"]:
        raise ValueError("Missing or duplicate nodes or edges")
    allowed = defaultdict(set)
    for c in elements(folder / "bike.con.xml"):
        if "to" in c.attrib:
            allowed[c.attrib["from"]].add(c.attrib["to"])
    if sum(map(len, allowed.values())) != manifest["turns"]["connections"]:
        raise ValueError("Missing or duplicate OSM movements")
    moves = defaultdict(set)
    seen, seen_nodes = set(), set()
    extra = 0
    offset = None
    for elem in elements(folder / "bike.net.xml.gz"):
        if elem.tag == "location":
            offset = tuple(map(float, elem.attrib["netOffset"].split(",")))
        elif elem.tag == "edge":
            key = elem.attrib["id"]
            verify_edge(elem, edges)
            if key in seen:
                raise ValueError(f"Duplicate edge {key}")
            seen.add(key)
        elif elem.tag == "junction":
            node = int(elem.attrib["id"])
            if math.dist(coords[node], xy(elem)) > 0.01:
                raise ValueError(f"Junction {node} changed position")
            seen_nodes.add(node)
        elif elem.tag == "connection":
            a, b = elem.attrib["from"], elem.attrib["to"]
            if (elem.get("fromLane") != "0" or elem.get("toLane") != "0"
                    or edges[a][1] != edges[b][0]):
                raise ValueError(f"Invalid connection {a} -> {b}")
            if b in allowed.get(a, ()):
                moves[a].add(b)
            else:
                extra += 1
    if offset != (0.0, 0.0) or seen != edges.keys() or seen_nodes != coords.keys():
        raise ValueError(f"Geometry mismatch {offset}, {len(seen)} edges, {len(seen_nodes)} nodes")
    actual = sum(map(len, moves.values()))
    if extra or actual != manifest["turns"]["connections"]:
        raise ValueError(f"SUMO turn mismatch: {extra} unexpected, {actual} accepted")
    return coords, edges, moves, dict(accepted=actual, rejected_sumo_extras=extra,
                                     missing_in_sumo=manifest["turns"]["connections"] - actual)


def coverage(towns, points, graph):
    ids, costs = sumo_region.matrix(graph)
    x, y = np.array([points[n] for n in ids]).T
    anchor = ids["25529748"]  # Reviewed crossing at Almstadtweg in Hannover-Linden.
    there = dijkstra(costs, indices=anchor)
    back = dijkstra(costs.T.tocsr(), indices=anchor)
    if not np.isfinite(there).all() or not np.isfinite(back).all():
        raise ValueError("Missing return path to Linden")
    names = list(ids)
    rows = {}
    for town in towns.sort_values("NAME_3").itertuples():
        polygon = town.geometry
        shapely.prepare(polygon)
        inside = np.flatnonzero(shapely.contains_xy(polygon, x, y))
        if not len(inside):
            raise ValueError(f"No reachable points in {town.NAME_3}")
        p = polygon.representative_point()
        i = inside[np.argmin((x[inside] - p.x)**2 + (y[inside] - p.y)**2)]
        rows[town.NAME_3] = dict(nodes=len(inside), sample="cb_" + names[i],
                                 from_linden_m=round(there[i], 2), to_linden_m=round(back[i], 2))
    return rows


def write_network(path, points, graph):
    with gzip.GzipFile(filename=path, mode="xb", mtime=0, compresslevel=5) as stream:
        stream.write(b'<?xml version="1.0" encoding="UTF-8"?>\n'
                     b'<!DOCTYPE network SYSTEM "http://www.matsim.org/files/dtd/network_v2.dtd">\n'
                     b'<network>\n<attributes><attribute class="java.lang.String" '
                     b'name="coordinateReferenceSystem">EPSG:25832</attribute></attributes>\n<nodes>\n')
        for node, (x, y) in points.items():
            stream.write(f'<node id="cb_{node}" x="{x}" y="{y}"/>\n'.encode())
        stream.write(b'</nodes>\n<links capperiod="01:00:00">\n')
        for key, (u, v, length) in graph.items():
            stream.write((f'<link id="{key}" from="cb_{u}" to="cb_{v}" length="{length}" '
                          'modes="cargobike" oneway="1" freespeed="4.167" capacity="375" '
                          'permlanes="1"/>\n').encode())
        stream.write(b'</links>\n</network>\n')


def export(folder, boundary, out):
    start = time.monotonic()
    manifest = json.loads((folder / "sumo.json").read_text(encoding="utf-8"))
    for ext in (".shp", ".shx", ".prj", ".dbf"):
        path = boundary.with_suffix(ext)
        if region.digest(path) != manifest["source"]["sha256"][path.name]:
            raise ValueError("Changed boundary")
    towns = region.municipalities(boundary)
    coords, edges, moves, turns = read_graph(folder, manifest)
    print("Imported", len(edges), turns, flush=True)
    expanded = sumo_region.expand(edges, moves)
    del moves
    graph = sumo_region.connected(expanded)
    physical = {k.split("~")[0] for k in graph}
    nodes = {n for u, v, _ in graph.values() for n in (u, v)}
    points = {n: coords[int(n.split("_")[0])] for n in sorted(nodes)}
    report = dict(sumo=manifest["version"], source=manifest["source"], turns=turns,
                  links=len(graph), nodes=len(nodes), original_sumo_links=len(edges),
                  distinct_sumo_links=len(physical), outside_component=len(edges) - len(physical),
                  directed_km=round(math.fsum(edges[k][2] for k in physical) / 1000, 3),
                  municipalities=coverage(towns, points, graph))
    out.mkdir(exist_ok=True, parents=True)
    path = out / "hannover-cargobike.xml.gz"
    write_network(path, points, graph)
    report.update(sha256=region.digest(path), seconds=round(time.monotonic() - start, 2))
    (out / "audit.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    print(len(graph), "links", len(nodes), "nodes", report["seconds"], "seconds")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input-dir", type=Path, required=True)
    parser.add_argument("--boundary", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    export(args.input_dir, args.boundary, args.output_dir)
