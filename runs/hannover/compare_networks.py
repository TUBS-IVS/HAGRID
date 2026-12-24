"""Audit two HAGRID Step A runs of RegionRun.java. Uses the Python standard library."""

import argparse
import csv
import gzip
import hashlib
import json
import math
import re
from collections import Counter
from datetime import datetime
from pathlib import Path
from xml.etree import ElementTree as ET


def seconds(value):
    hours, minutes, secs = map(float, value.split(":"))
    return hours * 3600 + minutes * 60 + secs


def elements(stream, tag):
    for _, node in ET.iterparse(stream):
        node.tag = node.tag.split("}")[-1]
        if node.tag == tag:
            yield node
            node.clear()


def network(run):
    with gzip.open(run / "network" / f"{run.name}_network_filtered.xml.gz") as data:
        return {
            link.attrib["id"]: (link.attrib["from"], link.attrib["to"], float(link.attrib["length"]))
            for link in elements(data, "link")
        }


def attribute(node, name):
    value = node.findtext(f"attributes/attribute[@name='{name}']")
    if not value:
        raise ValueError(f"{node.get('id')}: missing {name}")
    return value


def account_for_load(carrier, stage, volume, balance, stats):
    hub = attribute(carrier, "hubId")
    if stage == "delivery":
        stats["parcels"] += volume
        balance[hub] -= volume
        return
    movement = attribute(carrier, "supplyStage")
    if movement == "transfer":
        stats["transfer_parcels"] += volume
        balance[hub] -= volume
    elif movement == "inbound":
        stats["inbound_parcels"] += volume
    else:
        raise ValueError(f"Unknown supply stage {movement}")
    for service in carrier.findall("services/service"):
        balance[attribute(service, "destinationHub")] += int(service.attrib["capacityDemand"])


def audit(run, stage, links, balance):
    path = run / "carriers" / f"{run.name}_{stage}_carriers_routed.xml"
    tasks = {}
    schedules = {}
    stats = Counter()
    with path.open("rb") as stream:
        for carrier in elements(stream, "carrier"):
            cid = carrier.attrib["id"]
            services = service_map(carrier)
            fleet = {v.attrib["id"]: v.attrib for v in carrier.findall(".//vehicle")}
            selected = carrier.findall(".//plan[@selected='true']")
            if len(selected) != 1 or cid in schedules or not services:
                raise ValueError(f"{cid}: invalid carrier or selection")
            score = float(attribute(selected[0], "jspritScore"))
            if not math.isfinite(score):
                raise ValueError(f"{cid}: nonfinite jsprit score")
            stats["jsprit_score"] += score
            plans = []
            visited = Counter()
            stats["carriers"] += 1
            for tour in selected[0].findall("tour"):
                vehicle = fleet[tour.attrib["vehicleId"]]
                origin = vehicle["depotLinkId"]
                previous = origin
                stops = []
                route = []
                times = []
                actions = tour.findall("act")
                legs = tour.findall("leg")
                if (len(actions) != len(legs) + 1 or actions[0].get("type") != "start"
                        or actions[-1].get("type") != "end"
                        or any(a.get("type") != "service" for a in actions[1:-1])):
                    raise ValueError(f"{cid}: malformed tour")
                start = seconds(actions[0].attrib["end_time"])
                stats["early_departures"] += start < seconds(vehicle["earliestStart"])
                arrival = start
                for leg, act in zip(legs, actions[1:], strict=True):
                    travel = seconds(leg.attrib["expected_transp_time"])
                    departure = seconds(leg.attrib["expected_dep_time"])
                    arrival = departure + travel
                    times.append((departure, travel))
                    stats["drive_s"] += travel
                    dest = origin
                    if act.attrib["type"] == "service":
                        sid = act.attrib["serviceId"]
                        if sid not in services:
                            raise ValueError(f"{cid}: unknown service {sid}")
                        service = services[sid]
                        dest = service["to"]
                        stops.append(sid)
                        visited[sid] += 1
                        stats["late_starts"] += arrival > seconds(service["latestEnd"])
                    # MATSim stores intermediate links, excluding origin and destination.
                    path_ids = (leg.findtext("route") or "").split()
                    if path_ids or previous != dest:
                        for link in [*path_ids, dest]:
                            if links[previous][1] != links[link][0]:
                                raise ValueError(f"{cid}: disconnected {previous} -> {link}")
                            stats["distance_m"] += links[link][2]
                            route.append(link)
                            previous = link
                stats["late_returns"] += arrival > seconds(vehicle["latestEnd"])
                stats["tour_s"] += arrival - start
                stats["tours"] += 1
                plans.append((tour.attrib["vehicleId"], tuple(stops), tuple(route), start, tuple(times)))
            if visited != Counter(services.keys()):
                expected = Counter(services.keys())
                raise ValueError(f"{cid}: missing {expected - visited}, repeated {visited - expected}")
            schedules[cid] = (score, sorted(plans))
            volume = 0
            for sid, service in services.items():
                tasks[cid, sid] = tuple(sorted(service.items()))
                volume += int(service["capacityDemand"])
                stats["services"] += 1
            account_for_load(carrier, stage, volume, balance, stats)
    stats["km"] = round(stats.pop("distance_m", 0) / 1000, 3)
    return stats, tasks, schedules


def service_map(carrier):
    entries = carrier.findall("services/service")
    services = {s.attrib["id"]: s.attrib for s in entries}
    if len(services) != len(entries):
        raise ValueError(f"{carrier.attrib['id']}: duplicate service ID")
    return services


def audit_region(run):
    """Check routed XML against the exact inputs of the two routing stages."""
    roads = network(run)
    results = {}
    balance = Counter()
    for stage, source in (("delivery", "merged"), ("supply", "split_unrouted")):
        stats, tasks, plans = audit(run, stage, roads, balance)
        path = run / "carriers" / f"{run.name}_{stage}_carriers_{source}.xml"
        matched = 0
        seen = set()
        with path.open("rb") as stream:
            for carrier in elements(stream, "carrier"):
                cid = carrier.attrib["id"]
                if cid in seen:
                    raise ValueError(f"{stage}: duplicate carrier {cid}")
                seen.add(cid)
                for sid, attrs in service_map(carrier).items():
                    if tasks.get((cid, sid)) != tuple(sorted(attrs.items())):
                        raise ValueError(f"{stage}: missing or changed service {cid}/{sid}")
                    matched += 1
        if matched != len(tasks) or seen != plans.keys():
            raise ValueError(f"{stage}: unexpected carriers or services")
        total = stats["parcels" if stage == "delivery" else "inbound_parcels"]
        if total != 201725:
            raise ValueError(f"{stage}: parcel total {total} differs from 201725")
        results[stage] = stats, tasks, plans
    if any(balance.values()):
        raise ValueError(f"Unbalanced hub flows: {dict(balance)}")
    results["supply"][0]["balanced_hubs"] = len(balance)
    return results


def tour_conversions(log):
    """Count MATSim tour conversions, including any rejected candidate plans.

    Conversion messages have no carrier ID. For overlapping workers we only
    attribute one each when every finished carrier must have exactly one.
    """
    active = set()
    group = set()
    count = 0
    counts = {}
    with log.open(errors="replace") as stream:
        for line in stream:
            if "JSPRIT search for carrier " in line:
                cid = line.split("JSPRIT search for carrier ", 1)[1].split()[0]
                active.add(cid)
                group.add(cid)
            elif "Use the (MATSim) vehicleType that was stored inside" in line and active:
                count += 1
            elif "[END] " in line and " carrier " in line:
                cid = line.split(" carrier ", 1)[1].split()[0]
                if cid not in active:
                    continue
                active.remove(cid)
                if not active:
                    if len(group) == 1 and count:
                        counts[cid] = count
                    elif count == len(group):
                        counts.update(dict.fromkeys(group, 1))
                    group.clear()
                    count = 0
    return counts


def partial(run, log):
    """Last reported jsprit objective for completed carriers, even if XML export failed."""
    status = run / "routing" / f"{run.name}_routing_status.csv"
    with status.open(encoding="utf-8-sig") as stream:
        rows = [r for r in csv.DictReader(stream) if r["carrierType"] == "delivery"]
    start = min(datetime.fromisoformat(r["timestamp"]) for r in rows if r["event"] == "START")
    elapsed = {row["carrierId"]: row for row in rows if row["event"] == "DONE"}
    pattern = re.compile(
        r"Carrier (\S+): Iteration (\d+) BestCost=([\d.,]+) Routes=(\d+) "
        r"Unassigned=(\d+) VehiclesUsed=\d+ TransportTime=([\d.]+)s"
    )
    solved = {}
    with log.open(errors="replace") as stream:
        for line in stream:
            match = pattern.search(line)
            if match and match[1] in elapsed:
                row = elapsed[match[1]]
                solved[match[1]] = {
                    "iterations": int(match[2]),
                    "cost": float(match[3].replace(",", ".")),
                    "tours": int(match[4]),
                    "unassigned": int(match[5]),
                    "tour_s": float(match[6]),
                    "worker_s": float(row["elapsedSeconds"]),
                    "elapsed_s": (datetime.fromisoformat(row["timestamp"]) - start).total_seconds(),
                }
    if not solved or solved.keys() != elapsed.keys():
        raise ValueError(f"{log}: missing iterations for completed carriers")
    counts = tour_conversions(log)
    for cid, row in solved.items():
        row["matsim_tour_conversions"] = counts.get(cid)
    return solved


def input_signatures(run):
    """Include merged services, their order, time windows, links and vehicles in each comparison."""
    path = run / "carriers" / f"{run.name}_delivery_carriers_merged.xml"
    with path.open("rb") as stream:
        return {node.attrib["id"]: hashlib.sha256(ET.tostring(node)).digest()
                for node in elements(stream, "carrier")}


def summarize(first, second, common):
    totals = []
    for results in (first, second):
        converted = [results[cid]["matsim_tour_conversions"] for cid in common]
        totals.append({
            "last_iteration": {
                key: round(sum(results[cid][key] for cid in common), 3)
                for key in ("cost", "tours", "unassigned", "tour_s")
            },
            "matsim_tour_conversions": None if None in converted else sum(converted),
            "worker_s": round(sum(results[cid]["worker_s"] for cid in common), 3),
            "elapsed_s": max((results[cid]["elapsed_s"] for cid in common), default=None),
        })
    deltas = [abs(first[cid]["tour_s"] - second[cid]["tour_s"]) for cid in common]
    return {
        "common": len(common),
        "original": totals[0],
        "reduced": totals[1],
        "max_abs_tour_s": max(deltas, default=None),
        "tour_s_gt_1s": sum(delta > 1 for delta in deltas),
        "last_iteration_differences": {
            key: [cid for cid in common if first[cid][key] != second[cid][key]]
            for key in ("iterations", "cost", "tours", "unassigned", "tour_s")
        },
        "different_conversion_counts": [
            cid for cid in common if first[cid]["matsim_tour_conversions"]
            != second[cid]["matsim_tour_conversions"]
        ],
        "unresolved_conversions": [
            cid for cid in common if any(r[cid]["matsim_tour_conversions"] is None
                                       for r in (first, second))
        ],
    }


def partial_comparison(original, reduced, logs):
    first, second = [partial(run, log) for run, log in zip((original, reduced), logs, strict=True)]
    common = sorted(first.keys() & second.keys())
    if not common:
        raise ValueError("No matching completed carriers")
    a, b = input_signatures(original), input_signatures(reduced)
    if a.keys() != b.keys():
        raise ValueError("Carrier identifiers differ between runs")
    return {
        "partial": True,
        "completed": [len(first), len(second)],
        "all_matched_ids": summarize(first, second, common),
        "identical_inputs": summarize(first, second, [cid for cid in common if a[cid] == b[cid]]),
        "changed_inputs": summarize(first, second, [cid for cid in common if a[cid] != b[cid]]),
    }


def equivalent(result):
    """Require the same jobs and complete selected plans on both sides."""
    return bool(result) and all(
        row["identical_services"] and not row["different_carrier_plans"]
        for row in result.values()
    )


def compare(original, reduced):
    results = {run: audit_region(run) for run in dict.fromkeys((original, reduced))}
    output = {}
    for stage, (stats, tasks, schedules) in results[original].items():
        other, jobs, plans = results[reduced][stage]
        if schedules.keys() != plans.keys():
            raise ValueError(f"{stage}: carriers differ: {sorted(schedules.keys() ^ plans.keys())}")
        output[stage] = {
            "original": stats,
            "reduced": other,
            "identical_services": tasks == jobs,
            "different_scores": sorted(cid for cid in schedules if schedules[cid][0] != plans[cid][0]),
            "different_carrier_plans": sorted(cid for cid in schedules if schedules[cid] != plans[cid]),
        }
    return output


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path)
    parser.add_argument("reduced", type=Path, nargs="?", help="Omit to audit a single complete run")
    parser.add_argument("--partial-logs", type=Path, nargs=2)
    args = parser.parse_args()
    if args.partial_logs and not args.reduced:
        parser.error("--partial-logs requires two run directories")
    if not args.reduced:
        result = {stage: metrics[0] for stage, metrics in audit_region(args.original).items()}
    elif args.partial_logs:
        result = partial_comparison(args.original, args.reduced, args.partial_logs)
    else:
        result = compare(args.original, args.reduced)
    print(json.dumps(result, indent=2))
    if args.reduced and not args.partial_logs and not equivalent(result):
        raise SystemExit(1)
