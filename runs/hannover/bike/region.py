"""Extract complete OSM highways intersecting Region Hannover plus 3 km."""

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import time

import geopandas as gpd
import osmium as osm
import shapely


ROADS = {"cycleway", "path", "track", "residential", "living_street", "service",
         "unclassified", "road", "primary", "secondary", "tertiary",
         "primary_link", "secondary_link", "tertiary_link"}
EXPLICIT = {"footway", "pedestrian", "bridleway", "trunk", "trunk_link"}
YES = {"yes", "designated", "official"}


def accessible(tags):
    if tags.get("barrier", "no") != "no" or tags.get("motorroad") == "yes":
        return False
    if any(key.startswith(("maxwidth", "maxheight")) or
           ("conditional" in key and key.split(":")[0] in
            {"access", "vehicle", "bicycle", "oneway", "cargo_bike"}) for key in tags):
        return False
    return all(tags.get(k, "yes") in YES for k in ("access", "vehicle", "bicycle", "cargo_bike"))


def directions(tags):
    """Conservative static profile, with explicit cycle access on pedestrian facilities."""
    kind = tags.get("highway")
    if kind not in ROADS and not (kind in EXPLICIT and tags.get("bicycle") in YES):
        return False, False
    if not accessible(tags) or tags.get("area") == "yes" or tags.get("construction"):
        return False, False
    rule = tags.get("oneway", "yes" if tags.get("junction") == "roundabout" else "no")
    if any(tags.get(k, "").startswith("opposite")
           for k in ("cycleway", "cycleway:left", "cycleway:right", "cycleway:both")):
        rule = "no"
    rule = tags.get("oneway:bicycle", rule)

    def open_in(direction):
        return all(tags.get(k + ":" + direction, "yes") in YES
                   for k in ("access", "vehicle", "bicycle", "cargo_bike"))

    both = rule in {"no", "false", "0"}
    return ((both or rule in {"yes", "true", "1"}) and open_in("forward"),
            (both or rule == "-1") and open_in("backward"))


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def municipalities(path):
    frame = gpd.read_file(path).to_crs(25832)
    if (len(frame) != 21 or frame.NAME_3.nunique() != 21 or
            not (frame.NAME_2 == "Region Hannover").all() or
            frame.geometry.is_empty.any() or frame.geometry.isna().any()):
        raise ValueError("Expected the 21 municipalities of Region Hannover")
    frame.geometry = frame.geometry.make_valid()
    return frame


def intersecting(polygon, batch):
    if not batch:
        return set()
    ids, geometries = zip(*batch)
    hits = shapely.intersects(polygon, shapely.from_wkb(geometries))
    return {i for i, hit in zip(ids, hits) if hit}


def select(source, polygon):
    factory = osm.geom.WKBFactory()
    shapely.prepare(polygon)
    batch, ids = [], set()
    bad = 0
    ways = (osm.FileProcessor(source, osm.osm.NODE | osm.osm.WAY)
            .with_locations("sparse_mem_array")
            .with_filter(osm.filter.EntityFilter(osm.osm.WAY))
            .with_filter(osm.filter.KeyFilter("highway")))
    for way in ways:
        try:
            geometry = factory.create_linestring(way)
        except (RuntimeError, osm.InvalidLocationError):
            if any(not n.location.valid() for n in way.nodes):
                raise ValueError(f"Incomplete source way {way.id}")
            bad += 1
            continue
        batch.append((way.id, geometry))
        if len(batch) == 16384:
            ids.update(intersecting(polygon, batch))
            batch.clear()
    ids.update(intersecting(polygon, batch))
    return ids, bad


def extract(source, boundary, out):
    start = time.monotonic()
    out.mkdir(exist_ok=True, parents=True)
    towns = municipalities(boundary)
    area = towns.geometry.union_all().buffer(3000)
    polygon = gpd.GeoSeries([area], crs=25832).to_crs(4326).iloc[0]
    with osm.io.Reader(str(source)) as reader:
        header = reader.header()
        stamp = header.get("osmosis_replication_timestamp")
        bbox = header.box()
        if not shapely.box(bbox.bottom_left.lon, bbox.bottom_left.lat,
                           bbox.top_right.lon, bbox.top_right.lat).covers(polygon):
            raise ValueError("Source bounds do not cover the required area")
    print(stamp, sorted(towns.NAME_3), polygon.bounds, flush=True)
    ids, bad = select(source, polygon)
    if not ids:
        raise ValueError("No matching highways")
    print("Selected", len(ids), "ways", time.monotonic() - start, flush=True)
    local = out / "highways.osm.pbf"
    kinds = Counter()
    with osm.BackReferenceWriter(local, ref_src=source, remove_tags=False) as writer:
        for way in osm.FileProcessor(source, osm.osm.WAY).with_filter(osm.filter.IdFilter(ids)):
            writer.add_way(way)
            kinds[way.tags["highway"]] += 1
    if sum(kinds.values()) != len(ids):
        raise ValueError("Lost ways while extracting")
    restrictions = []
    count = 0
    for rel in osm.FileProcessor(source, osm.osm.RELATION):
        if not any(k.k.startswith("restriction") for k in rel.tags):
            continue
        count += 1
        members = [(m.type, m.ref, m.role) for m in rel.members]
        if any(t == "w" and ref in ids for t, ref, role in members):
            restrictions.append(dict(id=rel.id, tags=dict(rel.tags), members=members))
    if not count:
        raise ValueError("Source is missing OSM restrictions")
    turns = out / "restrictions.json"
    turns.write_text(json.dumps(restrictions), encoding="utf-8")
    files = [source, local, turns, *(boundary.with_suffix(ext) for ext in
                                    (".shp", ".shx", ".prj", ".dbf"))]
    report = dict(timestamp=stamp, source=source.name, attribution="© OpenStreetMap contributors, ODbL 1.0",
                  buffer_m=3000, crs="EPSG:25832", municipalities=sorted(towns.NAME_3),
                  ways=len(ids), highways=kinds, degenerate_source_ways=bad,
                  restrictions=len(restrictions), sha256={p.name: digest(p) for p in files},
                  seconds=round(time.monotonic() - start, 2))
    (out / "source.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(report["seconds"], kinds.most_common(10), len(restrictions), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--boundary", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    extract(args.source, args.boundary, args.output_dir)
