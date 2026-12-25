"""Compare completed HAGRID hub scenarios using matched parcels and QSim carrier costs."""

import argparse
from collections import Counter
import csv
import gzip
import json
import math
from pathlib import Path
from xml.etree import ElementTree as ET


def nonnegative(value):
    cost = float(value)
    if not math.isfinite(cost) or cost < 0:
        raise ValueError(f"Invalid nonnegative value {value}")
    return cost


def infrastructure(rules):
    """Charge a physical site once and reserve profiled bikes once per operator/day."""
    sites, fleets = {}, {}
    for rule in rules:
        hub = rule["hub"]
        key = hub["id"]
        sites[key] = nonnegative(hub.get("fixedEurPerDay", 0))
        bike = rule.get("bikeProfile")
        if bike:
            fleets[key, rule["operator"]] = rule["bikeCount"] * nonnegative(bike["fixedEurPerDay"])
    return sum(sites.values()), sum(fleets.values())


def attrs(element):
    return {entry.attrib["name"]: entry.text
            for entry in element.findall("{*}attributes/{*}attribute")}


def costs(path, allocation):
    def assignment(parcel):
        if parcel["mode"] == "cargobike":
            return ("cargobike", parcel["hub"], parcel["operator"], parcel["chain"], parcel["source"])
        return (parcel["mode"],)

    expected = {p["id"]: assignment(p) for p in allocation["parcels"]}
    delivered = {}
    rules = allocation["rules"]
    profiles = {(r["hub"]["id"], r["operator"], r["chainId"]) for r in rules
                if r.get("bikeProfile")}
    total = handling = transfer = 0.0
    bike_m = van_m = supply_m = seconds = 0.0
    count = 0
    with gzip.open(path, "rb") as stream:
        for _, carrier in ET.iterparse(stream):
            if carrier.tag.split("}")[-1] != "carrier":
                continue
            data = attrs(carrier)
            plans = carrier.findall('{*}plans/{*}plan[@selected="true"]')
            services = carrier.findall("{*}services/{*}service")
            if not services and not plans:
                continue
            if (len(plans) != 1 or int(data.get("unassignedParcels", "0"))
                    or int(data.get("unassignedJobs", "0")) or int(data.get("missedParcels", "0"))):
                raise ValueError(f"Incomplete plan for {carrier.get('id')}")
            tours = plans[0].findall("{*}tour")
            performed = [act.attrib["serviceId"] for tour in tours
                         for act in tour.findall('{*}act[@type="service"]')]
            if sorted(performed) != sorted(s.attrib["id"] for s in services):
                raise ValueError(f"Missing or duplicate service in {carrier.get('id')}")
            count += len(tours)
            # costTotal already contains the feeder's handling cost.
            charge = nonnegative(data["costTotal"])
            handling += nonnegative(data.get("costHandling", 0))
            metres = nonnegative(data["totalDistanceMeters"])
            seconds += nonnegative(data["totalTravelTimeSeconds"])
            if data["carrierType"] == "delivery":
                mode = data["carrierMode"]
                route = (mode,)
                if mode == "cargobike":
                    bike_m += metres
                    fleet = (data["hubId"], data["operator"], data["waveId"])
                    route = (mode, *fleet, data["sourceId"])
                    if fleet in profiles:
                        charge -= nonnegative(data["costFix"])
                else:
                    van_m += metres
                for service in services:
                    for key in json.loads(attrs(service)["parcelIds"]):
                        if key in delivered:
                            raise ValueError(f"Duplicate parcel {key}")
                        delivered[key] = route
            else:
                supply_m += metres
                transfer += sum(nonnegative(attrs(s).get("transshipmentCostEur", 0)) for s in services)
            total += charge
            carrier.clear()
    if not count or delivered != expected:
        raise ValueError("QSim parcel IDs, modes or waves differ from allocation")
    hub, fleet = infrastructure(rules)
    return dict(tours=count, bikeKm=round(bike_m / 1000, 6), vanKm=round(van_m / 1000, 6),
                supplyKm=round(supply_m / 1000, 6), travelHours=round(seconds / 3600, 6),
                hubFixedEur=hub, reservedBikeEur=fleet, handlingEur=handling,
                whiteLabelEur=transfer, costEur=round(total + hub + fleet + transfer, 6))


def check_handovers(parcels, timing):
    expected = Counter((p["source"], p["hub"], p["operator"], p["chain"], p["segment"])
                       for p in parcels if p["mode"] == "cargobike")
    actual = Counter()
    seen = set()
    for row in timing["groups"]:
        group = row["group"]
        keys = tuple(group[k] for k in ("sourceId", "destinationHub", "operator", "waveId"))
        if (keys in seen or row["parcels"] <= 0
                or row["parcels"] != row["b2b"] + row["b2c"]):
            raise ValueError(f"Inconsistent handovers for {keys}")
        seen.add(keys)
        for segment in ("B2B", "B2C"):
            actual[(*keys, segment)] += row[segment.lower()]
    if timing["status"] != "verified" or +actual != expected:
        raise ValueError("Missing or incomplete handovers")


def read_case(name, allocation_path, qsim):
    allocation = json.loads(Path(allocation_path).read_text(encoding="utf-8"))
    qsim = Path(qsim)
    if not allocation["bikeRoutingEnabled"]:
        raise ValueError(f"{name}: routing disabled")
    parcels = allocation["parcels"]
    demand = {p["id"]: (p["provider"], p["segment"], p["weightKg"]) for p in parcels}
    bikes = sum(p["mode"] == "cargobike" for p in parcels)
    reserve = sum("reserveReason" in p for p in parcels)
    if (not demand or len(demand) != len(parcels) or bikes != allocation["bikeParcels"]
            or reserve != allocation["reserveParcels"]
            or bikes + reserve + allocation["regularVanParcels"] != len(parcels)):
        raise ValueError(f"{name}: inconsistent or empty demand")
    if bikes:
        timing = json.loads((qsim / "microhub-timing.json").read_text(encoding="utf-8"))
        check_handovers(parcels, timing)
    result = costs(qsim / "output_carriers.xml.gz", allocation)
    capacity = {r["hub"]["id"]: r["hub"]["maxParcelsPerDay"] for r in allocation["rules"]}
    fleet = {(r["hub"]["id"], r["operator"]): r["bikeCount"] for r in allocation["rules"]}
    return dict(name=name, demand=demand, parcels=len(demand), bike=bikes,
                van=len(demand) - bikes, reserve=reserve, sites=len(capacity),
                capacity=sum(capacity.values()), fleet=sum(fleet.values()), **result)


def rank(rows):
    if not rows or len({r["name"] for r in rows}) != len(rows):
        raise ValueError("Provide uniquely named cases")
    if any(row["demand"] != rows[0]["demand"] for row in rows):
        raise ValueError("Cannot compare different parcel demand")

    def dominates(a, b):
        fields = ("costEur", "van", "reserve")
        return (all(a[k] <= b[k] for k in fields) and any(a[k] < b[k] for k in fields))

    return [dict({k: v for k, v in row.items() if k != "demand"},
                 pareto=not any(dominates(other, row) for other in rows))
            for row in sorted(rows, key=lambda x: (x["costEur"], x["name"]))]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", nargs=3, metavar=("NAME", "ALLOCATION", "QSIM"),
                        action="append", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    results = rank([read_case(*case) for case in args.case])
    with args.output.open("x", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=results[0])
        writer.writeheader()
        writer.writerows(results)
