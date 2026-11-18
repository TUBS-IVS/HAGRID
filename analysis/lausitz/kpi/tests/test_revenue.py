# -*- coding: utf-8 -*-
"""Task A14 (audit KPI-04): fare revenue from personMoney events, net by
purpose, passengers only; a cache without the money stream says "missing"."""
import json
import math
import shutil
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import revenue  # noqa: E402
from build_kpis import build  # noqa: E402

FIX = Path(__file__).parent / "fixtures" / "drtrun"

REVENUE_KPIS = ("fare_revenue_drt_fare_a", "fare_revenue_drt_surcharge_b",
                "fare_revenue_pt_and_feeder", "fare_revenue_parcel_persons")


def _ev(t, person, amount, purpose):
    return ('<event time="%s" type="personMoney" person="%s" amount="%s" '
            'purpose="%s" transactionPartner="VVO Tarifzone 20" reference="%s"  />\n'
            % (t, person, amount, purpose, person))


MONEY = "".join([
    _ev(100.0, "p1", -3.0, "drt fare A"),
    _ev(110.0, "p1", -1.0, "drt surcharge B"),
    _ev(120.0, "p4", -0.5, "drt fare A"),
    _ev(200.0, "p2", -2.6, "pt fare"),
    _ev(210.0, "p2", -2.6, "drt or drt-pt intermodal fare"),
    _ev(129600.0, "p2", 1.2, "pt fare refund"),
    # a parcel "person" (1c): kept OUT of every passenger KPI, reported apart
    _ev(300.0, "parcel_dhl_1_B2C", -2.0, "drt fare A"),
    _ev(310.0, "parcel_dhl_2_B2C", -0.25, "drt or drt-pt intermodal fare"),
    # a purpose nobody mapped: not dropped silently
    _ev(400.0, "p3", -5.0, "mystery levy"),
])


def _cache(tmp_path):
    p = tmp_path / "X.money_events_filtered.txt"
    p.write_text(MONEY, encoding="utf-8")
    return p


def _by_name(rows):
    return {r["kpi_name"]: r for r in rows}


def test_revenue_by_purpose_nets_each_kpi_passengers_only(tmp_path):
    rev = revenue.revenue_by_purpose(_cache(tmp_path))
    assert rev["fare_revenue_drt_fare_a"] == pytest.approx(3.5)        # parcel's 2.0 excluded
    assert rev["fare_revenue_drt_surcharge_b"] == pytest.approx(1.0)
    # pt fare + intermodal fare - refund from the daily cap
    assert rev["fare_revenue_pt_and_feeder"] == pytest.approx(2.6 + 2.6 - 1.2)
    assert rev["fare_revenue_parcel_persons"] == pytest.approx(2.25)


def test_every_known_purpose_maps_to_exactly_one_kpi():
    assert set(revenue.PURPOSE_TO_KPI) == {
        "drt fare A", "drt surcharge B", "pt fare",
        "drt or drt-pt intermodal fare", "pt fare refund"}
    assert set(revenue.PURPOSE_TO_KPI.values()) == set(REVENUE_KPIS[:3])


def test_revenue_rows_flag_an_unknown_purpose(tmp_path):
    k = _by_name(revenue.revenue_rows(_cache(tmp_path)))
    for name in REVENUE_KPIS:
        assert k[name]["kpi_group"] == "economic" and k[name]["unit"] == "EUR"
    assert k["fare_revenue_drt_fare_a"]["value"] == pytest.approx(3.5)
    unk = k["revenue_unknown_purpose"]
    assert unk["kpi_group"] == "meta"
    assert unk["value"] == pytest.approx(5.0)
    assert "mystery levy" in unk["source"]
    assert "revenue_missing_old_cache" not in k


def test_known_purposes_only_emit_no_unknown_row(tmp_path):
    p = tmp_path / "Y.money_events_filtered.txt"
    p.write_text(_ev(1.0, "p1", -2.6, "pt fare"), encoding="utf-8")
    k = _by_name(revenue.revenue_rows(p))
    assert "revenue_unknown_purpose" not in k
    # stream present, purpose absent: a measured 0, not a missing value
    assert k["fare_revenue_drt_fare_a"]["value"] == 0.0


def test_missing_stream_gives_nan_and_a_meta_row():
    k = _by_name(revenue.revenue_rows(None, missing=revenue.MISSING_OLD_CACHE,
                                      note="money: not in cache"))
    for name in REVENUE_KPIS:
        assert math.isnan(k[name]["value"]), name
    assert k["revenue_missing_old_cache"]["kpi_group"] == "meta"
    assert k["revenue_missing_old_cache"]["value"] == 1


def _long(out):
    rows = {}
    for line in (out / "kpis_long.csv").read_text(encoding="utf-8").splitlines()[1:]:
        f = line.split(";")
        rows[f[5]] = f
    return rows


def test_pruned_v1_run_through_the_whole_build(tmp_path):
    """Plan Review Focus 4, end to end: a v1 run whose events file was deleted
    and whose cache predates the money stream (stamp cache_version 1). The
    build must use the surviving DRT cache (event KPIs present) and publish the
    revenue KPIs as nan with a meta row -- never as 0, never by inventing a
    money cache."""
    d = tmp_path / "pruned"
    shutil.copytree(FIX, d)
    prefix = "DRT_TEST"
    (d / (prefix + ".drt_events_filtered.txt")).write_text(
        '<event time="100.0" type="dvrpTaskStarted" dvrpVehicle="drt_1" taskType="STAY"/>\n'
        '<event time="200.0" type="dvrpTaskEnded" dvrpVehicle="drt_1" taskType="STAY"/>\n'
        '<event time="200.0" type="dvrpTaskStarted" dvrpVehicle="drt_1" taskType="DRIVE"/>\n'
        '<event time="900.0" type="dvrpTaskEnded" dvrpVehicle="drt_1" taskType="DRIVE"/>\n'
        '<event time="900.0" type="dvrpTaskStarted" dvrpVehicle="drt_1" taskType="STAY"/>\n'
        '<event time="1000.0" type="dvrpTaskEnded" dvrpVehicle="drt_1" taskType="STAY"/>\n',
        encoding="utf-8")
    (d / (prefix + ".freight_events_filtered.txt")).write_text("", encoding="utf-8")
    (d / (prefix + ".events_cache_stamp.json")).write_text(json.dumps(
        {"cache_version": 1, "events_size": 123, "events_mtime_ns": 1}), encoding="utf-8")
    assert not (d / (prefix + ".output_events.xml.gz")).exists()

    out = build(d, no_events=False, out_dir=tmp_path / "out")

    k = _long(out)
    assert k["drt_rides"][6] == "9171"                       # CSV-based DRT KPI
    assert "service_ratio_active" in k                       # event KPI from the old cache
    assert "drt_tour_hours_total" in k
    for name in REVENUE_KPIS:
        assert k[name][6] == "nan", (name, k[name])
    assert k["revenue_missing_old_cache"][4] == "meta"
    assert "money" in k["revenue_missing_old_cache"][8]
    assert "fare_not_configured" not in k
    assert not (d / (prefix + ".money_events_filtered.txt")).exists()


def test_no_events_build_reports_revenue_missing_not_zero(tmp_path):
    out = build(FIX, no_events=True, out_dir=tmp_path)
    k = _long(out)
    for name in REVENUE_KPIS:
        assert k[name][6] == "nan", (name, k[name])
    assert k["revenue_missing_no_events"][4] == "meta"
    assert "revenue_missing_old_cache" not in k
