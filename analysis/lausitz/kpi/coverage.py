# -*- coding: utf-8 -*-
"""Which iterations a KPI value describes (Lausitz v2 Teilplan C, task C10a).

Every row of kpis_long.csv carries one of two coverage values:

* ``plateau`` -- the mean over the plateau window (default iterations 226-250). ONLY KPIs
  read from statistics MATSim or a HAGRID handler writes once PER ITERATION
  (drt_customer_stats, drt_vehicle_stats, drt_sharing_metrics, modestats,
  drt_service_window_stats, drt_stop_access_fallbacks) can be averaged that way.
* ``final_iteration`` -- everything else, as a diagnosis of the last iteration: every
  event-based KPI (the events are written for the last iteration only: revenues, service
  peak, vehicle-time reconstruction, emissions, parcel counts), every output file of the
  last iteration (output_trips/legs, carriers, final-iteration handler snapshots such as
  modular_tour_stats.csv and shareduse_channel_stats.csv) and the preprocessing provenance
  (iteration-invariant, so trivially the last iteration's value).

One basis per value (fix round 1, review I1): a value derived from other KPIs uses ONE
basis. Hours and energy exist only for the last iteration, so the cost model and
drt_vehicle_km_incl_homing_residual read the final-iteration TWINS of the plateau
statistics (`<name>_final_iteration`, the last row of the same CSV), never the plateau
means. The twins also give the comparison page a like-for-like basis.

The window actually used is the second column, ``coverage_window``: ``"a-b"`` for a
plateau row (the first and last iteration present in the file inside the requested
window), the final iteration number for a final_iteration row. A run that ends before the
window starts (smokes with maxIter=3, v1 runs with 150 iterations) has no plateau: its
per-iteration KPIs are the last row and are labelled ``final_iteration`` (review M2).
``meta/plateau_window`` flags every window that deviates from the requested one: no
plateau, a partial window, a run continuing after it, gaps inside it and duplicate
iteration rows (a resumed run appending to the CSVs; the last row per iteration is kept).

`COVERAGE` is the single KPI -> coverage table. `coverage_of` raises for a KPI it does not
know: the KPI suite checks every row of the fixture builds and every literal KPI name in
the extractor sources against it, so a new KPI without a mapping fails the tests.
"""
PLATEAU = "plateau"
FINAL_ITERATION = "final_iteration"
VALUES = (PLATEAU, FINAL_ITERATION)

#: Default plateau window (spec / plan C10: net numbers over iterations 226-250).
PLATEAU_FIRST = 226
PLATEAU_LAST = 250

#: Row keys an extractor may set to override the table (and to carry the window).
COVERAGE_KEY = "coverage"
WINDOW_KEY = "coverage_window"

_P, _F = PLATEAU, FINAL_ITERATION

COVERAGE = {
    # --- drt_customer_stats (per iteration) -------------------------------------------
    "drt_rides": _P, "drt_rejections": _P, "drt_rejection_rate": _P,
    "wait_mean": _P, "wait_median": _P, "wait_p95": _P,
    "wait_below_10min": _P, "wait_below_15min": _P, "in_vehicle_time_mean": _P,
    "detour_factor": _P, "drt_passengers": _P, "drt_trip_distance_mean": _P,
    # rejections split by the operating window (drt_service_window_stats, per iteration)
    "drt_rejections_outside_window": _P, "drt_rejections_excl_window": _P,
    "drt_rejection_rate_excl_window": _P,
    # final-iteration twins of the plateau statistics (last row; one basis for derived values)
    "drt_rides_final_iteration": _F, "drt_rejections_final_iteration": _F,
    "drt_rejection_rate_final_iteration": _F, "wait_mean_final_iteration": _F,
    "wait_median_final_iteration": _F, "drt_vehicles_final_iteration": _F,
    "drt_vehicle_km_final_iteration": _F,
    # passenger walk fallbacks: trips held in the final selected plans (output_plans; output_trips counts them as walk) and the Java
    # routing counter as a whole-run sum (drt_stop_access_fallbacks; window = its iterations)
    "pax_walk_fallback_trips": _F,
    "pax_walk_fallback_routings_beyond_radius": _F, "pax_walk_fallback_routings_same_stop": _F,
    # --- drt_vehicle_stats / drt_sharing_metrics (per iteration) ------------------------
    "drt_vehicles": _P, "drt_vehicle_km": _P, "drt_empty_ratio": _P,
    "drt_passenger_km": _P, "drt_dp_over_dt": _P,
    "pooling_rate": _P, "sharing_factor": _P,
    # --- extract_drt: output_trips / output_legs / schedule (final iteration) ----------
    "drt_feeder_trips": _F, "drt_feeder_share": _F,
    "rail_trips_total": _F, "rail_trips_drt_fed": _F, "rail_trips_drt_fed_share": _F,
    # homing residual file (written at the end of the last iteration); the incl. row adds it
    # to the plateau-mean drt_vehicle_km, i.e. a mixed value -> final_iteration
    "homing_residual_km": _F, "homing_residual_hours": _F,
    "drt_vehicle_km_incl_homing_residual": _F,
    # event reconstruction (drt_service_time) and the fleet file
    "service_ratio_active": _F, "mean_pax_aboard": _F, "service_ratio_shift": _F,
    "fleet_shift_hours": _F, "drt_vehicle_capacity": _F,
    "fleet_utilisation_by_time": _F, "fleet_utilisation_by_trips": _F,
    "drt_tour_hours_total": _F, "drt_drive_hours_total": _F, "drt_wait_hours_total": _F,
    "drt_service_hours_total": _F,
    "drt_freight_drive_hours_total": _F, "drt_freight_dwell_hours_total": _F,
    "drt_retooling_hours_total": _F, "drt_freight_hours_total": _F,
    "drt_tour_hours_total_pax": _F, "service_ratio_active_pax": _F,
    "fleet_utilisation_by_time_pax": _F, "mean_pax_aboard_pax": _F,
    # --- ride_cap (drt events of the final iteration; task DC) ---------------------------
    "ride_cap_rides": _F, "ride_over_cap_share_scheduled": _F,
    "ride_over_cap_share_realized": _F, "ride_over_cap_over_60s_share_realized": _F,
    "ride_over_cap_over_300s_share_realized": _F, "ride_over_cap_max_excess_s_realized": _F,
    # --- service_peak (events) ----------------------------------------------------------
    "service_peak_vehicles": _F, "service_peak_time_s": _F,
    "fleet_in_use_peak_vehicles": _F, "fleet_in_use_peak_time_s": _F,
    "vehicle_hours_overtime": _F, "vehicle_hours_mixed_diag": _F,
    "fleet_km_freight": _F,
    "fleet_km_freight_share": _F, "fleet_km_freight_share_incl_mixed": _F,
    # --- revenue (personMoney events) ---------------------------------------------------
    "fare_revenue_drt_fare_a": _F, "fare_revenue_drt_surcharge_b": _F,
    "fare_revenue_drt_or_intermodal_native": _F, "fare_revenue_pt_and_feeder": _F,
    "fare_revenue_parcel_persons": _F, "fare_revenue_passengers_total": _F,
    # --- extract_freight (carriers analysis TSVs + carriers XML of the last iteration) --
    "carriers": _F, "freight_tours": _F, "freight_vehicle_km": _F, "freight_tour_hours": _F,
    "freight_fixed_costs": _F, "freight_var_costs_dist": _F, "freight_var_costs_time": _F,
    "freight_total_costs": _F, "freight_vehicles": _F, "avg_max_load": _F,
    "parcels_handled": _F, "parcels_total": _F, "parcels_missed": _F,
    "parcels_unassigned": _F, "parcels_delivered_operational": _F,
    "delivery_rate_net_overlay": _F, "parcels_per_vehicle_km": _F,
    "retimer_repairs": _F,
    # --- parcel_counts (events + plan) --------------------------------------------------
    "parcels_offered": _F, "parcels_assigned": _F, "parcels_delivered": _F,
    "parcels_delivered_on_time": _F, "parcels_late": _F, "delivery_rate": _F,
    "non_delivery_rate": _F,
    # --- extract_modular (modular_tour_stats.csv = final-iteration snapshot) -------------
    "parcels_planned": _F, "parcels_served": _F, "delta_parcels": _F,
    "delta_share_undispatched": _F, "delta_share_dispatched_incomplete": _F,
    "tour_completion_rate": _F, "tours_planned": _F, "tours_dispatched": _F,
    "tours_completed_late": _F, "parcels_served_late": _F, "tours_rejected_at_splice": _F,
    "tours_expired_pending": _F, "tours_completed": _F, "tours_dispatched_incomplete": _F,
    "tours_pending_eod": _F, "parcels_expired_pending": _F, "parcels_dispatched": _F,
    "parcels_dispatched_unserved": _F, "parcels_pending_eod": _F,
    "swaps_completed": _F, "retooling_hours": _F, "deadhead_km_planned": _F,
    "service_km_planned": _F, "freight_vehicle_hours": _F,
    "parcels_demand": _F, "parcels_unassigned_jsprit": _F, "parcels_missed_overlay": _F,
    "max_parcels_per_tour": _F, "peak_concurrent_swaps": _F,
    "budget_active": _F, "budget_blocked_dispatches": _F, "budget_overrides_expiry": _F,
    "budget_urgency_admits": _F,
    "chain_ratio_samples": _F, "chain_ratio_p90": _F, "chain_ratio_max": _F,
    # --- accepted_insertions (shareduse_accepted_insertions.csv, final iteration) --------
    "insertions_accepted": _F, "insertions_idle_vehicle_share": _F,
    "insertion_vehicle_busy_s_sum": _F, "insertion_vehicle_busy_s_per_parcel": _F,
    "insertion_pax_delay_s_sum": _F, "insertion_pax_delay_s_per_parcel": _F,
    "insertion_pax_affected": _F, "insertion_estimate_gap_s_sum": _F,
    # --- modular_tours (modularTour events of the last iteration) ----------------------
    "tour_duration_mean_h": _F, "tour_duration_max_h": _F, "tour_approach_h_mean": _F,
    "tour_delivery_h_mean": _F, "tour_return_h_mean": _F, "parcels_per_tour_mean": _F,
    "stops_served": _F, "tour_first_dispatch_s": _F, "tour_last_completion_s": _F,
    # --- extract_shareduse (shareduse_channel_stats.csv = final-iteration snapshot; legs
    #     CSV of the last iteration; preprocessing provenance) ---------------------------
    "segments_injected": _F, "segments_submitted": _F, "segments_never_submitted": _F,
    "segments_delivered": _F, "segments_delivered_late": _F, "segments_window_expired": _F,
    "segments_pending_open": _F, "segments_rejected_final": _F, "segments_pending_eod": _F,
    "chi_blocked_insertion_attempts": _F, "chi_blocked_segments": _F,
    "segments_window_expired_chi_blocked": _F, "chi_form_divergence_over_60s": _F,
    "undelivered_rate": _F, "delivery_rate_total": _F,
    "share_channel_door": _F, "share_channel_locker": _F,
    "parcels_injected": _F, "parcels_submitted": _F, "parcels_never_submitted": _F,
    "parcels_delivered_after_window": _F, "parcels_undelivered": _F,
    "mean_time_to_delivery_s": _F, "parcels_drt_borne": _F, "drt_borne_share": _F,
    "parcels_walked": _F,
    "parcels_in_demand": _F, "parcels_dropped_at_depot_link": _F,
    "parcels_clipped_outside_area": _F,
    # B7 provenance (preprocessing, iteration-invariant)
    "parcels_shifted_from_depot_link": _F, "stops_shifted_from_depot_link": _F,
    "stops_dropped_at_depot_link": _F, "stops_clipped_outside_area": _F,
    # --- economics (derived; inputs include event-based hours/energy) ------------------
    "cost_total": _F, "cost_capital": _F, "cost_labour": _F, "cost_maintenance": _F,
    "cost_energy": _F, "cost_labour_share": _F, "cost_drt_total": _F,
    "cost_lmd_total": _F, "cost_per_ride": _F, "cost_per_parcel": _F,
    "cost_per_unit_separable": _F, "cost_drivers_per_vehicle_min": _F,
    "cost_overtime_sensitivity_instrumented": _F, "cost_evening_surcharge_instrumented": _F,
    "drt_cost_bottom_up_placeholder": _F, "drt_cost_per_ride_placeholder": _F,
    "drt_labour_share_placeholder": _F, "freight_cost_per_parcel": _F,
    # --- meta provenance rows (facts about this build / the last iteration) -------------
    "homing_split_unavailable": _F, "sim_end_source": _F, "open_tasks_closed": _F,
    "event_stream_missing": _F, "run_meta_degraded": _F, "service_peak_missing": _F,
    "emissions_total_missing": _F, "emissions_skipped": _F, "chi_detour_skipped": _F,
    "rail_feed_not_derivable": _F, "modular_contaminated_kpis": _F,
    "modular_secondary_contaminated": _F, "fleet_file_missing": _F,
    "modular_open_freight_windows": _F, "freight_cost_per_parcel_missing": _F,
    "cost_per_parcel_missing": _F, "cost_model_failed": _F,
    "modular_identity_violated": _F, "modular_run_aborted": _F,
    "modular_stats_unreadable": _F, "walk_channel_unconfirmed": _F,
    "parcel_counts_incomplete": _F, "parcel_counts_invariant_violated": _F,
    "revenue_missing_old_cache": _F, "revenue_missing_no_events": _F,
    "revenue_tariff_not_in_run": _F, "revenue_unknown_purpose": _F,
    "service_profile_unattributed_hours": _F, "service_profile_unattributed_tasks": _F,
    "service_profile_unknown_task_hours": _F, "service_profile_no_windows": _F,
    "parcel_contaminated_kpis": _F,
    "drt_off_control": _F, "background_traffic": _F, "model_v1": _F, "retimer_repairs_unavailable": _F,
    "fix_freeze_links": _F, "rebalancing_depot_zones": _F, "drt_enforce_ride_cap": _F,
    "tour_duration_target_s": _F, "tour_fold_ceiling_s": _F,
    "parcel_submit_order_sweep": _F, "drt_path_search_sparse": _F,
    "modular_tour_hours_gap_h": _F,
    "window_rejection_split_unavailable": _F, "pax_walk_fallback_trips_unavailable": _F,
    # describes the plateau window itself (requested vs used) -> plateau, with that window
    "plateau_window": _P,
}

#: Name prefixes of KPI families whose members are run-specific (modes, districts, sites,
#: price bands, profile categories). Checked after the exact table.
PREFIX_COVERAGE = (
    ("planned_mode_share_", _P),     # modestats (per iteration), incl. parcel persons
    ("modal_share_", _F),            # output_trips; the modestats fallback overrides to plateau
    ("district_parcels_", _F), ("district_segments_", _F),
    ("peak_concurrent_swaps_", _F),
    ("chi_detour_", _F),             # shareduse_detour_min.csv, final iteration only
    ("vehicle_hours_", _F),          # service_peak categories (events)
    ("vehicle_km_", _F),             # service_peak.km_by_use (events x link length)
    ("parcel_depot_wait_", _F),      # output_drt_legs parcel legs, final iteration
    ("cost_total_diesel_", _F), ("cost_total_premium_", _F),
)

#: Whole groups whose every row has one coverage. Only `environment`: every EMEP row is
#: computed from the last iteration's vehicle paths (events) or the carriers TSV, and the
#: extractor builds its names from fleet x metric x powertrain products.
GROUP_COVERAGE = {"environment": _F}

#: `<name>_pax_only` is re-derived from the last iteration's legs/rejections CSV;
#: `<name>_incl_parcels` is the stock row pax_only.apply_overrides demoted, same coverage
#: as `<name>`.
PAX_ONLY_SUFFIX = "_pax_only"
INCL_PARCELS_SUFFIX = "_incl_parcels"


def coverage_of(kpi_name, kpi_group=None):
    """The table's coverage for one KPI; KeyError for an unmapped KPI."""
    if kpi_name in COVERAGE:
        return COVERAGE[kpi_name]
    if kpi_name.endswith(PAX_ONLY_SUFFIX):
        return FINAL_ITERATION
    if kpi_name.endswith(INCL_PARCELS_SUFFIX):
        return coverage_of(kpi_name[:-len(INCL_PARCELS_SUFFIX)], kpi_group)
    for prefix, cov in PREFIX_COVERAGE:
        if kpi_name.startswith(prefix):
            return cov
    if kpi_group in GROUP_COVERAGE:
        return GROUP_COVERAGE[kpi_group]
    raise KeyError("KPI without a coverage mapping (coverage.COVERAGE): "
                   + str(kpi_group) + "/" + str(kpi_name))


def annotate(rows):
    """Set `coverage` from the table on every row that does not carry one yet (mutates).

    build_kpis calls this BEFORE pax_only.apply_overrides: that function renames rows
    (`drt_rides_pax_only` -> `drt_rides`), and the coverage belongs to where a value comes
    from, not to the name it ends up under."""
    for r in rows:
        if not r.get(COVERAGE_KEY):
            r[COVERAGE_KEY] = coverage_of(r["kpi_name"], r.get("kpi_group"))
    return rows


def resolve(r, final_iteration):
    """(coverage, coverage_window) of one row as written to kpis_long.csv.

    A plateau row without a window (a hand-built row in a direct writer call) gets "";
    the build always sets it (tests pin that)."""
    cov = r.get(COVERAGE_KEY) or coverage_of(r["kpi_name"], r.get("kpi_group"))
    if cov not in VALUES:
        raise ValueError("invalid coverage %r for %s" % (cov, r["kpi_name"]))
    win = r.get(WINDOW_KEY)
    if win is None:
        known = cov == FINAL_ITERATION and final_iteration is not None
        win = str(final_iteration) if known else ""
    return cov, str(win)


# --------------------------------------------------------------------------- plateau window

class Window:
    """The plateau window one per-iteration CSV actually provided.

    `first`/`last`: requested. `a`/`b`: first and last iteration inside it (None when the
    run has none there). `final`: the CSV's last iteration. `n`: rows averaged.
    `duplicates`: iteration rows dropped because the iteration occurred again later."""

    def __init__(self, first, last, a, b, final, n, duplicates):
        self.first, self.last, self.a, self.b = first, last, a, b
        self.final, self.n, self.duplicates = final, n, duplicates

    @property
    def reached(self):
        return self.a is not None

    @property
    def gaps(self):
        return self.reached and self.n != self.b - self.a + 1

    @property
    def coverage(self):
        return PLATEAU if self.reached else FINAL_ITERATION

    @property
    def text(self):
        return ("%d-%d" % (self.a, self.b)) if self.reached else str(self.final)

    def same_rows(self, other):
        return (other is not None and (self.a, self.b, self.n, self.final)
                == (other.a, other.b, other.n, other.final))

    def deviations(self):
        """Why the window differs from the requested one ([] = exactly as requested)."""
        out = []
        if not self.reached:
            out.append("the run ends at iteration %d, before the window starts: no plateau, "
                       "the last row is used (final_iteration)" % self.final)
        elif (self.a, self.b) != (self.first, self.last):
            out.append("partial window: used %d-%d" % (self.a, self.b))
        if self.reached and self.final > self.last:
            out.append("the run continues to iteration %d after the window" % self.final)
        if self.gaps:
            out.append("%d of %d iterations present inside %d-%d"
                       % (self.n, self.b - self.a + 1, self.a, self.b))
        if self.duplicates:
            out.append("%d duplicate iteration rows dropped (resumed run? the last row per "
                       "iteration is kept)" % self.duplicates)
        return out


def _dedup(df):
    it = df["iteration"].astype(int)
    keep = ~it.duplicated(keep="last")
    return df[keep], int((~keep).sum())


def plateau_rows(df, first=PLATEAU_FIRST, last=PLATEAU_LAST):
    """(rows inside the window, Window) of a per-iteration statistics frame.

    Duplicate iterations keep their last row. The window clips to the iterations present;
    a run that has none there gets its final iteration alone, with Window.reached False.
    A frame without an `iteration` column (never written by MATSim, only by reduced
    fixtures) is treated as one final row: (last row, None)."""
    if "iteration" not in df.columns:
        return df.tail(1), None
    df, dups = _dedup(df)
    it = df["iteration"].astype(int)
    final = int(it.max())
    sel = df[(it >= first) & (it <= last)]
    if sel.empty:
        return df[it == final], Window(first, last, None, None, final, 1, dups)
    used = sel["iteration"].astype(int)
    return sel, Window(first, last, int(used.min()), int(used.max()), final, len(sel), dups)


def plateau_mean(df, first=PLATEAU_FIRST, last=PLATEAU_LAST):
    """(values, Window): the column means over the window rows.

    One row in the window -> that row unchanged (ints stay ints, so a run that does not
    reach the window publishes byte-identical values to the old last-row read)."""
    sel, win = plateau_rows(df, first, last)
    if len(sel) == 1:
        return sel.iloc[0], win
    return sel.mean(numeric_only=True), win


def final_row(df):
    """The last iteration's row (duplicates: the last one) -- the final-iteration twin."""
    if "iteration" not in df.columns:
        return df.iloc[-1]
    df, _ = _dedup(df)
    it = df["iteration"].astype(int)
    return df[it == it.max()].iloc[-1]


def mark(r, win):
    """Set coverage + window of one row from the Window its value came from (mutates).
    win None (CSV without an iteration column) -> final_iteration, writer's window."""
    if win is None:
        r[COVERAGE_KEY] = FINAL_ITERATION
        return r
    r[COVERAGE_KEY] = win.coverage
    r[WINDOW_KEY] = win.text
    return r


def window_text(win):
    """"a-b" (plateau) or "N" (no plateau) for the coverage_window column; None -> None."""
    return None if win is None else win.text


def number(v):
    """A count from a (possibly averaged) statistics value: int when integral, else float."""
    f = float(v)
    return int(f) if f.is_integer() else f


def label(coverage, window):
    """Board marker: "Plateau It. a-b" or "Iteration N" ("" when nothing is known)."""
    if coverage == PLATEAU:
        return ("Plateau It. " + str(window)) if window else "Plateau"
    if coverage == FINAL_ITERATION:
        return ("Iteration " + str(window)) if window else "letzte Iteration"
    return ""
