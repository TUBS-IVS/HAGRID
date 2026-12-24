"""Regression tests for the audited Hannover bicycle corridor."""

import unittest
from xml.etree import ElementTree as ET

import almstadtweg as bike


class AccessTest(unittest.TestCase):
    def test_explicit_counterflow_overrides_road_direction_only(self):
        tags = {"oneway": "yes"}
        self.assertTrue(bike.permitted(tags, forward=True))
        self.assertFalse(bike.permitted(tags, forward=False))
        tags["oneway:bicycle"] = "no"
        self.assertTrue(bike.permitted(tags, forward=False))
        tags["bicycle:backward"] = "no"
        self.assertFalse(bike.permitted(tags, forward=False))

    def test_denials_are_not_overridden_by_bike_mode(self):
        for key, value in [
            ("access", "private"), ("bicycle", "no"), ("bicycle", "dismount"),
            ("vehicle", "destination"), ("barrier", "bollard"), ("highway", "steps"),
            ("bicycle:conditional", "yes @ (Mo-Fr)"), ("oneway:bicycle", "reversible"),
            ("maxwidth", "0.9"),
        ]:
            with self.subTest(key=key):
                self.assertFalse(bike.permitted({key: value}, forward=True))

    def test_only_separate_paths_with_reviewed_width(self):
        self.assertTrue(bike.separate({"highway": "cycleway", "width": "2"}))
        path = {"highway": "path", "width": "3", "bicycle": "designated"}
        self.assertTrue(bike.separate(path))
        for change in [{"width": "1"}, {"width": "unknown"}, {"width": "nan"},
                       {"bicycle": "yes"}, {"highway": "residential"}]:
            self.assertFalse(bike.separate(path | change))

    def test_turn_must_use_the_checked_lane_including_returns(self):
        edges = {"a": ("1", "2", "0"), "b": ("2", "1", "1")}
        turns = {("a", "0", "b", "1"), ("b", "1", "a", "0")}
        self.assertEqual(2, bike.check_turns(edges, turns))
        with self.assertRaises(ValueError):
            bike.check_turns(edges, {("a", "0", "b", "0"), ("b", "1", "a", "0")})

    def test_allowed_lane_and_connection_classes(self):
        for attrs, expected in [({}, True), ({"allow": "bicycle pedestrian"}, True),
                                ({"allow": "passenger"}, False), ({"disallow": "all"}, False),
                                ({"disallow": "bicycle"}, False)]:
            self.assertEqual(expected, bike.allows_bike(ET.Element("lane", attrs)))

    def test_via_ways_and_interior_nodes_block_export(self):
        for members in [[("w", 39991999)], [("n", 34037451)]]:
            with self.assertRaises(ValueError):
                bike.check_members(members, {34037451})


if __name__ == "__main__":
    unittest.main()
