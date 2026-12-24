"""Prevent bicycle network import and turn regressions."""

from importlib.util import find_spec
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

for dependency in ("osmium", "geopandas", "scipy"):
    if find_spec(dependency) is None:
        raise unittest.SkipTest(f"Regional bike import requires {dependency}")

import sumo_region as sr


class NetworkTest(unittest.TestCase):
    @unittest.skipUnless(os.environ.get("SUMO_HOME"), "Set SUMO_HOME to SUMO 1.25.0")
    def test_sumo_roundtrip_keeps_a_prohibited_turn_closed(self):
        import export_bikes
        import osmium
        import region

        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "tiny.osm"
            source.write_text(
                '<osm version="0.6"><node id="1" lat="52.370" lon="9.720"/>'
                '<node id="2" lat="52.370" lon="9.721"/><node id="3" lat="52.371" lon="9.721"/>'
                '<way id="10"><nd ref="1"/><nd ref="2"/><tag k="highway" v="residential"/>'
                '<tag k="oneway" v="yes"/></way><way id="20"><nd ref="2"/><nd ref="3"/>'
                '<tag k="highway" v="footway"/><tag k="bicycle" v="yes"/></way></osm>',
                encoding="utf-8")
            local = root / "highways.osm.pbf"
            with osmium.SimpleWriter(local) as writer:
                for obj in osmium.FileProcessor(source):
                    writer.add(obj)
            turns = root / "restrictions.json"
            restriction = dict(id=1, tags=dict(restriction="no_left_turn"),
                               members=[("w", 10, "from"), ("n", 2, "via"), ("w", 20, "to")])
            turns.write_text(json.dumps([restriction]))
            sums = {p.name: region.digest(p) for p in (local, turns)}
            (root / "source.json").write_text(json.dumps({"sha256": sums}))
            out = root / "sumo"
            sr.convert(root, Path(os.environ["SUMO_HOME"]), out)
            manifest = json.loads((out / "sumo.json").read_text())
            coords, edges, moves, audit = export_bikes.read_graph(out, manifest)
            self.assertEqual(len(coords), 3)
            self.assertEqual(len(edges), 3)
            self.assertNotIn("cb_10_1_2", moves)
            self.assertEqual(audit["accepted"], 2)
            self.assertEqual(set(sr.connected(sr.expand(edges, moves))),
                             {"cb_20_2_3", "cb_20_3_2"})

    def test_explicit_dead_end_disables_invented_sumo_connections(self):
        from io import StringIO
        out = StringIO()
        counts = sr.write_turns(out, {2: [("a", 10, 1)]}, {2: [("b", 20, 3)]},
                                {(2, 10): [("no_left_turn", {20})]})
        self.assertIn('<connection from="a"/>', out.getvalue())
        self.assertEqual(counts["prohibited"], 1)

    def test_sumo_permission_and_length_are_both_checked(self):
        from xml.etree import ElementTree as ET
        import export_bikes

        edge = ET.fromstring('<edge id="cb_1_2_3" from="2" to="3">'
                             '<lane index="0" allow="bicycle" length="7"/></edge>')
        expected = {"cb_1_2_3": (2, 3, 7)}
        export_bikes.verify_edge(edge, expected)
        edge[0].set("allow", "passenger")
        with self.assertRaises(ValueError):
            export_bikes.verify_edge(edge, expected)
        edge[0].set("allow", "bicycle")
        edge[0].set("length", "6")
        with self.assertRaises(ValueError):
            export_bikes.verify_edge(edge, expected)

    def test_parallel_links_use_shortest_distance(self):
        ids, graph = sr.matrix({"a": ("1", "2", 7), "b": ("1", "2", 6)})
        self.assertEqual(graph[ids["1"], ids["2"]], 6)

    def test_barrier_removes_crossing_and_preserves_ends(self):
        parts = sr.segments([1, 2, 3, 4, 5, 6], {3}, {5})
        self.assertEqual(list(parts), [[1, 2], [4, 5], [5, 6]])

    def test_roundtrip_loop_split(self):
        self.assertEqual(list(sr.segments([1, 2, 3, 1], set(), set())), [[1, 2, 3], [3, 1]])

    def test_restrictions_and_exemption(self):
        rel = dict(id=1, tags=dict(restriction="no_left_turn"),
                   members=[("w", 10, "from"), ("n", 2, "via"), ("w", 20, "to")])
        rules, _ = sr.restrictions([rel])
        self.assertFalse(sr.permitted(rules, 2, 10, 20, False))
        self.assertTrue(sr.permitted(rules, 2, 10, 30, False))
        rel["tags"]["except"] = "bus;bicycle"
        rules, _ = sr.restrictions([rel])
        self.assertTrue(sr.permitted(rules, 2, 10, 20, False))

    def test_known_incomplete_relation_quarantines_its_only_way(self):
        broken = dict(id=19342246, tags=dict(restriction="no_left_turn"),
                      members=[("w", 1413946839, "from")])
        rules, counts = sr.restrictions([broken])
        self.assertEqual(counts["quarantined_way"], 1413946839)
        with self.assertRaises(ValueError):
            sr.restrictions([dict(broken, id=1)])

    def test_only_and_uturn(self):
        self.assertFalse(sr.permitted({(2, 10): [("only_right_turn", {20})]}, 2, 10, 30, False))
        rules = {(2, 10): [("no_u_turn", {10})]}
        self.assertTrue(sr.permitted(rules, 2, 10, 10, False))
        self.assertFalse(sr.permitted(rules, 2, 10, 10, True))

    def test_split_cannot_reintroduce_blocked_turn(self):
        edges = {"a": (1, 2, 6), "b": (3, 2, 8), "c": (2, 4, 7), "d": (2, 5, 9)}
        moves = {"a": {"d"}, "b": {"c", "d"}}
        graph = sr.expand(edges, moves)
        self.assertEqual({(a.split("~")[0], b.split("~")[0])
                          for a, (_, v, _) in graph.items()
                          for b, (u, _, _) in graph.items() if v == u},
                         {("a", "d"), ("b", "c"), ("b", "d")})

    def test_largest_strong_component_only(self):
        edges = {"a": ("1", "2", 7), "b": ("2", "1", 8), "c": ("2", "3", 9)}
        self.assertEqual(set(sr.connected(edges)), {"a", "b"})
