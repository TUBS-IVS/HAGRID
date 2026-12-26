"""Add OSM classes and optional node elevations to the audited regional export."""

import argparse
from collections import Counter
import gzip
import json
import math
import os
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from xml.sax.saxutils import escape

import osmium as osm

from region import digest


def grade(value, forward):
    if value in ("up", "down"):
        slope = 1 if value == "up" else -1
    else:
        try:
            slope = float((value or "").removesuffix("%").removesuffix("°"))
        except ValueError:
            return "unknown"
        if not math.isfinite(slope):
            return "unknown"
    if slope == 0:
        return "flat"
    return "up" if (slope > 0) == forward else "down"


def elevation_window(col, row, width, height):
    """Interpolate between pixel centres, clamping the outer half pixel to the edge."""
    x = min(width - 1, max(0, round(col - 0.5, 9)))
    y = min(height - 1, max(0, round(row - 0.5, 9)))
    left, top = int(x), int(y)
    return (left, top, 1 + math.ceil(x) - left, 1 + math.ceil(y) - top), x - left, y - top


def elevated_lines(lines, path, audit):
    """Read at most four neighbouring pixels per node without loading the entire DEM."""
    import rasterio

    if not path.is_file():
        raise FileNotFoundError(path)
    if audit["source"].get("crs") != "EPSG:25832":
        raise ValueError("Expected network CRS EPSG:25832 in audit.json")
    with rasterio.open(path, driver="GTiff") as raster:
        if raster.crs != rasterio.CRS.from_epsg(25832):
            raise ValueError("Elevation GeoTIFF must use EPSG:25832")
        if raster.count != 1:
            raise ValueError("Elevation GeoTIFF must have exactly one band")
        unit = (raster.units[0] or "").strip().lower()
        if unit not in ("", "m", "meter", "meters", "metre", "metres"):
            raise ValueError(f"Expected elevation in metres, got {unit!r}")
        scale, offset = raster.scales[0], raster.offsets[0]
        pixel = ~raster.transform
        pattern = re.compile(r'<node id="([^"]+)" x="([^"]+)" y="([^"]+)"/>')
        projected = False
        nodes = 0
        for line in lines:
            if 'name="coordinateReferenceSystem">EPSG:25832</attribute>' in line:
                projected = True
            if not line.startswith("<node "):
                yield line
                continue
            if not projected:
                raise ValueError("Expected network CRS EPSG:25832 in XML")
            match = pattern.fullmatch(line.rstrip())
            if not match:
                raise ValueError(f"Unexpected node layout {line[:100]}")
            node, x, y = match.groups()
            col, row = pixel * (float(x), float(y))
            if not (0 <= col < raster.width and 0 <= row < raster.height):
                raise ValueError(f"Node {node} ({x}, {y}) outside elevation raster")
            window, dx, dy = elevation_window(col, row, raster.width, raster.height)
            sample = raster.read(1, window=rasterio.windows.Window(*window), masked=True)
            if sample.mask.any() or (raster.nodata is not None and (sample.data == raster.nodata).any()):
                raise ValueError(f"NoData elevation at node {node} ({x}, {y})")
            values = sample.data.astype(float, copy=False)
            upper = (1 - dx) * values[0, 0] + dx * values[0, -1]
            lower = (1 - dx) * values[-1, 0] + dx * values[-1, -1]
            z = ((1 - dy) * upper + dy * lower) * scale + offset
            if not math.isfinite(z):
                raise ValueError(f"Non-finite elevation at node {node} ({x}, {y})")
            nodes += 1
            yield line.rstrip()[:-2] + f' z="{z}"/>\n'
        if nodes != audit["nodes"]:
            raise ValueError("Missing or repeated nodes")


def classify(highways, network, output, elevation=None):
    if output.exists():
        raise FileExistsError(output)
    audit = json.loads(network.with_name("audit.json").read_text(encoding="utf-8"))
    if (digest(highways) != audit["source"]["sha256"]["highways.osm.pbf"]
            or digest(network) != audit["sha256"]):
        raise ValueError("Network and OSM extract must match audit.json")
    ways = {}
    for way in osm.FileProcessor(highways, osm.osm.WAY):
        incline = way.tags.get("incline")
        refs = [n.ref for n in way.nodes] if incline else None
        surface = way.tags.get("surface", "unknown")
        if not re.fullmatch("[a-z0-9_]+", surface):
            surface = "unknown"
        ways[way.id] = (way.tags["highway"], surface, incline, refs)
    with TemporaryDirectory(dir=output.parent) as folder:
        tmp = Path(folder) / output.name
        with gzip.open(network, "rt", encoding="utf-8") as src, gzip.open(
                tmp, "xt", encoding="utf-8", compresslevel=4) as dst:
            lines = elevated_lines(src, elevation, audit) if elevation is not None else src
            counts = write_classified(lines, dst, ways)
        if sum(counts.values()) != audit["links"]:
            raise ValueError("Missing or repeated links")
        # Publish only a complete file, failing if another writer won the race.
        if os.name == "nt":
            tmp.rename(output)
        else:
            output.hardlink_to(tmp)
    print(dict(counts), digest(output))


def write_classified(lines, dst, ways):
    counts = Counter()
    # Only the single-line link layout generated by export_bikes.py is accepted.
    pattern = re.compile(r'<link id="cb_(\d+)_(\d+)_(\d+)')
    for line in lines:
        if not line.startswith("<link "):
            dst.write(line)
            continue
        match = pattern.match(line)
        if not match or not line.rstrip().endswith("/>"):
            raise ValueError(f"Unexpected link layout {line[:100]}")
        way, u, v = map(int, match.groups())
        highway, surface, incline, refs = ways[way]
        slope = "unknown"
        if refs and refs.count(u) == refs.count(v) == 1:
            slope = grade(incline, refs.index(u) < refs.index(v))
        counts[slope] += 1
        label = escape(f"{highway}|{surface}|{slope}")
        dst.write(line.rstrip()[:-2] + '><attributes><attribute name="bikeClass" '
                  f'class="java.lang.String">{label}</attribute></attributes></link>\n')
    return counts


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--highways", type=Path, required=True)
    parser.add_argument("--network", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--elevation", type=Path,
                        help="Local single-band GeoTIFF in EPSG:25832 with elevations in metres")
    args = parser.parse_args()
    try:
        classify(args.highways, args.network, args.output, args.elevation)
    except (OSError, ValueError, ImportError) as error:
        parser.error(str(error))
