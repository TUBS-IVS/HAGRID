# -*- coding: utf-8 -*-
"""Build the canonical KPI CSVs (+ dashboard, Task 9) for ONE run directory.

Usage (from analysis/lausitz/kpi/):
    python -u build_kpis.py --run-dir ../../../hagrid/simulation/hagrid-matsim-output/DRT_BASELINE_13052025_married120_iter150_jsprit100
"""
import argparse
import sys
from pathlib import Path

import coverage
import economics
import extract_drt
import extract_freight
import extract_modular
import extract_shareduse
import freight_events
import kpi_writer
import pax_only
import revenue
import ride_cap
import service_peak
import timeseries
from common import row as common_row
from events_cache import STREAMS, CacheStreams, ensure_streams, has_any_cache
from parse_checks import MissingColumnError
from run_meta import load_run_meta
import run_paths

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "drt-headline"))
import drt_service_time  # noqa: E402

# 1c/1d register their scenario-specific extractors here:
# each entry: (predicate(run_dir, meta) -> bool,
#              extract(run_dir, prefix, streams=CacheStreams) -> rows)
EXTRACTORS = []
EXTRACTORS.append((extract_shareduse.has_shareduse_stats, extract_shareduse.extract))
EXTRACTORS.append((extract_modular.has_modular_stats, extract_modular.extract))


def _default_fleet_file(run_dir, meta):
    # hagrid-output/<run_id>/<run_id>_drt_fleet.xml.gz -- located via run_metadata.json, else the
    # <module-root> sibling convention (run_paths; the explicit --fleet-file is handled by build())
    cand = run_paths.hagrid_output_dir(run_dir, meta.run_id) / (meta.run_id + "_drt_fleet.xml.gz")
    return cand if cand.exists() else None


def _served_quantities(rows, run_dir, meta):
    """`n_pax`/`n_parcels` kwargs for the emissions extractor's 1c allocation
    rows -- or {} when the run is not a Shared-Use run.

    The extractor cannot know these: it sees vehicle paths, not demand. The
    denominators are the CANONICAL rows, i.e. read AFTER
    pax_only.apply_overrides, so `drt_rides` is the pax-only count on a 1c run
    and not the parcel-contaminated aggregate (pax_only module docstring).
    `parcels_delivered` is the parcel_counts row (Task A13, EMI-05: emissions
    per parcel divide by DELIVERED parcels, the same number in every arm); a
    run without it (no events) gets no per-parcel intensity, never one on
    another basis.

    Gated on has_shareduse_stats because mass allocation only applies where
    parcels ride as persons; the extractor repeats that check on the data
    itself (no parcel kg*km -> no row), so a wrong caller cannot publish a
    0 % parcel share on a 1d run.
    """
    if not extract_shareduse.has_shareduse_stats(run_dir, meta):
        return {}
    by_name = {r["kpi_name"]: r["value"] for r in rows}
    return {"n_pax": by_name.get("drt_rides"),
            "n_parcels": by_name.get("parcels_delivered"),
            # the capacity-slot share counts parcels that took a SLOT in a vehicle:
            # the DRT-borne ones, not the walked ones (Task A13 fix round 1) -- every
            # dropped-off one, in or after its window (final review)
            "n_parcels_aboard": by_name.get("parcels_drt_borne")}


#: Outputs a build writes only when their input exists. Removed up front, so
#: whatever is in `out` afterwards comes from THIS build: a rebuild with less
#: input (--no-events after a full build, a failed provider parse) used to keep
#: the previous build's file, and render.load_run_data showed it next to the
#: fresh headline KPIs (review 2026-10-02 #6).
CONDITIONAL_OUTPUTS = ("kpis_provider.csv", "kpi_vehicles.csv",
                       "kpi_emissions_vehicles.csv", "map_data.json",
                       service_peak.PROFILE_FILE, "kpi_modular_tours.csv",
                       "kpi_insertions.csv")


#: drt_service_time's sim-end sources that come from the run itself; the others are fallbacks.
_SIM_END_FROM_RUN = ("run_metadata", "argument")


def _recon_meta_rows(recon):
    """Meta rows for the fallbacks drt_service_time.reconstruct otherwise reports on
    stdout only (final review): every RELOCATE booked as REBALANCE because no homing start
    is known, a sim end taken from the events instead of run_metadata.json, and tasks
    still open at the sim end that were closed there."""
    if recon is None:
        return []
    f = recon.get("fleet", {})
    out = []
    relocate_s = (f.get("rebalance_s") or 0.0) + (f.get("homing_s") or 0.0)
    if f.get("homing_start_s") is None and relocate_s > 0:
        out.append(common_row(
            "meta", "homing_split_unavailable", 1, "flag",
            "no homing_start_s (run_metadata.json): all " + str(round(relocate_s))
            + " s of RELOCATE booked as rebalancing, homing 0"))
    src = f.get("sim_end_source")
    if src is not None and src not in _SIM_END_FROM_RUN:
        out.append(common_row(
            "meta", "sim_end_source", 1, "flag",
            str(src) + " -- no sim_end_s in run_metadata.json, the sim end (horizon, "
            "closing time of open tasks) is a fallback"))
    if (f.get("open_tasks_closed") or 0) > 0:
        out.append(common_row(
            "meta", "open_tasks_closed", int(f["open_tasks_closed"]), "count",
            "DRT tasks still open at the sim end, closed there (sim end from "
            + str(src) + ")"))
    return out


#: run_metadata keys of the background traffic (lausitz-v2 C3): the C2 output directory and
#: the identity of what the run loaded from it. All null when off; absent on older metadata.
_BG_KEYS = ("background_traffic", "background_traffic_nce_sha256",
            "background_traffic_bg_version")

#: Boolean v2 switches that run_metadata carries on a DRT run (final review N1): each
#: becomes a 1/0 meta row so that an on/off board pair shows which switch differs.
_SWITCH_KEYS = (
    ("fix_freeze_links", "QSim freeze-link fix (fixFreezeLinks, C10b)"),
    ("rebalancing_depot_zones", "rebalancing zones for depots outside the area "
                                "(rebalancingDepotZones, B8b)"),
    ("drt_enforce_ride_cap", "ride-time cap for scheduled passengers (drtEnforceRideCap, DC)"),
)


def fleet_km_totals(rows):
    """(van km, DRT fleet km of the final iteration) from the KPI rows built so far, None each
    when the run has none -- the two totals service_peak.km_rows needs for the freight share.

    The DRT km must be the final iteration, like the event km they scale: the twin
    `drt_vehicle_km_final_iteration` on a run with a plateau window, `drt_vehicle_km` itself
    on a run that never reached the window (a smoke, a 150-iteration run), where that row IS
    the final iteration. A plateau mean without a twin (an old CSV) is not taken."""
    by_name = {r["kpi_name"]: r for r in rows}
    vans = by_name.get("freight_vehicle_km")
    twin = by_name.get("drt_vehicle_km_final_iteration")
    plain = by_name.get("drt_vehicle_km")
    if twin is not None:
        drt = twin["value"]
    elif plain is not None and plain.get(coverage.COVERAGE_KEY) == coverage.FINAL_ITERATION:
        drt = plain["value"]
    else:
        drt = None
    return (None if vans is None else vans["value"]), drt


def _run_provenance_rows(meta):
    """Meta rows from run_metadata.json that label the whole run (C10a):

    * `drt_off_control` -- the drtOff control run (C9): a DRT_BASELINE run without DRT,
      fleet 0. Its DRT KPIs do not exist (n/a), they are not 0.
    * `background_traffic` -- 1 on / 0 off, with the data dir and its manifest identity
      (NCE SHA-256, bg_version) in the source. Only when the metadata carries the key: a
      run written before C3 cannot say either way, so it gets no row rather than a 0.
    * `fix_freeze_links`, `rebalancing_depot_zones`, `drt_enforce_ride_cap` -- 1 on / 0 off
      (final review N1); no row when the key is null (non-DRT run) or absent (older run).
    * `parcel_submit_order_sweep` (1c with parcel agents) and `drt_path_search_sparse` (DRT
      fleet) -- 1 / 0 from the string keys; no row when null or absent."""
    out = []
    if meta.drt_off:
        out.append(common_row(
            "meta", "drt_off_control", 1, "flag",
            "no-DRT control run (run_metadata drt_off=true, fleet_size "
            + str(meta.fleet_size) + "): no DRT mode, no DRT KPIs -- every DRT KPI is n/a, "
            "not 0; the scenario column stays DRT_BASELINE"))
    raw = meta.raw or {}
    if "background_traffic" in raw:
        on = bool(raw.get("background_traffic"))
        src = ("background traffic ON (residual flow capacities): dir=" + str(raw.get(_BG_KEYS[0]))
               + " | nce_sha256=" + str(raw.get(_BG_KEYS[1]))
               + " | bg_version=" + str(raw.get(_BG_KEYS[2]))) if on else \
            "background traffic OFF (run_metadata background_traffic=null)"
        out.append(common_row("meta", "background_traffic", 1 if on else 0, "flag", src))
    for key, what in _SWITCH_KEYS:
        # true/false on a DRT run; null (non-DRT run) or absent (metadata older than the
        # switch) gives no row: such a run cannot say either way, so it gets no 0
        if raw.get(key) is not None:
            on = bool(raw.get(key))
            out.append(common_row(
                "meta", key, 1 if on else 0, "flag",
                what + (" ON" if on else " OFF") + " (run_metadata " + key + "="
                + ("true" if on else "false") + ")"))
    # 1d: the duration rule the capsule tours were planned under. With folding
    # (tourFoldCeilingS > 0) max_tour_duration_s is the target and the ceiling the hard limit.
    if getattr(meta, "scenario", None) == "DRT_MODULAR" and raw.get("max_tour_duration_s") is not None:
        out.append(common_row(
            "meta", "tour_duration_target_s", raw["max_tour_duration_s"], "s",
            "planned duration of a capsule tour (jsprit): the hard limit, or the target when "
            "tours are folded (run_metadata max_tour_duration_s)"))
        if raw.get("tour_fold_ceiling_s") is not None:
            out.append(common_row(
                "meta", "tour_fold_ceiling_s", raw["tour_fold_ceiling_s"], "s",
                "tour folding (tourFoldCeilingS): hard limit of a folded plan, 0 = folding off; "
                "budget per saved tour " + str(raw.get("tour_fold_budget_s")) + " s "
                "(run_metadata tour_fold_ceiling_s, tour_fold_budget_s)"))
    # 1c: submit order of the parcel sub-loads (parcelSubmitOrder, METHODS-LOG 2.114). Written
    # for every scenario; a row only where it acts (drt_sharedUse with parcel agents)
    if (getattr(meta, "scenario", None) == "DRT_SHAREDUSE" and not raw.get("no_parcels")
            and raw.get("parcel_submit_order") is not None):
        sweep = raw["parcel_submit_order"] == "sweep"
        out.append(common_row(
            "meta", "parcel_submit_order_sweep", 1 if sweep else 0, "flag",
            "submit order of the 1c parcel sub-loads (parcelSubmitOrder): "
            + ("sweep = by angle around the depot" if sweep else "random = the state before the key")
            + " (run_metadata parcel_submit_order=" + str(raw["parcel_submit_order"]) + ")"))
    # Detour path search of the DRT insertion (METHODS-LOG 2.115): same results either way,
    # labelled for run-time comparisons; null without a DRT fleet, absent on older runs
    if raw.get("drt_path_search") is not None:
        sparse = raw["drt_path_search"] == "sparse"
        out.append(common_row(
            "meta", "drt_path_search_sparse", 1 if sparse else 0, "flag",
            "detour path search of the DRT insertion: "
            + ("sparse reset (default)" if sparse else "native MATSim (hagrid.drt.nativePathSearch=true)")
            + ", same results, different run time (run_metadata drt_path_search="
            + str(raw["drt_path_search"]) + ")"))
    if is_v1_model(meta):
        out.append(common_row(
            "meta", "model_v1", 1, "flag",
            "v1-Modell: Lausitz-Lauf vor dem v2-Update (run_metadata.json ohne code_commit); "
            "nicht ungekennzeichnet mit v2-Laeufen in eine Tabelle (METHODS-LOG 2.81)"))
    return out


def is_v1_model(meta):
    """A Lausitz run made with code before the Lausitz v2 update (C11). `code_commit`
    enters run_metadata.json with A4, so every run written by v2 code carries it; a v1 run
    (or the dir-name fallback, raw = {}) does not. Hannover runs are not Lausitz model runs."""
    return (str(meta.study_area).startswith("lausitz")
            and "code_commit" not in (meta.raw or {}))


def _nan_partial_totals(emis_rows):
    """Set every environment `total_*` row to nan in place."""
    for r in emis_rows:
        if r["kpi_group"] == "environment" and r["kpi_name"].startswith("total_"):
            r["value"] = float("nan")
            r["source"] = r["source"] + " [nan: drt event stream missing]"


def build(run_dir, no_events=False, fleet_file=None, out_dir=None,
          plateau_first=coverage.PLATEAU_FIRST, plateau_last=coverage.PLATEAU_LAST):
    """`plateau_first`/`plateau_last`: the plateau window of the per-iteration statistics
    (coverage.py; default 226-250, clipped to the iterations the run has)."""
    run_dir = Path(run_dir)
    meta = load_run_meta(run_dir)
    out = Path(out_dir) if out_dir else run_dir / "analysis"
    out.mkdir(parents=True, exist_ok=True)
    for name in CONDITIONAL_OUTPUTS:
        (out / name).unlink(missing_ok=True)

    # A drtOff control run (C9) has no DRT statistics; should a stray one exist it must still
    # not turn the control into a DRT board.
    is_drt = ((run_dir / (meta.prefix + ".drt_customer_stats_drt.csv")).exists()
              and not meta.drt_off)
    has_freight = (run_dir / "analysis" / "freight" / "TimeDistance_perCarrier.tsv").exists()

    # Event caches, one per stream (events_cache). A pruned run (events file
    # deleted, caches kept) is served from the caches it still has; a stream
    # it lacks is MISSING (None), never rebuilt from nothing -- the revenue
    # KPIs then say so instead of reading 0 (plan Review Focus 4).
    drt_cache = frt_cache = None
    stream_missing = {}   # stream -> reason, published as meta rows below
    # What parcel_counts (inside the freight extractors) reads: the streams resolved
    # here, or -- --no-events / nothing to read -- a stand-in with every stream
    # missing, so an extractor never builds caches behind the caller's back.
    no_stream = ("build with --no-events" if no_events
                 else "no events file and no event cache")
    parcel_streams = CacheStreams({n: None for n in STREAMS}, {n: no_stream for n in STREAMS})
    revenue_source = {"money_cache": None, "missing": revenue.MISSING_NO_EVENTS,
                      "note": "build without event caches (--no-events, or no "
                              "events file and no cache)"}
    events_file = run_dir / (meta.prefix + ".output_events.xml.gz")
    if not no_events and (events_file.exists() or has_any_cache(run_dir, meta.prefix)):
        streams = ensure_streams(run_dir, meta.prefix)
        parcel_streams = streams
        drt_cache, frt_cache = streams.paths["drt"], streams.paths["freight"]
        stream_missing = dict(streams.missing)
        if streams.paths["money"] is not None:
            revenue_source = {"money_cache": streams.paths["money"]}
        else:
            revenue_source = {"money_cache": None,
                              "missing": revenue.MISSING_OLD_CACHE,
                              "note": "money: " + streams.missing["money"]}

    fleet = Path(fleet_file) if fleet_file else _default_fleet_file(run_dir, meta)

    # Reconstruct once (~minutes over the ~95 MB DRT event cache) and share the result
    # with every consumer instead of each one re-scanning the events.
    recon = (drt_service_time.reconstruct(str(drt_cache), str(fleet) if fleet else None)
             if drt_cache else None)

    # Parse the freight events cache and the carriers XML (`pf`) once, up
    # front, so both the hourly series below and the provider/vehicles
    # blocks further down can reuse them instead of each re-parsing --
    # graceful degradation preserved: any freight XML problem here just
    # leaves pf None, which skips the hourly series and the provider block
    # below (extract_vehicles falls back to parsing pf itself internally).
    fev = freight_events.parse_freight_cache(frt_cache) if frt_cache is not None else None
    pf = None
    if has_freight:
        try:
            import extract_freight_provider as efp
            pf = efp.parse_run(run_dir, meta.prefix)
        except MissingColumnError:  # a broken input aborts, it is not an absent source
            raise
        except Exception as e:
            print("[build] freight provider parse skipped: " + str(e))  # ASCII only

    # Computed ONCE (review C1/I2/I3 fixwave): this is the CSV-path contamination
    # signal extract_drt needs to emit its marker/`*_pax` rows independent of
    # whether events were reconstructed for THIS build (drt_cache/recon can be
    # None on a --no-events build even though the run itself is a 1d Modular run).
    # A control arm (tours_dispatched == 0) is excluded: its vehicles never carried freight.
    # Unreadable counts (None) keep the marker -- the conservative side.
    modular = (extract_modular.has_modular_stats(run_dir, meta)
               and extract_modular.dispatched_tours(run_dir, meta) != 0)

    rows = _recon_meta_rows(recon) + _run_provenance_rows(meta)
    if is_drt:
        rows += extract_drt.extract(run_dir, meta.prefix, fleet_file=fleet, recon=recon,
                                     modular=modular, revenue_source=revenue_source,
                                     plateau_first=plateau_first, plateau_last=plateau_last)
    elif meta.drt_off:
        # the control run's modal split (L3 option "Baseline ohne DRT" compares it with the
        # native calibration); nothing else of extract_drt applies without DRT
        rows += extract_drt.modal_share_rows(run_dir, meta.prefix)
    if has_freight:
        rows += extract_freight.extract(run_dir, meta.prefix, pf=pf, streams=parcel_streams)
    for predicate, extract_fn in EXTRACTORS:
        if predicate(run_dir, meta):
            rows += extract_fn(run_dir, meta.prefix, streams=parcel_streams)
    # 1d: the tours of the last iteration, one by one (modular_tours). The totals above
    # come from modular_tour_stats.csv; these need the drt event stream.
    capsule_tours = []
    if drt_cache is not None and extract_modular.has_modular_stats(run_dir, meta):
        import modular_tours
        capsule_tours = modular_tours.read_tours(drt_cache)
        rows += modular_tours.kpi_rows(capsule_tours)
        day_hours = next((r["value"] for r in rows if r["kpi_name"] == "freight_vehicle_hours"),
                         None)
        rows += modular_tours.identity_rows(capsule_tours, day_hours)
    # Bedienspitze (spec 4.9, Task A16): 5-min service profile from the task
    # sequence + passenger ids. Needs the reconstruction; a DRT run without its
    # drt stream gets a meta row instead of a peak of 0. A freight-only run's
    # empty drt cache reconstructs to zero vehicles -> nothing to profile.
    if recon is not None and recon["per_veh"]:
        sp_df, sp_tot = service_peak.profile_and_totals(recon, drt_cache)
        service_peak.write_profile(sp_df, out)
        rows += service_peak.kpi_rows(sp_df, sp_tot)
        rows += service_peak.hours_rows(service_peak.hours_by_use(recon, drt_cache))
    elif is_drt:
        rows.append(common_row(
            "meta", "service_peak_missing", 1, "flag",
            "no DRT event reconstruction: " + (stream_missing.get("drt") or no_stream)))
    # Ride-time cap (task DC): passenger rides over their own maxRideDuration, at
    # scheduling and realized. No rows without the drt stream or without a capped ride.
    if is_drt and drt_cache is not None:
        rows += ride_cap.kpi_rows(drt_cache)

    # Coverage (C10a) is fixed HERE, before the renames below: `drt_rides_pax_only` (last
    # iteration's legs) becomes `drt_rides` on a Shared-Use run and must stay final_iteration.
    coverage.annotate(rows)

    # Promote the Shared-Use pax-only corrections to the canonical KPI names
    # BEFORE economics runs -- economics._get("drt_rides") must see the
    # pax-only ride count, not the parcel-contaminated one.
    pax_only.apply_overrides(rows)

    # Network-based DRT distributions (drt_tour_distance, occ_km): reconstruct
    # per-vehicle link paths + link geometry ONCE here so Task 6 (maps.py) and
    # the emissions extractor below can reuse the same veh_path/link_geo
    # objects without re-scanning the ~95 MB event cache.
    #
    # This block used to sit AFTER kpi_writer.write_long. It is pulled up
    # unchanged (Task 8) because the emissions rows depend on it and have to
    # reach kpis_long.csv -- rows appended after the writer exist in memory
    # only, which is the same failure mode that once hid the whole `modular`
    # group from the dashboard (render.table_groups docstring).
    import geometry
    veh_path = veh_path_ts = link_geo = None
    veh_km = occ_km_shares = None
    network = run_dir / (meta.prefix + ".output_network.xml.gz")
    # `drt_cache is not None` is NOT a DRT-only gate: events_cache.ensure_streams
    # builds every stream whenever the events file exists, so a DRT-less
    # freight/LMD run gets an EMPTY drt cache file (not None) and still enters
    # this block -- reconstruct yields ({}, set()) and link_geo is loaded from
    # `freight_used` alone, which is what maps.py needs for the LMD layers.
    # drt_cache is None for --no-events, for no events file and no cache, and
    # for a pruned run whose drt stream is missing or refused. Verified
    # 2026-07-28 (retracts a BACKLOG finding that claimed LMD maps render
    # empty here).
    if drt_cache is not None and network.exists():
        # DETAILED form (4-tuples incl. the pax/parcel split and the event
        # time): the emissions extractor needs both -- the 1d freight arm
        # intersects the path with MODULAR_FREIGHT_DRIVE windows, and the 1c
        # allocation needs parcels separated from passengers. One pass, then
        # projected for the legacy 2-tuple consumers (maps, veh_km, occ_km).
        veh_path_ts, used = geometry.reconstruct_drt_paths_detailed(drt_cache)
        veh_path = geometry.project_paths(veh_path_ts)
        freight_used = geometry.freight_used_links(fev) if fev is not None else set()
        link_geo = geometry.load_link_geometry(network, used | freight_used)
        veh_km = {}
        dist_by_occ = {}
        for v, path in veh_path.items():
            km = 0.0
            for lid, occ in path:
                lg = link_geo.get(lid)
                if lg is None:
                    continue
                km += lg.length_m / 1000.0
                dist_by_occ[occ] = dist_by_occ.get(occ, 0.0) + lg.length_m
            veh_km[v] = km
        tot = sum(dist_by_occ.values())
        occ_km_shares = {lv: dist_by_occ[lv] / tot for lv in dist_by_occ} if tot else {}
    elif drt_cache is not None:
        print("[build] network file absent -> drt_tour_distance/occ_km skipped")  # ASCII

    # Vehicle-km by use class (service_peak.km_by_use) and the freight
    # share of the fleet km (METHODS-LOG 2.100). Needs the task reconstruction and the
    # link lengths. Only the Baseline has a separate van fleet (freight_vehicle_km); in
    # 1c/1d the freight km are a class of the DRT fleet's own km.
    if (recon is not None and recon["per_veh"] and veh_path_ts is not None
            and link_geo is not None):
        lmd_km, drt_total_km = fleet_km_totals(rows)
        rows += service_peak.km_rows(
            service_peak.km_by_use(recon, drt_cache, veh_path_ts, link_geo),
            lmd_km=lmd_km, drt_total_km=drt_total_km)

    # Emissions (EMEP/EEA Tier-3, group "environment") -- pure post-processing,
    # both powertrain arms. Reuses recon + the detailed veh_path from above;
    # the conventional freight arm reads its own TSV.
    #
    # The catch-all must not turn a real defect into a quiet absence: an
    # unmapped vehicle type raises ValueError in segment_for_type(), and a bare
    # print would leave the run WITHOUT environment KPIs and no trace in the
    # CSV. So the failure is recorded as a meta row too -- provenance travels
    # with the KPIs, like run_meta_degraded (common.py docstring).
    #
    # The 1d freight windows come from the DRT cache, not the freight one: the
    # MODULAR_FREIGHT_DRIVE tasks are DVRP tasks on drt_* vehicles, so the
    # freight cache is 0 bytes on every 1d run. Wiring the freight cache here
    # cost one smoke run: freight_modular_* silently disappeared and its km
    # were booked as pax km, with no error anywhere (measured on m1d050:
    # drt_co2e_wtw 12708.7 instead of 12706.1 + 2.6 freight).
    import extract_emissions
    emis_detail = None
    try:
        emis_rows, emis_detail = extract_emissions.extract(
            run_dir, meta.prefix, recon=recon, veh_path=veh_path_ts,
            network_gz=network if network.exists() else None,
            drt_task_events=drt_cache,
            **_served_quantities(rows, run_dir, meta))
        if is_drt and "drt" in stream_missing:
            # Pruned run whose drt stream is missing/refused: the drt and
            # freight_modular arms cannot be built, so total_* would be the
            # sum of the remaining arms only -- reading LOW instead of
            # missing (fix round A14 #2). nan, with the reason.
            _nan_partial_totals(emis_rows)
            rows.append(common_row(
                "meta", "emissions_total_missing", 1, "flag",
                "total_* nan, not partial: DRT run without its drt event "
                "stream (" + stream_missing["drt"] + ")"))
        rows += emis_rows
    except MissingColumnError:  # a broken input aborts, it is not an absent source
        raise
    except Exception as e:
        note = type(e).__name__ + ": " + str(e)
        print("[build] emissions skipped: " + note)  # ASCII only
        rows.append(common_row("meta", "emissions_skipped", 1, "flag", note))

    # A stream the caches lack used to vanish with a print only: its event
    # KPIs were simply absent from kpis_long.csv (fix round A14 #2).
    # ONE row (final review): a row per stream repeated the kpi name, i.e. duplicate
    # columns in kpis_wide.csv. Value = number of missing streams; " | " joins the reasons
    # because a ";" would force CSV quoting in the ;-separated kpis_long.csv.
    if stream_missing:
        rows.append(common_row("meta", "event_stream_missing", len(stream_missing), "count",
                               " | ".join(name + ": " + stream_missing[name]
                                         for name in sorted(stream_missing))))

    if meta.meta_source != "run_metadata.json":
        # Degraded metadata changes which KPIs exist at all (no fleet_size ->
        # no economics rows), so it has to travel with the CSV, not just stdout.
        rows.append(common_row("meta", "run_meta_degraded", 1, "flag",
                               "dir-name parsing: " + meta.run_dir_name))
    # chi detour distribution (2026-08-10, METHODS-LOG 2.31). Silent no-op for every run
    # without the file (all non-1c runs, and 1c runs from before the instrumentation), so no
    # meta flag on the normal path; the try/except is for a file that exists but is corrupt,
    # which must not abort a whole build (same policy as the provider block below).
    chi_dist_rows = []
    try:
        import chi_detour
        chi_long, chi_dist_rows = chi_detour.extract(run_dir, meta.prefix)
        rows += chi_long
    except Exception as e:  # noqa: BLE001 - degrade, never abort
        note = type(e).__name__ + ": " + str(e)
        print("[build] chi detour skipped: " + note)  # ASCII only
        rows.append(common_row("meta", "chi_detour_skipped", 1, "flag", note))

    # 1c: what each accepted parcel insertion cost vehicle and passengers (accepted_insertions).
    # No file on runs from before the record and on every other arm; a file with a missing
    # column aborts (parse_checks), it is not an absent source.
    import accepted_insertions
    insertions = accepted_insertions.read(run_dir, meta.prefix)
    if insertions is not None and len(insertions):
        rows += accepted_insertions.kpi_rows(insertions)
        accepted_insertions.write(insertions, meta, out / accepted_insertions.OUT_FILE)

    # meta gates the cost model (Lausitz -> unified, Hannover -> legacy
    # placeholder); pf carries the LMD vehicle-type mix the van capital needs.
    rows += economics.extract(rows, fleet_size=meta.fleet_size, meta=meta, pf=pf)

    kpi_writer.write_long(rows, meta, out / "kpis_long.csv")
    kpi_writer.write_wide(rows, meta, out / "kpis_wide.csv")
    if emis_detail:
        extract_emissions.write_detail(emis_detail, meta,
                                       out / "kpi_emissions_vehicles.csv")
    ts = timeseries.extract(run_dir, meta.prefix, freight_cache=frt_cache)
    if drt_cache is not None:
        # 1c: parcel drop-offs per hour; no parcel persons -> no rows
        try:
            sizes = chi_detour.parcels_by_segment(run_dir, meta.prefix)
        except Exception:  # noqa: BLE001 - corrupt file, already flagged chi_detour_skipped
            sizes = {}
        ts += timeseries.parcel_deliveries(drt_cache, sizes)
    if fev is not None and pf is not None:
        ts += freight_events.hourly_series(fev, pf.carriers, pf.excluded)
    if capsule_tours:
        ts += modular_tours.hourly_series(capsule_tours)
        modular_tours.write(capsule_tours, meta, out / modular_tours.FILE)
    timeseries.write(ts, meta, out / "kpi_timeseries.csv")

    print("KPI CSVs written to " + str(out) + " (" + str(len(rows)) + " KPIs, "
          + str(len(ts)) + " timeseries points)")

    import extract_iterations, distributions
    it_rows = extract_iterations.extract(run_dir, meta.prefix)
    extract_iterations.write(it_rows, meta, out / "kpi_iterations.csv")

    dist_rows = distributions.extract(run_dir, meta.prefix, recon=recon,
                                       veh_km=veh_km, occ_km_shares=occ_km_shares)
    dist_rows += chi_dist_rows   # collected above, written through the same file
    distributions.write(dist_rows, meta, out / "kpi_distributions.csv")
    prov_rows = []
    if has_freight and pf is not None:
        try:
            prov_rows = efp.extract(run_dir, meta.prefix, pf=pf)
            efp.write(prov_rows, meta, out / "kpis_provider.csv")
        except MissingColumnError:  # a broken input aborts, it is not an absent source
            raise
        except Exception as e:
            print("[build] provider KPIs skipped: " + str(e))  # ASCII only
    print("v2 CSVs: iterations={} distributions={} provider={}".format(
        len(it_rows), len(dist_rows), len(prov_rows)))

    import extract_vehicles
    veh_rows = extract_vehicles.extract(run_dir, meta.prefix, recon=recon, pf=pf)
    if veh_rows:
        extract_vehicles.write(veh_rows, meta, out / "kpi_vehicles.csv")
    print("kpi_vehicles: {} rows".format(len(veh_rows)))

    # Plan D Task 8: build the Leaflet map layers ONLY when events were parsed
    # (maps need reconstructed DRT paths / freight events). --no-events (or a
    # run without an events file) leaves both caches None -> blocks stays None
    # -> render_run_page gets maps=None -> no vendored Leaflet bytes.
    import maps, render_maps
    blocks = None
    if not no_events and (drt_cache is not None or frt_cache is not None):
        # Usage-mode colouring needs to know which legs carried freight. 1c gets
        # that from occ_parcels in veh_path_ts for free; 1d leaves occ_parcels at
        # 0 and marks freight with MODULAR_FREIGHT_DRIVE task windows instead, so
        # only that arm pays for the extra cache scan.
        freight_wins = {}
        if drt_cache is not None and meta.scenario == "DRT_MODULAR":
            from extract_emissions import freight_windows
            freight_wins = freight_windows(drt_cache)

        md = maps.build_map_data(run_dir, meta.prefix, veh_path=veh_path,
                                 link_geo=link_geo, fev=fev,
                                 carriers=pf.carriers if pf is not None else None,
                                 excluded=pf.excluded if pf is not None else None,
                                 veh_path_ts=veh_path_ts, freight_wins=freight_wins,
                                 capsule_tours=capsule_tours)
        maps.write(md, out / "map_data.json")
        blocks = render_maps.build_blocks(md, uid="m0")

    import render
    from urllib.parse import quote
    data = render.load_run_data(out)
    # the run overview (build_overview.py) lies two levels above a board in <run>/analysis
    overview = ("../../kpi_overview.html#sel=" + quote(run_dir.name)
                if out.resolve() == (run_dir / "analysis").resolve() else None)
    html = render.render_run_page(data, title=meta.run_id, maps=blocks, overview_href=overview)
    (out / "kpi_dashboard.html").write_text(html, encoding="utf-8")
    print("dashboard: " + str(out / "kpi_dashboard.html"))
    return out


def main():
    ap = argparse.ArgumentParser(description="Canonical KPI CSVs for one HAGRID run")
    ap.add_argument("--run-dir", required=True)
    ap.add_argument("--no-events", action="store_true",
                    help="skip event-based KPIs (service time, freight stops/h)")
    ap.add_argument("--fleet-file", default=None)
    ap.add_argument("--out-dir", default=None)
    ap.add_argument("--plateau-first", type=int, default=coverage.PLATEAU_FIRST,
                    help="first iteration of the plateau mean (default %(default)s)")
    ap.add_argument("--plateau-last", type=int, default=coverage.PLATEAU_LAST,
                    help="last iteration of the plateau mean (default %(default)s)")
    a = ap.parse_args()
    build(a.run_dir, no_events=a.no_events, fleet_file=a.fleet_file, out_dir=a.out_dir,
          plateau_first=a.plateau_first, plateau_last=a.plateau_last)


if __name__ == "__main__":
    main()
