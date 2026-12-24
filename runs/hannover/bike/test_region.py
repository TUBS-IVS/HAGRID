"""Regional bicycle import regression tests, independent of production data."""

from importlib.util import find_spec
import unittest

for dependency in ("osmium", "geopandas", "scipy"):
    if find_spec(dependency) is None:
        raise unittest.SkipTest(f"Regional bike import requires {dependency}")

import region


class RegionTest(unittest.TestCase):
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
