"""Compile an explicit, directed bicycle profile with SUMO netconvert 1.25.0."""

import argparse
from collections import Counter, defaultdict
import json
import math
import os
from pathlib import Path
import subprocess
import time

import osmium as osm
from pyproj import Transformer

import region


def segments(refs, blocked, junctions):
    """Split at shared nodes. Never bridge a barrier or emit a self-loop."""
    part = []
    for ref in refs:
        if ref in blocked:
            if len(part) >= 2:
                yield part
            part = []
            continue
        if part and part[-1] == ref:
            continue
        if part and part[0] == ref:
            yield part
            part = part[-1:]
        part.append(ref)
        if ref in junctions and len(part) >= 2:
            yield part
            part = [ref]
    if len(part) >= 2:
        yield part


def restrictions(rows):
    rules = defaultdict(list)
    counts = Counter()
    for row in rows:
        tags = row["tags"]
        if "bicycle" in tags.get("except", "").replace(" ", "").split(";"):
            counts["exempt"] += 1
            continue
        kind = tags.get("restriction:bicycle", tags.get("restriction", ""))
        if not kind.startswith(("only_", "no_")):
            raise ValueError(f"Unknown restriction {row['id']}")
        members = row["members"]
        sources = {i for t, i, r in members if t == "w" and r == "from"}
        targets = {i for t, i, r in members if t == "w" and r == "to"}
        via = [i for t, i, r in members if t == "n" and r == "via"]
        chain = [i for t, i, r in members if t == "w" and r == "via"]
        if (row["id"] == 19342246 and kind == "no_left_turn" and
                len(members) == 1 and sources == {1413946839}):
            # The frozen source names neither the junction nor the destination.
            counts["quarantined_way"] = 1413946839
            continue
        if len(via) == 1 and not chain:
            counts["via_node"] += 1
            node = via[0]
        elif not via and kind.startswith("no_"):
            # Without path histories, conservatively forbid the last turn at any
            # matching junction, including approaches from other directions.
            counts["conservative"] += 1
            node = None
            if chain:
                sources = {chain[-1]}
        else:
            raise ValueError(f"Unsupported restriction {row['id']}")
        if not sources or not targets:
            raise ValueError(f"Incomplete restriction {row['id']}")
        for source in sources:
            rules[node, source].append((kind, targets))
    return rules, counts


def permitted(rules, via, source, target, reverse):
    for node in (via, None):
        for kind, targets in rules.get((node, source), ()):
            match = target in targets
            if source == target:
                if kind.endswith("u_turn"):
                    match &= reverse
                elif kind.endswith("straight_on"):
                    match &= not reverse
            if match != kind.startswith("only_"):
                return False
    return True


def read_source(local):
    positions, blocked, ways = {}, set(), {}
    seen, crossings = set(), set()
    for n in osm.FileProcessor(local, osm.osm.NODE):
        positions[n.id] = (n.location.lon, n.location.lat)
        if n.tags and not region.accessible(dict(n.tags)):
            blocked.add(n.id)
    for way in osm.FileProcessor(local, osm.osm.WAY):
        allowed = region.directions(dict(way.tags))
        if not any(allowed):
            continue
        refs = [n.ref for n in way.nodes]
        ways[way.id] = (refs, allowed, way.tags["highway"])
        for ref in refs:
            if ref in seen:
                crossings.add(ref)
            seen.add(ref)
    project = Transformer.from_crs(4326, 25832, always_xy=True)
    projected = {i: project.transform(*positions[i]) for i in seen if i not in blocked}
    return projected, blocked, ways, crossings


def write_plain(local, rows, out):
    rules, counts = restrictions(rows)
    points, blocked, ways, crossings = read_source(local)
    if "quarantined_way" in counts:
        ways.pop(counts["quarantined_way"], None)
    crossings.update(n for n, way in rules if n is not None)
    used, ids = set(), set()
    incoming, outgoing = defaultdict(list), defaultdict(list)
    kinds = Counter()
    with (out / "bike.edg.xml").open("x", encoding="utf-8") as stream:
        stream.write("<edges>\n")
        for way, (refs, (forward, backward), kind) in ways.items():
            for j, part in enumerate(segments(refs, blocked, crossings)):
                coords = [points[i] for i in part]
                length = sum(map(math.dist, coords, coords[1:]))
                if length < 0.01:
                    counts["degenerate"] += 1
                    continue
                for direction, allowed in ((1, forward), (-1, backward)):
                    if not allowed:
                        continue
                    u, v = (part[0], part[-1]) if direction == 1 else (part[-1], part[0])
                    key = f"cb_{way}_{u}_{v}"
                    if key in ids:
                        key += f"_{j}"
                    if key in ids:
                        raise ValueError(f"Duplicate edge {key}")
                    ids.add(key)
                    used.update((u, v))
                    incoming[v].append((key, way, u))
                    outgoing[u].append((key, way, v))
                    kinds[kind] += 1
                    shape = " ".join(f"{x:.3f},{y:.3f}" for x, y in coords[::direction])
                    stream.write(f'<edge id="{key}" from="{u}" to="{v}" allow="bicycle" '
                                 f'speed="4.167" numLanes="1" length="{length:.3f}" '
                                 f'shape="{shape}"/>\n')
        stream.write("</edges>\n")
    with (out / "bike.nod.xml").open("x", encoding="utf-8") as stream:
        stream.write("<nodes>\n")
        for i in sorted(used):
            x, y = points[i]
            stream.write(f'<node id="{i}" x="{x:.3f}" y="{y:.3f}"/>\n')
        stream.write("</nodes>\n")
    with (out / "bike.con.xml").open("x", encoding="utf-8") as stream:
        counts.update(write_turns(stream, incoming, outgoing, rules))
    return dict(nodes=len(used), links=len(ids), ways=len(ways), blocked_points=len(blocked),
                directed_by_highway=kinds, turns=counts)


def write_turns(stream, incoming, outgoing, rules):
    counts = Counter()
    stream.write("<connections>\n")
    for via, arrivals in incoming.items():
        for a, first, before in arrivals:
            dead_end = True
            for b, second, after in outgoing.get(via, ()):
                if permitted(rules, via, first, second, before == after):
                    stream.write(f'<connection from="{a}" to="{b}" fromLane="0" toLane="0"/>\n')
                    counts["connections"] += 1
                    dead_end = False
                else:
                    counts["prohibited"] += 1
            if dead_end:
                # An absent source invites SUMO to infer turns at this junction.
                stream.write(f'<connection from="{a}"/>\n')
                counts["dead_end"] += 1
    stream.write("</connections>\n")
    return counts


def expand(edges, moves):
    """Split only junctions with different turn permissions per arrival.

    Copy outgoing links per distinct allowed entry state. Their destinations
    still encode the original incoming edge at the next junction.
    """
    groups = defaultdict(dict)
    ends = {}
    for key, (_, v, _) in edges.items():
        allowed = frozenset(moves.get(key, ()))
        states = groups[v]
        if allowed not in states:
            states[allowed] = str(v) if not states else f"{v}_{len(states)}"
        ends[key] = states[allowed]
    result = {}
    for key, (u, _, length) in edges.items():
        origins = ([name for allowed, name in groups[u].items() if key in allowed]
                   if u in groups else [str(u)])
        for i, origin in enumerate(origins):
            name = key if not i else f"{key}~{i}"
            result[name] = (origin, ends[key], length)
    return result


def matrix(edges):
    import numpy as np
    from scipy.sparse import csr_matrix

    ids = {}
    rows, cols, costs = [], [], []
    for u, v, length in edges.values():
        rows.append(ids.setdefault(u, len(ids)))
        cols.append(ids.setdefault(v, len(ids)))
        costs.append(length)
    # Keep the shortest parallel edge, never the sum of their lengths.
    order = np.lexsort((costs, cols, rows))
    u, v = np.asarray(rows)[order], np.asarray(cols)[order]
    distinct = np.r_[True, (np.diff(u) != 0) | (np.diff(v) != 0)]
    return ids, csr_matrix((np.asarray(costs)[order][distinct], (u[distinct], v[distinct])),
                           shape=(len(ids), len(ids)))


def connected(edges):
    import numpy as np
    from scipy.sparse.csgraph import connected_components

    if not edges:
        raise ValueError("Empty bike network")
    ids, graph = matrix(edges)
    _, labels = connected_components(graph, directed=True, connection="strong")
    largest = np.bincount(labels).argmax()
    nodes = {node for node, i in ids.items() if labels[i] == largest}
    if len(nodes) < 2:
        raise ValueError("No return paths")
    return {k: edge for k, edge in edges.items() if edge[0] in nodes and edge[1] in nodes}


def convert(source, home, out):
    start = time.monotonic()
    exe = (home / "bin" / ("netconvert.exe" if os.name == "nt" else "netconvert")).resolve()
    version = subprocess.check_output([exe, "--version"], text=True).splitlines()[0]
    if version != "Eclipse SUMO netconvert 1.25.0":
        raise ValueError(f"Expected SUMO 1.25.0, found {version}")
    local, turns = source / "highways.osm.pbf", source / "restrictions.json"
    manifest = json.loads((source / "source.json").read_text(encoding="utf-8"))
    for path in (local, turns):
        if region.digest(path) != manifest["sha256"][path.name]:
            raise ValueError(f"Changed input {path}")
    out.mkdir(exist_ok=True, parents=True)
    stats = write_plain(local, json.loads(turns.read_text(encoding="utf-8")), out)
    print(stats, flush=True)
    cmd = ["--node-files", "bike.nod.xml", "--edge-files", "bike.edg.xml",
           "--connection-files", "bike.con.xml", "--offset.disable-normalization",
           "--no-internal-links", "--precision", "3", "--output-file", "bike.net.xml.gz"]
    with (out / "netconvert.log").open("x") as log:
        subprocess.run([exe, *cmd], cwd=out, env=dict(os.environ, SUMO_HOME=str(home.resolve())),
                       check=True, stdout=log, stderr=subprocess.STDOUT)
    stats.update(version=version, cmd=cmd, seconds=round(time.monotonic() - start, 2),
                 source=manifest, sha256={p.name: region.digest(p) for p in out.glob("bike.*")})
    (out / "sumo.json").write_text(json.dumps(stats, indent=2), encoding="utf-8")
    print("SUMO complete", stats["seconds"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input-dir", type=Path, required=True)
    parser.add_argument("--sumo-home", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    convert(args.input_dir, args.sumo_home, args.output_dir)
