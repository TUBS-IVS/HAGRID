# -*- coding: utf-8 -*-
"""Pure streaming parser for MATSim carriers.xml.gz / carriersVehicleTypes.xml.gz.

No aggregation, no classification -- this module only turns the freight-supply
XML into plain dataclasses (that is Task 3's job). Namespace-agnostic tag-suffix
matching mirrors the existing idiom in extract_freight._carrier_attrs so real
married250 runs (default xmlns) and the namespace-free mini_lmd fixtures both
parse the same way.
"""
from __future__ import annotations  # PEP 563: keep `list[str]` etc. lazy for Python 3.8 (sim-PC)

import gzip
import io
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path

from parse_checks import MissingColumnError, require_attr


@dataclass
class ServiceDef:
    service_id: str
    capacity_demand: int


@dataclass
class VehicleDef:
    vehicle_id: str
    type_id: str


@dataclass
class TourDef:
    vehicle_id: str
    tour_id: str
    service_ids: list[str] = field(default_factory=list)
    #: 1-based position among the selected plan's tours of this carrier
    position: int = 1

    def event_vehicle_id(self, carrier_id):
        # MATSim CarrierAgent.createDriverId: "freight_<carrier>_veh_<vehicle>_<n>", n counting
        # 1, 2, ... over the selected plan's scheduled tours. NOT the jsprit tourId -- the two
        # only coincide while the tourIds happen to be in plan order.
        return "freight_" + carrier_id + "_veh_" + self.vehicle_id + "_" + str(self.position)


@dataclass
class CarrierDef:
    carrier_id: str
    attrs: dict[str, str] = field(default_factory=dict)
    services: dict[str, ServiceDef] = field(default_factory=dict)
    vehicles: dict[str, VehicleDef] = field(default_factory=dict)
    tours: list[TourDef] = field(default_factory=list)
    selected_plan_score: float | None = None


@dataclass
class VehTypeDef:
    type_id: str
    capacity: float
    fixed_cost_per_day: float
    costs_per_meter: float


def attr_float(attrs, name, default=0.0):
    v = attrs.get(name)
    try:
        return float(v)
    except (TypeError, ValueError):
        return default


def attr_int(attrs, name, default=0):
    v = attrs.get(name)
    try:
        return int(float(v))
    except (TypeError, ValueError):
        return default


def _carrier_attrs(carrier_el):
    """Carrier attrs from the carrier's OWN <attributes> child only -- do NOT
    use el.iter(), which would also pick up nested <service>/<costInformation>
    <attribute> elements."""
    out = {}
    for child in carrier_el:
        if child.tag.endswith("attributes"):
            for a in child:
                if a.tag.endswith("attribute"):
                    out[a.get("name")] = (a.text or "").strip()
    return out


def _carrier_services(carrier_el, source):
    out = {}
    for child in carrier_el:
        if child.tag.endswith("services"):
            for s in child:
                if s.tag.endswith("service"):
                    sid = require_attr(s.attrib, "id", source, "service attribute")
                    # MATSim writes capacityDemand on every service; the old default of 1
                    # turned a file without it into one parcel per stop, silently.
                    demand = require_attr(s.attrib, "capacityDemand", source, "service attribute")
                    out[sid] = ServiceDef(service_id=sid, capacity_demand=int(float(demand)))
    return out


def _carrier_vehicles(carrier_el, source):
    out = {}
    for child in carrier_el:
        if child.tag.endswith("capabilities"):
            for vs in child:
                if vs.tag.endswith("vehicles"):
                    for v in vs:
                        if v.tag.endswith("vehicle"):
                            vid = require_attr(v.attrib, "id", source, "vehicle attribute")
                            type_id = require_attr(v.attrib, "typeId", source,
                                                   "vehicle attribute")
                            out[vid] = VehicleDef(vehicle_id=vid, type_id=type_id)
    return out


def _selected_plan(carrier_el):
    plans_el = None
    for child in carrier_el:
        if child.tag.endswith("plans"):
            plans_el = child
            break
    if plans_el is None:
        return None

    all_plans = [p for p in plans_el if p.tag.endswith("plan")]
    if not all_plans:
        return None
    for p in all_plans:
        if (p.get("selected") or "").lower() == "true":
            return p
    if len(all_plans) == 1:
        return all_plans[0]
    return None


def _selected_plan_score(carrier_el):
    """Selected plan's `score` attr as float, or None when absent/unparseable."""
    plan_el = _selected_plan(carrier_el)
    if plan_el is None:
        return None
    v = plan_el.get("score")
    if v is None:
        return None
    try:
        return float(v)
    except (TypeError, ValueError):
        return None


def _carrier_tours(carrier_el, source):
    tours = []
    plan_el = _selected_plan(carrier_el)
    if plan_el is None:
        return tours

    for idx, tour_el in enumerate(t for t in plan_el if t.tag.endswith("tour")):
        vehicle_id = require_attr(tour_el.attrib, "vehicleId", source, "tour attribute")
        tour_id = tour_el.get("tourId")
        if tour_id is None:
            tour_id = str(idx)
        service_ids = []
        for act in tour_el:
            if act.tag.endswith("act") and act.get("type") == "service":
                # a service act without its serviceId used to be dropped, and its parcels
                # with it
                service_ids.append(require_attr(act.attrib, "serviceId", source,
                                                "service act attribute"))
        tours.append(TourDef(vehicle_id=vehicle_id, tour_id=tour_id, service_ids=service_ids,
                             position=idx + 1))
    return tours


def _open_maybe_gzip(path: Path):
    """Open a MATSim XML that may or may not be gzipped. MATSim's own writers emit .xml.gz, but
    the INTEGRATED (1d) carriers are a preprocessing artefact written UNCOMPRESSED
    (hagrid-output/<run>/carriers/<run>_lmd_carriers_routed.xml). Sniffing the gzip magic bytes
    beats trusting the suffix: the 1d file is named .xml and is genuinely plain, and a caller
    that guessed wrong used to fail with an opaque "Not a gzipped file".
    """
    path = Path(path)
    with io.open(path, "rb") as probe:
        gzipped = probe.read(2) == bytes((0x1F, 0x8B))  # gzip magic
    return gzip.open(path, "rb") if gzipped else io.open(path, "rb")


def parse_carriers(carriers_xml_gz: Path) -> list[CarrierDef]:
    """Stream-parse carriers.xml.gz -> list[CarrierDef]. Namespace-agnostic
    (tag-suffix matching); parses the selected <plan> only."""
    out = []
    source = str(carriers_xml_gz)
    with _open_maybe_gzip(carriers_xml_gz) as f:
        for _, el in ET.iterparse(f):
            if el.tag.endswith("carrier"):
                out.append(CarrierDef(
                    carrier_id=require_attr(el.attrib, "id", source, "carrier attribute"),
                    attrs=_carrier_attrs(el),
                    services=_carrier_services(el, source),
                    vehicles=_carrier_vehicles(el, source),
                    tours=_carrier_tours(el, source),
                    selected_plan_score=_selected_plan_score(el),
                ))
                el.clear()
    return out


def parse_vehicle_types(vtypes_xml_gz: Path) -> dict[str, VehTypeDef]:
    """Stream-parse carriersVehicleTypes.xml.gz -> {type_id: VehTypeDef}."""
    out = {}
    source = str(vtypes_xml_gz)
    with _open_maybe_gzip(vtypes_xml_gz) as f:
        for _, el in ET.iterparse(f):
            if el.tag.endswith("vehicleType"):
                type_id = require_attr(el.attrib, "id", source, "vehicleType attribute")
                # capacity and the two cost figures used to fall back to 0.0, which made every
                # load factor 0 and every fixed cost vanish without a trace
                found = {}
                for child in el:
                    if child.tag.endswith("capacity"):
                        found["capacity/@other"] = child.get("other")
                    elif child.tag.endswith("costInformation"):
                        found["costInformation/@fixedCostsPerDay"] = child.get("fixedCostsPerDay")
                        found["costInformation/@costsPerMeter"] = child.get("costsPerMeter")
                for name in ("capacity/@other", "costInformation/@fixedCostsPerDay",
                             "costInformation/@costsPerMeter"):
                    if found.get(name) is None:
                        raise MissingColumnError(name, source,
                                                 "vehicleType '" + type_id + "' attribute")
                capacity = float(found["capacity/@other"])
                fixed_cost_per_day = float(found["costInformation/@fixedCostsPerDay"])
                costs_per_meter = float(found["costInformation/@costsPerMeter"])
                out[type_id] = VehTypeDef(
                    type_id=type_id,
                    capacity=capacity,
                    fixed_cost_per_day=fixed_cost_per_day,
                    costs_per_meter=costs_per_meter,
                )
                el.clear()
    return out
