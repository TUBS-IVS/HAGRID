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
exactly one KPI (PURPOSE_TO_KPI). Pure DRT revenue is never mixed with PT
revenue (spec KPI-04):
- `fare_revenue_drt_fare_a` / `fare_revenue_drt_surcharge_b`: the Teilplan-B
  tariffs. On a run where neither purpose occurs (every v1 run) both are nan
  with the meta row `revenue_tariff_not_in_run` -- the run charged DRT fares,
  just not under these purposes, so 0 would be wrong.
- `fare_revenue_drt_or_intermodal_native`: the native PtAndDrtFareModule
  purpose "drt or drt-pt intermodal fare". Without tariff A (v1, tariff B) it
  books every trip with a DRT leg, pure DRT and DRT-PT feeder alike (not
  separable); under tariff A the pure DRT trips go to `fare_revenue_drt_fare_a`
  and this purpose carries only the DRT-PT trips -- the source text follows the
  run (final review R7/C10). Kept apart from PT either way.
- `fare_revenue_pt_and_feeder`: "pt fare" net of "pt fare refund". The
  daily-cap refund spans the PT and the native DRT purpose and cannot be
  split between them; the row's source text says so. On v1 runs the refund
  exceeds the PT fares, so this row is negative.
- `fare_revenue_passengers_total`: the HEADLINE row, the net sum of the four
  passenger components above (a nan tariff row adds 0: its purpose did not
  occur). The PT and native-DRT rows are components only and are not
  meaningful alone; their source text points here. Unknown purposes are not
  in it (they have their own meta row).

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
from common import row
from events_cache import parse_attrs
from pax_only import PARCEL_PREFIX

TARIFF_A = "fare_revenue_drt_fare_a"
SURCHARGE_B = "fare_revenue_drt_surcharge_b"
NATIVE_DRT = "fare_revenue_drt_or_intermodal_native"
PT = "fare_revenue_pt_and_feeder"
PARCEL_KPI = "fare_revenue_parcel_persons"
TOTAL = "fare_revenue_passengers_total"

#: personMoney `purpose` -> revenue KPI. Exactly one KPI per purpose.
PURPOSE_TO_KPI = {
    # Teilplan B tariffs, pure DRT trips
    "drt fare A": TARIFF_A,
    "drt surcharge B": SURCHARGE_B,
    # native PtAndDrtFareModule: any trip with a DRT leg (pure DRT + feeder)
    "drt or drt-pt intermodal fare": NATIVE_DRT,
    # native PtAndDrtFareModule: PT, net of the daily-cap refund
    "pt fare": PT,
    "pt fare refund": PT,
}
#: The Teilplan-B purposes; none of them in the stream -> tariff KPIs nan.
TARIFF_PURPOSES = ("drt fare A", "drt surcharge B")
REVENUE_KPIS = (TARIFF_A, SURCHARGE_B, NATIVE_DRT, PT, PARCEL_KPI, TOTAL)
#: The passenger components TOTAL sums (each purpose maps to one of them).
COMPONENT_KPIS = (TARIFF_A, SURCHARGE_B, NATIVE_DRT, PT)

MISSING_OLD_CACHE = "revenue_missing_old_cache"
MISSING_NO_EVENTS = "revenue_missing_no_events"
TARIFF_NOT_IN_RUN = "revenue_tariff_not_in_run"
UNKNOWN_PURPOSE = "revenue_unknown_purpose"

SRC = ("personMoney net by purpose (-sum amount, refunds netted), passengers "
       "only (person id not '" + PARCEL_PREFIX + "')")
_COMPONENT_NOTE = ("; component; not meaningful alone -- the daily-cap refund spans "
                   "both; use " + TOTAL)
_KPI_SRC = {
    NATIVE_DRT: SRC + "; native PtAndDrtFareModule: pure DRT + DRT-PT feeder, "
                      "not separable" + _COMPONENT_NOTE,
    PT: SRC + "; 'pt fare' net of 'pt fare refund' -- the daily-cap refund spans "
              "this and the native DRT purpose and cannot be split" + _COMPONENT_NOTE,
    TOTAL: SRC + "; headline: net sum of " + ", ".join(COMPONENT_KPIS)
                 + " (a nan tariff row adds 0); unknown purposes excluded",
}
#: NATIVE_DRT source text on a tariff-A run (final review R7/C10): DrtFareAHandler books a pure
#: DRT trip under 'drt fare A', so the native purpose carries only the DRT+pt (feeder) trips.
_NATIVE_SRC_TARIFF_A = (SRC + "; native PtAndDrtFareModule purpose; tariff A in this run: only "
                        "DRT+pt (feeder) trips, the pure DRT trips are in " + TARIFF_A
                        + _COMPONENT_NOTE)


def _net(money_cache):
    """(passenger net revenue per purpose, parcel-person net revenue,
    every purpose seen in the stream incl. parcel persons)."""
    by_purpose = {}
    parcel = 0.0
    seen = set()
    with open(money_cache, "r", encoding="utf-8") as f:
        for line in f:
            if 'type="personMoney"' not in line:
                continue
            a = parse_attrs(line)
            rev = -float(a["amount"])
            p = a.get("purpose", "")
            seen.add(p)
            if a.get("person", "").startswith(PARCEL_PREFIX):
                parcel += rev
            else:
                by_purpose[p] = by_purpose.get(p, 0.0) + rev
    return by_purpose, parcel, seen


def revenue_by_purpose(money_cache):
    """Net revenue (EUR) per revenue KPI, passengers only; parcel persons under
    PARCEL_KPI. Tariff A / surcharge B are nan when neither Teilplan-B purpose
    occurs in the stream. Purposes outside PURPOSE_TO_KPI are not in the result
    (see revenue_rows)."""
    return _to_kpis(*_net(money_cache))


def _tariff_in_run(seen):
    return any(p in seen for p in TARIFF_PURPOSES)


def _to_kpis(by_purpose, parcel, seen):
    out = {k: 0.0 for k in REVENUE_KPIS}
    for p, v in by_purpose.items():
        k = PURPOSE_TO_KPI.get(p)
        if k is not None:
            out[k] += v
    out[PARCEL_KPI] = parcel
    out[TOTAL] = sum(out[k] for k in COMPONENT_KPIS)
    if not _tariff_in_run(seen):
        out[TARIFF_A] = out[SURCHARGE_B] = float("nan")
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
    by_purpose, parcel, seen = _net(money_cache)
    rev = _to_kpis(by_purpose, parcel, seen)
    src = dict(_KPI_SRC)
    if "drt fare A" in seen:
        src[NATIVE_DRT] = _NATIVE_SRC_TARIFF_A
    rows = [row("economic", k, rev[k], "EUR", src.get(k, SRC))
            for k in REVENUE_KPIS if k != PARCEL_KPI]
    rows.append(row("economic", PARCEL_KPI, rev[PARCEL_KPI], "EUR",
                    "personMoney of '" + PARCEL_PREFIX + "' persons, all purposes "
                    "(diagnostic, excluded from the passenger revenue)"))
    if not _tariff_in_run(seen):
        rows.append(row("meta", TARIFF_NOT_IN_RUN, 1, "flag",
                        TARIFF_A + "/" + SURCHARGE_B + " nan, not 0: no '"
                        + "'/'".join(TARIFF_PURPOSES) + "' personMoney in this run; "
                        "its DRT fares (if any) are in " + NATIVE_DRT))
    unknown = {p: v for p, v in by_purpose.items() if p not in PURPOSE_TO_KPI}
    if unknown:
        rows.append(row("meta", UNKNOWN_PURPOSE, sum(unknown.values()), "EUR",
                        "personMoney purposes without a revenue KPI (passengers, "
                        "net EUR, NOT in any fare_revenue_* row): "
                        + "; ".join("%s=%.2f" % (p, unknown[p]) for p in sorted(unknown))))
    return rows
