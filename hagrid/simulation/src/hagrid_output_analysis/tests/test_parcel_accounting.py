import json
import xml.etree.ElementTree as ET

import pandas as pd
import pytest

from hagrid_output_analysis import analysis, parsers


def _carrier(segments, failures):
    root = ET.fromstring('<carriers xmlns="http://www.matsim.org/files/dtd"><carrier id="dhl">'
                         '<attributes><attribute name="missedParcelDeliveriesAsString">'
                         f'{failures}</attribute></attributes>'
                         '<plan selected="true"/></carrier></carriers>')
    carrier = root[0]
    ns = "{http://www.matsim.org/files/dtd}"
    for i, (count, meta) in enumerate(segments):
        sid = f"service_MIXED_dhl_0_s{i}"
        service = ET.SubElement(carrier, ns+"service", id=sid, capacityDemand=str(count))
        attrs = ET.SubElement(service, ns+"attributes")
        ET.SubElement(attrs, ns+"attribute", name="b2c").text = str(count)
        if meta:
            ET.SubElement(attrs, ns+"attribute", name="mergedMetadata").text = json.dumps(meta)
        tour = ET.SubElement(carrier[1], ns+"tour", vehicleId="cep_size_l")
        ET.SubElement(tour, ns+"act", type="service", serviceId=sid)
    carriers = parsers.parse_carriers_from_xml(root)
    result = pd.DataFrame({"vehicle_id": [f"freight_dhl_veh_{v.vehicle_id}"
                                         for v in carriers[0].vehicles.values()]})
    return analysis.enrich_vehicle_spatial(
        analysis.add_vehicle_demand_to_result(carriers, result), carriers)


def test_partial_failures_on_unmerged_stop():
    assert _carrier([(7, None)], "service_MIXED_dhl_0_s0,service_MIXED_dhl_0_s0")[
        "missed deliveries"].tolist() == [2]


def test_legacy_repeated_metadata_is_consumed_once_in_segment_order():
    meta = {"x": {"type": "B2C", "capacity": 3, "weights": [2, 3, 5]}}
    df = _carrier([(2, meta), (1, meta)], "x,x,x")
    assert df["missed deliveries"].tolist() == [2, 1]
    assert df["weights_list"].tolist() == [[2, 3], [5]]


def test_segment_counts_can_assign_failure_to_the_second_vehicle():
    parts = [(1, {"x": {"capacity": 1, "weights": [2], "missedParcels": n}}) for n in (0, 1)]
    assert _carrier(parts, "x")["missed deliveries"].tolist() == [0, 1]


def test_moved_failures_must_also_be_in_the_carrier_total():
    meta = {"moved": {"capacity": 3, "weights": [2, 3, 5], "missedParcelIndices": "1;2"}}
    with pytest.raises(ValueError, match="moved"):
        _carrier([(3, meta)], "moved")


def test_impossible_failure_count_is_reported():
    with pytest.raises(ValueError, match="dhl"):
        _carrier([(1, None)], "service_MIXED_dhl_0_s0,service_MIXED_dhl_0_s0")


def test_hannover_square_is_one_square_kilometre():
    meta = {str(i): {"coord": coord, "capacity": 1} for i, coord in enumerate(
        [[550000, 5800000], [551000, 5800000], [551000, 5801000], [550000, 5801000]])}
    assert _carrier([(4, meta)], "")["delivery_area_km2"].tolist() == [1.0]


def test_only_entered_links_count_including_repeated_traversal(monkeypatch):
    vehicle = "freight_dhl_veh_cep_size_l_1"
    events = [{"type": "entered link", "time": t, "link": "loop", "vehicle": vehicle}
              for t in (10, 20)]
    events.append({"type": "actstart", "time": 30, "actType": "end",
                   "person": vehicle, "link": "loop"})
    monkeypatch.setattr(parsers.matsim, "event_reader", lambda *args, **kwargs: events)
    assert parsers.parse_events("unused")["vehicle_tour"][vehicle] == [("loop", 10), ("loop", 20)]
