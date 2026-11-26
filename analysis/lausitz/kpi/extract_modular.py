# -*- coding: utf-8 -*-
"""Modular (1d capsule swap) KPI rows from <prefix>.modular_tour_stats.csv (Task 9 contract).

The pax REQUEST side needs no correction here (design D7): parcels never ride as DVRP
passengers, so drt_customer_stats is pax-truth as-is. That is where D7's promise stops --
it does NOT extend to the vehicle side. The same vehicles run the freight excursions, so
several drt_vehicle_stats- and event-derived SYSTEM KPIs are mixed on a 1d run; unlike 1c
there is no `parcel_` id prefix to filter on, because the contamination is freight TASKS on
passenger vehicles rather than parcel agents. Those KPIs are handled (corrected where
possible, named where not) in extract_drt.py -- see its module docstring and
`meta/modular_contaminated_kpis`, plus METHODS-LOG 2.14.

This module only surfaces the freight/tour side: the delta decomposition
(undispatched = expired_pending + pending_eod, vs dispatched_incomplete), tour completion,
the splice-rejection diagnostic, and the swap/retooling/deadhead cost of modularity.

Key metric definitions (for readers of this extractor):
1. deadhead_km_planned counts approach + return legs only; every inter-stop leg,
   including depot->first-stop, counts as service_km_planned. This differs from usual
   freight convention where depot->first-stop is often deadhead.
2. freight_vehicle_hours excludes incomplete excursions (they have no completion timestamp),
   which biases it downward exactly when the fleet is most saturated.
3. WATCH THE TOUR SETS (review Minor 6): 1. is summed over DISPATCHED tours while 2. is summed
   over DISPATCHED AND COMPLETED ones. A dispatched-but-incomplete excursion therefore
   contributes its kilometres and none of its hours, so any km-per-freight-hour ratio formed
   from these is INFLATED -- the more so the more saturated the arm. Both filters are
   deliberate (see ModularKpiHandler's javadoc); it is the mismatch between them that bites.
4. These are planned kilometres from dispatch-time routing, not travelled kilometres from
   events -- which is why the metric names carry _planned.
5. tours_rejected_at_splice is a DIAGNOSTIC that overlaps the delta buckets, not a fourth
   bucket: it counts tours the splicer refused at least once, which is a different failure
   from the dispatcher's pending expiry. The expiry compares the dispatcher's chain estimate
   (the longest routed excursion observed for the tour in the buffered iterations, else
   minimumChainDurationS x CHAIN_BOOTSTRAP_FACTOR) against the deadline cap; the splicer
   judges the actual DRT-routed completion from the chosen vehicle, approach leg included.
   Until 2026-09-05 the expiry used 2*RETOOLING_S + the car-network plannedDuration instead
   (METHODS-LOG 2.58). Read against tours_dispatched: a tour counted here that
   never reached DISPATCHED had the gate open for it and still did not fit, so the answer is
   "loosen the tour cap", not "lower theta".

Task 2 (paper-readiness fixwave, review F1/I6/M1/M2/M4, METHODS-LOG 2.16) added four more
things, all documented at their point of use below:
6. Task 1's five appended plan-time metrics (parcels_demand, parcels_unassigned_jsprit,
   parcels_missed_overlay, max_parcels_per_tour, peak_concurrent_swaps) via stats.get() --
   absent on pre-review CSVs, whose five names then simply do not appear in kpis_long.csv
   (no "pre_review" flag row; see the backward-compat test).
7. The 8 raw decomposition counters (parcels_expired_pending, parcels_pending_eod,
   parcels_dispatched, parcels_dispatched_unserved, tours_completed,
   tours_dispatched_incomplete, tours_expired_pending, tours_pending_eod) published as their
   own rows (review M2): the delta-bucket comment below argued at length that "undispatched"
   is two different failures folded together, then published neither half -- fixed now.
8. Python-side re-checking of the five conservation identities from ModularKpiHandler's
   javadoc, plus identity 0 (parcels_demand == parcels_planned + parcels_unassigned_jsprit,
   only when the Task-1 metrics exist) and the two negative-residual guards (review I6):
   Java already computes and logs these, but into the MATSim run log, which this pipeline
   never reads. A violation now surfaces as a `("meta", "modular_identity_violated")` row
   naming every failed check, emitted ONLY when at least one actually fails.
9. The OMITTED-not-0.0 convention for undefined ratios (review M4): on the theta=1.0 control
   arm (tours_dispatched == 0), tour_completion_rate and delta_share_dispatched_incomplete
   are UNDEFINED, not 0.0 -- a 0.0 plots on a theta-sweep chart as a genuine "0% of dispatched
   tours completed" data point instead of "no tours were dispatched". Likewise
   delta_share_undispatched and delta_share_dispatched_incomplete are omitted when
   delta_parcels == 0 (the other zero-delta case: a run that delivered everything).

Task 6 (self-referential capacity budget, plan 2026-09-04) added a tenth thing:
10. The budget's dispatch counters. `budget_active` is a FLAG row Java writes on every run
    (1 = the budget ran, 0 = budgetMode=off) and `budget_blocked_dispatches` /
    `budget_overrides_expiry` exist ONLY when it ran. That asymmetry is the point, not an
    oversight: "the budget was off" and "the budget was on and never bound" are completely
    different runs, and a pair of zeros with no flag would make them identical here. This
    extractor MIRRORS the Java convention (ModularKpiHandler.notifyShutdown states it once)
    rather than re-deriving one:
      budget_active == 0 -> emit the flag row alone, no counters;
      budget_active == 1 -> emit the flag row plus both counters, zeros included.
    `budget_blocked_dispatches` counts ATTEMPTS, not tours -- when the budget is tight every
    pending tour is re-checked every simstep, so one tour held all morning contributes
    thousands. It is a pressure measure and must never be read against tours_planned; the unit
    string says "attempts" for exactly that reason. `budget_overrides_expiry` (a DISPATCH count,
    see item 11) is the honesty
    check on the arm: a high count means the budget was overridden into decoration and the run
    is really the old theta gate wearing a new name. Together with tours_rejected_at_splice
    ("the tour never fit") and tours_expired_pending ("the gate was too tight") they are the
    THREE separate causes a tour can fail to go out; conflating any two points the theta sweep
    at the wrong knob (METHODS-LOG 2.18). Absent entirely on any CSV written before this
    feature -- same silent backward-compat as the Task-1 block above, no flag row for it.

The honest-envelope plan (2026-09-05, METHODS-LOG 2.58) added an eleventh:
11. `budget_urgency_admits` and the chain-ratio pair. The binary "last dispatch opportunity"
    override was replaced by a RAMP: as a tour's remaining slack falls below
    budgetUrgencyLeadS its urgency grows from 0 to the full headroom reserve, so it leaves
    while the splicer can still place it. `budget_urgency_admits` counts the dispatches that
    ONLY the ramp made possible -- refused at urgency 0, admitted with it, deadline not yet
    passed. It is the counter that says whether the ramp did anything at all: a run with
    budget_urgency_admits == 0 exercised no ramp and is the plain budget arm under a new name,
    however healthy the rest of the CSV looks. It is deliberately separate from
    budget_overrides_expiry, which is now the terminal branch (deadline already passed) -- the
    two must not be summed, since a large override count still means the budget was decorative.

    Both counters are incremented per DISPATCH since audit MOD-02 (2026-11-18): the budget
    verdict is taken first, but the count is booked only after the splicer accepted the tour.
    Before that fix they were booked at admission, so a tour the splicer refused was counted
    again on every dispatch tick and neither number could be read against tours_dispatched.
    Both are now bounded by tours_dispatched and carry the unit "dispatches". Only
    budget_blocked_dispatches stays per ATTEMPT (unit "attempts").

    `chain_ratio_p90` / `chain_ratio_max` are the observed routedDurationS divided by the
    scheduler's free-flow lower bound, i.e. the measurement that retires
    Modular.CHAIN_BOOTSTRAP_FACTOR (1.15 since 2026-09-06; 1.25 before). They exist
    ONLY when at least one tour was dispatched -- `chain_ratio_samples` says how many -- and
    ABSENCE rather than NaN is how "nothing was dispatched" is stated, matching the
    budget_active convention one level up. Same silent backward-compat: absent on every CSV
    written before 2026-09-05, no flag row for it.

The audit fixes of 2026-11-18 (MOD-07/08) changed the schema twice more; both variants read:
12. The chain-ratio rows are written on EVERY run since then, not only with the budget, so
    they are read independently of budget_active (older CSVs: only on budget runs).
13. A run that died writes `run_aborted;1` as its last row; it becomes the flag row
    ("meta", "modular_run_aborted"). Finished runs and older CSVs have no such row and emit
    nothing.

Unreadable-CSV policy (review M1): a MISSING modular_tour_stats.csv is a different case --
`has_modular_stats` gates every call into `extract`, so that stays silent
(has_modular_stats() == False, no row at all). A file that EXISTS but is 0 bytes
(pandas.errors.EmptyDataError at read time) or header-only (parses to an empty dict, so any
key lookup below raises KeyError) now degrades the same way every other optional input in
this pipeline already does (meta/fleet_file_missing, meta/run_meta_degraded precedent): one
flagged `("meta", "modular_stats_unreadable")` row and nothing else from this extractor, never
an exception reaching build_kpis.
"""
from pathlib import Path

import pandas as pd

import parcel_counts
from common import row
from parse_checks import MissingColumnError


def has_modular_stats(run_dir, meta):
    # Run-ID-prefixed, like every MATSim output (1c bug 89f1ee5 - never a bare filename).
    return (Path(run_dir) / (meta.prefix + ".modular_tour_stats.csv")).exists()


def dispatched_tours(run_dir, meta):
    """tours_dispatched from modular_tour_stats.csv, or None when the file is missing or
    unreadable. 0 is the theta=1.0 control arm: no excursion ever left the depot, so the
    passenger vehicles carried no freight and nothing is contaminated."""
    try:
        stats = dict(pd.read_csv(Path(run_dir) / (meta.prefix + ".modular_tour_stats.csv"),
                                 sep=";").values)
        return int(stats["tours_dispatched"])
    except (OSError, pd.errors.EmptyDataError, KeyError, ValueError):
        return None


#: The 13 counters an extraction cannot proceed without (the ones identities 1-5 are built
#: from). Present in every modular_tour_stats.csv since Task 9 -- old 21-metric format and
#: the new 26-metric one alike -- so a lookup failure here means the file itself is
#: unreadable (0 bytes / header-only), not a downstream bug.
_REQUIRED_FIELDS = (
    "tours_planned", "tours_expired_pending", "tours_dispatched", "tours_completed",
    "tours_dispatched_incomplete", "tours_pending_eod",
    "parcels_planned", "parcels_expired_pending", "parcels_dispatched", "parcels_served",
    "parcels_dispatched_unserved", "parcels_pending_eod", "delta_parcels",
)


def extract(run_dir, prefix, streams=None):
    """`streams`: the events_cache.CacheStreams build_kpis holds (None resolves
    them in parcel_counts)."""
    csv_path = Path(run_dir) / (prefix + ".modular_tour_stats.csv")
    try:
        # Review Important 1: the try/except below must cover ONLY the CSV read and the
        # lookup of the 13 required fields -- exactly what can legitimately fail on a 0-byte
        # or header-only file (M1). Everything past this point (the optional Task-1 block,
        # ratio omission, identity checks, row assembly) runs OUTSIDE the try, in
        # _rows_from_stats below, so a genuine bug there (e.g. a future KeyError from a typo'd
        # metric name) raises for real instead of being silently relabelled
        # "modular_stats_unreadable" -- the exact failure mode this narrowing exists to rule
        # out.
        stats = dict(pd.read_csv(csv_path, sep=";").values)
        core = {name: int(stats[name]) for name in _REQUIRED_FIELDS}
    except (pd.errors.EmptyDataError, KeyError) as exc:
        # Review M1: degrade like every other optional input (meta/fleet_file_missing,
        # meta/run_meta_degraded) rather than crash build_kpis. A 0-byte file raises
        # EmptyDataError at read_csv time; a header-only file parses to {} and then raises
        # KeyError on the first required-field lookup above.
        # Review Minor 2: str(exc) can in principle carry non-ASCII bytes (e.g. from a
        # corrupted metric name) -- guard the CSV/console-bound "source" field explicitly
        # rather than relying on the exception text always being ASCII.
        reason = str(exc).encode("ascii", "replace").decode("ascii")
        return [row("meta", "modular_stats_unreadable", 1, "flag",
                     "modular_tour_stats.csv unreadable (" + type(exc).__name__ + ": "
                     + reason + ") - no modular KPI rows emitted, review M1")]
    return _rows_from_stats(stats, core, run_dir, prefix, streams)


def _district_rows(run_dir, prefix):
    """Task 10 (spec 2026-08-17, "make the idealisations measurable"): per-district catchment
    size, straight from the ROUTED carriers XML (LmdCarrierBuilder.buildDistrict: one carrier per
    district, carrier id == its own "district" attribute). This is what puts the 89-parcel yard
    into kpis_long.csv instead of a footnote -- at seven open depots the spread is 89 (spreetal)
    to 1886 (hoy_nord), a factor of 21 nearest-depot assignment does not price in.

    district_segments_<id> counts CarrierService entries (one per POOLED stop -
    LmdCarrierBuilder.buildDistrict's own convention, a stop can carry several providers' parcels
    pooled together), NOT parcels -- district_parcels_<id> is the parcel count.

    Carriers with no "district" attribute (legacy buildCore, single-provider carriers predating
    the district rework) are skipped -- they are not a district and out of this metric's scope,
    same tolerance as extract()'s existing has_plan_stats gate for pre-Task-1 CSVs. A missing or
    unreadable carriers XML degrades to NO rows at all (mirrors extract_freight's
    _provider_cost_totals graceful fallback) rather than raising out of build_kpis -- this is an
    ADDITIVE metric with nothing else depending on it.
    """
    # TWO locations, because the two scenario families write carriers at different stages.
    # LMD_BASELINE lets MATSim's own carriers module write <prefix>.output_carriers.xml.gz into the
    # run dir. DRT_MODULAR never runs that module -- its carriers are a PREPROCESSING artefact
    # (LausitzFreightPreprocessor -> jsprit -> ModularTourConverter) and land uncompressed under
    # hagrid-output/<run_id>/carriers/. Same sibling-directory convention as build_kpis.py's own
    # drt_fleet lookup (run_paths: run_metadata.json first, so it survives HAGRID_OUTPUT_ROOT).
    # Tried in order, first readable one wins; the baseline path stays FIRST so
    # a run that has both keeps reading MATSim's executed output rather than the plan.
    import carriers_parse
    import run_paths
    candidates = [
        Path(run_dir) / (prefix + ".output_carriers.xml.gz"),
        (run_paths.hagrid_output_dir(run_dir, prefix) / "carriers"
         / (prefix + "_lmd_carriers_routed.xml")),
    ]
    carriers = None
    misses = []
    for cand in candidates:
        try:
            carriers = carriers_parse.parse_carriers(cand)
            break
        except MissingColumnError:  # a broken input aborts, it is not an absent source
            raise
        except Exception as e:
            misses.append(cand.name + " (" + str(e) + ")")
    if carriers is None:
        print("[modular] district load rows unavailable, no readable carriers XML: "
              + " | ".join(misses).encode("ascii", "replace").decode("ascii"))  # ASCII only
        return []
    rows = []
    # Sorted by carrier/district id (not the XML's own order) -- determinism, mirroring
    # ModularTourConverter's own "never the raw Carriers map order" convention.
    for c in sorted(carriers, key=lambda c: c.carrier_id):
        district = c.attrs.get("district")
        if district is None:
            continue
        parcels = carriers_parse.attr_int(c.attrs, "numberOfParcels")
        rows.append(row("freight", "district_parcels_" + district, parcels, "parcels",
                        "output_carriers (LmdCarrierBuilder.buildDistrict)"))
        rows.append(row("freight", "district_segments_" + district, len(c.services), "stops",
                        "output_carriers (LmdCarrierBuilder.buildDistrict)"))
    return rows


def _rows_from_stats(stats, core, run_dir, prefix, streams=None):
    # All counts, not measurements -- ints throughout (ambiguity resolution: identity checks
    # compare ints exactly, including identity 5's delta_parcels). Pulled from `core` (already
    # int-cast inside extract()'s try/except, review Important 1) rather than re-looked-up
    # here, so this function never raises the KeyError the try/except exists to catch.
    tours_planned = core["tours_planned"]
    tours_expired_pending = core["tours_expired_pending"]
    tours_dispatched = core["tours_dispatched"]
    tours_completed = core["tours_completed"]
    tours_dispatched_incomplete = core["tours_dispatched_incomplete"]
    tours_pending_eod = core["tours_pending_eod"]

    parcels_planned = core["parcels_planned"]
    parcels_expired_pending = core["parcels_expired_pending"]
    parcels_dispatched = core["parcels_dispatched"]
    parcels_served = core["parcels_served"]
    parcels_dispatched_unserved = core["parcels_dispatched_unserved"]
    parcels_pending_eod = core["parcels_pending_eod"]
    delta = core["delta_parcels"]

    # UNDISPATCHED, not "expired" (review Minor 7): this bucket is expired_pending PLUS
    # pending_eod -- parcels whose tour never got onto a vehicle, whether because its
    # completion envelope passed or because the day simply ended with it still queued.
    undispatched = parcels_expired_pending + parcels_pending_eod
    incomplete = parcels_dispatched_unserved

    rows = [
        row("freight", "parcels_planned", parcels_planned, "parcels", "modular_tour_stats"),
        row("freight", "parcels_served", parcels_served, "parcels", "modular_tour_stats"),
        row("freight", "delta_parcels", delta, "parcels", "modular_tour_stats"),
    ]
    # Review M4: undefined is not 0.0. delta_share_undispatched and
    # delta_share_dispatched_incomplete are both omitted when delta == 0 (the "everything
    # delivered" case); delta_share_dispatched_incomplete and tour_completion_rate are ALSO
    # omitted when tours_dispatched == 0 (the theta=1.0 control arm), independent of delta --
    # a policy choice (not just a division guard): incomplete is trivially 0 whenever nothing
    # was ever dispatched, and reporting that as a share would misread as a measured outcome.
    if delta:
        rows.append(row("freight", "delta_share_undispatched",
                         undispatched / delta, "share", "modular_tour_stats"))
    if delta and tours_dispatched:
        rows.append(row("freight", "delta_share_dispatched_incomplete",
                         incomplete / delta, "share", "modular_tour_stats"))
    if tours_dispatched:
        rows.append(row("freight", "tour_completion_rate",
                         tours_completed / tours_dispatched, "share", "modular_tour_stats"))
    rows += [
        row("freight", "tours_planned", tours_planned, "tours", "modular_tour_stats"),
        row("freight", "tours_dispatched", tours_dispatched, "tours", "modular_tour_stats"),
        # C8 ex-post honesty of the 07:30-21:00 promise (dashboard card noted in backlog)
        row("freight", "tours_completed_late", int(stats["tours_completed_late"]),
            "tours", "modular_tour_stats"),
        row("freight", "parcels_served_late", int(stats["parcels_served_late"]),
            "parcels", "modular_tour_stats"),
        # Review Finding 3: splits "the gate was too tight" from "the tour never fit" in the
        # delta decomposition above - see key metric definition 5 in the module docstring.
        row("freight", "tours_rejected_at_splice", int(stats["tours_rejected_at_splice"]),
            "tours", "modular_tour_stats"),
        # Review M2: the raw decomposition counters, published individually so a paper table
        # of the delta breakdown can be built straight from kpis_long.csv.
        row("freight", "tours_expired_pending", tours_expired_pending,
            "tours", "modular_tour_stats"),
        row("freight", "tours_completed", tours_completed, "tours", "modular_tour_stats"),
        row("freight", "tours_dispatched_incomplete", tours_dispatched_incomplete,
            "tours", "modular_tour_stats"),
        row("freight", "tours_pending_eod", tours_pending_eod, "tours", "modular_tour_stats"),
        row("freight", "parcels_expired_pending", parcels_expired_pending,
            "parcels", "modular_tour_stats"),
        row("freight", "parcels_dispatched", parcels_dispatched,
            "parcels", "modular_tour_stats"),
        row("freight", "parcels_dispatched_unserved", parcels_dispatched_unserved,
            "parcels", "modular_tour_stats"),
        row("freight", "parcels_pending_eod", parcels_pending_eod,
            "parcels", "modular_tour_stats"),
        row("modular", "swaps_completed", int(stats["swaps_completed"]),
            "swaps", "modular_tour_stats"),
        row("modular", "retooling_hours", float(stats["retooling_hours"]),
            "h", "modular_tour_stats"),
        row("modular", "deadhead_km_planned", float(stats["deadhead_km_planned"]),
            "km", "modular_tour_stats"),
        row("modular", "service_km_planned", float(stats["service_km_planned"]),
            "km", "modular_tour_stats"),
        # completed tours only (incomplete excursions have no completion timestamp) - the
        # "vehicle-hours withdrawn from pax service" ingredient; the pax-side delta comes
        # from comparing wait/rejection KPIs against the 10-seat baseline run.
        row("modular", "freight_vehicle_hours", float(stats["freight_vehicle_hours"]),
            "h", "modular_tour_stats"),
    ]

    # Task 1 (review F1/F3/F5/F7, METHODS-LOG 2.16): five metrics appended after
    # tours_rejected_at_splice. Absent on pre-review CSVs -- stats.get() (not stats[...])
    # so an old 21-metric run keeps extracting everything else and simply lacks these five
    # names (brief's explicit decision AGAINST a "modular_stats_pre_review" flag row).
    has_plan_stats = "parcels_demand" in stats
    parcels_demand = None
    parcels_unassigned_jsprit = None
    if has_plan_stats:
        parcels_demand = int(stats.get("parcels_demand"))
        parcels_unassigned_jsprit = int(stats.get("parcels_unassigned_jsprit"))
        parcels_missed_overlay = int(stats.get("parcels_missed_overlay"))
        max_parcels_per_tour = int(stats.get("max_parcels_per_tour"))
        peak_concurrent_swaps = int(stats.get("peak_concurrent_swaps"))
        rows += [
            row("freight", "parcels_demand", parcels_demand, "parcels", "modular_tour_stats"),
            row("freight", "parcels_unassigned_jsprit", parcels_unassigned_jsprit,
                "parcels", "modular_tour_stats"),
            row("freight", "parcels_missed_overlay", parcels_missed_overlay,
                "parcels", "modular_tour_stats"),
            row("freight", "max_parcels_per_tour", max_parcels_per_tour,
                "parcels", "modular_tour_stats"),
            row("modular", "peak_concurrent_swaps", peak_concurrent_swaps,
                "swaps", "modular_tour_stats"),
        ]

    # Task 10 fix round 1: peak_concurrent_swaps_<site> rows, one per PHYSICAL SITE that ever
    # recorded a swap (Java already strips any maxJobsPerDistrict "#<n>" split suffix before this
    # key reaches the CSV, so a split catchment's sub-districts are pre-aggregated onto their one
    # shared yard -- this extractor does not need to know about the suffix at all). Surfaced via a
    # key-prefix scan, not a fixed name list: the site set is run-specific (however many depots
    # are open) and unbounded, unlike the fixed five names above. Absent entirely on a CSV
    # predating this feature or on a run with zero swaps recorded anywhere -- sorted for
    # determinism (dict key order already mirrors the CSV's own TreeMap-sorted write order, but
    # this must not rely on that).
    for _name in sorted(stats):
        if _name.startswith("peak_concurrent_swaps_"):
            rows.append(row("modular", _name, int(stats[_name]), "swaps", "modular_tour_stats"))

    # Task 6 (plan 2026-09-04): the capacity-budget counters. See docstring item 10 for the
    # full convention; the short version is that `budget_active` is the discriminator between
    # "budget off" and "budget on, never bound", and the counters exist only in the second
    # case. `in stats` (not .get()) because the three states -- absent / off / on -- are three
    # different runs, and .get()-with-a-default would collapse the first two.
    #
    # The two counter lookups are stats[...] and NOT stats.get(...) on purpose: a CSV that says
    # budget_active;1 and omits a counter can only come from a Java-side bug, and this module's
    # documented policy (review Important 1) is that a genuine bug outside the narrow
    # read/required-field try/except must raise for real rather than be relabelled
    # "modular_stats_unreadable".
    if "budget_active" in stats:
        budget_active = int(stats["budget_active"])
        rows.append(row("modular", "budget_active", budget_active, "flag",
                        "modular_tour_stats (1 = budgetMode=selfref ran, 0 = off)"))
        if budget_active:
            rows.append(row("modular", "budget_blocked_dispatches",
                            int(stats["budget_blocked_dispatches"]), "attempts",
                            "modular_tour_stats (per ATTEMPT, not per tour - see module docstring)"))
            rows.append(row("modular", "budget_overrides_expiry",
                            int(stats["budget_overrides_expiry"]), "dispatches",
                            "modular_tour_stats (high = the budget was decorative)"))
            # 2026-09-05 (METHODS-LOG 2.58). .get() with a None default here and NOT stats[...]
            # -- unlike the two counters above, because a budget_active;1 CSV written between
            # Task 6 and this plan legitimately has no urgency row, and that is a readable old
            # run rather than a Java-side bug. A missing row therefore emits nothing, exactly
            # like the pre-Task-6 CSVs the block above tolerates.
            if stats.get("budget_urgency_admits") is not None:
                rows.append(row("modular", "budget_urgency_admits",
                                int(stats["budget_urgency_admits"]), "dispatches",
                                "modular_tour_stats (0 = the urgency ramp never bound)"))

    # The ratio pair is present only when something was dispatched; chain_ratio_samples carries
    # that fact, so it is emitted whenever it exists and the pair follows it. NOT nested under
    # budget_active any more (audit MOD-07, 2026-11-18): Java writes these rows on every run
    # since then, budget or not. Both CSV variants read correctly: before 2026-11-18 the rows
    # exist only on budget runs, and where they are absent nothing is emitted.
    if stats.get("chain_ratio_samples") is not None:
        samples = int(stats["chain_ratio_samples"])
        defn = _chain_ratio_definition(run_dir)
        rows.append(row("modular", "chain_ratio_samples", samples, "dispatches",
                        "modular_tour_stats (routed/free-flow-bound sample count) -- " + defn))
        if samples:
            rows.append(row("modular", "chain_ratio_p90",
                            float(stats["chain_ratio_p90"]), "ratio",
                            "modular_tour_stats (checks CHAIN_BOOTSTRAP_FACTOR, 1.15 since "
                            "2026-09-06) -- " + defn))
            rows.append(row("modular", "chain_ratio_max",
                            float(stats["chain_ratio_max"]), "ratio",
                            "modular_tour_stats (worst observed routed/bound ratio) -- " + defn))

    # Audit MOD-08 (2026-11-18): Java appends run_aborted;1 when MATSim shut down because the
    # run died -- the counters then describe a half iteration under the same names as a
    # finished one. Surfaced as a meta flag; absent on finished runs and on every older CSV
    # (which could not say either way), so nothing is emitted there.
    if stats.get("run_aborted") is not None and int(stats["run_aborted"]):
        rows.append(row("meta", "modular_run_aborted", 1, "flag",
                        "modular_tour_stats (run_aborted;1 - MATSim shut down unexpectedly,"
                        " counters cover a partial iteration)"))

    # Zustellquote (Task A13, audit EMI-05/KPI-05): aus parcel_counts, EINE Definition in
    # allen drei Armen -- fristgerecht zugestellt / angeboten, fristgerecht = Stoppbeginn
    # <= 21:00. Der Stoppbeginn ist der dvrpTaskStarted des MODULAR_FREIGHT_STOP-Tasks, den
    # STOP_SERVED (Ende der Standzeit) schliesst; angeboten = parcels_demand (jsprit-
    # unzugeordnete Pakete sind ein echter Ausfall). Das Not-at-home-Overlay wird weiterhin
    # nirgends abgezogen (parcels_missed_overlay steht nur da). Alte CSVs ohne parcels_demand
    # haben keinen Nenner mehr: Quote fehlt (meta parcel_counts_incomplete), statt still
    # auf parcels_planned auszuweichen.
    rows += parcel_counts.kpi_rows(
        parcel_counts.parcel_counts(run_dir, prefix, "modular", streams=streams),
        "modular (modular_tour_stats + MODULAR_FREIGHT_STOP task starts + STOP_SERVED)")

    rows.append(_identity_violation_row(
        tours_planned, tours_expired_pending, tours_dispatched, tours_completed,
        tours_dispatched_incomplete, tours_pending_eod, parcels_planned,
        parcels_expired_pending, parcels_dispatched, parcels_served,
        parcels_dispatched_unserved, parcels_pending_eod, delta,
        has_plan_stats, parcels_demand, parcels_unassigned_jsprit))
    # Task 10: per-district catchment size (district_parcels_<id>/district_segments_<id>),
    # sourced from the routed carriers XML, not from modular_tour_stats.csv at all -- appended
    # last, additively, so it can never disturb the metric set/order above.
    rows += _district_rows(run_dir, prefix)
    return [r for r in rows if r is not None]


def _chain_ratio_definition(run_dir):
    """Which chain ratio this run's chain_ratio_* rows measure (Teilplan B ruling B10 M4):
    v1 (legacy dispatch) = routed duration INCLUDING the approach leg / free-flow core bound,
    v2 (modularDispatch=v2) = routed CORE without the approach / the same bound. The two are
    not comparable, so every row says which one it is."""
    from run_meta import read_metadata_json
    try:
        mode = (read_metadata_json(run_dir) or {}).get("modular_dispatch")
    except Exception:  # noqa: BLE001 - a label must not abort the build
        mode = None
    common = "chain_ratio_* is defined differently in v1 and v2, not comparable between v1 and v2"
    if str(mode).lower() == "v2":
        return ("v2 definition: routed core (without the approach) / free-flow core bound; "
                + common)
    return ("v1 definition (modular_dispatch=" + str(mode) + "): routed duration incl. the "
            "approach / free-flow core bound; " + common)


def _identity_violation_row(tours_planned, tours_expired_pending, tours_dispatched,
        tours_completed, tours_dispatched_incomplete, tours_pending_eod, parcels_planned,
        parcels_expired_pending, parcels_dispatched, parcels_served,
        parcels_dispatched_unserved, parcels_pending_eod, delta,
        has_plan_stats, parcels_demand, parcels_unassigned_jsprit):
    """Review I6: re-check the five conservation identities from ModularKpiHandler's javadoc
    (plus identity 0 and the two negative-residual guards) instead of trusting the CSV --
    Java already computes and logs these, but into the MATSim run log, which this pipeline
    never reads. Returns a single named meta row, or None when everything conserves."""
    checks = [
        ("identity_1_tours_planned", tours_planned,
         tours_expired_pending + tours_dispatched + tours_pending_eod),
        ("identity_2_tours_dispatched", tours_dispatched,
         tours_completed + tours_dispatched_incomplete),
        ("identity_3_parcels_planned", parcels_planned,
         parcels_expired_pending + parcels_dispatched + parcels_pending_eod),
        ("identity_4_parcels_dispatched", parcels_dispatched,
         parcels_served + parcels_dispatched_unserved),
        ("identity_5_delta_parcels", delta, parcels_planned - parcels_served),
    ]
    if has_plan_stats:
        # METHODS-LOG 2.16: parcels_demand is the RAW demand before jsprit dropped anything;
        # parcels_planned + parcels_unassigned_jsprit must account for all of it.
        checks.append(("identity_0_parcels_demand", parcels_demand,
                        parcels_planned + parcels_unassigned_jsprit))
    failed = [name for name, lhs, rhs in checks if lhs != rhs]
    # Minor 2 (Task 9 review, carried into this Python check): the two *_pending_eod residuals
    # are derived by subtraction and can go negative if a tour/parcel is double-counted into
    # more than one mutually-exclusive bucket -- a failure mode none of the five identities
    # above can see by themselves.
    if tours_pending_eod < 0:
        failed.append("tours_pending_eod_negative")
    if parcels_pending_eod < 0:
        failed.append("parcels_pending_eod_negative")
    if not failed:
        return None
    return row("meta", "modular_identity_violated", len(failed), "flag",
               "conservation identities failed: " + ", ".join(failed))
