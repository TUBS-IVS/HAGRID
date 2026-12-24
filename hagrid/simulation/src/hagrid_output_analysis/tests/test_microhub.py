import xml.etree.ElementTree as ET

from hagrid_output_analysis import parsers
from hagrid_output_analysis.utils import classify_vehicle


def test_stage_and_fleet_override_misleading_names(monkeypatch):
    root = ET.fromstring("""
    <carriers xmlns="http://www.matsim.org/files/dtd">
      <carrier id="opaque">
        <attributes><attribute name="supplyStage">microhub_feeder</attribute></attributes>
        <capabilities><vehicles><vehicle id="cep_x" typeId="ct_cep_size_m"/></vehicles></capabilities>
        <service id="one" capacityDemand="5"/>
        <plan selected="true"><tour vehicleId="cep_x" tourId="7"/></plan>
      </carrier>
      <carrier id="supply_alias">
        <attributes><attribute name="carrierMode">cargobike</attribute></attributes>
        <capabilities><vehicles><vehicle id="cep_x" typeId="ct_cep_50_bike"/></vehicles></capabilities>
        <service id="two" capacityDemand="5"/>
        <plan selected="true"><tour vehicleId="cep_x" tourId="9"/></plan>
      </carrier>
    </carriers>
    """)
    fleet = {}
    carriers = parsers.parse_carriers_from_xml(root, fleet=fleet)
    assert len(carriers) == 1
    assert sum(s.capacity_demand for s in carriers[0].services.values()) == 5
    # CarrierAgent numbers drivers from one, independently of the tour ID.
    assert list(carriers[0].vehicles) == ["cep_x_1"]
    feeder = "freight_opaque_veh_cep_x_1"
    bike = "freight_supply_alias_veh_cep_x_1"
    events = []
    for vehicle in (feeder, bike):
        events.append(dict(type="entered link", time=1, vehicle=vehicle, link="loop"))
        events.append(dict(type="actstart", actType="service", time=2, person=vehicle, link="loop"))
    monkeypatch.setattr(parsers.matsim, "event_reader", lambda *args, **kwargs: events)
    observed = parsers.parse_events("unused", fleet=fleet)
    assert observed["link_counts"].at["loop", "bike_count"] == 1
    assert observed["link_counts"].at["loop", "total_count_supply"] == 1
    assert observed["link_counts"].at["loop", "supply_van"] == 1
    assert observed["microhub_feeders"] == 1
    assert observed["cargo_bikes"] == 1
    assert list(observed["service_events"]) == [bike]
    assert classify_vehicle("ct_cep_50_bike") == "bike"
    assert classify_vehicle(bike, fleet) == "bike"


def test_finite_road_feeder_uses_the_supply_van_class():
    fleet = {"v": parsers.PlannedVehicle("microhub_feeder_m", "microhub_feeder", "car")}
    assert parsers._classify_vehicle("v", fleet) == "supply_van"
