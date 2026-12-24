"""Build the reviewed Almstadtweg benchmark, never a general road network."""

import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import subprocess
from xml.etree import ElementTree as ET


# Junctions in original OSM order. Every section must pass in both directions.
WAYS = {
    139151589: ("1524991337", "25529748"),
    139151590: ("25529748", "1524991385", "1524991358", "1356419043", "25529741"),
    26577065: ("25529748", "1356419056", "1524991411"),
    39991999: ("1524991337", "1524991300", "1524991267", "1524991259", "1524991198", "1029492805"),
}


def tags(element):
    return {t.attrib["k"]: t.attrib["v"] for t in element.findall("tag")}


def permitted(properties, forward):
    """Check access separately from the infrastructure and width requirements."""
    if properties.get("highway") == "steps" or "barrier" in properties:
        return False
    if any("conditional" in k or k.startswith("maxwidth") for k in properties):
        return False
    direction = "forward" if forward else "backward"
    for key in ("access", "vehicle", "bicycle"):
        for suffix in ("", ":" + direction):
            if properties.get(key + suffix, "yes") not in {"yes", "designated"}:
                return False
    oneway = properties.get("oneway:bicycle", properties.get("oneway", "no"))
    return oneway == "no" or oneway == ("yes" if forward else "-1")


def separate(properties):
    try:
        width = float(properties.get("width", ""))
    except ValueError:
        return False
    kind = properties.get("highway")
    return math.isfinite(width) and width >= 2 and (
        kind == "cycleway" or (kind == "path" and properties.get("bicycle") == "designated")
    )


def allows_bike(element):
    allowed = element.get("allow", "all").split()
    denied = element.get("disallow", "").split()
    return bool({"all", "bicycle"}.intersection(allowed)) and not {"all", "bicycle"}.intersection(denied)


def check_turns(edges, turns):
    """MATSim permits all adjacent links here, including immediate returns."""
    count = 0
    for incoming, (_, end, in_lane) in edges.items():
        for outgoing, (start, _, out_lane) in edges.items():
            if end != start:
                continue
            if (incoming, in_lane, outgoing, out_lane) not in turns:
                raise ValueError(f"No bicycle connection from {incoming} to {outgoing}")
            count += 1
    return count


def check_members(members, nodes):
    for kind, ref in members:
        if (kind == "w" and ref in WAYS) or (kind == "n" and ref in nodes):
            raise ValueError(f"Restriction touches {kind}{ref}, manual review required")

def sections(osm):
    from pyproj import Transformer

    transform = Transformer.from_crs(4326, 25832, always_xy=True)
    nodes = {n.get("id"): n for n in osm.findall("node")}
    ways = {int(w.attrib["id"]): w for w in osm.findall("way")}
    points = {}
    lengths = {}
    for way_id, junctions in WAYS.items():
        way = ways[way_id]
        properties = tags(way)
        if not separate(properties) or not all(permitted(properties, d) for d in (True, False)):
            raise ValueError(f"Unverified path or direction on way {way_id}")
        refs = [n.attrib["ref"] for n in way.findall("nd")]
        if refs[0] != junctions[0] or refs[-1] != junctions[-1] or len(refs) != len(set(refs)):
            raise ValueError(f"Unexpected way geometry on {way_id}")
        for ref in refs:
            node = nodes[ref]
            # All surveyed nodes are untagged. Even new informational tags require review.
            if tags(node):
                raise ValueError(f"Review node {ref} before use")
            points[ref] = transform.transform(float(node.attrib["lon"]), float(node.attrib["lat"]))
        for a, b in zip(junctions, junctions[1:]):
            path = refs[refs.index(a):refs.index(b) + 1]
            length = sum(math.dist(points[x], points[y]) for x, y in zip(path, path[1:]))
            if not math.isfinite(length) or length <= 0:
                raise ValueError(f"Invalid geometry {a} to {b}")
            lengths[way_id, a, b] = lengths[way_id, b, a] = length
    return points, lengths


def check_point(element, expected):
    xy = float(element.attrib["x"]), float(element.attrib["y"])
    if not math.dist(xy, expected) < 0.05:
        raise ValueError(f"Unexpected coordinates at {element.get('id')}")


def check_sumo(sumo, points, lengths):
    location = sumo.find("location")
    if (location.get("netOffset") != "0.00,0.00" or
            location.get("projParameter") != "+proj=utm +zone=32 +ellps=WGS84 +datum=WGS84 +units=m +no_defs"):
        raise ValueError("Unexpected SUMO projection or offset")
    junctions = {j.attrib["id"]: j for j in sumo.findall("junction")}
    lanes = {}
    edges = {}
    for edge in sumo.findall("edge"):
        name = edge.attrib["id"]
        ref = name.lstrip("-").partition("#")[0]
        if not ref.isdecimal() or int(ref) not in WAYS:
            continue
        a, b = edge.attrib["from"], edge.attrib["to"]
        key = int(ref), a, b
        check_point(junctions[a], points[a])
        usable = [lane for lane in edge.findall("lane") if allows_bike(lane)]
        if len(usable) != 1 or key in lanes or key not in lengths:
            raise ValueError(f"Missing or ambiguous SUMO bicycle lane on {name}")
        lane = usable[0]
        original = lane.find("param[@key='origId']")
        length = float(lane.attrib["length"])
        if original is None or original.get("value") != ref or not abs(length - lengths[key]) < 0.1:
            raise ValueError(f"Unexpected geometry or origin on {name}")
        lanes[key] = (name, length)
        edges[name] = (a, b, lane.attrib["index"])
    if lanes.keys() != lengths.keys():
        raise ValueError(f"Missing SUMO directions {lengths.keys() - lanes.keys()}")
    turns = {(c.get("from"), c.get("fromLane"), c.get("to"), c.get("toLane"))
             for c in sumo.findall("connection") if c.get("from") in edges and allows_bike(c)}
    return lanes, check_turns(edges, turns)


def export(osm, direct, sumo):
    points, lengths = sections(osm)
    lanes, turns = check_sumo(sumo, points, lengths)
    direct_links = {}
    for link in direct.findall("links/link"):
        ref = link.findtext("attributes/attribute[@name='origid']")
        if not ref or int(ref) not in WAYS:
            continue
        key = int(ref), link.attrib["from"], link.attrib["to"]
        if key in direct_links or key not in lengths or link.get("modes") != "bike":
            raise ValueError(f"Unexpected MATSim direction or mode on {key}")
        if not abs(float(link.attrib["length"]) - lengths[key]) < 0.05:
            raise ValueError(f"Unexpected MATSim length on {key}")
        direct_links[key] = link
    if direct_links.keys() != lengths.keys():
        raise ValueError(f"Missing MATSim directions {lengths.keys() - direct_links.keys()}")

    root = ET.Element("network")
    attributes = ET.SubElement(root, "attributes")
    ET.SubElement(attributes, "attribute", name="coordinateReferenceSystem",
                  attrib={"class": "java.lang.String"}).text = "EPSG:25832"
    nodes = ET.SubElement(root, "nodes")
    originals = {n.attrib["id"]: n for n in direct.findall("nodes/node")}
    for ref in sorted({a for _, a, _ in lengths}):
        node = originals[ref]
        check_point(node, points[ref])
        ET.SubElement(nodes, "node", id="cb_" + ref, x=node.attrib["x"], y=node.attrib["y"])

    links = ET.SubElement(root, "links", capperiod="01:00:00")
    audit = {"turns": turns, "links": {}}
    for key, link in sorted(direct_links.items()):
        way, a, b = key
        name = f"cb_{way}_{a}_{b}"
        edge, distance = lanes[key]
        speed = float(link.attrib["freespeed"])
        capacity = float(link.attrib["capacity"])
        if not (0 < speed < math.inf and 0 < capacity < math.inf):
            raise ValueError(f"Invalid MATSim speed or capacity on {name}")
        ET.SubElement(links, "link", id=name, attrib={"from": "cb_" + a}, to="cb_" + b,
                      modes="cargobike", length=link.attrib["length"], oneway="1",
                      freespeed=str(min(speed, 4.167)), capacity=str(capacity), permlanes="1")
        audit["links"][name] = dict(osm=way, osm_m=lengths[key], sumo=edge, sumo_m=distance,
                                    direct=link.attrib["id"], direct_m=float(link.attrib["length"]))
    ET.indent(root)
    header = (b'<?xml version="1.0" encoding="UTF-8"?>\n'
              b'<!DOCTYPE network SYSTEM "http://www.matsim.org/files/dtd/network_v2.dtd">\n')
    return header + ET.tostring(root, encoding="utf-8") + b"\n", audit

def digest(path, expected=None):
    with path.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if expected and actual != expected:
        raise ValueError(f"Unreviewed input {path.name}, SHA-256 {actual}")
    return actual


def restrictions(source, osm):
    import osmium

    # The small highway extract has no relations. Check every node, including
    # shape points, and every way against the original state-wide relations.
    nodes = {int(n.attrib["ref"]) for w in osm.findall("way") if int(w.attrib["id"]) in WAYS
             for n in w.findall("nd")}
    count = 0
    for relation in osmium.FileProcessor(source, osmium.osm.RELATION):
        if ("restriction" in relation.tags.get("type", "") or
                any(t.k.startswith("restriction") for t in relation.tags)):
            count += 1
            check_members(((m.type, m.ref) for m in relation.members), nodes)
    if not count:
        raise ValueError("Missing OSM restriction relations")
    return count


def convert(home, osm, output, hashes):
    exe = home / "bin" / ("netconvert.exe" if os.name == "nt" else "netconvert")
    version = subprocess.check_output([exe, "--version"], text=True).splitlines()[0]
    if version != "Eclipse SUMO netconvert 1.25.0":
        raise ValueError(f"Unreviewed netconvert version {version}")
    types = home / "data/typemap"
    road = types / "osmNetconvert.typ.xml"
    bike = types / "osmNetconvertBicycle.typ.xml"
    hashes[road.name] = digest(road, "e3de4b6aadd2e6bf0d0f6186d84c621bbf807e65b81bba9aec8fe0d7b0d77786")
    hashes[bike.name] = digest(bike, "b2b446eb67a8f4ab4d77f52079a0e3155c9a3fb9d8f83a92c5cca69696594953")
    with (output / "netconvert.log").open("x") as log:
        subprocess.run([exe, "--osm-files", osm, "--output-file", output / "mitte.net.xml",
                        "--type-files", f"{road},{bike}", "--osm.bike-access", "--osm.lane-access",
                        "--osm.all-attributes", "--output.original-names", "--proj.utm",
                        "--offset.disable-normalization", "--no-internal-links"],
                       env=dict(os.environ, SUMO_HOME=str(home)), check=True,
                       stdout=log, stderr=subprocess.STDOUT)
    return version


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "input-dir", "sumo-home", "output-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    osm_path = args.input_dir / "mitte.osm"
    direct_path = args.input_dir / "mitte-direct.xml"
    hashes = {
        args.source.name: digest(args.source, "1aa9041d182b5ac5bf4a52a2eb15ad725fffd322223147ea1ef1c418d580b118"),
        osm_path.name: digest(osm_path, "809a50141e72ccf830fd8e79f3d472a34846212019d8a87d8729e2a21f285910"),
        direct_path.name: digest(direct_path),
    }
    osm = ET.parse(osm_path)
    count = restrictions(args.source, osm)
    out = args.output_dir
    out.mkdir(parents=True)
    version = convert(args.sumo_home.resolve(), osm_path, out, hashes)
    xml, audit = export(osm, ET.parse(direct_path), ET.parse(out / "mitte.net.xml"))
    audit.update(sha256=hashes, netconvert=version, restrictions_checked=count,
                 snapshot="2026-01-01T21:21:30Z", source="© OpenStreetMap contributors, ODbL 1.0",
                 crs="EPSG:25832", network_sha256=hashlib.sha256(xml).hexdigest())
    (out / "audit.json").write_text(json.dumps(audit, indent=2, ensure_ascii=False), encoding="utf-8")
    (out / "almstadtweg.xml").write_bytes(xml)
    print(f"{out}: {len(audit['links'])} directed links, {audit['turns']} turns, {count} restrictions checked")


if __name__ == "__main__":
    main()
