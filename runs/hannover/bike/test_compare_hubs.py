"""Checks for ranking complete, demand-matched microhub experiments."""

import gzip
from pathlib import Path
import tempfile
import unittest

from compare_hubs import rank, infrastructure, check_handovers, costs


class CompareTest(unittest.TestCase):
    def test_selected_service_must_be_delivered_and_daily_cost_is_not_charged_twice(self):
        allocation = dict(parcels=[dict(id="p", mode="cargobike", hub="hub", source="depot",
                                        operator="wl", chain="am")],
                          rules=[dict(hub=dict(id="hub", fixedEurPerDay=7), operator="wl",
                                      chainId="am", bikeCount=2, bikeProfile=dict(fixedEurPerDay=15))])
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "carriers.xml.gz"
            for missed in (0, 1):
                data = dict(carrierMode="cargobike", carrierType="delivery", hubId="hub",
                            operator="wl", waveId="am", sourceId="depot", costTotal=20, costFix=15,
                            missedParcels=missed, totalDistanceMeters=1500, totalTravelTimeSeconds=600)
                attrs = "".join(f'<attribute name="{k}">{v}</attribute>' for k, v in data.items())
                with gzip.open(path, "wt", encoding="utf-8") as out:
                    out.write(f'''<carriers><carrier id="c"><attributes>{attrs}</attributes>
                      <services><service id="s"><attributes>
                      <attribute name="parcelIds">["p"]</attribute></attributes></service></services>
                      <plans><plan selected="true"><tour><act type="service" serviceId="s"/></tour>
                      </plan></plans></carrier></carriers>''')
                if missed:
                    with self.assertRaisesRegex(ValueError, "Incomplete"):
                        costs(path, allocation)
                else:
                    result = costs(path, allocation)
                    self.assertEqual(result["costEur"], 42)
                    self.assertEqual(result["bikeKm"], 1.5)
                    self.assertEqual(result["travelHours"], round(600 / 3600, 6))

    def test_correct_total_at_wrong_wave_is_not_a_valid_handover(self):
        parcels = [dict(mode="cargobike", source="depot", hub="linden", operator="wl",
                        chain="early", segment="B2C")]
        group = dict(sourceId="depot", destinationHub="linden", operator="wl", waveId="early")
        timing = dict(status="verified", groups=[dict(group=group, parcels=1, b2b=0, b2c=1)])
        check_handovers(parcels, timing)
        group["waveId"] = "late"
        with self.assertRaisesRegex(ValueError, "handovers"):
            check_handovers(parcels, timing)

    def test_sites_and_profiled_fleets_reserved_once_across_waves(self):
        hub = {"id": "linden", "fixedEurPerDay": 50}
        rule = {"hub": hub, "operator": "dhl", "bikeCount": 2,
                "bikeProfile": {"fixedEurPerDay": 15}}
        self.assertEqual(infrastructure([rule, rule]), (50, 30))
        self.assertEqual(infrastructure([rule, dict(rule, operator="hermes")]), (50, 60))

    def test_cheaper_scenario_with_more_vans_is_a_tradeoff(self):
        rows = [dict(name=name, costEur=cost, van=van, reserve=reserve, demand={"a": ("dhl", 1)})
                for name, cost, van, reserve in [("A", 10, 1, 1), ("B", 15, 0, 0),
                                                  ("C", 16, 0, 0)]]
        self.assertEqual([r["name"] for r in rank(rows) if r["pareto"]], ["A", "B"])
        rows[-1]["demand"] = {"b": ("dhl", 1)}
        with self.assertRaisesRegex(ValueError, "demand"):
            rank(rows)
