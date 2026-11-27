# -*- coding: utf-8 -*-
"""1c Task 8: extract_shareduse.py -- channel/delta stats from
shareduse_channel_stats.csv (Task 7 format) plus D10 pax-only corrected
passenger KPIs and the best-effort D10(c) fare split."""
import gzip
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import build_kpis
import extract_shareduse as es
from common import KPI_GROUPS

FIX = Path(__file__).parent / "fixtures" / "shareduse"
# Real runs write the handler CSV run-ID-prefixed; the fixture mirrors that
# ("SHAREDUSE_TEST.shareduse_channel_stats.csv"), so the predicate/extractor
# are exercised against the actual on-disk filename convention.
PREFIX = "SHAREDUSE_TEST"


def _meta(prefix):
    return SimpleNamespace(prefix=prefix)


def _rows_by_name(rows):
    return {r["kpi_name"]: r for r in rows}


def _seed_stats(dirpath, prefix):
    """Copy the channel-stats fixture into dirpath under the run-ID-prefixed
    name the extractor reads ({prefix}.shareduse_channel_stats.csv), mirroring
    MATSim's prefixed output."""
    (dirpath / (prefix + ".shareduse_channel_stats.csv")).write_text(
        (FIX / (PREFIX + ".shareduse_channel_stats.csv")).read_text(encoding="utf-8"),
        encoding="utf-8")


def _write_plans_xml(tmp_path, prefix, people):
    """Task 10: a minimal output_plans.xml.gz fixture, mirroring a REAL 1c run's serialized
    parcel-person attributes (verified against an actual DRT_SHAREDUSE output_plans.xml.gz: a
    parcel-person carries dvrp:load:parcels as java.lang.Integer and district as
    java.lang.String). `people` is a list of (person_id, district_or_None, load_or_None) tuples --
    an ordinary pax person carries neither attribute at all, exactly like a real demographic
    person untouched by ParcelAgentGenerator."""
    lines = ['<?xml version="1.0" encoding="utf-8"?>', "<population>"]
    for person_id, district, load in people:
        lines.append('  <person id="%s">' % person_id)
        lines.append("    <attributes>")
        if load is not None:
            lines.append('      <attribute name="dvrp:load:parcels" class="java.lang.Integer">%d'
                          "</attribute>" % load)
        if district is not None:
            lines.append('      <attribute name="district" class="java.lang.String">%s'
                          "</attribute>" % district)
        lines.append("    </attributes>")
        lines.append("  </person>")
    lines.append("</population>")
    path = tmp_path / (prefix + ".output_plans.xml.gz")
    with gzip.open(path, "wt", encoding="utf-8") as f:
        f.write("\n".join(lines))


def test_district_rows_from_parcel_persons(tmp_path):
    """Task 10 (spec 2026-08-17, "make the idealisations measurable"): 1c has no MATSim freight
    Carriers at all, so district_parcels_<id>/district_segments_<id> come from the parcel-PERSONS
    in the final population instead (the "parcel persons" half of the brief's "routed carriers /
    parcel persons" instruction). An ordinary pax person (no "parcel_" id prefix, no district/load
    attributes) must not leak into any district bucket."""
    _seed_stats(tmp_path, PREFIX)
    _write_plans_xml(tmp_path, PREFIX, [
        ("parcel_hoy_nord_1", "hoy_nord", 20),
        ("parcel_hoy_nord_2", "hoy_nord", 15),
        ("parcel_spreetal_1", "spreetal", 5),
        ("1033824", None, None),   # ordinary pax person
    ])
    rows = es.extract(tmp_path, PREFIX)
    by_name = {(r["kpi_group"], r["kpi_name"]): r for r in rows}
    hoy_parcels = by_name[("freight", "district_parcels_hoy_nord")]
    assert hoy_parcels["value"] == 35
    assert hoy_parcels["unit"] == "parcels"
    assert by_name[("freight", "district_segments_hoy_nord")]["value"] == 2
    spreetal_parcels = by_name[("freight", "district_parcels_spreetal")]
    assert spreetal_parcels["value"] == 5
    assert by_name[("freight", "district_segments_spreetal")]["value"] == 1


def test_district_rows_absent_when_output_plans_missing(tmp_path):
    """No output_plans.xml.gz at all (every OTHER fixture in this file) must degrade to ZERO
    district rows -- no exception, no meta flag. Additive metric, nothing else depends on it."""
    _seed_stats(tmp_path, PREFIX)
    rows = es.extract(tmp_path, PREFIX)
    names = {r["kpi_name"] for r in rows}
    assert not any(n.startswith("district_parcels_") or n.startswith("district_segments_")
                   for n in names)


def test_has_shareduse_stats_predicate(tmp_path):
    assert es.has_shareduse_stats(FIX, meta=_meta(PREFIX)) is True
    assert es.has_shareduse_stats(tmp_path, meta=_meta(PREFIX)) is False


def test_registered_in_build_kpis_extractors():
    assert (es.has_shareduse_stats, es.extract) in build_kpis.EXTRACTORS


def test_chi_gate_counters_emitted_when_present(tmp_path):
    """M6 chi-gate instrumentation: the three counters that answer whether chi
    binds at all. segments_rejected_final CANNOT answer it -- a chi-blocked
    parcel is never terminally rejected, it expires its window silently."""
    _seed_stats(tmp_path, PREFIX)
    stats = tmp_path / (PREFIX + ".shareduse_channel_stats.csv")
    stats.write_text(stats.read_text(encoding="utf-8")
                     + "chi_blocked_insertion_attempts;41234\n"
                     + "chi_blocked_segments;77\n"
                     + "segments_window_expired_chi_blocked;12\n", encoding="utf-8")

    k = _rows_by_name(es.extract(tmp_path, PREFIX))

    assert k["chi_blocked_insertion_attempts"]["kpi_group"] == "channel"
    assert k["chi_blocked_insertion_attempts"]["value"] == 41234
    assert k["chi_blocked_insertion_attempts"]["unit"] == "attempts", \
        "an EVALUATION counter, not a segment count -- the unit must say so"
    assert k["chi_blocked_segments"]["value"] == 77
    assert k["chi_blocked_segments"]["unit"] == "segments"
    assert k["segments_window_expired_chi_blocked"]["value"] == 12
    assert k["segments_window_expired_chi_blocked"]["kpi_group"] == "channel"


def test_chi_gate_counters_absent_on_pre_instrumentation_runs():
    """Runs finished before 2026-07-29 have no chi_* lines. They must drop the
    three rows, never KeyError -- the whole channel block would be lost."""
    k = _rows_by_name(es.extract(FIX, PREFIX))

    for name in ("chi_blocked_insertion_attempts", "chi_blocked_segments",
                 "segments_window_expired_chi_blocked"):
        assert name not in k
    assert k["segments_window_expired"]["value"] == 0, "the rest of the block still extracts"


def test_chi_form_divergence_read_when_present(tmp_path):
    """Lausitz v2 B9 (SU-01): the handler writes chi_form_divergence_over_60s under
    chiGateForm=marginal only. Present -> one channel row, an EVALUATION counter."""
    _seed_stats(tmp_path, PREFIX)
    stats = tmp_path / (PREFIX + ".shareduse_channel_stats.csv")
    stats.write_text(stats.read_text(encoding="utf-8")
                     + "chi_form_divergence_over_60s;5120\n", encoding="utf-8")

    k = _rows_by_name(es.extract(tmp_path, PREFIX))

    assert k["chi_form_divergence_over_60s"]["kpi_group"] == "channel"
    assert k["chi_form_divergence_over_60s"]["value"] == 5120
    assert k["chi_form_divergence_over_60s"]["unit"] == "evaluations"
    assert "chiGateForm=marginal" in k["chi_form_divergence_over_60s"]["source"]


def test_chi_form_divergence_absent_under_legs_is_not_reported_as_zero():
    """chiGateForm=legs (and every run before B9) writes no such line: no row at all,
    never a 0 -- a 0 would claim the two chi forms agree everywhere."""
    k = _rows_by_name(es.extract(FIX, PREFIX))

    assert "chi_form_divergence_over_60s" not in k


def test_channel_and_freight_rows_from_stats_csv():
    """Values pinned to the exact 'metric;value' lines from Task 7's
    SharedUseKpiHandlerTest#tracksSegmentsAndWritesCsv fixture (post
    review C1/C2/I1/F8 handler format)."""
    k = _rows_by_name(es.extract(FIX, "SHAREDUSE_TEST"))

    assert k["undelivered_rate"]["kpi_group"] == "channel"
    assert k["undelivered_rate"]["value"] == pytest.approx(0.4)
    assert k["delivery_rate_total"]["kpi_group"] == "channel"
    assert k["delivery_rate_total"]["value"] == pytest.approx(0.6)
    assert k["share_channel_door"]["kpi_group"] == "channel"
    assert k["share_channel_door"]["value"] == pytest.approx(1.0)
    assert k["share_channel_locker"]["kpi_group"] == "channel"
    assert k["share_channel_locker"]["value"] == pytest.approx(0.0)

    # I1: the FULL segment decomposition reaches kpis_long (was a 7-metric subset)
    assert k["segments_injected"]["kpi_group"] == "channel"
    assert k["segments_injected"]["value"] == 2
    assert k["segments_submitted"]["value"] == 2
    assert k["segments_never_submitted"]["value"] == 0
    assert k["segments_delivered"]["value"] == 1
    assert k["segments_delivered_late"]["value"] == 0
    assert k["segments_window_expired"]["value"] == 0
    assert k["segments_pending_open"]["value"] == 1
    for name in ("segments_injected", "segments_submitted", "segments_never_submitted",
                 "segments_delivered", "segments_delivered_late",
                 "segments_window_expired", "segments_pending_open"):
        assert k[name]["kpi_group"] == "channel"
        assert k[name]["unit"] == "segments"

    assert k["parcels_submitted"]["kpi_group"] == "freight"
    assert k["parcels_submitted"]["value"] == 5
    assert k["parcels_injected"]["value"] == 5
    assert k["parcels_never_submitted"]["value"] == 0
    # A13: the handler's parcels_delivered is exported as parcels_drt_borne; the name
    # parcels_delivered belongs to parcel_counts (events), absent in this event-less fixture
    assert k["parcels_drt_borne"]["value"] == 3
    assert "parcels_delivered" not in k
    assert k["parcels_delivered_after_window"]["value"] == 0
    assert "parcels_delivered_late" not in k   # final review: renamed, see the LATE test
    assert k["parcels_undelivered"]["value"] == 2
    for name in ("parcels_injected", "parcels_never_submitted", "parcels_delivered_after_window"):
        assert k[name]["kpi_group"] == "freight"
        assert k[name]["unit"] == "parcels"

    # C1: renamed from mean_delivery_delay_s; the source spells out the censoring
    assert k["mean_time_to_delivery_s"]["kpi_group"] == "freight"
    assert k["mean_time_to_delivery_s"]["value"] == pytest.approx(1800.0)
    assert "right-censored" in k["mean_time_to_delivery_s"]["source"]
    assert "mean_delivery_delay_s" not in k

    for name in ("undelivered_rate", "share_channel_door", "share_channel_locker",
                 "parcels_submitted", "parcels_undelivered"):
        assert k[name]["source"] == "shareduse_channel_stats"


def test_legacy_stats_csv_still_extracts_old_rows(tmp_path):
    """Tolerant reading (I1): a channel-stats CSV from a FINISHED run written by
    the pre-review handler (13 metrics, mean_delivery_delay_s, no injected/late
    counters) must still yield the 7 legacy rows without a KeyError -- the new
    keys are simply absent."""
    (tmp_path / "LEGACY.shareduse_channel_stats.csv").write_text(
        "metric;value\n"
        "segments_submitted;2\n"
        "segments_delivered;1\n"
        "segments_rejected_final;0\n"
        "segments_window_expired;0\n"
        "segments_pending_open;1\n"
        "segments_pending_eod;1\n"
        "parcels_submitted;5\n"
        "parcels_delivered;3\n"
        "parcels_undelivered;2\n"
        "undelivered_rate;0.4\n"
        "share_channel_door;1.0\n"
        "share_channel_locker;0.0\n"
        "mean_delivery_delay_s;1800.0\n",
        encoding="utf-8")

    k = _rows_by_name(es.extract(tmp_path, "LEGACY"))

    # the 7 rows the old extractor emitted are all still there ...
    assert k["undelivered_rate"]["value"] == pytest.approx(0.4)
    assert k["share_channel_door"]["value"] == pytest.approx(1.0)
    assert k["share_channel_locker"]["value"] == pytest.approx(0.0)
    assert k["parcels_submitted"]["value"] == 5
    assert k["parcels_drt_borne"]["value"] == 3          # the handler's parcels_delivered (A13)
    assert k["parcels_undelivered"]["value"] == 2
    # ... the delay arrives under the NEW name via the legacy-key fallback, with
    # an HONEST provenance label (pre-I1 value included late deliveries -- it must
    # not claim the new in-window-only semantics) ...
    assert k["mean_time_to_delivery_s"]["value"] == pytest.approx(1800.0)
    assert "pre-I1" in k["mean_time_to_delivery_s"]["source"]
    assert "in-window only" not in k["mean_time_to_delivery_s"]["source"]
    assert "mean_delivery_delay_s" not in k
    # ... and keys the old handler never wrote are absent, not zero-filled.
    for absent in ("segments_injected", "segments_never_submitted", "parcels_injected",
                   "parcels_never_submitted", "parcels_delivered_after_window",
                   "segments_delivered_late", "delivery_rate_total"):
        assert absent not in k


def test_legacy_zero_delivery_delay_pseudo_result_suppressed(tmp_path):
    """Review pass on the fix package: the OLD handler wrote
    `mean_delivery_delay_s;0.0` even with ZERO deliveries (the chi=0 probe --
    exactly the C1 pseudo-result the rename kills). Re-extracting such a legacy
    CSV must NOT resurrect the 0.0 under the new name."""
    (tmp_path / "PROBE.shareduse_channel_stats.csv").write_text(
        "metric;value\n"
        "segments_submitted;2929\n"
        "segments_delivered;0\n"
        "segments_rejected_final;0\n"
        "segments_window_expired;2929\n"
        "segments_pending_open;0\n"
        "segments_pending_eod;2929\n"
        "parcels_submitted;6188\n"
        "parcels_delivered;0\n"
        "parcels_undelivered;6188\n"
        "undelivered_rate;1.0\n"
        "share_channel_door;1.0\n"
        "share_channel_locker;0.0\n"
        "mean_delivery_delay_s;0.0\n",
        encoding="utf-8")

    k = _rows_by_name(es.extract(tmp_path, "PROBE"))

    assert "mean_time_to_delivery_s" not in k
    assert "mean_delivery_delay_s" not in k
    assert k["undelivered_rate"]["value"] == pytest.approx(1.0)


def test_delivered_late_rows_reach_kpis_long(tmp_path):
    """I1/F4 delivered-late split: nonzero late counters must be exported."""
    (tmp_path / "LATE.shareduse_channel_stats.csv").write_text(
        "metric;value\n"
        "segments_submitted;3\n"
        "segments_delivered;1\n"
        "segments_delivered_late;2\n"
        "parcels_submitted;10\n"
        "parcels_delivered;3\n"
        "parcels_delivered_late;7\n"
        "parcels_undelivered;7\n"
        "undelivered_rate;0.7\n",
        encoding="utf-8")

    k = _rows_by_name(es.extract(tmp_path, "LATE"))

    assert k["segments_delivered_late"]["kpi_group"] == "channel"
    assert k["segments_delivered_late"]["value"] == 2
    # final review: the handler's per-person-window count is exported under its own name;
    # `parcels_late` belongs to parcel_counts (stop start after 21:00), a different measure
    assert k["parcels_delivered_after_window"]["kpi_group"] == "freight"
    assert k["parcels_delivered_after_window"]["value"] == 7
    assert "parcels_delivered_late" not in k
    # delta counts late as NOT within-window: undelivered includes the 7 late parcels
    assert k["parcels_undelivered"]["value"] == 7
    # ... but a DRT vehicle CARRIED them: drt-borne = in-window 3 + after-window 7
    # (final review: it used to be the in-window 3 only, so late parcels left the slot share)
    assert k["parcels_drt_borne"]["value"] == 10
    assert "after-window" in k["parcels_drt_borne"]["source"]


def test_no_delay_row_when_key_absent(tmp_path):
    """C1: the handler OMITS mean_time_to_delivery_s when nothing was delivered
    in-window (chi=0 probe); the extractor must not re-materialize a 0.0."""
    (tmp_path / "NODELIV.shareduse_channel_stats.csv").write_text(
        "metric;value\n"
        "segments_submitted;3\n"
        "segments_delivered;0\n"
        "parcels_submitted;10\n"
        "parcels_delivered;0\n"
        "parcels_undelivered;10\n"
        "undelivered_rate;1.0\n",
        encoding="utf-8")

    k = _rows_by_name(es.extract(tmp_path, "NODELIV"))

    assert "mean_time_to_delivery_s" not in k
    assert "mean_delivery_delay_s" not in k
    assert k["undelivered_rate"]["value"] == pytest.approx(1.0)


def test_pax_only_corrections_exclude_parcel_legs():
    """Fixture legs: 3 pax legs (waitTime 300/400/100) + 2 parcel_ legs
    (waitTime 9999/8888, deliberately huge outliers). drt_rides_pax_only must
    count ONLY the 3 pax legs, and wait_mean/median_pax_only must average
    ONLY those -- if a parcel leg leaked in, the mean would blow past 1000s."""
    k = _rows_by_name(es.extract(FIX, "SHAREDUSE_TEST"))

    assert k["drt_rides_pax_only"]["kpi_group"] == "passenger"
    assert k["drt_rides_pax_only"]["value"] == 3
    assert k["wait_mean_pax_only"]["value"] == pytest.approx((300 + 400 + 100) / 3.0)
    assert k["wait_median_pax_only"]["value"] == pytest.approx(300.0)
    assert k["wait_mean_pax_only"]["value"] < 1000.0
    assert k["wait_median_pax_only"]["kpi_group"] == "passenger"


def test_no_fare_rows_from_the_legs_csv(tmp_path):
    """Audit KPI-04 (Task A14): fareForLeg is filled only by MATSim's own
    DrtFareHandler; HAGRID prices through PtAndDrtFareModule, so the column is
    0 on every run and `fare_not_configured` fired on every 1c run although
    fares WERE charged. Revenue now comes from personMoney (revenue.py); this
    extractor emits no fare rows and no fare flag, whatever the column holds."""
    k = _rows_by_name(es.extract(FIX, "SHAREDUSE_TEST"))   # fixture fares 2.0 / 1.5
    assert "fare_revenue_pax_only" not in k
    assert "parcel_fare_revenue" not in k
    assert "fare_not_configured" not in k

    _seed_stats(tmp_path, "ZEROFARE")
    (tmp_path / "ZEROFARE.output_drt_legs_drt.csv").write_text(
        "submissionTime;departureTime;personId;requestId;vehicleId;waitTime;fareForLeg\n"
        "25000;25200;p1;drt_1;drt_veh_1;300;0.0\n"
        "30000;30100;parcel_dhl_1_B2C;drt_4;drt_veh_2;9999;0.0\n",
        encoding="utf-8")
    k = _rows_by_name(es.extract(tmp_path, "ZEROFARE"))
    assert "fare_not_configured" not in k
    assert "fare_revenue_pax_only" not in k


def test_all_rows_have_five_keys_and_valid_kpi_group():
    rows = es.extract(FIX, "SHAREDUSE_TEST")
    assert len(rows) > 0
    for r in rows:
        assert set(r.keys()) == {"kpi_group", "kpi_name", "value", "unit", "source"}
        assert r["kpi_group"] in KPI_GROUPS


def test_extract_skips_pax_rows_gracefully_without_legs_file(tmp_path):
    """Only shareduse_channel_stats.csv present (no legs CSV for this
    prefix) -- channel/freight rows must still be emitted, but none of the
    legs-derived passenger/economic pax-only rows."""
    _seed_stats(tmp_path, "NO_LEGS")

    rows = es.extract(tmp_path, "NO_LEGS")
    k = _rows_by_name(rows)

    assert "parcels_submitted" in k
    assert "drt_rides_pax_only" not in k
    assert "wait_mean_pax_only" not in k
    assert "fare_revenue_pax_only" not in k


def test_extract_omits_wait_rows_when_pax_slice_is_empty(tmp_path):
    """Legs CSV with ONLY parcel_ legs (no pax at all): drt_rides_pax_only
    must be 0, and wait_mean/median_pax_only must be omitted entirely rather
    than emitting NaN (pandas .mean()/.median() on 0 rows -> NaN)."""
    _seed_stats(tmp_path, "ONLYPARCEL")
    (tmp_path / "ONLYPARCEL.output_drt_legs_drt.csv").write_text(
        "submissionTime;departureTime;personId;requestId;vehicleId;waitTime;fareForLeg\n"
        "30000;30100;parcel_dhl_1_B2C;drt_4;drt_veh_2;9999;1.5\n",
        encoding="utf-8")

    rows = es.extract(tmp_path, "ONLYPARCEL")
    k = _rows_by_name(rows)

    assert k["drt_rides_pax_only"]["value"] == 0
    assert "wait_mean_pax_only" not in k
    assert "wait_median_pax_only" not in k
    # no fare rows from the legs CSV any more (Task A14: revenue.py, personMoney)
    assert "fare_revenue_pax_only" not in k
    assert "parcel_fare_revenue" not in k


def test_extract_skips_fare_rows_when_column_absent(tmp_path):
    """Older/alternate legs CSV without fareForLeg: fare rows must be
    omitted gracefully, while the pax-only wait/ride corrections still work."""
    _seed_stats(tmp_path, "NOFARE")
    (tmp_path / "NOFARE.output_drt_legs_drt.csv").write_text(
        "submissionTime;departureTime;personId;requestId;vehicleId;waitTime\n"
        "25000;25200;p1;drt_1;drt_veh_1;300\n"
        "30000;30100;parcel_dhl_1_B2C;drt_4;drt_veh_2;9999\n",
        encoding="utf-8")

    rows = es.extract(tmp_path, "NOFARE")
    k = _rows_by_name(rows)

    assert k["drt_rides_pax_only"]["value"] == 1
    assert "fare_revenue_pax_only" not in k
    assert "parcel_fare_revenue" not in k

# --------------------------------------------------------------------- Zustellquote 1c (2026-08-26)
# Der Handler nennt die zu Fuss zugestellten Pakete "never_submitted" (es wurde nie ein
# DRT-Request gestellt) und meldet daneben parcels_undelivered=0 -- zusammen ergab das
# delivery_rate=0.9849 neben "0 unzugestellt", was sich widerspricht. Am echten f140-Lauf
# gemessen: 945 Paket-Personen fahren DRT, 10 laufen, ALLE 955 kommen an parcelDelivery an.
# Dazu 15 Pakete, die im Preprocessing am eigenen Hoftor verworfen werden und in keiner
# Run-Datei stehen -- die liefert erst die Provenance-Datei aus dem Schwesterverzeichnis.

def _run_dir_with_sibling(tmp_path, prefix):
    """Layout wie in echt: run_dir unter hagrid-matsim-output/, Preprocessing-Artefakte unter
    hagrid-output/<prefix>/ -- dieselbe Schwesterverzeichnis-Konvention wie build_kpis.py."""
    run_dir = tmp_path / "hagrid-matsim-output" / prefix
    run_dir.mkdir(parents=True)
    sibling = tmp_path / "hagrid-output" / prefix
    sibling.mkdir(parents=True)
    return run_dir, sibling


def _write_provenance(sibling, prefix, offered, injected, dropped, clipped):
    lines = [
        "metric;value",
        "parcels_offered;%d" % offered,
        "parcels_injected_preprocessing;%d" % injected,
        "parcels_dropped_at_depot_link;%d" % dropped,
        "parcels_clipped_outside_area;%d" % clipped,
        "stops_dropped_at_depot_link;2",
        "stops_clipped_outside_area;0",
    ]
    (sibling / (prefix + "_parcel_demand_provenance.csv")).write_text(
        "\n".join(lines) + "\n", encoding="utf-8")


def _write_channel_stats(run_dir, prefix, injected, delivered, never_submitted, undelivered,
                         segments_never_submitted):
    lines = [
        "metric;value",
        "segments_never_submitted;%d" % segments_never_submitted,
        "parcels_injected;%d" % injected,
        "parcels_submitted;%d" % delivered,
        "parcels_never_submitted;%d" % never_submitted,
        "parcels_delivered;%d" % delivered,
        "parcels_delivered_late;0",
        "parcels_undelivered;%d" % undelivered,
        "delivery_rate_total;%r" % (delivered / injected),
    ]
    (run_dir / (prefix + ".shareduse_channel_stats.csv")).write_text(
        "\n".join(lines) + "\n", encoding="utf-8")


def _write_trips(run_dir, prefix, drt_persons, walk_persons):
    """output_trips.csv.gz mit den Spalten, die die Zaehlung liest (echte Laeufe haben mehr)."""
    lines = ["person;main_mode;end_activity_type;dep_time;trav_time"]
    for i in range(drt_persons):
        lines.append("parcel_hoy_sued_%d;drt;parcelDelivery;09:00:00;00:20:00" % i)
    for i in range(walk_persons):
        lines.append("parcel_hoy_nord_%d;walk;parcelDelivery;09:00:00;00:40:00" % i)
    lines.append("12345;car;home;08:00:00;00:10:00")   # ein Pax-Trip, der nicht mitzaehlen darf
    with gzip.open(run_dir / (prefix + ".output_trips.csv.gz"), "wt", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")


def _drt_streams(run_dir, prefix, parcels=5946):
    """drt event stream: ONE parcel person carrying `parcels`, dropped off at 10:00 (the
    count is what matters; the handler's 945 segments are not re-enacted)."""
    from test_parcel_counts import _streams, _su_events, _write
    import events_cache
    return _streams(drt=_write(run_dir / (prefix + events_cache.DRT_SUFFIX),
                               _su_events("parcel_hoy_sued_0", parcels, 36000)))


def _full_fixture(tmp_path, walk_persons=10):
    prefix = "SU"
    run_dir, sibling = _run_dir_with_sibling(tmp_path, prefix)
    _write_channel_stats(run_dir, prefix, 6037, 5946, 91, 0, 10)
    _write_provenance(sibling, prefix, 6052, 6037, 15, 0)
    _write_trips(run_dir, prefix, drt_persons=945, walk_persons=walk_persons)
    return run_dir, prefix


def test_walked_parcels_count_as_delivered_when_the_trips_confirm_them(tmp_path):
    """Die Fussgaenger kommen an, gehoeren also in den Zaehler -- und die Basis ist die
    NACHFRAGE (6052), nicht die injizierte Menge (6037). Auf der injizierten Basis kaeme 1.0
    heraus, ununterscheidbar von der Baseline, obwohl 1c 15 Pakete weniger zustellt."""
    run_dir, prefix = _full_fixture(tmp_path)

    k = _rows_by_name(es.extract(run_dir, prefix, streams=_drt_streams(run_dir, prefix)))

    assert k["parcels_walked"]["value"] == 91
    assert k["parcels_drt_borne"]["value"] == 5946
    assert k["parcels_dropped_at_depot_link"]["value"] == 15
    assert k["parcels_in_demand"]["value"] == 6052
    assert k["parcels_delivered"]["value"] == 6037       # DRT 5946 + walked 91 (A13)
    assert k["delivery_rate"]["value"] == pytest.approx(6037 / 6052)


def test_drt_borne_share_keeps_the_number_todays_delivery_rate_actually_holds(tmp_path):
    """0.9849 ist kein Fehler, nur falsch etikettiert: es ist der DRT-getragene Anteil. Er
    bleibt erhalten, aber unter einem Namen, der sagt was er misst."""
    run_dir, prefix = _full_fixture(tmp_path)

    k = _rows_by_name(es.extract(run_dir, prefix, streams=_drt_streams(run_dir, prefix)))

    assert k["drt_borne_share"]["value"] == pytest.approx(5946 / 6037)
    assert k["delivery_rate"]["value"] != pytest.approx(5946 / 6037)


def test_parts_sum_to_the_demand(tmp_path):
    """Teile gegen das Ganze -- der Check, der die 15 Pakete ueberhaupt sichtbar gemacht hat."""
    run_dir, prefix = _full_fixture(tmp_path)

    k = _rows_by_name(es.extract(run_dir, prefix))

    assert (k["parcels_drt_borne"]["value"] + k["parcels_walked"]["value"]
            + k["parcels_dropped_at_depot_link"]["value"]
            + k["parcels_undelivered"]["value"]) == k["parcels_in_demand"]["value"]


def test_walk_claim_is_dropped_when_the_trips_do_not_confirm_it(tmp_path):
    """DER diskriminierende Fall. Zeigen die Trips WENIGER Fussgaenger als der Handler
    never_submitted meldet, ist "never_submitted == zu Fuss zugestellt" nicht belegt. Dann darf
    die Quote nicht auf die volle Basis gehoben werden -- sonst waere parcels_walked bloss ein
    Umbenennen von never_submitted, und kein Test koennte das von einer Messung unterscheiden."""
    run_dir, prefix = _full_fixture(tmp_path, walk_persons=4)   # 4 statt 10

    k = _rows_by_name(es.extract(run_dir, prefix, streams=_drt_streams(run_dir, prefix)))

    assert "parcels_walked" not in k
    # A13: the walked parcels are neither claimed nor silently dropped -- delivered is
    # unknown, so there is no rate (before A13: 5946/6037 on the DRT-borne base)
    assert "delivery_rate" not in k and "parcels_delivered" not in k
    assert k["walk_channel_unconfirmed"]["value"] == 1
    assert k["parcel_counts_incomplete"]["value"] == 1


def test_run_without_provenance_has_no_delivery_rate(tmp_path):
    """Laeufe vor 2026-08-26 haben keine Provenance-Datei, also kein `angeboten`. Seit A13
    gibt es dann keine Quote (frueher 5946/6037 auf der injizierten Basis) -- ein Nenner
    auf anderer Basis als in den anderen Armen waere nicht vergleichbar."""
    prefix = "SU"
    run_dir, _ = _run_dir_with_sibling(tmp_path, prefix)
    _write_channel_stats(run_dir, prefix, 6037, 5946, 91, 0, 10)
    _write_trips(run_dir, prefix, drt_persons=945, walk_persons=10)

    k = _rows_by_name(es.extract(run_dir, prefix, streams=_drt_streams(run_dir, prefix)))

    assert "delivery_rate" not in k
    assert k["parcels_delivered"]["value"] == 6037
    assert "parcels_in_demand" not in k
    assert "parcels_dropped_at_depot_link" not in k


def test_wait_below_thresholds_are_strict_like_matsim(tmp_path):
    """Audit KPI-03: MATSim's percentage_WT_below_* counts `<`; the 1c twin counted
    `<=`, so a ride waiting exactly 600 s / 900 s sat in the share. Both thresholds
    are probed on the boundary: 600 and 900 must NOT count."""
    _seed_stats(tmp_path, "STRICT")
    (tmp_path / "STRICT.output_drt_legs_drt.csv").write_text(
        "submissionTime;departureTime;personId;requestId;vehicleId;waitTime\n"
        "1;2;p1;r1;v1;599\n"
        "1;2;p2;r2;v1;600\n"
        "1;2;p3;r3;v1;899\n"
        "1;2;p4;r4;v1;900\n",
        encoding="utf-8")

    k = _rows_by_name(es.extract(tmp_path, "STRICT"))

    assert k["wait_below_10min_pax_only"]["value"] == pytest.approx(1 / 4)
    assert k["wait_below_15min_pax_only"]["value"] == pytest.approx(3 / 4)


def test_drt_borne_prefers_the_event_count_of_dropped_off_parcels(tmp_path):
    """Final review: with the drt stream at hand, parcels_drt_borne is parcel_counts'
    DRT channel (every parcel person dropped off, any time) -- not the handler's in-window
    count. Handler 5900 in-window + 0 after-window, events 5946 dropped off: 5946."""
    prefix = "SU"
    run_dir, sibling = _run_dir_with_sibling(tmp_path, prefix)
    _write_channel_stats(run_dir, prefix, 6037, 5900, 91, 46, 10)
    _write_provenance(sibling, prefix, 6052, 6037, 15, 0)
    _write_trips(run_dir, prefix, drt_persons=945, walk_persons=10)

    k = _rows_by_name(es.extract(run_dir, prefix, streams=_drt_streams(run_dir, prefix)))

    assert k["parcels_drt_borne"]["value"] == 5946
    assert "parcel_counts" in k["parcels_drt_borne"]["source"]
    assert k["drt_borne_share"]["value"] == pytest.approx(5946 / 6037)


def test_drt_borne_is_absent_when_nothing_says_what_the_fleet_carried(tmp_path):
    """No drt stream and no handler parcels_delivered: no row (never 0); parcel_counts
    already carries the meta flag for the missing stream."""
    (tmp_path / "BARE.shareduse_channel_stats.csv").write_text(
        "metric;value\nparcels_injected;10\n", encoding="utf-8")

    rows = es.extract(tmp_path, "BARE")
    k = _rows_by_name(rows)

    assert "parcels_drt_borne" not in k
    assert "drt_borne_share" not in k
    assert k["parcel_counts_incomplete"]["kpi_group"] == "meta"


# Waiting time of parcel segments at the depot (2026-11-25) --------------------------------------

def test_depot_wait_rows_summarise_the_wait_of_the_parcel_legs():
    import pandas as pd
    legs = pd.DataFrame({"personId": ["parcel_a", "parcel_b", "parcel_c", "parcel_d"],
                         "waitTime": [600.0, 1200.0, 1800.0, 7200.0]})
    k = _rows_by_name(es.depot_wait_rows(legs))
    assert k["parcel_depot_wait_median_s"]["value"] == pytest.approx(1500.0)
    assert k["parcel_depot_wait_mean_s"]["value"] == pytest.approx(2700.0)
    assert k["parcel_depot_wait_p90_s"]["value"] == pytest.approx(5580.0)
    assert k["parcel_depot_wait_over_60min_share"]["value"] == pytest.approx(0.25)
    assert k["parcel_depot_wait_median_s"]["kpi_group"] == "freight"
    assert es.depot_wait_rows(legs.iloc[0:0]) == []


def test_extract_reports_the_depot_wait_of_parcels_not_of_passengers(tmp_path):
    """v1 d1c_f140_c900 s1337 (2026-11-25): submitted 07:30-10:00, loaded until 18:00 --
    median 19 min, 9 % over four hours. The board showed that only inside "Zeit bis
    Zustellung"."""
    _seed_stats(tmp_path, "WAIT")
    (tmp_path / "WAIT.output_drt_legs_drt.csv").write_text(
        "submissionTime;departureTime;personId;requestId;vehicleId;waitTime;fareForLeg\n"
        "25000;25200;p1;drt_1;drt_veh_1;300;0.0\n"
        "30000;30100;parcel_dhl_1_B2C;drt_4;drt_veh_2;9000;0.0\n"
        "30000;30200;parcel_dhl_2_B2C;drt_5;drt_veh_2;1000;0.0\n",
        encoding="utf-8")
    k = _rows_by_name(es.extract(tmp_path, "WAIT"))
    assert k["parcel_depot_wait_median_s"]["value"] == pytest.approx(5000.0)
    assert k["parcel_depot_wait_over_60min_share"]["value"] == pytest.approx(0.5)
