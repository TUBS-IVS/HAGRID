# -*- coding: utf-8 -*-
"""Fare revenue from `personMoney` events (audit KPI-04, spec v2 KPI-04).

Source: the money stream of events_cache (`<prefix>.money_events_filtered.txt`),
one line per MATSim `personMoney` event with the attributes `person`, `amount`,
`purpose`, `transactionPartner` and `reference` (verified 2026-11-18 on the 1c
smoke DRT_SHAREDUSE_13052025_chidetsmoke: purposes "pt fare",
"drt or drt-pt intermodal fare", "pt fare refund"). This replaces the legs-CSV
column `fareForLeg`, which only MATSim's own DrtFareHandler fills and which is
therefore 0 on every HAGRID run (the runs price through PtAndDrtFareModule).

Revenue = minus the summed amounts (a fare is a negative amount for the
person, a refund a positive one), i.e. NET per KPI. Each purpose maps to
exactly one KPI (PURPOSE_TO_KPI); pure DRT revenue (tariff A, surcharge B,
both from Teilplan B) is never mixed with the PtAndDrtFareModule purposes.
Note for v1 runs: PtAndDrtFareModule books every trip with a DRT leg under
"drt or drt-pt intermodal fare", the pure DRT trips included, so on a v1 run
`fare_revenue_pt_and_feeder` carries the pure DRT fares too and the two
tariff KPIs are 0.

Parcel "persons" (1c, id prefix `parcel_`) are kept out of every passenger
KPI; what they paid is reported apart as `fare_revenue_parcel_persons`
(diagnostic, 0 in v2 where the tariff handler skips them). A purpose not in
the mapping is not dropped silently: it becomes the meta row
`revenue_unknown_purpose` (net EUR, purposes listed in the source text).

A run whose cache has no money stream (events file gone) gets the revenue
KPIs as nan with the meta row `revenue_missing_old_cache`; a build that did
not look at events at all gets `revenue_missing_no_events`. A missing stream
is never reported as 0.
"""
import re

from common import row
from pax_only import PARCEL_PREFIX

#: personMoney `purpose` -> revenue KPI. Exactly one KPI per purpose.
PURPOSE_TO_KPI = {
    # Teilplan B tariffs, pure DRT trips
    "drt fare A": "fare_revenue_drt_fare_a",
    "drt surcharge B": "fare_revenue_drt_surcharge_b",
    # native PtAndDrtFareModule purposes: PT and feeder, net of the daily-cap refund
    "pt fare": "fare_revenue_pt_and_feeder",
    "drt or drt-pt intermodal fare": "fare_revenue_pt_and_feeder",
    "pt fare refund": "fare_revenue_pt_and_feeder",
}
PARCEL_KPI = "fare_revenue_parcel_persons"
REVENUE_KPIS = ("fare_revenue_drt_fare_a", "fare_revenue_drt_surcharge_b",
                "fare_revenue_pt_and_feeder", PARCEL_KPI)

MISSING_OLD_CACHE = "revenue_missing_old_cache"
MISSING_NO_EVENTS = "revenue_missing_no_events"
UNKNOWN_PURPOSE = "revenue_unknown_purpose"

SRC = ("personMoney net by purpose (-sum amount, refunds netted), passengers "
       "only (person id not '" + PARCEL_PREFIX + "')")

_ATTR = re.compile(r'(\w+)="([^"]*)"')


def _net(money_cache):
    """(passenger net revenue per purpose, parcel-person net revenue)."""
    by_purpose = {}
    parcel = 0.0
    with open(money_cache, "r", encoding="utf-8") as f:
        for line in f:
            if 'type="personMoney"' not in line:
                continue
            a = dict(_ATTR.findall(line))
            rev = -float(a["amount"])
            if a.get("person", "").startswith(PARCEL_PREFIX):
                parcel += rev
            else:
                p = a.get("purpose", "")
                by_purpose[p] = by_purpose.get(p, 0.0) + rev
    return by_purpose, parcel


def revenue_by_purpose(money_cache):
    """Net revenue (EUR) per revenue KPI, passengers only; parcel persons under
    PARCEL_KPI. Purposes outside PURPOSE_TO_KPI are not in the result (see
    revenue_rows)."""
    return _to_kpis(*_net(money_cache))


def _to_kpis(by_purpose, parcel):
    out = {k: 0.0 for k in REVENUE_KPIS}
    for p, v in by_purpose.items():
        k = PURPOSE_TO_KPI.get(p)
        if k is not None:
            out[k] += v
    out[PARCEL_KPI] = parcel
    return out


def revenue_rows(money_cache, missing=None, note=""):
    """KPI rows for the revenue KPIs. `money_cache` None -> every revenue KPI
    is nan and the meta row named `missing` (MISSING_OLD_CACHE or
    MISSING_NO_EVENTS) says why, with `note` as its source text."""
    if money_cache is None:
        missing = missing or MISSING_OLD_CACHE
        rows = [row("economic", k, float("nan"), "EUR",
                    SRC + " [money stream missing]") for k in REVENUE_KPIS]
        rows.append(row("meta", missing, 1, "flag",
                        "revenue KPIs nan, not 0: " + (note or "no money stream")))
        return rows
    by_purpose, parcel = _net(money_cache)
    rev = _to_kpis(by_purpose, parcel)
    rows = [row("economic", k, rev[k], "EUR", SRC) for k in REVENUE_KPIS[:-1]]
    rows.append(row("economic", PARCEL_KPI, rev[PARCEL_KPI], "EUR",
                    "personMoney of '" + PARCEL_PREFIX + "' persons, all purposes "
                    "(diagnostic, excluded from the passenger revenue)"))
    unknown = {p: v for p, v in by_purpose.items() if p not in PURPOSE_TO_KPI}
    if unknown:
        rows.append(row("meta", UNKNOWN_PURPOSE, sum(unknown.values()), "EUR",
                        "personMoney purposes without a revenue KPI (passengers, "
                        "net EUR, NOT in any fare_revenue_* row): "
                        + "; ".join("%s=%.2f" % (p, unknown[p]) for p in sorted(unknown))))
    return rows
