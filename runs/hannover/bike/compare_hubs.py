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
    """Charge a physical site once and reserve profiled vehicles once per operator/day."""
    sites, fleets = {}, {}
    for rule in rules:
        hub = rule["hub"]
        key = hub["id"]
        sites[key] = nonnegative(hub.get("fixedEurPerDay", 0))
        bike = rule.get("bikeProfile")
        if bike:
            fleets[key, rule["operator"], rule.get("deliveryVehicleSize", "bike")] = rule["bikeCount"] * nonnegative(bike["fixedEurPerDay"])
    return sum(sites.values()), sum(fleets.values())


def attrs(element):
    return {entry.attrib["name"]: entry.text
            for entry in element.findall("{*}attributes/{*}attribute")}


def costs(path, allocation, recovered=False):
    def assignment(parcel):
        if parcel["mode"] == "cargobike" or ("chain" in parcel and "reserveReason" not in parcel):
            return (parcel["mode"], parcel["hub"], parcel["operator"], parcel["chain"], parcel["source"])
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
                    or int(data.get("unassignedJobs", "0")) or (not recovered and int(data.get("missedParcels", "0")))):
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
                else:
                    van_m += metres
                if mode == "cargobike" or "waveId" in data:
                    fleet = (data["hubId"], data["operator"], data["waveId"])
                    route = (mode, *fleet, data["sourceId"])
                    if fleet in profiles:
                        charge -= nonnegative(data["costFix"])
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
    _, vans = infrastructure([rule for rule in rules
                              if rule.get("deliveryVehicleSize", "bike") != "bike"])
    return dict(tours=count, bikeKm=round(bike_m / 1000, 6), vanKm=round(van_m / 1000, 6),
                supplyKm=round(supply_m / 1000, 6), travelHours=round(seconds / 3600, 6),
                hubFixedEur=hub, reservedBikeEur=fleet - vans, reservedVanEur=vans, handlingEur=handling,
                whiteLabelEur=transfer, costEur=round(total + hub + fleet + transfer, 6))


def check_handovers(parcels, timing):
    expected = Counter((p["source"], p["hub"], p["operator"], p["chain"], p["segment"])
                       for p in parcels if p["mode"] == "cargobike"
                       or ("chain" in p and "reserveReason" not in p))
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


def verify_outcomes(qsim, destinations):
    """Match actual delivery and recovery events to the original package IDs."""
    summary = json.loads((qsim / "parcel-outcomes.json").read_text(encoding="utf-8"))
    if summary["returned"]:
        raise ValueError(f"Unserved parcels returned to depot: {summary['returned']}")
    first, pending, follow = set(), {}, set()
    counts = Counter()
    with gzip.open(qsim / "parcel-events.jsonl.gz", "rt", encoding="utf-8") as events:
        for line in events:
            event = json.loads(line)
            phase = event["phase"]
            if phase not in ("delivery", "shop", "retry", "returned"):
                continue
            if phase == "returned":
                raise ValueError("Unserved parcels returned to depot")
            if phase != "delivery":
                counts["extraStops"] += 1
            failed = set(event["failed"])
            if not failed <= set(event["parcelIds"]):
                raise ValueError("Unknown failed parcel")
            for key in event["parcelIds"]:
                if phase == "delivery":
                    if key in first:
                        raise ValueError(f"Duplicate delivery attempt for {key}")
                    if event["link"] != destinations.get(key):
                        raise ValueError(f"Wrong customer link for {key}")
                    first.add(key)
                    if key in failed:
                        pending[key] = (event["vehicle"], event["seconds"])
                    else:
                        counts["firstDelivered"] += 1
                else:
                    if (phase != summary["policy"] or key in follow or key not in pending or key in failed
                            or (phase == "retry" and event["link"] != destinations.get(key))
                            or (phase == "shop" and not event["shop"])
                            or pending[key][0] != event["vehicle"] or pending[key][1] > event["seconds"]):
                        raise ValueError(f"Invalid recovery for {key}")
                    follow.add(key)
                    counts[phase + "Delivered"] += 1
    if (first != set(destinations) or set(pending) != follow
            or summary["parcels"] != len(destinations) or any(
                counts[k] != summary[k] for k in ("firstDelivered", "shopDelivered",
                                                 "retryDelivered", "extraStops"))):
        raise ValueError("Unverified parcel outcomes")
    return {k: summary[k] for k in ("policy", "firstDelivered", "shopDelivered",
                                    "retryDelivered", "extraStops")}


def read_case(name, allocation_path, qsim):
    allocation = json.loads(Path(allocation_path).read_text(encoding="utf-8"))
    qsim = Path(qsim)
    if not allocation.get("routingEnabled", allocation.get("bikeRoutingEnabled")):
        raise ValueError(f"{name}: routing disabled")
    parcels = allocation["parcels"]
    scope = tuple(allocation.get(k) for k in ("date", "comparisonSeed", "windowStart", "windowEnd"))
    demand = {p["id"]: (p["provider"], p["segment"], p["weightKg"], p.get("originalStop"),
                        p.get("x"), p.get("y"), p.get("stopType"), scope) for p in parcels}
    hub_vans = sum(p["mode"] == "car" and "chain" in p and "reserveReason" not in p for p in parcels)
    bikes = sum(p["mode"] == "cargobike" for p in parcels)
    reserve = sum("reserveReason" in p for p in parcels)
    if (not demand or len(demand) != len(parcels) or bikes != allocation["bikeParcels"]
            or reserve != allocation["reserveParcels"]
            or hub_vans != allocation.get("hubVanParcels", 0)
            or bikes + hub_vans + reserve + allocation["regularVanParcels"] != len(parcels)):
        raise ValueError(f"{name}: inconsistent or empty demand")
    if bikes or hub_vans:
        timing = json.loads((qsim / "microhub-timing.json").read_text(encoding="utf-8"))
        check_handovers(parcels, timing)
    recovery = {}
    if "routingEnabled" in allocation:
        recovery = verify_outcomes(qsim, {p["id"]: p["customerLink"] for p in parcels})
    # With a verified event ledger, missedParcels is only a statistical prediction.
    # Older files without events still need the conservative carrier check.
    filename = "output_carriers.xml.gz"
    files = [p for p in qsim.iterdir() if p.is_file()
             and (p.name == filename or p.name.endswith("." + filename))]
    if len(files) != 1:
        raise ValueError(f"{name}: expected exactly one carrier output in {qsim}, found {len(files)}")
    result = costs(files[0], allocation,
                   recovery.get("policy") in ("disabled", "shop", "retry"))
    capacity = {r["hub"]["id"]: r["hub"]["maxParcelsPerDay"] for r in allocation["rules"]}
    fleet = {(r["hub"]["id"], r["operator"], r.get("deliveryVehicleSize", "bike")):
             r["bikeCount"] for r in allocation["rules"]}
    return dict(name=name, demand=demand, parcels=len(demand), bike=bikes,
                van=len(demand) - bikes, reserve=reserve, sites=len(capacity),
                capacity=sum(capacity.values()), fleet=sum(fleet.values()), **recovery, **result)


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
