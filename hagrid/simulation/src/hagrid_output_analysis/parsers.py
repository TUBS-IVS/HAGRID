"""
HAGRID Output Analysis – Event & Carrier Parsers
==================================================

**Key optimisation:** Event parsing is now **single-pass**.  The
previous implementation read the events file *twice* with different
type filters.  This version reads it once, collecting link traversals,
service boundaries, and tour start/end events simultaneously.

All functions return plain data structures.  Network merging (which
requires the ``network`` GeoDataFrame) is deliberately **not** done
here; the caller is responsible for that join.
"""

from __future__ import annotations

import gzip
import logging
import json
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict
from typing import Any

import matsim
import pandas as pd

from hagrid_output_analysis.config import DAYEND
from hagrid_output_analysis.models import Carrier, Plan, Service, Vehicle
from hagrid_output_analysis.utils import PlannedVehicle, classify_vehicle, is_supply_vehicle


# ====================================================================
# Event parsing (SINGLE PASS)
# ====================================================================

def _classify_vehicle(vehicle: str, fleet: dict[str, PlannedVehicle] | None = None) -> str | None:
    """Return the count-column key, or *None* if not freight."""
    if fleet and vehicle in fleet:
        plan = fleet[vehicle]
        if plan.stage != "delivery":
            if plan.type_id.startswith(("ct_cep_", "microhub_feeder_")) or "light_van" in plan.type_id:
                return "supply_van"
            return "truck_light_count" if "light" in plan.type_id else "truck_count"
        kind = classify_vehicle(vehicle, fleet)
        if kind in ("bike", "van"):
            return kind + "_count"
    if "ct_cep_50_bike" in vehicle:
        return "bike_count"
    if "_Supply_Vehicle_" in vehicle or "_veh_supply_" in vehicle:
        if "supply_light_van" in vehicle:
            return "supply_van"
        if "light" in vehicle:
            return "truck_light_count"
        return "truck_count"
    if (
        "_CEP_Vehicle_" in vehicle
        or "_veh_cep_" in vehicle
        or "ct_cep_size" in vehicle
        or "_egrocery_van_" in vehicle
    ):
        return "van_count"
    if "_cargoBike_" in vehicle or "_cargobike_" in vehicle:
        return "bike_count"
    return None


_FREIGHT_KEYWORDS: tuple[str, ...] = (
    "_Supply_Vehicle_", "_veh_supply_",
    "_CEP_Vehicle_", "_veh_cep_",
    "_egrocery_van_", "ct_cep_size", "freight_",
    "_cargoBike_", "_cargobike_",
)


def parse_events(
    event_file: str,
    dayend: int = DAYEND,
    *,
    fleet: dict[str, PlannedVehicle] | None = None,
) -> dict[str, Any]:
    """**Single-pass** event parser.

    Reads ``entered link``, ``actstart``, and ``actend`` events in one
    pass and returns all data previously gathered by ``parse_events``
    *and* ``create_plot_data``.

    Returns
    -------
    dict with keys:
        vehicle_tour : dict[str, list[tuple[str, float]]]
        service_events : dict[str, list[str]]
        link_counts : DataFrame  (link_id as index, count columns)
        nr_events : int
        tour_start_events : list[dict]   – actend where actType == 'start'
        tour_end_events : list[dict]     – actstart where actType == 'end'
        service_start_events : list[dict] – actstart where actType == 'service'
        service_end_events : list[dict]   – actend where actType == 'service'
    """
    events = matsim.event_reader(
        event_file, types="entered link,actstart,actend",
    )

    link_counts: dict[str, dict[str, int]] = defaultdict(lambda: defaultdict(int))
    vehicle_tour: dict[str, list[tuple[str, float]]] = defaultdict(list)
    service_events: dict[str, list[str]] = defaultdict(list)

    # For plot_data (previously a second pass)
    tour_start_events: list[dict] = []
    tour_end_events: list[dict] = []
    service_start_events: list[dict] = []
    service_end_events: list[dict] = []

    nr_events = 0

    for ev in events:
        if ev["time"] > dayend:
            continue
        nr_events += 1
        etype = ev["type"]

        if etype == "entered link":
            vehicle = ev["vehicle"]
            link = ev["link"]
            time = ev["time"]
            vtype = _classify_vehicle(vehicle, fleet)
            if vtype is None:
                continue

            link_counts[link][vtype] += 1
            vehicle_tour[vehicle].append((link, time))
            if vtype == "van_count":
                if "size_m" in vehicle:
                    link_counts[link]["m_count"] += 1
                elif "size_xl" in vehicle:
                    link_counts[link]["xl_count"] += 1

        elif etype == "actstart":
            person = ev.get("person", "")
            act = ev.get("actType", "")

            if act == "end" and any(kw in person for kw in _FREIGHT_KEYWORDS):
                tour_end_events.append(ev)

            elif act == "service":
                if not is_supply_vehicle(person, fleet):
                    service_start_events.append(ev)
                    service_events[person].append(ev["link"])
                elif not fleet or person not in fleet or fleet[person].stage != "microhub_feeder":
                    service_events[person].append(ev["link"])

        elif etype == "actend":
            person = ev.get("person", "")
            act = ev.get("actType", "")

            if act == "start":
                if not is_supply_vehicle(person, fleet):
                    tour_start_events.append(ev)
                if fleet and person in fleet and (
                    fleet[person].stage == "microhub_feeder" or classify_vehicle(person, fleet) == "bike"
                ):
                    vehicle_tour.setdefault(person, [])

            elif act == "service" and not is_supply_vehicle(person, fleet):
                service_end_events.append(ev)

    # Build link-counts DataFrame
    df = pd.DataFrame(link_counts).T
    df.index.name = "link_id"
    df.fillna(0, inplace=True)

    for col in ("truck_count", "truck_light_count", "supply_van", "van_count", "bike_count"):
        if col not in df.columns:
            df[col] = 0

    df["total_count"] = (
        df["truck_count"] + df["truck_light_count"]
        + df.get("supply_van", 0) + df["van_count"] + df["bike_count"]
    )
    df["total_count_supply"] = (
        df["truck_count"] + df["truck_light_count"] + df.get("supply_van", 0)
    )

    return {
        "vehicle_tour": dict(vehicle_tour),
        "microhub_feeders": sum(
            1 for v in vehicle_tour if fleet and v in fleet and fleet[v].stage == "microhub_feeder"
        ),
        "cargo_bikes": sum(classify_vehicle(v, fleet) == "bike" for v in vehicle_tour),
        "service_events": dict(service_events),
        "link_counts": df,
        "nr_events": nr_events,
        "tour_start_events": tour_start_events,
        "tour_end_events": tour_end_events,
        "service_start_events": service_start_events,
        "service_end_events": service_end_events,
    }


def merge_link_counts_with_network(
    link_counts: pd.DataFrame,
    network: Any,
) -> Any:
    """Left-join *link_counts* onto *network* GeoDataFrame."""
    nv = network.merge(link_counts, left_on="link_id", right_index=True, how="left")
    nv.fillna(0, inplace=True)
    return nv


# ====================================================================
# Plot-data builder (from pre-collected events)
# ====================================================================

def build_plot_data(
    vehicles: list[str],
    tour_start_events: list[dict],
    tour_end_events: list[dict],
    service_start_events: list[dict],
    service_end_events: list[dict],
) -> tuple[pd.DataFrame, Any, Any]:
    """Build per-vehicle timing DataFrame from already-parsed events.

    This replaces the old ``create_plot_data`` which re-read the
    events file a second time.

    Returns
    -------
    plot_data : DataFrame
    startG : DataFrameGroupBy  (service starts by person)
    endG : DataFrameGroupBy    (service ends by person)
    """
    # Tour start / end
    df_tour_start = pd.DataFrame(tour_start_events)
    df_tour_end = pd.DataFrame(tour_end_events)

    veh_set = set(vehicles)
    plot_rows: list[dict] = []
    for vid in vehicles:
        start_row = (
            df_tour_start[df_tour_start["person"] == vid] if not df_tour_start.empty else pd.DataFrame()
        )
        end_row = (
            df_tour_end[df_tour_end["person"] == vid] if not df_tour_end.empty else pd.DataFrame()
        )
        start_t = float(start_row.iloc[0]["time"]) if not start_row.empty else 0.0
        end_t = float(end_row.iloc[0]["time"]) if not end_row.empty else 0.0
        plot_rows.append({
            "vehicle_id": vid,
            "Start time": start_t,
            "End time": end_t,
            "Tour Duration": end_t - start_t,
            "Service Duration": 0.0,
            "Travel Duration": 0.0,
        })

    plot_data = pd.DataFrame(plot_rows)

    # Service events grouped
    df_svc_start = pd.DataFrame(service_start_events)
    df_svc_end = pd.DataFrame(service_end_events)

    if not df_svc_start.empty and not df_svc_end.empty:
        startG = df_svc_start.groupby("person")
        endG = df_svc_end.groupby("person")

        for vid in vehicles:
            try:
                g_s = startG.get_group(vid).reset_index(drop=True)
                g_e = endG.get_group(vid).reset_index(drop=True)
            except KeyError:
                continue
            merged = pd.merge(g_s, g_e, left_index=True, right_index=True)
            svc_dur = (merged["time_y"] - merged["time_x"]).sum()
            mask = plot_data["vehicle_id"] == vid
            plot_data.loc[mask, "Service Duration"] = abs(svc_dur)
    else:
        startG = pd.DataFrame().groupby([])
        endG = pd.DataFrame().groupby([])

    plot_data["Travel Duration"] = (
        plot_data["Tour Duration"] - plot_data["Service Duration"]
    )

    for col in ("Start time", "End time", "Tour Duration",
                "Service Duration", "Travel Duration"):
        plot_data[f"{col} formatted"] = pd.to_datetime(plot_data[col], unit="s")

    return plot_data, startG, endG


# ====================================================================
# Carrier XML parsing
# ====================================================================

def _restore_legacy_splits(carrier: Carrier) -> None:
    """Older writers copied all originals into every _sN segment.

    Recover weights in source order within each parcel type. Individual
    failure indices were unavailable, so fill earlier segments first.
    """
    groups = defaultdict(list)
    for service in carrier.services.values():
        group, _, index = service.service_id.rpartition("_s")
        raw = service.get_attr("mergedMetadata")
        if raw and index.isdigit():
            groups[group].append((int(index), service))
    for group, segments in groups.items():
        segments.sort(key=lambda pair: pair[0])
        raw = segments[0][1].get_attr("mergedMetadata")
        if any(s.get_attr("mergedMetadata") != raw for _, s in segments):
            continue
        sources = json.loads(raw)
        total = sum(int(meta["capacity"]) for meta in sources.values())
        if total <= segments[0][1].capacity_demand:
            continue
        if total != sum(s.capacity_demand for _, s in segments):
            raise ValueError(f"{group}: incomplete legacy split")
        logging.getLogger(__name__).warning(
            "%s: legacy split lacks parcel positions. Allocating failures in segment order.", group,
        )
        offsets = defaultdict(int)
        failures = Counter(carrier.missed_deliveries)
        for _, service in segments:
            quota = {k: int(service.get_attr(k.lower(), 0)) for k in ("B2B", "B2C")}
            part = {}
            for sid, meta in sources.items():
                kind = meta["type"]
                start = offsets[sid]
                cap = int(meta["capacity"])
                n = min(quota[kind], cap - start)
                if n <= 0:
                    continue
                piece = dict(meta, capacity=n, missedParcels=min(n, failures[sid]))
                if "weights" in meta:
                    piece["weights"] = meta["weights"][start:start+n]
                if "serviceDuration" in meta:
                    piece["serviceDuration"] *= n / cap
                part[sid] = piece
                failures[sid] -= piece["missedParcels"]
                quota[kind] -= n
                offsets[sid] += n
            if any(quota.values()) or sum(p["capacity"] for p in part.values()) != service.capacity_demand:
                raise ValueError(f"{group}: inconsistent legacy parcel types")
            service.extra["mergedMetadata"] = json.dumps(part)


def parse_carriers_from_xml(
    source: str | ET.Element,
    *,
    fleet: dict[str, PlannedVehicle] | None = None,
) -> list[Carrier]:
    """Parse carriers from a gzipped XML or an already-parsed root element.

    Parameters
    ----------
    source : str or Element
        If ``str``, interpreted as a file path (gzipped XML).
        If ``Element``, used directly as the XML root.

    Returns
    -------
    list[Carrier]
    """
    if isinstance(source, str):
        with gzip.open(source, mode="rt") as fh:
            tree = ET.parse(fh)
            root = tree.getroot()
    else:
        root = source

    ns = {"m": "http://www.matsim.org/files/dtd"}
    carriers: list[Carrier] = []

    for carrier_xml in root.findall("m:carrier", ns):
        carrier_id = carrier_xml.attrib.get("id", "")
        attrs = {a.get("name"): a.text for a in carrier_xml.findall("m:attributes/m:attribute", ns)}
        types = {v.get("id"): v.get("typeId", "") for v in carrier_xml.findall(".//m:vehicle", ns)}
        mode = attrs.get("carrierMode", "")
        stage = attrs.get("supplyStage") or attrs.get("carrierType")
        if not stage:
            bike = mode == "cargobike" or "ct_cep_50_bike" in types.values()
            stage = "supply" if not bike and "supply" in carrier_id else "delivery"
        if fleet is not None:
            charges = json.loads(attrs["overtimeByVehicle"]) if "overtimeByVehicle" in attrs else {}
            for plan_xml in carrier_xml.findall(".//m:plan[@selected='true']", ns):
                for index, tour in enumerate(plan_xml.findall(".//m:tour", ns), 1):
                    vehicle_id = tour.get("vehicleId", "")
                    # MATSim numbers drivers in plan order, independently of tour IDs.
                    event_id = f"freight_{carrier_id}_veh_{vehicle_id}_{index}"
                    if "hagridOvertime" in attrs and event_id not in charges:
                        raise ValueError(f"{event_id}: missing overtime charge in scored carrier XML")
                    fleet[event_id] = PlannedVehicle(
                        types.get(vehicle_id, ""), stage, mode, charges.get(event_id)
                    )
        if stage != "delivery":
            continue

        carrier = Carrier(carrier_id)

        # Missed deliveries
        declared_missed = None
        for attr_block in carrier_xml.findall("m:attributes", ns):
            for attr in attr_block.findall("m:attribute", ns):
                if attr.attrib.get("name") == "missedParcels":
                    declared_missed = int(attr.text)
                elif attr.attrib.get("name") == "missedParcelDeliveriesAsString":
                    raw = (attr.text or "").replace("[", "").replace("]", "").replace(" ", "")
                    carrier.missed_deliveries = [s for s in raw.split(",") if s]

        if declared_missed is not None and declared_missed != len(carrier.missed_deliveries):
            raise ValueError(f"{carrier_id}: missedParcels differs from the failure list")

        # Services
        for svc_xml in carrier_xml.findall(".//m:service", ns):
            sid = svc_xml.attrib.get("id", "")
            demand = int(svc_xml.attrib.get("capacityDemand", 0))
            dur_raw = svc_xml.attrib.get("serviceDuration", "0")
            try:
                if ":" in dur_raw:
                    h, m, s = map(int, dur_raw.split(":"))
                    dur = h * 3600 + m * 60 + s
                else:
                    dur = int(dur_raw)
            except (ValueError, TypeError):
                dur = 0
            svc_link = svc_xml.attrib.get("to", "")

            known_keys = {"id", "capacityDemand", "serviceDuration", "to"}
            extra: dict[str, Any] = {
                k: v for k, v in svc_xml.attrib.items() if k not in known_keys
            }
            attrs_el = svc_xml.find("m:attributes", ns)
            if attrs_el is not None:
                for a in attrs_el.findall("m:attribute", ns):
                    key = a.attrib.get("name", "")
                    val: Any = a.text
                    if key in ("b2b", "b2c"):
                        try:
                            val = int(val)  # type: ignore[arg-type]
                        except (ValueError, TypeError):
                            val = 0
                    extra[key] = val

            carrier.add_service(
                Service("service", sid, demand, dur, svc_link, extra)
            )

        _restore_legacy_splits(carrier)

        # Plans → Vehicles
        for plan_xml in carrier_xml.findall(".//m:plan", ns):
            if plan_xml.attrib.get("selected") != "true":
                continue
            for tour_idx, tour_xml in enumerate(plan_xml.findall(".//m:tour", ns), 1):
                veh_id = f"{tour_xml.attrib.get('vehicleId', '')}_{tour_idx}"
                vehicle = Vehicle(veh_id, types.get(tour_xml.get("vehicleId"), "cep"))

                activities: dict[str, Any] = {}
                legs: dict[str, Any] = {}
                routes: dict[str, Any] = {}

                for act in tour_xml.findall(".//m:act", ns):
                    act_type = act.attrib.get("type", "")
                    if act_type in ("start", "end"):
                        activities[act_type] = act
                    else:
                        activities[act.attrib.get("serviceId", act_type)] = act

                for li, leg in enumerate(tour_xml.findall(".//m:leg", ns)):
                    legs[f"leg_{li}"] = leg

                for ri, route in enumerate(tour_xml.findall(".//m:route", ns)):
                    routes[f"route_{ri}"] = (
                        route.text.split(" ") if route.text else None
                    )

                for leg_key, leg_el in legs.items():
                    route_key = f"route_{leg_key.split('_')[1]}"
                    leg_el.attrib["route"] = routes.get(route_key)

                plan = Plan(f"plan_{veh_id}", vehicle.vehicle_id, activities, legs)
                plan.build_sequence()
                vehicle.add_plan(plan)
                carrier.add_vehicle(vehicle)

        carriers.append(carrier)

    return carriers


# ====================================================================
# Vehicle-type XML parsing
# ====================================================================

def parse_vehicle_types(
    source: str | ET.Element,
) -> dict[str, dict[str, Any]]:
    """Parse ``output_carriersVehicleTypes.xml.gz`` into a lookup dict.

    Parameters
    ----------
    source : str or Element
        File path (gzipped XML) or already-parsed root element.

    Returns
    -------
    dict mapping ``type_id`` → ``{capacity, fixed_cost, cost_per_km,
    cost_per_sec, cost_per_sec_waiting, cost_per_sec_service,
    length_m, max_velocity_mps, skills}``.
    """
    if isinstance(source, str):
        with gzip.open(source, mode="rt") as fh:
            tree = ET.parse(fh)
            root = tree.getroot()
    else:
        root = source

    ns = {"m": "http://www.matsim.org/files/dtd"}
    vtypes: dict[str, dict[str, Any]] = {}

    for vt_xml in root.findall("m:vehicleType", ns):
        tid = vt_xml.attrib.get("id", "")

        # Capacity
        cap_el = vt_xml.find("m:capacity", ns)
        capacity = float(cap_el.attrib.get("other", 0)) if cap_el is not None else 0.0

        # Physical dimensions
        len_el = vt_xml.find("m:length", ns)
        length_m = float(len_el.attrib.get("meter", 0)) if len_el is not None else 0.0

        vel_el = vt_xml.find("m:maximumVelocity", ns)
        max_vel = float(vel_el.attrib.get("meterPerSecond", 0)) if vel_el is not None else 0.0

        # Cost information
        cost_el = vt_xml.find("m:costInformation", ns)
        fixed_cost = 0.0
        cost_per_m = 0.0
        cost_per_sec = 0.0
        cost_per_sec_waiting = 0.0
        cost_per_sec_service = 0.0

        if cost_el is not None:
            fixed_cost = float(cost_el.attrib.get("fixedCostsPerDay", 0))
            cost_per_m = float(cost_el.attrib.get("costsPerMeter", 0))
            cost_per_sec = float(cost_el.attrib.get("costsPerSecond", 0))

            for attr_el in cost_el.findall(".//m:attribute", ns):
                name = attr_el.attrib.get("name", "")
                if name == "costsPerSecondWaiting":
                    cost_per_sec_waiting = float(attr_el.text or 0)
                elif name == "costsPerSecondInService":
                    cost_per_sec_service = float(attr_el.text or 0)

        # Skills
        skills = ""
        attrs_el = vt_xml.find("m:attributes", ns)
        if attrs_el is not None:
            for a in attrs_el.findall("m:attribute", ns):
                if a.attrib.get("name") == "skills":
                    skills = a.text or ""

        vtypes[tid] = {
            "capacity": int(capacity),
            "fixed_cost": fixed_cost,
            "cost_per_km": cost_per_m * 1000.0,
            "cost_per_sec": cost_per_sec,
            "cost_per_sec_waiting": cost_per_sec_waiting,
            "cost_per_sec_service": cost_per_sec_service,
            "length_m": length_m,
            "max_velocity_mps": max_vel,
            "skills": skills,
        }

    return vtypes


def resolve_vehicle_type(vehicle_id: str, vtypes: dict[str, dict]) -> dict | None:
    """Find the vehicle-type entry for a full vehicle ID.

    Handles two naming conventions:

    1. **Standard** – vehicle ``cep_size_m_8_1`` → type ``ct_cep_size_m``
    2. **Numeric size** – vehicle ``cep_size_80_l_14`` → type ``ct_cep_80_l``
       (the ``size_`` prefix only exists in the vehicle ID, not the type ID).

    Falls back to substring matching against all known type IDs.
    """
    if vehicle_id in vtypes:
        return vtypes[vehicle_id]
    # freight_dpd_30419_veh_cep_size_m_8_1 → extract "cep_size_m_8_1"
    parts = vehicle_id.split("_veh_", 1)
    if len(parts) < 2:
        # No "_veh_" separator – try the full ID
        veh_part = vehicle_id
    else:
        veh_part = parts[1]  # e.g. "cep_size_80_l_14"

    tokens = veh_part.split("_")

    # ── Strategy 1: standard "cep_size_<code>" pattern ────────────
    try:
        size_idx = tokens.index("size") + 1
        base = "_".join(tokens[: size_idx + 1])  # "cep_size_m"
        type_key = f"ct_{base}"
        if type_key in vtypes:
            return vtypes[type_key]

        # ── Strategy 2: numeric size – type ID omits "size_" ──────
        # vehicle: cep_size_80_l_14 → try ct_cep_80_l
        # Build candidate by dropping "size_" and appending remaining
        # non-numeric tokens after the size code.
        size_code = tokens[size_idx]  # e.g. "80"
        prefix_tokens = tokens[: size_idx - 1]  # ["cep"]
        # Collect suffix tokens that are not pure fleet/tour indices
        # (i.e. stop after hitting two consecutive numeric tokens)
        suffix_tokens: list[str] = []
        remaining = tokens[size_idx + 1 :]
        numeric_run = 0
        for t in remaining:
            if t.isdigit():
                numeric_run += 1
                if numeric_run >= 2:
                    break
                # Could still be part of the type (e.g. "80")
                suffix_tokens.append(t)
            else:
                numeric_run = 0
                suffix_tokens.append(t)

        # Try progressively shorter suffixes
        for end in range(len(suffix_tokens), -1, -1):
            candidate_parts = prefix_tokens + [size_code] + suffix_tokens[:end]
            candidate = f"ct_{'_'.join(candidate_parts)}"
            if candidate in vtypes:
                return vtypes[candidate]

    except ValueError:
        pass

    # ── Strategy 3: substring fallback against all type IDs ───────
    for tid, info in vtypes.items():
        if tid.startswith("ct_"):
            bare = tid[3:]  # "cep_80_l"
            if bare in veh_part:
                return info

    return None

