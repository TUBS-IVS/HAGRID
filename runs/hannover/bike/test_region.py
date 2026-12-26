"""Regional bicycle import regression tests, independent of production data."""

import gzip
from importlib.util import find_spec
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from xml.etree import ElementTree as ET

for dependency in ("osmium", "geopandas", "scipy"):
    if find_spec(dependency) is None:
        raise unittest.SkipTest(f"Regional bike import requires {dependency}")

import region
from classify_links import classify


class ClassificationTest(unittest.TestCase):
    def setUp(self):
        from export_bikes import write_network

        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.highways = root / "highways.osm"
        self.highways.write_text(
            '<osm version="0.6"><way id="10"><nd ref="1"/><nd ref="2"/>'
            '<tag k="highway" v="residential"/><tag k="surface" v="gravel"/>'
            '<tag k="incline" v="5%"/></way></osm>', encoding="utf-8")
        self.network = root / "network.xml.gz"
        self.output = root / "classified.xml.gz"
        self.raster = root / "elevation.tif"
        write_network(self.network, {"1": (550005, 5800015), "2": (550015, 5800005)},
                      {"cb_10_1_2": ("1", "2", 18.5), "cb_10_2_1": ("2", "1", 18.5)})
        audit = dict(source=dict(crs="EPSG:25832", sha256={
            "highways.osm.pbf": region.digest(self.highways)}),
            sha256=region.digest(self.network), nodes=2, links=2)
        (root / "audit.json").write_text(json.dumps(audit), encoding="utf-8")

    def write_raster(self, *, crs="EPSG:25832", count=1, value=51.25, origin=550000,
                     unit=None, masked=False):
        import numpy as np
        import rasterio

        with rasterio.open(self.raster, "w", driver="GTiff", width=2, height=2, count=count,
                           dtype="float32", crs=crs, nodata=-9999,
                           transform=rasterio.transform.from_origin(origin, 5800020, 10, 10)) as dst:
            dst.write(np.array([[0, 17], [23, value]], dtype="float32"), 1)
            if unit:
                dst.set_band_unit(1, unit)
            if masked:
                dst.write_mask(np.array([[255, 255], [255, 0]], dtype="uint8"))

    def test_without_raster_keeps_2d_nodes_and_directional_classes(self):
        classify(self.highways, self.network, self.output)
        root = ET.fromstring(gzip.decompress(self.output.read_bytes()))
        self.assertEqual(root.findall("nodes/node[@z]"), [])
        classes = root.findall("links/link/attributes/attribute[@name='bikeClass']")
        self.assertEqual([a.text for a in classes],
                         ["residential|gravel|up", "residential|gravel|down"])

    @unittest.skipUnless(find_spec("rasterio"), "Elevation requires rasterio")
    def test_interpolates_between_cell_centres_without_a_height_step(self):
        from classify_links import elevated_lines

        self.write_raster(value=60)
        lines = ['<attribute name="coordinateReferenceSystem">EPSG:25832</attribute>',
                 '<node id="centre" x="550010" y="5800010"/>',
                 '<node id="edge" x="550001" y="5800019"/>']
        audit = dict(source=dict(crs="EPSG:25832"), nodes=2)
        _, middle, edge = list(elevated_lines(lines, self.raster, audit))
        self.assertAlmostEqual(float(ET.fromstring(middle).get("z")), 25.0)
        self.assertEqual(float(ET.fromstring(edge).get("z")), 0.0)

    @unittest.skipUnless(find_spec("rasterio"), "Elevation requires rasterio")
    def test_elevation_only_adds_z_and_keeps_real_zero(self):
        plain = self.output.with_name("plain.xml.gz")
        classify(self.highways, self.network, plain)
        self.write_raster()
        classify(self.highways, self.network, self.output, elevation=self.raster)
        root = ET.fromstring(gzip.decompress(self.output.read_bytes()))
        self.assertEqual([float(n.attrib.pop("z")) for n in root.findall("nodes/node")],
                         [0.0, 51.25])
        original = ET.fromstring(gzip.decompress(plain.read_bytes()))
        self.assertEqual(ET.tostring(root), ET.tostring(original))
        existing = self.output.read_bytes()
        with self.assertRaises(FileExistsError):
            classify(self.highways, self.network, self.output, elevation=self.raster)
        self.assertEqual(self.output.read_bytes(), existing)

    @unittest.skipUnless(find_spec("rasterio"), "Elevation requires rasterio")
    def test_cli_reports_missing_projection_without_traceback(self):
        self.write_raster(crs=None)
        result = subprocess.run(
            [sys.executable, "-B", Path(__file__).with_name("classify_links.py"),
             "--highways", self.highways, "--network", self.network,
             "--output", self.output, "--elevation", self.raster],
            capture_output=True, text=True, timeout=30)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("EPSG:25832", result.stderr)
        self.assertNotIn("Traceback", result.stderr)
        self.assertFalse(self.output.exists())

    @unittest.skipUnless(find_spec("rasterio"), "Elevation requires rasterio")
    def test_invalid_elevation_leaves_no_partial_output(self):
        for options, message in [
            (dict(crs=None), "EPSG:25832"), (dict(crs="EPSG:4326"), "EPSG:25832"),
            (dict(count=2), "band"), (dict(unit="ft"), "metre"),
            (dict(value=-9999), "cb_2"), (dict(value=float("nan")), "cb_2"),
            (dict(masked=True), "cb_2"), (dict(origin=549995), "cb_2"),
        ]:
            with self.subTest(options=options):
                self.write_raster(**options)
                before = set(self.output.parent.iterdir())
                with self.assertRaisesRegex(ValueError, message):
                    classify(self.highways, self.network, self.output, elevation=self.raster)
                self.assertEqual(set(self.output.parent.iterdir()), before)


class RegionTest(unittest.TestCase):
    def test_slope_follows_link_direction_and_missing_values_are_explicit(self):
        from classify_links import grade

        self.assertEqual(grade("5%", True), "up")
        self.assertEqual(grade("5%", False), "down")
        self.assertEqual(grade("down", False), "up")
        self.assertEqual(grade("0%", False), "flat")
        self.assertEqual(grade(None, True), "unknown")
        self.assertEqual(grade("yes", True), "unknown")

    def test_select_whole_ways_crossing_buffer_even_with_both_ends_outside(self):
        import shapely

        box = shapely.box(0, 0, 2, 1)
        lines = [shapely.LineString([(-1, y), (4, y)]) for y in (0.5, 2)]
        batch = [(i, line.wkb_hex) for i, line in enumerate(lines)]
        self.assertEqual(region.intersecting(box, batch), {0})

    def test_directions(self):
        for attrs, expected in [
            (dict(highway="residential", oneway="yes"), (True, False)),
            (dict(highway="residential", oneway="-1"), (False, True)),
            ({"highway": "residential", "oneway": "yes", "oneway:bicycle": "no"}, (True, True)),
            (dict(highway="residential", junction="roundabout"), (True, False)),
            (dict(highway="footway", bicycle="yes"), (True, True)),
            (dict(highway="footway"), (False, False)),
            (dict(highway="cycleway", access="private"), (False, False)),
            (dict(highway="cycleway", bicycle="dismount"), (False, False)),
            (dict(highway="steps", bicycle="yes"), (False, False)),
            ({"highway": "cycleway", "bicycle:forward": "no"}, (False, True)),
            ({"highway": "cycleway", "bicycle:conditional": "no @ (Mo-Fr)"}, (False, False)),
        ]:
            with self.subTest(attrs=attrs):
                self.assertEqual(region.directions(attrs), expected)
