"""Checks for ranking complete, demand-matched microhub experiments."""

import gzip
import json
from pathlib import Path
import tempfile
import unittest

from compare_hubs import rank, infrastructure, check_handovers, costs, verify_outcomes, read_case


class CompareTest(unittest.TestCase):
    def test_outcomes_require_original_destination_and_same_vehicle(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            summary = dict(policy="shop", returned=0, parcels=2, firstDelivered=1,
                           retryDelivered=0, shopDelivered=1, extraStops=1)
            (root / "parcel-outcomes.json").write_text(json.dumps(summary), encoding="utf-8")
            first = dict(phase="delivery", vehicle="v1", link="door", seconds=5,
                         parcelIds=["a", "b"], failed=["b"])
            shop = dict(phase="shop", vehicle="v1", shop="store", link="store_link",
                        seconds=10, parcelIds=["b"], failed=[])

            def evaluate(*events):
                with gzip.open(root / "parcel-events.jsonl.gz", "wt", encoding="utf-8") as out:
                    for event in events:
                        print(json.dumps(event), file=out)
                return verify_outcomes(root, {"a": "door", "b": "door"})

            self.assertEqual(evaluate(first, shop)["shopDelivered"], 1)
            with self.assertRaisesRegex(ValueError, "Wrong customer link"):
                evaluate(dict(first, link="other"), shop)
            with self.assertRaisesRegex(ValueError, "Duplicate"):
                evaluate(first, first, shop)
            with self.assertRaisesRegex(ValueError, "Invalid recovery"):
                evaluate(first, dict(shop, vehicle="v2"))
            with self.assertRaisesRegex(ValueError, "Unserved"):
                evaluate(first, dict(shop, phase="returned"))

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

    def test_disabled_recovery_uses_completed_services_over_statistical_misses(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            parcel = dict(id="p", mode="car", provider="dhl", segment="B2C", weightKg=1,
                          customerLink="door", originalStop="address_a")
            allocation = dict(routingEnabled=True, parcels=[parcel], rules=[], bikeParcels=0,
                              reserveParcels=0, regularVanParcels=1)
            path = root / "allocation.json"
            path.write_text(json.dumps(allocation), encoding="utf-8")
            summary = dict(policy="disabled", returned=0, parcels=1, firstDelivered=1,
                           retryDelivered=0, shopDelivered=0, extraStops=0)
            (root / "parcel-outcomes.json").write_text(json.dumps(summary), encoding="utf-8")
            with gzip.open(root / "output_carriers.xml.gz", "wt", encoding="utf-8") as out:
                data = dict(carrierMode="car", carrierType="delivery", costTotal=20,
                            missedParcels=1, totalDistanceMeters=1500, totalTravelTimeSeconds=600)
                attrs = "".join(f'<attribute name="{k}">{v}</attribute>' for k, v in data.items())
                out.write(f"""<carriers><carrier id="c"><attributes>{attrs}</attributes>
                  <services><service id="s"><attributes>
                  <attribute name="parcelIds">["p"]</attribute></attributes></service></services>
                  <plans><plan selected="true"><tour><act type="service" serviceId="s"/></tour>
                  </plan></plans></carrier></carriers>""")
            event = dict(phase="delivery", vehicle="v1", link="door", seconds=5,
                         parcelIds=["p"], failed=[])
            with gzip.open(root / "parcel-events.jsonl.gz", "wt", encoding="utf-8") as out:
                print(json.dumps(event), file=out)
            original = read_case("van", path, root)
            self.assertEqual(original["firstDelivered"], 1)
            changed = dict(allocation, parcels=[dict(parcel, originalStop="address_b")])
            other = root / "changed.json"
            other.write_text(json.dumps(changed), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "demand"):
                rank([original, read_case("changed", other, root)])
            raw = root / "output_carriers.xml.gz"
            named = root / "BASECASE_13052025_baseline.output_carriers.xml.gz"
            raw.rename(named)
            self.assertEqual(read_case("van", path, root)["firstDelivered"], 1)
            raw.write_bytes(named.read_bytes())
            with self.assertRaisesRegex(ValueError, "one carrier"):
                read_case("van", path, root)
            raw.unlink()
            with gzip.open(root / "parcel-events.jsonl.gz", "wt", encoding="utf-8") as out:
                print(json.dumps(dict(event, failed=["p"])), file=out)
            with self.assertRaisesRegex(ValueError, "Unverified"):
                read_case("van", path, root)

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
        van = dict(rule, deliveryVehicleSize="electricVan")
        self.assertEqual(infrastructure([rule, van, van]), (50, 60))
        self.assertEqual(infrastructure([rule, dict(rule, operator="hermes")]), (50, 60))

    def test_cheaper_scenario_with_more_vans_is_a_tradeoff(self):
        rows = [dict(name=name, costEur=cost, van=van, reserve=reserve, demand={"a": ("dhl", 1)})
                for name, cost, van, reserve in [("A", 10, 1, 1), ("B", 15, 0, 0),
                                                  ("C", 16, 0, 0)]]
        self.assertEqual([r["name"] for r in rank(rows) if r["pareto"]], ["A", "B"])
        rows[-1]["demand"] = {"b": ("dhl", 1)}
        with self.assertRaisesRegex(ValueError, "demand"):
            rank(rows)
