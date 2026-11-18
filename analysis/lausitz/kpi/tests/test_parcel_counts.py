# -*- coding: utf-8 -*-
"""parcel_counts: one set of parcel numbers and ONE delivery rate for all three
arms (Task A13; audit EMI-05, KPI-05, RND-04).

The edge test runs the SAME timeline in every arm: a stop from 20:59 to 21:01
against the 21:00 deadline is on time (judged at the stop START), a stop from
21:01 to 21:03 is late. Before A13 the Baseline judged its service start, 1c its
dropoff and 1d the dwell END -- the same stop was on time in two arms and late
in the third."""
import gzip
import json
import re
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import events_cache  # noqa: E402
import parcel_counts as pcm  # noqa: E402
from parcel_counts import ParcelCounts, invariant_holds, kpi_rows, parcel_counts  # noqa: E402

END = 21 * 3600.0
STOP_EDGE = (END - 60, END + 60)     # 20:59-21:01 -> on time
STOP_LATE = (END + 60, END + 180)    # 21:01-21:03 -> late
JAVA_DELIVERY_DAY = (Path(__file__).resolve().parents[4] / "hagrid" / "simulation" / "src"
                     / "main" / "java" / "hagrid" / "lausitz" / "DeliveryDay.java")


def _streams(**paths):
    """CacheStreams with the given stream files; every other stream missing."""
    out, missing = {}, {}
    for n in events_cache.STREAMS:
        out[n] = paths.get(n)
        if out[n] is None:
            missing[n] = "not in this fixture"
    return events_cache.CacheStreams(out, missing)


def _write(path, lines):
    path.write_text("".join(l + "\n" for l in lines), encoding="utf-8")
    return path


def _by_name(rows):
    return {r["kpi_name"]: r["value"] for r in rows}


# --------------------------------------------------------------------------- constant

def test_deadline_mirrors_the_java_delivery_day():
    src = JAVA_DELIVERY_DAY.read_text(encoding="utf-8")
    m = re.search(r"END_S\s*=\s*(\d+)\s*\*\s*3600(?:\.0)?", src)
    assert m, "DeliveryDay.END_S not found in " + str(JAVA_DELIVERY_DAY)
    assert pcm.DELIVERY_DAY_END_S == int(m.group(1)) * 3600.0 == END


# --------------------------------------------------------------------------- baseline

def _carriers_xml(run, prefix, services, planned, number_of_parcels=None):
    """One carrier `c1`: services {sid: demand}; the selected plan's one tour visits
    `planned`."""
    svc = "".join('<service id="%s" to="l1" capacityDemand="%d" serviceDuration="120"/>'
                  % (sid, d) for sid, d in services.items())
    acts = "".join('<act type="service" serviceId="%s"/>' % sid for sid in planned)
    attrs = ""
    if number_of_parcels is not None:
        attrs = ('<attributes><attribute name="numberOfParcels" class="java.lang.Integer">%d'
                 '</attribute></attributes>' % number_of_parcels)
    xml = ('<?xml version="1.0" encoding="UTF-8"?><carriers><carrier id="c1">' + attrs
           + '<capabilities fleetSize="INFINITE"><vehicles><vehicle id="v1" depotLinkId="l0" '
           'typeId="t"/></vehicles></capabilities><services>' + svc + '</services><plans>'
           '<plan score="-1" selected="true"><tour tourId="1" vehicleId="v1">'
           '<act type="start"/>' + acts + '<act type="end"/></tour></plan></plans>'
           '</carrier></carriers>')
    with gzip.open(run / (prefix + ".output_carriers.xml.gz"), "wt", encoding="utf-8") as f:
        f.write(xml)


def _service_start(t, sid, demand, carrier="c1"):
    return ('<event time="%.1f" type="Freight service starts" link="l1" vehicle="freight_%s_veh_v1_1" '
            'carrierId="%s" serviceId="%s" serviceDuration="120.0" capacityDemand="%d"  />'
            % (t, carrier, carrier, sid, demand))


def _baseline(tmp_path, services, planned, starts, number_of_parcels=None):
    _carriers_xml(tmp_path, "B", services, planned, number_of_parcels)
    svc = _write(tmp_path / ("B" + events_cache.FREIGHT_SERVICE_SUFFIX), starts)
    return parcel_counts(tmp_path, "B", "baseline", streams=_streams(freight_service=svc))


def test_baseline_service_with_four_parcels_counts_four(tmp_path):
    pc = _baseline(tmp_path, {"s1": 4}, ["s1"], [_service_start(30000, "s1", 4)])
    assert (pc.offered, pc.assigned, pc.delivered, pc.delivered_on_time) == (4, 4, 4, 4)
    assert pc.source_complete


def test_baseline_assigned_but_never_started_counts_in_assigned_only(tmp_path):
    # s3 is demand jsprit left unassigned (not in the plan); s2 is planned but never started
    pc = _baseline(tmp_path, {"s1": 4, "s2": 2, "s3": 5}, ["s1", "s2"],
                   [_service_start(30000, "s1", 4)], number_of_parcels=11)
    assert pc.offered == 11
    assert pc.assigned == 6
    assert pc.delivered == 4 and pc.delivered_on_time == 4
    assert invariant_holds(pc)


def test_baseline_deduplicates_per_carrier_and_service(tmp_path):
    pc = _baseline(tmp_path, {"s1": 4}, ["s1"],
                   [_service_start(30000, "s1", 4), _service_start(30500, "s1", 4)])
    assert pc.delivered == 4


def test_baseline_service_start_without_capacity_demand(tmp_path):
    """Fix round 1: no capacityDemand on the event -> the carrier service's demand; a
    service the carriers XML does not know -> delivered unknown (None), never a guessed 1."""
    known = _service_start(30000, "s1", 4).replace(' capacityDemand="4"', "")
    pc = _baseline(tmp_path, {"s1": 4}, ["s1"], [known])
    assert pc.delivered == 4 and pc.source_complete
    unknown = _service_start(30000, "zz", 4).replace(' capacityDemand="4"', "")
    pc = _baseline(tmp_path, {"s1": 4}, ["s1"], [known, unknown])
    assert pc.delivered is None and pc.delivered_on_time is None
    assert not pc.source_complete and "capacityDemand" in pc.missing[0]


def test_baseline_edge_timeline(tmp_path):
    pc = _baseline(tmp_path, {"s1": 3, "s2": 2}, ["s1", "s2"],
                   [_service_start(STOP_EDGE[0], "s1", 3), _service_start(STOP_LATE[0], "s2", 2)])
    assert pc.delivered == 5
    assert pc.delivered_on_time == 3      # the 20:59 stop is in, the 21:01 one is not
    assert _by_name(kpi_rows(pc, "baseline"))["parcels_late"] == 2


def test_old_cache_without_service_events_gives_none_not_zero(tmp_path):
    """A run pruned before A14: drt + freight caches under a cache_version-1 stamp,
    no events file -- the freight_service stream cannot exist."""
    prefix = "OLD"
    _carriers_xml(tmp_path, prefix, {"s1": 4}, ["s1"])
    (tmp_path / (prefix + events_cache.DRT_SUFFIX)).write_text("", encoding="utf-8")
    (tmp_path / (prefix + events_cache.FREIGHT_SUFFIX)).write_text("", encoding="utf-8")
    (tmp_path / (prefix + events_cache.STAMP_SUFFIX)).write_text(
        json.dumps({"cache_version": 1}), encoding="utf-8")
    pc = parcel_counts(tmp_path, prefix, "baseline")
    assert pc.delivered is None and pc.delivered_on_time is None
    assert pc.source_complete is False
    assert pc.offered == 4 and pc.assigned == 4          # carrier-side numbers survive
    k = _by_name(kpi_rows(pc, "baseline"))
    assert "parcels_delivered" not in k and "delivery_rate" not in k and "parcels_late" not in k
    assert k["parcel_counts_incomplete"] == 1


def test_baseline_reads_service_starts_through_the_event_cache(tmp_path):
    """No caller-provided streams: the freight_service stream is built from the
    events file, and only `Freight service starts` lines count."""
    prefix = "EV"
    _carriers_xml(tmp_path, prefix, {"s1": 4}, ["s1"])
    with gzip.open(tmp_path / (prefix + ".output_events.xml.gz"), "wt", encoding="utf-8") as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n<events version="1.0">\n')
        f.write(_service_start(30000, "s1", 4) + "\n")
        f.write(_service_start(30120, "s1", 4).replace("starts", "ends") + "\n")
        f.write("</events>\n")
    pc = parcel_counts(tmp_path, prefix, "baseline")
    assert (pc.delivered, pc.delivered_on_time, pc.source_complete) == (4, 4, True)


# --------------------------------------------------------------------------- shareduse

def _su_events(person, load, stop, req="drt_1", veh="drt_7", scheduled=True):
    out = ['<event time="%.1f" type="DrtRequest submitted" mode="drt" request="%s" person="%s" '
           'fromLink="a" toLink="b" load="parcels=%d"  />' % (stop - 900, req, person, load)]
    if scheduled:
        out.append('<event time="%.1f" type="PassengerRequest scheduled" mode="drt" request="%s" '
                   'person="%s" vehicle="%s"  />' % (stop - 899, req, person, veh))
    if stop is not None and scheduled:
        out.append('<event time="%.1f" type="passenger dropped off" person="%s" mode="drt" '
                   'request="%s" vehicle="%s"  />' % (stop, person, req, veh))
    return out


def _provenance(tmp_path, prefix, offered):
    d = tmp_path / "hagrid-output" / prefix
    d.mkdir(parents=True)
    (d / (prefix + pcm.PROVENANCE_SUFFIX)).write_text(
        "metric;value\nparcels_offered;%d\n" % offered, encoding="utf-8")
    (tmp_path / "run_metadata.json").write_text(
        json.dumps({"hagrid_output_dir": str(d)}), encoding="utf-8")


def _shareduse(tmp_path, lines, offered, prefix="S"):
    _provenance(tmp_path, prefix, offered)
    drt = _write(tmp_path / (prefix + events_cache.DRT_SUFFIX), lines)
    return parcel_counts(tmp_path, prefix, "shareduse", streams=_streams(drt=drt))


def test_shareduse_segment_with_three_parcels_counts_three(tmp_path):
    pc = _shareduse(tmp_path, _su_events("parcel_a_1", 3, 30000), offered=3)
    assert (pc.offered, pc.assigned, pc.delivered, pc.delivered_on_time) == (3, 3, 3, 3)
    assert pc.by_channel["drt"]["delivered"] == 3


def test_shareduse_ignores_passengers_and_counts_scheduled_undelivered_as_assigned(tmp_path):
    lines = (_su_events("parcel_a_1", 3, 30000)
             + _su_events("4711", 1, 30000, req="drt_2")            # a passenger
             + _su_events("parcel_a_2", 5, 30000, req="drt_3")[:2]  # scheduled, never dropped
             + _su_events("parcel_a_3", 2, 30000, req="drt_4", scheduled=False))  # never scheduled
    pc = _shareduse(tmp_path, lines, offered=12)
    assert (pc.offered, pc.assigned, pc.delivered, pc.delivered_on_time) == (12, 8, 3, 3)


def test_shareduse_edge_timeline(tmp_path):
    lines = (_su_events("parcel_a_1", 3, STOP_EDGE[0])
             + _su_events("parcel_a_2", 2, STOP_LATE[0], req="drt_2"))
    pc = _shareduse(tmp_path, lines, offered=5)
    assert (pc.delivered, pc.delivered_on_time) == (5, 3)
    assert _by_name(kpi_rows(pc, "shareduse"))["parcels_late"] == 2


def _walk_run(tmp_path, prefix, walkers, never_submitted_segments, never_submitted_parcels):
    (tmp_path / (prefix + ".shareduse_channel_stats.csv")).write_text(
        "metric;value\nsegments_never_submitted;%d\nparcels_never_submitted;%d\n"
        % (never_submitted_segments, never_submitted_parcels), encoding="utf-8")
    rows = ["person;trip_number;dep_time;trav_time;main_mode",
            "4711;1;08:00:00;00:10:00;walk"]                  # a walking passenger: ignored
    rows += ["%s;1;%s;%s;walk" % w for w in walkers]
    with gzip.open(tmp_path / (prefix + ".output_trips.csv.gz"), "wt", encoding="utf-8") as f:
        f.write("\n".join(rows) + "\n")


def test_v1_confirmed_walk_parcels_count_in_assigned_and_delivered(tmp_path):
    _walk_run(tmp_path, "S", [("parcel_w_1", "09:00:00", "00:30:00")], 1, 4)
    pc = _shareduse(tmp_path, _su_events("parcel_a_1", 3, 30000), offered=7)
    walk = pc.by_channel["walk_legacy"]
    assert walk == {"assigned": 4, "delivered": 4, "delivered_on_time": 4}
    assert (pc.assigned, pc.delivered, pc.delivered_on_time) == (7, 7, 7)
    assert invariant_holds(pc)
    for ch in pc.by_channel.values():   # the invariant holds per channel too
        assert ch["assigned"] >= ch["delivered"] >= ch["delivered_on_time"]
    assert pc.source_complete


def test_walk_arriving_after_the_deadline_leaves_on_time_unknown(tmp_path):
    """The walkers' loads are not in the events, so a late walker cannot be split off:
    on time is unknown (None), never all-on-time."""
    _walk_run(tmp_path, "S", [("parcel_w_1", "20:50:00", "00:20:00")], 1, 4)
    pc = _shareduse(tmp_path, _su_events("parcel_a_1", 3, 30000), offered=7)
    assert pc.delivered == 7 and pc.delivered_on_time is None and not pc.source_complete


def test_unconfirmed_walk_channel_is_none_not_zero(tmp_path):
    # handler says 2 segments walked, output_trips shows only one walker
    _walk_run(tmp_path, "S", [("parcel_w_1", "09:00:00", "00:30:00")], 2, 4)
    pc = _shareduse(tmp_path, _su_events("parcel_a_1", 3, 30000), offered=7)
    assert pc.delivered is None and pc.source_complete is False


def test_shareduse_without_provenance_has_no_offered(tmp_path):
    drt = _write(tmp_path / ("S" + events_cache.DRT_SUFFIX), _su_events("parcel_a_1", 3, 30000))
    pc = parcel_counts(tmp_path, "S", "shareduse", streams=_streams(drt=drt))
    assert pc.offered is None and pc.delivered == 3 and pc.source_complete is False
    assert "delivery_rate" not in _by_name(kpi_rows(pc, "shareduse"))


# --------------------------------------------------------------------------- modular

def _mod_stats(tmp_path, prefix, demand, planned):
    (tmp_path / (prefix + ".modular_tour_stats.csv")).write_text(
        "metric;value\nparcels_planned;%d\nparcels_served;0\nparcels_demand;%d\n"
        % (planned, demand), encoding="utf-8")


def _mod_stop(veh, stop, parcels, tour="t0"):
    start, end = stop
    return ['<event time="%.1f" type="dvrpTaskStarted" person="%s" link="l" dvrpVehicle="%s" '
            'taskType="MODULAR_FREIGHT_STOP" taskIndex="4" dvrpMode="drt"  />' % (start, veh, veh),
            '<event time="%.1f" type="dvrpTaskEnded" person="%s" link="l" dvrpVehicle="%s" '
            'taskType="MODULAR_FREIGHT_STOP" taskIndex="4" dvrpMode="drt"  />' % (end, veh, veh),
            '<event time="%.1f" type="modularTour" tourId="%s" phase="STOP_SERVED" vehicle="%s" '
            'parcels="%d" deadheadMeters="0.0" serviceMeters="0.0"  />' % (end, tour, veh, parcels)]


def _modular(tmp_path, lines, demand, planned, prefix="M"):
    _mod_stats(tmp_path, prefix, demand, planned)
    drt = _write(tmp_path / (prefix + events_cache.DRT_SUFFIX), lines)
    return parcel_counts(tmp_path, prefix, "modular", streams=_streams(drt=drt))


def test_modular_edge_timeline_judged_at_stop_start(tmp_path):
    lines = _mod_stop("drt_1", STOP_EDGE, 3) + _mod_stop("drt_2", STOP_LATE, 2, tour="t1")
    pc = _modular(tmp_path, lines, demand=6, planned=5)
    assert (pc.offered, pc.assigned, pc.delivered, pc.delivered_on_time) == (6, 5, 5, 3)
    assert _by_name(kpi_rows(pc, "modular"))["parcels_late"] == 2


def test_modular_links_stop_start_per_vehicle(tmp_path):
    """Interleaved vehicles: each STOP_SERVED takes ITS vehicle's stop start."""
    a, b = _mod_stop("drt_1", STOP_EDGE, 3), _mod_stop("drt_2", STOP_LATE, 2, tour="t1")
    lines = [a[0], b[0], b[1], b[2], a[1], a[2]]
    pc = _modular(tmp_path, lines, demand=5, planned=5)
    assert pc.delivered_on_time == 3


def test_modular_stop_served_without_parcels_is_unknown_not_zero(tmp_path):
    lines = _mod_stop("drt_1", STOP_EDGE, 3)
    lines[2] = lines[2].replace(' parcels="3"', "")
    pc = _modular(tmp_path, lines, demand=3, planned=3)
    assert pc.delivered is None and pc.delivered_on_time is None and not pc.source_complete


def test_modular_csv_without_parcels_planned_is_incomplete(tmp_path):
    (tmp_path / "M.modular_tour_stats.csv").write_text(
        "metric;value\nparcels_served;3\nparcels_demand;3\n", encoding="utf-8")
    drt = _write(tmp_path / ("M" + events_cache.DRT_SUFFIX), _mod_stop("drt_1", STOP_EDGE, 3))
    pc = parcel_counts(tmp_path, "M", "modular", streams=_streams(drt=drt))
    assert pc.assigned is None and pc.source_complete is False
    assert any("parcels_planned" in m for m in pc.missing)


def test_modular_stop_served_without_a_stop_start_is_not_guessed(tmp_path):
    lines = _mod_stop("drt_1", STOP_EDGE, 3)[2:]
    pc = _modular(tmp_path, lines, demand=3, planned=3)
    assert pc.delivered == 3 and pc.delivered_on_time is None and not pc.source_complete


# --------------------------------------------------------------------------- shared

@pytest.mark.parametrize("arm", ["baseline", "shareduse", "modular"])
def test_same_timeline_in_all_three_arms(tmp_path, arm):
    """KPI-05 Randtest: one stop 20:59-21:01 (3 parcels, on time) and one 21:01-21:03
    (2 parcels, late), offered 6, in every arm -- identical counts and rate."""
    if arm == "baseline":
        pc = _baseline(tmp_path, {"s1": 3, "s2": 2, "s3": 1}, ["s1", "s2"],
                       [_service_start(STOP_EDGE[0], "s1", 3),
                        _service_start(STOP_LATE[0], "s2", 2)])
    elif arm == "shareduse":
        pc = _shareduse(tmp_path, _su_events("parcel_a_1", 3, STOP_EDGE[0])
                        + _su_events("parcel_a_2", 2, STOP_LATE[0], req="drt_2"), offered=6)
    else:
        pc = _modular(tmp_path, _mod_stop("drt_1", STOP_EDGE, 3)
                      + _mod_stop("drt_2", STOP_LATE, 2, tour="t1"), demand=6, planned=5)
    assert (pc.offered, pc.assigned, pc.delivered, pc.delivered_on_time) == (6, 5, 5, 3)
    assert invariant_holds(pc)
    k = _by_name(kpi_rows(pc, arm))
    assert k["parcels_late"] == 2
    assert k["delivery_rate"] == pytest.approx(3 / 6)
    assert k["non_delivery_rate"] == pytest.approx(3 / 6)
    assert k["parcels_delivered"] == 5


def test_invariant_flags_a_violation():
    bad = ParcelCounts(5, 6, 4, 4, True)
    assert invariant_holds(bad) is False
    assert "parcel_counts_invariant_violated" in _by_name(kpi_rows(bad, "x"))
    assert invariant_holds(ParcelCounts(None, None, 4, None, False)) is None


def test_unknown_arm_raises(tmp_path):
    with pytest.raises(ValueError):
        parcel_counts(tmp_path, "X", "hannover", streams=_streams())
