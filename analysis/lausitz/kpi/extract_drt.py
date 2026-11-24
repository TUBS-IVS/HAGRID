# -*- coding: utf-8 -*-
"""Passenger/system/channel KPI rows from MATSim's DRT analysis CSVs
(authoritative; event reconstruction is ~3% low) plus optional event-based
service-time KPIs via drt_service_time.reconstruct.

1d MODULAR contamination
------------------------
On a DRT_MODULAR run the SAME vehicles that serve passengers also run freight
excursions, so several of the system KPIs below stop being passenger numbers.
Design D7 promised no correction would be needed here; that promise holds for
the pax REQUEST side (parcels never become DVRP passengers, so
drt_customer_stats is pax-truth) but NOT for the vehicle side, and the reason it
does not is structural: 1c's contamination came from parcel AGENTS, which carry
a `parcel_` id prefix and can therefore be filtered; 1d's comes from freight
TASKS on ordinary passenger vehicles, and nothing filters those.

The event-reconstruction KPIs ARE corrected (drt_service_time now separates
freight driving, freight dwell and capsule-swap retooling from passenger drive
and stop time -- see that module's docstring). Four more KPIs
(MODULAR_FREIGHT_IN_WINDOW) are corrected HERE, by hand, against
`drt_freight_hours_total` -- but review I2 found the old recipe wrong for 3 of
the 4: `drt_tour_hours_total` is a subtraction, but `service_ratio_active`,
`fleet_utilisation_by_time` and `mean_pax_aboard` are RATIOS whose denominator
is the active window, so removing the freight window means RESCALING by
tour_h / (tour_h - freight_h) -- valid only because an excursion is
occupancy-0 throughout (D2's passenger lockout). See `_modular_pax_rows` for
the `*_pax` companion rows that carry this out.

`fleet_utilisation_by_trips` cannot be recovered even by hand (moved to
MODULAR_UNCORRECTABLE, review I2): it is a SEGMENT count, and a freight-only
vehicle contributes an unpublished occupancy-0 segment no published KPI
carries a boundary for.

The three drt_vehicle_stats-derived KPIs in MODULAR_NOT_CORRECTED are NOT
corrected here -- review I3: that is a DECISION, not a limit ("cannot be
corrected" was factually wrong). MATSim aggregates the excursion kilometres
into totalDistance/emptyRatio/d_p_d_t before this code ever sees the CSV, but
freight DRIVES are real DVRP drives that DO emit LinkEnterEvents
(ModularTourScheduler.java:151,161,171) -- the same events MATSim's own
DrtVehicleDistanceStats used to build these very numbers, and this repo
already reconstructs per-link distances elsewhere
(geometry.reconstruct_drt_paths; formerly also
drt-headline/build_vehicle_tours.py, deleted 2026-07-29, see git history). A
window correction of these three is buildable in principle; it is not built
because a self-computed number would replace MATSim's authoritative CSV.
(D7's request-side claim stays true and is a separate fact, not the reason
these go uncorrected: freight STOPS -- the parcel delivery stops themselves --
emit no native passenger events.)

All three sets, plus MODULAR_SECONDARY_CONTAMINATED (consumers with no
provenance channel of their own: kpi_distributions.csv, kpi_vehicles.csv, the
occupancy map), are named in the `meta/modular_contaminated_kpis` /
`meta/modular_secondary_contaminated` provenance rows emitted below, following
the precedent pax_only.CONTAMINATION_KPI sets for Shared-Use. Review C1: both
rows are emitted whenever `modular=True` (the CSV-path signal that this run's
modular_tour_stats.csv exists), independent of whether THIS build happened to
reconstruct events -- the marker used to live only inside the event-reconstruction
branch, so a --no-events build (or a run whose output_events.xml.gz was never
cached) published every contaminated KPI with no marker at all.
See METHODS-LOG 2.14.

`meta/fleet_file_missing` was moved out of that same branch for the same reason
(backlog parking P1) -- see `_fleet_file_rows`.
"""
import gzip
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

import pandas as pd

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "drt-headline"))
import drt_service_time  # noqa: E402

from common import row  # noqa: E402
import coverage  # noqa: E402
import pax_only  # noqa: E402
import revenue  # noqa: E402

#: Name of the meta provenance row emitted on a 1d Modular run. Mirrors
#: pax_only.CONTAMINATION_KPI (the Shared-Use equivalent) -- one name, defined
#: once, next to the machinery that writes it.
MODULAR_CONTAMINATION_KPI = "modular_contaminated_kpis"

#: NOT corrected here -- review I3: this is a decision, not a limit ("cannot be
#: corrected" was the wrong claim). Source is drt_vehicle_stats, which reports
#: whole-vehicle totals: the excursion's kilometres are already inside
#: `totalDistance` (-> drt_empty_ratio's denominator) and inside `d_p/d_t` by the
#: time this code sees the CSV, and there is no per-task distance split in that
#: CSV to net them out against. A window correction (reconstructing per-link
#: distance from the DRT event stream and subtracting the freight window, the
#: way drt_service_time already does for TIME) is correctable IN PRINCIPLE --
#: freight drives are real DVRP drives and do emit LinkEnterEvents -- it is just
#: not done: a self-computed number would replace MATSim's authoritative CSV.
#: (D7's freight-STOPS claim is a separate, still-true fact about the REQUEST
#: side -- see the module docstring; it is not why these three go uncorrected.)
MODULAR_NOT_CORRECTED = (
    "drt_vehicle_km",
    "drt_empty_ratio",
    "drt_dp_over_dt",
    # B6b: drt_vehicle_km + homing residual -- carries the same freight km on a 1d run
    "drt_vehicle_km_incl_homing_residual",
)

#: NOT correctable in analysis, at all -- unlike the trio above there is no "in
#: principle" fix here. `fleet_utilisation_by_trips` is a SEGMENT count
#: (unweighted mean of x/capacity over constant-occupancy intervals); a
#: freight-only vehicle contributes its own occupancy-0 segment, but that
#: segment carries no published boundary a reader could subtract or rescale
#: against. MOVED here from MODULAR_FREIGHT_IN_WINDOW (review I2): the old
#: recipe wrongly claimed a flat subtraction recovered it along with the other
#: four "adjustable" KPIs.
MODULAR_UNCORRECTABLE = MODULAR_NOT_CORRECTED + ("fleet_utilisation_by_trips",)

#: Correct as measurements, but their window/denominator is the vehicle's ACTIVE
#: span, which on a 1d run includes the freight excursion -- depressed relative
#: to the baseline's and NOT directly comparable with it. Review I2: the fix is
#: NOT a uniform subtraction of `drt_freight_hours_total`. `drt_tour_hours_total`
#: (the span itself) is a subtraction; the other three are RATIOS whose
#: denominator is that span, so removing the freight window means RESCALING by
#: tour_h / (tour_h - freight_h) -- valid because an excursion is occupancy-0
#: throughout (D2's passenger lockout). See `_modular_pax_rows` for the `*_pax`
#: companion rows that apply whichever recipe is correct for each name here.
MODULAR_FREIGHT_IN_WINDOW = (
    "drt_tour_hours_total",
    "service_ratio_active",
    "fleet_utilisation_by_time",
    "mean_pax_aboard",
)

#: WERE contaminated, now corrected by drt_service_time's freight/retooling split.
#: Named in the provenance row too, so a reader holding an older CSV can tell which
#: side of the fix it came from: before it, `drt_wait_hours_total` absorbed the
#: fleet's entire freight workload as "idle" and `drt_service_hours_total` counted
#: capsule retooling as passenger service.
MODULAR_CORRECTED = (
    "drt_drive_hours_total",
    "drt_service_hours_total",
    "drt_wait_hours_total",
)

#: Contaminated the same way as the two sets above, but published by OTHER
#: extractors (kpi_distributions.csv, kpi_vehicles.csv, the occupancy map) that
#: carry no provenance channel of their own -- named here so at least one row in
#: kpis_long.csv says so (METHODS-LOG 2.14, Paper-Readiness-Review point 4). Not
#: corrected by this module; a reader must treat every one of these as
#: contaminated on a 1d run.
MODULAR_SECONDARY_CONTAMINATED = (
    "drt_tour_duration", "occ_time", "occ_segments", "occ_km", "drt_tour_distance",
    "vehicles.active_h", "vehicles.ratio_active", "map.occupancy_colors",
)

#: The marker's "source" text: one correction verb per KPI (review I2 -- the old
#: text claimed a single "subtract drt_freight_hours_total" recipe fixed all of
#: MODULAR_FREIGHT_IN_WINDOW, which is only true for the first name below).
_MARKER_SOURCE = (
    "subtract: " + MODULAR_FREIGHT_IN_WINDOW[0]
    + " | rescale x tour/(tour-freight): " + ", ".join(MODULAR_FREIGHT_IN_WINDOW[1:])
    + " | not recoverable: fleet_utilisation_by_trips"
    + " | not corrected (see METHODS-LOG 2.14): " + ", ".join(MODULAR_NOT_CORRECTED)
)


#: Note on every output_trips modal share (review I2): MATSim's walk fallback keeps routing
#: mode drt, but output_trips labels such a trip main_mode walk -- so it counts as walk here.
_MODAL_SRC = ("output_trips (no parcel persons; final iteration; walk-fallback trips appear "
              "as main_mode walk and count as walk, not drt: modal_share_drt excludes them, "
              "see pax_walk_fallback_trips)")

#: Source of the planned_mode_share_* family (controller ruling M1).
_PLANNED_SRC = ("modestats: geplante Fahrten inkl. Paketpersonen (1c/1d) -- planned trips of "
                "the selected plans, parcel persons included on 1c/1d; NOT the cross-arm "
                "modal_share_* definition (output_trips, pax only)")


def _modal_share_rows(trips, modestats_file, plateau_first=coverage.PLATEAU_FIRST,
                      plateau_last=coverage.PLATEAU_LAST):
    """`modal_share_*` for EVERY arm from one source: output_trips without parcel
    persons (audit KPI-02). Baseline has none, 1c/1d carry parcel_ persons whose single
    trip is always `drt`; the shares are recomputed together so they sum to 1. Where
    parcel persons exist the old all-persons set stays visible as `*_incl_parcels`.
    output_trips is the final iteration (coverage final_iteration); it stays the primary,
    cross-arm definition (controller ruling M1).

    modestats is the fallback only for a trips file without person/main_mode columns
    (reduced fixtures); it is written per iteration, so that fallback is the plateau mean
    (C10a). Why modestats and output_trips differ even without parcels
    (b120rgs drt 0.061139 vs 0.060789): modestats counts the PLANNED trips of the
    selected plans (144458), output_trips only the trips that were completed in the
    mobsim (144351); the 107 missing are the unfinished trips of the 38
    `stuckAndAbort` agents (30 of them on drt, 0 on car/bike -- car/bike counts match
    exactly). See METHODS-LOG."""
    if "main_mode" in trips.columns and len(trips):
        pax, parcels = pax_only.split_parcels(trips, "person")
        if len(pax):
            out = [row("system", "modal_share_" + str(m), float(v), "share", _MODAL_SRC)
                   for m, v in pax["main_mode"].value_counts(normalize=True).items()]
            if len(parcels):
                out += [row("system", "modal_share_" + str(m) + pax_only.INCL_SUFFIX,
                            float(v), "share", "output_trips (incl. parcel persons)")
                        for m, v in trips["main_mode"].value_counts(normalize=True).items()]
            return out
    ms, win = coverage.plateau_mean(pd.read_csv(modestats_file, sep=";"),
                                    plateau_first, plateau_last)
    return [coverage.mark(row("system", "modal_share_" + m, float(ms[m]), "share", "modestats"),
                          win)
            for m in ms.index if m != "iteration"]


def _planned_mode_share_rows(modestats_file, plateau_first, plateau_last):
    """`planned_mode_share_<mode>`: the plateau family from modestats (controller ruling M1),
    next to the primary output_trips modal_share_*. Absent modestats -> no rows."""
    if modestats_file is None or not Path(modestats_file).exists():
        return []
    df = pd.read_csv(modestats_file, sep=";")
    if "iteration" not in df.columns:
        return []
    ms, win = coverage.plateau_mean(df, plateau_first, plateau_last)
    return [coverage.mark(row("system", "planned_mode_share_" + str(m), float(ms[m]), "share",
                              _PLANNED_SRC), win)
            for m in ms.index if m != "iteration"]


def modal_share_rows(run_dir, prefix):
    """The modal split of a run without DRT statistics (drtOff control, Lausitz v2 C9):
    output_trips only -- such a run has no DRT KPIs at all, only its mode shares."""
    trips = pd.read_csv(Path(run_dir) / (prefix + ".output_trips.csv.gz"), sep=";")
    if "main_mode" not in trips.columns or not len(trips):
        return []
    return _modal_share_rows(trips, None)


#: Source text of the headline rejection rate: which rejections it counts (Teilplan B carry B6a).
#: drt_customer_stats `rejections` counts every rejected request sequence, the validator's
#: outside_drt_service_window rejections included (verified in the MATSim sources, see
#: _window_rejection_rows).
_REJECTION_RATE_SRC = ("computed: rejections/(rides+rejections) of drt_customer_stats (count "
                       "columns, not the rounded rejectionRate) over all rejections "
                       "incl. outside_drt_service_window when the operating window is on "
                       "(split: drt_rejections_outside_window / drt_rejections_excl_window)")

#: Detour wording (Gate B finding C3): the cap acts on the insertion, not on the realized ride.
_DETOUR_SRC = ("computed: drt_customer_stats distance_m_mean / directDistance_m_mean. The detour "
               "cap (drt_max_detour_alpha / drt_max_absolute_detour_s) is an insertion constraint "
               "on the planned ride; realized rides can exceed it (Gate B: 33 % of rides in the "
               "detour arm, 42 % without the cap). Without drtEnforceRideCap only the request being "
               "inserted is checked; the shares over the cap are ride_over_cap_share_scheduled / "
               "ride_over_cap_share_realized")

#: Appended to the source of a plateau-averaged median / p95 (review note).
_MEAN_OF = " (plateau: mean of the per-iteration %s)"


def _stats_file(run_dir, prefix, name):
    """A per-iteration handler CSV in the run dir: `<prefix>.<name>` (MATSim's
    getOutputFilename prefixes the run id), else the bare name; None when absent."""
    for cand in (Path(run_dir) / (prefix + "." + name), Path(run_dir) / name):
        if cand.exists():
            return cand
    return None


def _window_rejection_rows(run_dir, prefix, rides, rejections, cs_win, plateau_first,
                           plateau_last):
    """Rejections with cause outside_drt_service_window apart from the others (B6a carry),
    from drt_service_window_stats.csv (window on only; absent -> no rows).

    Why `rejections - outside` is the in-window rest (review M5, MATSim 2025.0 sources in
    external/matsim-libs/contribs): DefaultPassengerEngine creates the DrtRequest -- which
    emits DrtRequestSubmittedEvent (drt/.../DrtRequestCreator.java:84-86) -- BEFORE it
    validates (dvrp/.../DefaultPassengerEngine.java:174-181, "must come before
    validateAndSubmitRequest"); a validator rejection is a PassengerRequestRejectedEvent with
    the validator's cause (dvrp/.../InternalPassengerHandling.java:67-75; HAGRID's validator
    adds outside_drt_service_window, ServiceWindowRequestValidator.java:31-37, bound in
    ServiceWindowModule.java:80). DrtEventSequenceCollector attaches it to the submitted
    sequence (drt/.../DrtEventSequenceCollector.java:270-273) and drt_customer_stats writes
    the number of rejected sequences as `rejections`
    (drt/.../DrtAnalysisControlerListener.java:207-213). ServiceWindowStats counts the same
    events by that cause (ServiceWindowStats.java:54-57), one per request. So the window
    rejections are a subset of `rejections` in every iteration.

    Guards: both files must provide the same iterations (same Window rows), else the split
    is withheld with a meta row; a negative rest (impossible by the chain above, i.e. a
    sign of a Java-side change) is withheld the same way, never published. Every drt
    request is counted (on a Shared-Use run the parcel requests too, like the stock
    drt_rejections)."""
    f = _stats_file(run_dir, prefix, "drt_service_window_stats.csv")
    if f is None:
        return []
    ws, win = coverage.plateau_mean(pd.read_csv(f, sep=";"), plateau_first, plateau_last)
    outside = coverage.number(ws["requests_rejected_outside_window"])
    src = ("drt_service_window_stats requests_rejected_outside_window (cause "
           "outside_drt_service_window)")
    out = [coverage.mark(row("passenger", "drt_rejections_outside_window", outside, "requests",
                             src), win)]
    problem = None
    if cs_win is not None and not win.same_rows(cs_win):
        problem = ("drt_service_window_stats covers iterations %s (%d rows), drt_customer_stats "
                   "%s (%d rows): not the same iterations" % (win.text, win.n, cs_win.text,
                                                               cs_win.n))
    elif rejections - outside < 0:
        problem = ("rejections %s < outside-window rejections %s -- drt_customer_stats would "
                   "not contain the validator rejections (Java-side change?)"
                   % (rejections, outside))
    if problem is not None:
        out.append(row("meta", "window_rejection_split_unavailable", 1, "flag",
                       "drt_rejections_excl_window / drt_rejection_rate_excl_window withheld: "
                       + problem))
        return out
    other = coverage.number(rejections - outside)
    out += [
        coverage.mark(row("passenger", "drt_rejections_excl_window", other, "requests",
                          "drt_customer_stats rejections - drt_rejections_outside_window "
                          "(requests inside the window without a feasible insertion)"), win),
        coverage.mark(row("passenger", "drt_rejection_rate_excl_window",
                          other / max(1, rides + other), "share",
                          "computed: drt_rejections_excl_window / (rides + "
                          "drt_rejections_excl_window) -- requests inside the operating "
                          "window only"), win),
    ]
    return out


def _count_plan_walk_fallbacks(plans_file):
    """Passenger walk-fallback trips in the SELECTED plans of a MATSim output_plans file.

    A trip is the leg sequence between two real activities (stage activities, type ending
    in " interaction", are not trip ends). It is a fallback when a leg carries
    routingMode=drt but no leg has mode drt. Streams the file (it is large)."""
    n = 0
    with gzip.open(plans_file, "rb") as fh:
        for _ev, el in ET.iterparse(fh, events=("end",)):
            if el.tag != "person":
                continue
            pid = str(el.get("id", ""))
            if not pid.startswith(pax_only.PARCEL_PREFIX):
                for plan in el.findall("plan"):
                    if plan.get("selected") != "yes":
                        continue
                    legs = []
                    for child in plan:
                        if child.tag == "leg":
                            rm = None
                            for at in child.iter("attribute"):
                                if at.get("name") == "routingMode":
                                    rm = (at.text or "").strip()
                            legs.append((child.get("mode"), rm))
                        elif child.tag == "activity":
                            if str(child.get("type", "")).endswith(" interaction"):
                                continue
                            if (legs and any(r == "drt" for _m, r in legs)
                                    and not any(m == "drt" for m, _r in legs)):
                                n += 1
                            legs = []
            el.clear()
    return n


def _walk_fallback_rows(run_dir, prefix, trips):
    """Passenger walk fallbacks (B7 carry, review I2, C10a r2).

    `pax_walk_fallback_trips`: passenger trips of the final iteration's SELECTED plans
    (output_plans) whose legs carry routingMode drt but contain no drt leg -- MATSim's walk
    fallback keeps the routing mode. output_trips labels these trips main_mode walk, so
    they are counted as walk there (modal_share_drt excludes them; it is a lower bound on
    virtual-stop runs). Without output_plans no row, a meta flag instead (never 0).

    The Java counter drt_stop_access_fallbacks.csv (drtStops=virtual only) counts ROUTING
    CALLS of each iteration's replanning; with innovation off in the plateau it is ~0 by
    construction, so it is published only as a whole-run diagnostic: the sum over all its
    iterations, coverage final_iteration with the iteration range as window."""
    out = []
    plans = _stats_file(run_dir, prefix, "output_plans.xml.gz")
    if plans is not None:
        out.append(row("passenger", "pax_walk_fallback_trips",
                       _count_plan_walk_fallbacks(plans), "trips",
                       "output_plans (final iteration, selected plans, no parcel persons): "
                       "trips with routingMode drt but no drt leg (MATSim walk fallback); "
                       "output_trips labels them main_mode walk, so modal_share_drt "
                       "excludes them"))
    else:
        out.append(row("meta", "pax_walk_fallback_trips_unavailable", 1, "flag",
                       "pax_walk_fallback_trips withheld: output_plans.xml.gz not found"))
    f = _stats_file(run_dir, prefix, "drt_stop_access_fallbacks.csv")
    if f is not None:
        df = pd.read_csv(f, sep=";")
        if len(df) and "iteration" in df.columns:
            df = df[~df["iteration"].astype(int).duplicated(keep="last")]
            it = df["iteration"].astype(int)
            rng = "%d-%d" % (int(it.min()), int(it.max()))
            src = ("drt_stop_access_fallbacks (drtStops=virtual), WHOLE-RUN DIAGNOSTIC: main-mode "
                   "drt routing calls without a route (walk fallback), summed over iterations "
                   + rng + "; routing calls of the replanning, not trips (see "
                   "pax_walk_fallback_trips)")
            for col, name, why in (
                    ("beyond_radius", "pax_walk_fallback_routings_beyond_radius",
                     "no virtual stop within drtPaxMaxWalkM"),
                    ("same_stop", "pax_walk_fallback_routings_same_stop",
                     "start and end share their nearest stop")):
                r = row("passenger", name, int(df[col].sum()), "routings", src + " -- " + why)
                r[coverage.COVERAGE_KEY] = coverage.FINAL_ITERATION
                r[coverage.WINDOW_KEY] = rng
                out.append(r)
    return out


def _route_modes(schedule_file):
    """{(transit_line, transit_route): transportMode} from output_transitSchedule.xml.gz."""
    out = {}
    with gzip.open(schedule_file, "rb") as f:
        line = route = None
        for ev, el in ET.iterparse(f, events=("start", "end")):
            tag = el.tag.rsplit("}", 1)[-1]
            if ev == "start" and tag == "transitLine":
                line = el.get("id")
            elif ev == "start" and tag == "transitRoute":
                route = el.get("id")
            elif ev == "end" and tag == "transportMode":
                out[(line, route)] = (el.text or "").strip()
            elif ev == "end" and tag == "transitRoute":
                el.clear()
    return out


def _rail_feed_rows(trips, legs_file, schedule_file):
    """`rail_trips_drt_fed_share` (audit KPI-07/RND-13): numerator and denominator count
    only trips with at least one RAIL leg, not every pt-main trip (a bus trip is no
    "Bahnweg"). A leg is rail when its (transit_line, transit_route) resolves to
    transportMode rail in the run's own schedule. Without output_legs (all v1 runs) the
    proxy "modes contains pt" is used ONLY when the schedule exists and is rail-only
    (then every pt leg is rail). A missing schedule or one with other modes -> no rail
    rows but a `meta/rail_feed_not_derivable` row naming the reason (never silent, never
    a bus-contaminated share)."""
    def not_derivable(reason):
        return [row("meta", "rail_feed_not_derivable", 1, "flag",
                    reason + " - rail_trips_* omitted rather than counting bus trips as rail")]

    if not schedule_file.exists():
        return not_derivable("output_transitSchedule.xml.gz schedule missing, pt legs "
                             "cannot be resolved to a transport mode")
    route_mode = _route_modes(schedule_file)
    unresolved = 0
    if legs_file.exists():
        legs = pd.read_csv(legs_file, sep=";")
        need = {"mode", "trip_id", "transit_line", "transit_route"}
        if not need <= set(legs.columns):
            return not_derivable("output_legs lacks column(s) "
                                 + ",".join(sorted(need - set(legs.columns))))
        pt = legs[legs["mode"] == "pt"]
        modes = [route_mode.get((l, r)) for l, r in zip(pt["transit_line"], pt["transit_route"])]
        unresolved = sum(m is None for m in modes)
        rail_ids = set(pt.loc[[m == "rail" for m in modes], "trip_id"])
        drt_ids = set(legs.loc[legs["mode"] == "drt", "trip_id"])
        total = len(rail_ids)
        fed = len(rail_ids & drt_ids)
        src = "output_legs + transitSchedule"
    else:
        if set(route_mode.values()) != {"rail"}:
            return not_derivable("no output_legs and the schedule carries non-rail routes")
        rail = trips[trips["modes"].str.contains("pt", na=False)]
        total = len(rail)
        fed = int(rail["modes"].str.contains("drt", na=False).sum())
        src = "output_trips (pt proxy, rail-only schedule)"
    if unresolved:
        src += "; %d pt legs not in schedule (not counted as rail)" % unresolved
    return [
        row("channel", "rail_trips_total", total, "trips", src),
        row("channel", "rail_trips_drt_fed", fed, "trips", src),
        row("channel", "rail_trips_drt_fed_share", (fed / total) if total else float("nan"),
            "share", src),
    ]


_RESIDUAL_SRC = ("drt_homing_residual.csv (lausitz-v2 B6b): per vehicle the network path from its "
                 "ACTUAL position at the simulation end to its own depot link, free flow + vehicle max "
                 "speed (a lower bound under congestion); driving still owed after the sim end. km = "
                 "links not yet entered (the current link is already in drt_vehicle_stats via its "
                 "link-enter event), s = rest of the current link + further links")


def _homing_residual_rows(run_dir, drt_vehicle_km):
    """`homing_residual_km` / `homing_residual_hours` and `drt_vehicle_km_incl_homing_residual`.

    `drt_vehicle_km` itself stays MATSim's authoritative CSV value (MODULAR_NOT_CORRECTED: a
    self-computed number does not replace it); the companion row adds the residual. The residual
    hours are already inside drt_drive_hours_total / drt_tour_hours_total (drt_service_time).
    A v1 run has no file: `homing_residual_km` is nan with source "nicht verfuegbar" -- never 0,
    which would read as "every vehicle was home"."""
    res = drt_service_time.read_homing_residual(run_dir)
    if res is None:
        return [row("system", "homing_residual_km", float("nan"), "km",
                    drt_service_time.NOT_AVAILABLE + ": no " + drt_service_time.HOMING_RESIDUAL_FILE
                    + " in the run directory (v1 run, written since lausitz-v2 B6b)")]
    km = sum(r["km"] for r in res.values())
    return [
        row("system", "homing_residual_km", km, "km", _RESIDUAL_SRC),
        row("system", "homing_residual_hours", sum(r["s"] for r in res.values()) / 3600.0, "h",
            _RESIDUAL_SRC + " [included in drt_drive_hours_total and drt_tour_hours_total]"),
        row("system", "drt_vehicle_km_incl_homing_residual", drt_vehicle_km + km, "km",
            "drt_vehicle_stats totalDistance of the FINAL iteration (last row, one basis with "
            "the residual) + homing_residual_km (links not yet entered at the sim end, free "
            "flow: a lower bound under congestion)"),
    ]


def _plateau_window_rows(win, first, last):
    """`meta/plateau_window` whenever the window used deviates from the requested one (review
    M3): no plateau (run ends before `first`), a partial window, a run continuing after
    `last`, gaps inside the window, duplicate iteration rows. Value = iterations averaged."""
    if win is None:
        return []
    why = win.deviations()
    if not why:
        return []
    r = row("meta", "plateau_window", win.n, "iterations",
            "requested plateau window %d-%d: " % (first, last) + "; ".join(why))
    return [coverage.mark(r, win)]


#: Source of a final-iteration twin (review I1): the last row of the plateau statistic.
_TWIN_SRC = ("%s, last row = final iteration (twin of the plateau mean; the basis of the cost "
             "model and of like-for-like comparisons with final-iteration values)")


def _customer_twins(last):
    """Final-iteration twins of the drt_customer_stats KPIs the cost model and the comparison
    headline need (review I1/I3). Only emitted when the canonical rows are plateau means."""
    rides, rej = coverage.number(last["rides"]), coverage.number(last["rejections"])
    src = _TWIN_SRC % "drt_customer_stats"
    return [
        row("passenger", "drt_rides_final_iteration", rides, "trips", src),
        row("passenger", "drt_rejections_final_iteration", rej, "requests", src),
        row("passenger", "drt_rejection_rate_final_iteration", rej / max(1, rides + rej),
            "share", src + "; all rejections incl. outside_drt_service_window"),
        row("passenger", "wait_mean_final_iteration", float(last["wait_average"]), "s", src),
        row("passenger", "wait_median_final_iteration", float(last["wait_median"]), "s", src),
    ]


def extract(run_dir, prefix, fleet_file=None, recon=None, modular=False,
            revenue_source=None, plateau_first=coverage.PLATEAU_FIRST,
            plateau_last=coverage.PLATEAU_LAST):
    """`revenue_source`: None -> no fare-revenue rows (direct callers that
    do not deal with events); else the kwargs of revenue.revenue_rows
    (money_cache, and for a missing money stream `missing` + `note`), so
    the revenue KPIs are either measured from personMoney or nan with a
    meta row saying why -- never 0 for "not looked at" (audit KPI-04).

    The three per-iteration DRT statistics (customer, vehicle, sharing) are read as the
    plateau mean over iterations `plateau_first`..`plateau_last` (Lausitz v2 C10a; before
    that: the last row). A run that does not reach the window keeps its last row and gets
    `meta/plateau_window`."""
    run_dir = Path(run_dir)

    def p(suffix):
        return run_dir / (prefix + suffix)

    def plateau(*rs):
        return [coverage.mark(r, win) for r in rs]

    rows = []

    cs_df = pd.read_csv(p(".drt_customer_stats_drt.csv"), sep=";")
    cs, win = coverage.plateau_mean(cs_df, plateau_first, plateau_last)
    cs_win = win
    rows += _plateau_window_rows(win, plateau_first, plateau_last)
    averaged = win is not None and win.reached and win.n > 1
    rides, rejections = coverage.number(cs["rides"]), coverage.number(cs["rejections"])
    rows += plateau(
        row("passenger", "drt_rides", rides, "trips", "drt_customer_stats"),
        row("passenger", "drt_rejections", rejections, "requests", "drt_customer_stats"),
        row("passenger", "drt_rejection_rate",
            rejections / max(1, rides + rejections), "share", _REJECTION_RATE_SRC),
        row("passenger", "wait_mean", float(cs["wait_average"]), "s", "drt_customer_stats"),
        row("passenger", "wait_median", float(cs["wait_median"]), "s",
            "drt_customer_stats" + (_MEAN_OF % "medians" if averaged else "")),
        row("passenger", "wait_p95", float(cs["wait_p95"]), "s",
            "drt_customer_stats" + (_MEAN_OF % "p95" if averaged else "")),
        row("passenger", "wait_below_10min",
            float(cs["percentage_WT_below_10"]) / 100.0, "share", "drt_customer_stats"),
        row("passenger", "wait_below_15min",
            float(cs["percentage_WT_below_15"]) / 100.0, "share", "drt_customer_stats"),
        row("passenger", "in_vehicle_time_mean",
            float(cs["inVehicleTravelTime_mean"]), "s", "drt_customer_stats"),
        row("passenger", "detour_factor",
            float(cs["distance_m_mean"]) / float(cs["directDistance_m_mean"]),
            "ratio", _DETOUR_SRC),
    )
    if "rides_pax" in cs.index:
        rows += plateau(row("passenger", "drt_passengers", coverage.number(cs["rides_pax"]),
                            "pax", "drt_customer_stats"))
    if "distance_m_mean" in cs.index:
        rows += plateau(row("passenger", "drt_trip_distance_mean",
                            float(cs["distance_m_mean"]) / 1000.0,
                            "km", "drt_customer_stats"))
    if win is not None and win.reached:
        rows += _customer_twins(coverage.final_row(cs_df))
    rows += _window_rejection_rows(run_dir, prefix, rides, rejections, cs_win, plateau_first,
                                   plateau_last)

    vs_df = pd.read_csv(p(".drt_vehicle_stats_drt.csv"), sep=";")
    vs, win = coverage.plateau_mean(vs_df, plateau_first, plateau_last)
    rows += plateau(
        row("system", "drt_vehicles", coverage.number(vs["vehicles"]), "vehicles",
            "drt_vehicle_stats"),
        row("system", "drt_vehicle_km", float(vs["totalDistance"]) / 1000.0, "km", "drt_vehicle_stats"),
        row("system", "drt_empty_ratio", float(vs["emptyRatio"]), "share", "drt_vehicle_stats"),
        row("passenger", "drt_passenger_km",
            float(vs["totalPassengerDistanceTraveled"]) / 1000.0, "km", "drt_vehicle_stats"),
        row("system", "drt_dp_over_dt", float(vs["d_p/d_t"]), "ratio", "drt_vehicle_stats"),
    )
    km_final = float(vs["totalDistance"]) / 1000.0
    if win is not None and win.reached:
        vs_last = coverage.final_row(vs_df)
        km_final = float(vs_last["totalDistance"]) / 1000.0
        rows += [
            row("system", "drt_vehicles_final_iteration", coverage.number(vs_last["vehicles"]),
                "vehicles", _TWIN_SRC % "drt_vehicle_stats"),
            row("system", "drt_vehicle_km_final_iteration", km_final, "km",
                _TWIN_SRC % "drt_vehicle_stats totalDistance"),
        ]
    rows += _homing_residual_rows(run_dir, km_final)

    sh, win = coverage.plateau_mean(pd.read_csv(p(".drt_sharing_metrics_drt.csv"), sep=";"),
                                    plateau_first, plateau_last)
    rows += plateau(
        row("passenger", "pooling_rate", float(sh["poolingRate"]), "share", "drt_sharing_metrics"),
        row("passenger", "sharing_factor", float(sh["sharingFactor"]), "ratio", "drt_sharing_metrics"),
    )

    trips = pd.read_csv(p(".output_trips.csv.gz"), sep=";")
    rows += _modal_share_rows(trips, p(".modestats.csv"), plateau_first, plateau_last)
    rows += _planned_mode_share_rows(p(".modestats.csv"), plateau_first, plateau_last)
    rows += _walk_fallback_rows(run_dir, prefix, trips)

    drt_trips = trips[trips["modes"].str.contains("drt", na=False)]
    feeder = drt_trips["modes"].str.contains("pt", na=False)
    rows += [
        row("channel", "drt_feeder_trips", int(feeder.sum()), "trips", "output_trips"),
        row("channel", "drt_feeder_share",
            float(feeder.mean()) if len(drt_trips) else 0.0, "share", "computed"),
    ]
    rows += _rail_feed_rows(trips, p(".output_legs.csv.gz"), p(".output_transitSchedule.xml.gz"))

    # Review C1: independent of whether the event path ran at all -- the
    # contamination is a fact about which CSVs this RUN wrote (a
    # modular_tour_stats.csv means the same passenger vehicles ran freight
    # excursions), not about whether THIS build happened to reconstruct events.
    if modular:
        rows += _modular_marker_rows()

    # Same discipline as the marker above, for the same reason (backlog parking P1):
    # whether this run's DVRP fleet file can be read is a fact about the RUN's INPUTS,
    # not about whether THIS build reconstructed events. The flag used to live inside
    # the `recon is not None` branch below, so a --no-events build -- or a run whose
    # output_events.xml.gz was never cached -- published the capacity/shift KPIs'
    # absence with nothing in kpis_long.csv saying why.
    rows += _fleet_file_rows(fleet_file)

    if revenue_source is not None:
        rows += revenue.revenue_rows(**revenue_source)

    if recon is not None:
        fl = recon["fleet"]
        seg_t = fl["seg_time"]
        tot_t = sum(seg_t.values())
        mean_pax_aboard = (sum(lv * s for lv, s in seg_t.items()) / tot_t) if tot_t else 0.0
        rows += [
            row("system", "service_ratio_active", fl["ratio_active"], "share", "events"),
            row("passenger", "mean_pax_aboard", mean_pax_aboard, "pax", "events"),
        ]
        # Shift- and capacity-denominated KPIs exist ONLY when the DVRP fleet file was
        # actually found. drt_service_time no longer substitutes a default seat count or
        # the sim horizon for a missing shift window, so an absent fleet file drops these
        # KPIs instead of silently publishing a wrong denominator; `meta/fleet_file_missing`
        # (emitted above, outside this branch) is what makes that omission visible in
        # kpis_long.csv rather than in stdout only.
        if "ratio_shift" in fl:
            rows.append(row("system", "service_ratio_shift", fl["ratio_shift"], "share", "events"))
            rows.append(row("system", "fleet_shift_hours",
                             fl["sum_shift_s"] / 3600.0, "h", "events/fleet file"))
        if fl.get("capacity"):
            # Also the KPI maps.py looks for when colouring occupancy -- without it that
            # lookup silently fell back to a hardcoded 8 seats.
            rows.append(row("system", "drt_vehicle_capacity", int(fl["capacity"]),
                             "seats", "fleet file"))
            rows.append(row("system", "fleet_utilisation_by_time",
                             fl["util_by_time"], "share", "events"))
            rows.append(row("system", "fleet_utilisation_by_trips",
                             fl["util_by_trips"], "share", "events"))
        if "tour_s" in fl:
            rows.append(row("system", "drt_tour_hours_total",
                             fl["tour_s"] / 3600.0, "h", "events"))
        if "drive_s" in fl:
            rows.append(row("system", "drt_drive_hours_total",
                             fl["drive_s"] / 3600.0, "h", "events"))
        if "waiting_s" in fl:
            rows.append(row("system", "drt_wait_hours_total",
                             fl["waiting_s"] / 3600.0, "h", "events"))
        if "stop_s" in fl:
            rows.append(row("system", "drt_service_hours_total",
                             fl["stop_s"] / 3600.0, "h", "events"))
        rows += _modular_rows(fl)
        if modular:
            rows += _modular_pax_rows(fl, mean_pax_aboard)
    return rows


def _modular_marker_rows():
    """meta/modular_contaminated_kpis + meta/modular_secondary_contaminated.

    Review C1: gated on the `modular` CSV-path flag alone (see `extract`'s call
    site), never on anything inside `fl` -- a run's vehicle-side contamination
    does not depend on whether this particular build reconstructed events.
    """
    return [
        row("meta", MODULAR_CONTAMINATION_KPI,
            len(MODULAR_UNCORRECTABLE) + len(MODULAR_FREIGHT_IN_WINDOW), "kpis",
            _MARKER_SOURCE),
        row("meta", "modular_secondary_contaminated",
            len(MODULAR_SECONDARY_CONTAMINATED), "kpis",
            "kpi_distributions.csv (drt_tour_duration, occ_time, occ_segments, occ_km,"
            " drt_tour_distance) and kpi_vehicles.csv (active_h, ratio_active) and the"
            " occupancy map (map.occupancy_colors) carry no provenance channel for 1d"
            " freight contamination; see METHODS-LOG 2.14"),
    ]


#: The KPIs that exist only when the DVRP fleet file could be read. Named in the
#: `meta/fleet_file_missing` row's source text so a reader holding only the CSV can
#: tell WHICH numbers went missing, instead of having to notice their absence.
_FLEET_FILE_DENOMINATED = (
    "drt_vehicle_capacity",
    "fleet_utilisation_by_time",
    "fleet_utilisation_by_trips",
    "service_ratio_shift",
    "fleet_shift_hours",
)


def _fleet_file_rows(fleet_file):
    """`meta/fleet_file_missing`, decided WITHOUT the event reconstruction.

    Backlog parking P1: this used to sit inside `extract`'s `recon is not None`
    branch, which made the flag unreachable on exactly the builds that need it most
    -- a `--no-events` build omits every capacity/shift KPI anyway, so with the flag
    gone too there was nothing in `kpis_long.csv` separating "this run had no fleet
    file" from "this build simply did not reconstruct events". Same class of defect as
    review C1 (the modular marker), same fix: gate on an input the caller already
    holds, not on whether the event path happened to run.

    Predicate: `bool(read_shift_windows(...))` -- deliberately drt_service_time's OWN
    `fleet_file_known` definition rather than a re-implementation, and deliberately not
    a plain `os.path.exists`, which would miss the "file present but no parseable
    t_0/t_1 attributes" case. It reads the same path `build_kpis` hands
    `drt_service_time.reconstruct`, so the recon-free verdict and `fl["fleet_file_known"]`
    cannot disagree; the fleet XML is a few hundred vehicles, i.e. free next to the
    ~95 MB event cache the reconstruction walks.
    """
    if drt_service_time.read_shift_windows(str(fleet_file) if fleet_file else None):
        return []
    return [row("meta", "fleet_file_missing", 1, "flag",
                "DVRP fleet file not found or without readable shift windows - "
                + ", ".join(_FLEET_FILE_DENOMINATED)
                + " omitted rather than computed against a guessed seat count or the"
                  " sim horizon")]


def _modular_rows(fl):
    """The 1d freight time component rows.

    Emitted ONLY when the reconstruction actually observed freight activity, so a
    baseline / Shared-Use / LMD run's kpis_long.csv keeps exactly the KPI names it
    had before -- the same discipline `meta/fleet_file_missing` and
    `meta/parcel_contaminated_kpis` follow. These are event-derived FACTS (not
    gated on the `modular` CSV-path flag the way the marker and the `*_pax`
    correction rows are): a modular_tour_stats.csv could in principle exist
    without any freight excursion having actually run.

    The four component rows exist so the fleet's freight workload is VISIBLE
    rather than merely no longer misfiled: `drt_drive_hours_total` and
    `drt_service_hours_total` are passenger-only now, and without these the
    difference between them and the tour span would just be an unexplained gap.
    They are also the `drt_freight_hours_total` that `_modular_pax_rows` below
    subtracts/rescales against.

    A fifth, CONDITIONAL row (review I7) rides along: `meta/modular_open_freight_windows`,
    emitted only when `drt_service_time.reconstruct` found at least one excursion window
    still open at +inf (a DISPATCHED with no matching COMPLETED). That count should equal
    `tours_dispatched_incomplete` from modular_tour_stats.csv; a mismatch means a modularTour
    mark was lost or reordered between Java and here, which would otherwise silently turn the
    rest of that vehicle's day into unflagged freight.
    """
    if not fl.get("modular_freight_seen"):
        return []
    rows = [
        row("system", "drt_freight_drive_hours_total",
            fl["freight_drive_s"] / 3600.0, "h", "events(MODULAR_FREIGHT_DRIVE)"),
        row("system", "drt_freight_dwell_hours_total",
            fl["freight_stop_s"] / 3600.0, "h", "events(MODULAR_FREIGHT_STOP)"),
        # The capsule swaps. Event-derived and therefore INDEPENDENT of the Java
        # handler's `retooling_hours` (= swaps_completed x 420 s), which is a
        # derivation, not a measurement -- the two agreeing is a real cross-check.
        row("system", "drt_retooling_hours_total",
            fl["retooling_s"] / 3600.0, "h", "events(STOP inside a freight window)"),
        row("system", "drt_freight_hours_total",
            fl["freight_s"] / 3600.0, "h", "events(freight drive + dwell + retooling)"),
    ]
    # Review I7: an unbalanced modularTour mark (a DISPATCHED with no matching COMPLETED)
    # otherwise turns a vehicle's remainder-of-day into freight with no diagnostic anywhere
    # in kpis_long.csv -- this is the only place that count becomes visible. Emitted only
    # when > 0 (same discipline as every other meta row here): a baseline/Shared-Use/LMD run,
    # or a 1d run where every excursion closed cleanly, keeps exactly the rows it had before.
    open_windows = fl.get("open_freight_windows", 0)
    if open_windows > 0:
        rows.append(row(
            "meta", "modular_open_freight_windows", open_windows, "windows",
            "expected == tours_dispatched_incomplete from modular_tour_stats.csv;"
            " mismatch means lost/reordered modularTour marks"))
    return rows


def _modular_pax_rows(fl, mean_pax_aboard):
    """The `*_pax` companion rows: review I2's actual correction recipe for the
    four MODULAR_FREIGHT_IN_WINDOW KPIs that CAN be recovered by hand
    (`fleet_utilisation_by_trips` cannot -- it lives in MODULAR_UNCORRECTABLE
    instead). Only when `modular=True` AND the event path ran (the caller only
    invokes this from inside the `recon is not None` branch).

    `drt_tour_hours_total_pax` is a plain subtraction, emitted whenever there is
    freight time to subtract. The other three are RATIOS whose denominator is
    the active window, so removing the freight window means RESCALING by
    tour_h / (tour_h - freight_h) -- valid only because an excursion is
    occupancy-0 throughout (D2's passenger lockout), so none of the freight
    window's time was ever counted as passenger-carrying to begin with. Guard:
    the three rescaled rows are omitted (not clamped) when tour_h does not
    exceed freight_h -- a fleet whose freight hours meet or exceed its active
    span cannot be rescaled into a meaningful ratio.
    """
    if "tour_s" not in fl:
        return []
    freight_h = fl.get("freight_s", 0.0) / 3600.0
    if freight_h <= 0:
        return []
    tour_h = fl["tour_s"] / 3600.0

    rows = [row("system", "drt_tour_hours_total_pax", tour_h - freight_h, "h",
                 "events(corrected: freight window removed)")]

    if tour_h <= freight_h:
        return rows

    rescale = tour_h / (tour_h - freight_h)
    rows.append(row("system", "service_ratio_active_pax",
                     fl["ratio_active"] * rescale, "share",
                     "events(corrected: freight window removed)"))
    if fl.get("capacity"):
        rows.append(row("system", "fleet_utilisation_by_time_pax",
                         fl["util_by_time"] * rescale, "share",
                         "events(corrected: freight window removed)"))
    rows.append(row("passenger", "mean_pax_aboard_pax",
                     mean_pax_aboard * rescale, "pax",
                     "events(corrected: freight window removed)"))
    return rows
