"""Integration checks against the frozen, local Hannover inputs."""

import sys
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

import almstadtweg as bike


class CorridorTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.osm = ET.parse(inputs / "mitte.osm")
        cls.direct = ET.parse(inputs / "mitte-direct.xml")
        cls.sumo = ET.parse(sumo_path)

    def export(self):
        return bike.export(self.osm, self.direct, self.sumo)

    def test_round_trip(self):
        xml, audit = self.export()
        root = ET.fromstring(xml)
        nodes = root.findall("nodes/node")
        links = root.findall("links/link")
        self.assertEqual(13, len(nodes))
        self.assertEqual(24, len({e.get("id") for e in links}))
        self.assertEqual(48, audit["turns"])
        self.assertEqual({"cargobike"}, {e.get("modes") for e in links})
        self.assertTrue(all(0 < float(e.get("freespeed")) <= 4.167 for e in links))
        self.assertEqual("EPSG:25832", root.findtext("attributes/attribute"))
        node = root.find("nodes/node[@id='cb_25529748']")
        self.assertAlmostEqual(548509.837, float(node.get("x")), places=2)
        self.assertAlmostEqual(5803113.057, float(node.get("y")), places=2)
        lengths = {(e.get("from"), e.get("to")): float(e.get("length")) for e in links}
        route = "1029492805 1524991198 1524991259 1524991267 1524991300 1524991337 25529748 "
        route += "1524991385 1524991358 1356419043 25529741"
        nodes = ["cb_" + n for n in route.split()]
        for path in (nodes, nodes[::-1]):
            self.assertAlmostEqual(626.1902, sum(lengths[pair] for pair in zip(path, path[1:])), places=3)

    def test_blocked_intermediate_node_stops_export(self):
        node = self.osm.find("node[@id='34037451']")
        barrier = ET.SubElement(node, "tag", k="barrier", v="bollard")
        try:
            with self.assertRaisesRegex(ValueError, "34037451"):
                self.export()
        finally:
            node.remove(barrier)

    def test_lost_reverse_lane_stops_export(self):
        lane = self.sumo.find("edge[@id='-139151589']/lane")
        previous = lane.attrib["allow"]
        lane.set("allow", "pedestrian")
        try:
            with self.assertRaisesRegex(ValueError, "-139151589"):
                self.export()
        finally:
            lane.set("allow", previous)

    def test_lost_turn_stops_export(self):
        turn = self.sumo.find("connection[@from='-139151589'][@to='39991999#0']")
        turn.set("disallow", "bicycle")
        try:
            with self.assertRaisesRegex(ValueError, "39991999#0"):
                self.export()
        finally:
            del turn.attrib["disallow"]

    def test_shifted_projection_stops_export(self):
        location = self.sumo.find("location")
        old = location.attrib["netOffset"]
        location.set("netOffset", "1.00,0.00")
        try:
            with self.assertRaisesRegex(ValueError, "projection"):
                self.export()
        finally:
            location.set("netOffset", old)


if __name__ == "__main__":
    inputs = Path(sys.argv.pop(1))
    sumo_path = Path(sys.argv.pop(1))
    unittest.main()
