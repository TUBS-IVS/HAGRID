# -*- coding: utf-8 -*-
import gzip
import pytest
import json
import shutil
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from build_kpis import build

FIX = Path(__file__).parent / "fixtures" / "drtrun"
MINI_FIX = Path(__file__).parent / "fixtures" / "mini_lmd"
MINI_EVENTS_FIX = Path(__file__).parent / "fixtures" / "mini_events"


def test_build_writes_all_csvs(tmp_path):
    out = build(FIX, no_events=True, out_dir=tmp_path)
    assert (out / "kpis_long.csv").exists()
    assert (out / "kpis_wide.csv").exists()
    assert (out / "kpi_timeseries.csv").exists()
    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    # drt + freight + economics all present in one canonical file
    assert ";passenger;drt_rides;9171;" in long_txt
    assert ";freight;parcels_total;500;" in long_txt
    # Lausitz runs go through the unified cost model (economics.extract ->
    # cost_model). This fixture is a married baseline built WITHOUT events, so
    # the DRT fleet has no drt_tour_hours_total and the model must refuse: it
    # used to publish the van fleet's cost alone as cost_total (review
    # 2026-10-02 #1). The refusal names the missing input.
    assert ";economic;cost_total;" not in long_txt
    assert ";economic;cost_per_parcel;" not in long_txt
    assert ";meta;cost_model_failed;" in long_txt
    assert "drt_tour_hours_total" in long_txt.split(";meta;cost_model_failed;")[1].splitlines()[0]

    # FROZEN-SCHEMA REGRESSION: the 1e long-CSV columns stay in place; Lausitz v2 C10a
    # APPENDS coverage + coverage_window after source (readers address columns by name).
    long_header = long_txt.splitlines()[0]
    assert long_header == ("run_id;study_area;scenario;operation_mode;"
                            "kpi_group;kpi_name;value;unit;source;coverage;coverage_window")

    # v2 Plan A Task 8: new per-run CSVs alongside the frozen long/wide/timeseries ones.
    assert (out / "kpi_iterations.csv").exists()
    it_txt = (out / "kpi_iterations.csv").read_text(encoding="utf-8")
    assert it_txt.splitlines()[0] == "run_id;series;iteration;value;unit"

    # drtrun HAS freight (TimeDistance_perCarrier.tsv) -> kpis_provider.csv written.
    assert (out / "kpis_provider.csv").exists()
    prov_txt = (out / "kpis_provider.csv").read_text(encoding="utf-8")
    assert prov_txt.splitlines()[0] == "run_id;provider;kpi_name;value;unit;source"

    assert (out / "kpi_distributions.csv").exists()
    dist_txt = (out / "kpi_distributions.csv").read_text(encoding="utf-8")
    assert dist_txt.splitlines()[0] == "run_id;series;bin_lo;bin_hi;value;unit"
    # drtrun lacks analysis/freight/TimeDistance_perVehicle.tsv, so lmd_tour_distance
    # cannot be exercised here; drtrun DOES have output_drt_legs_drt.csv, so assert on
    # drt_wait instead (network-free, events-free -- works even with no_events=True,
    # where recon is None and occ_*/drt_tour_duration rows are absent as expected).
    assert ";drt_wait;" in dist_txt

    # v2 Plan C Task 3: drtrun's carriers XML has no <tour> elements (summary
    # attributes only), so extract_vehicles finds 0 VehRecords; with
    # no_events=True, recon is None too -> 0 drt rows. build_kpis must not
    # write an empty kpi_vehicles.csv (mirrors the kpis_provider.csv guard).
    assert not (out / "kpi_vehicles.csv").exists()


def test_no_events_dashboard_has_no_leaflet(tmp_path):
    """Task 8 regression: maps are only built in the events branch. With
    no_events=True the dashboard must carry ZERO Leaflet bytes (blocks stays
    None -> render_run_page gets maps=None -> no vendored map head)."""
    out = build(FIX, no_events=True, out_dir=tmp_path)
    html = (out / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "Leaflet 1.9.4" not in html
    assert not (out / "map_data.json").exists()


def test_build_survives_missing_vehicle_types_xml(tmp_path):
    """v2 Plan A final-review: a bad/missing freight XML (here, the vehicle-types
    gz) must NOT kill the whole build. The DRT path, kpi_iterations.csv, and
    kpi_distributions.csv (all written before the provider block) must be
    preserved; only kpis_provider.csv is allowed to be skipped."""
    d = tmp_path / "drtrun_copy"
    shutil.copytree(FIX, d)
    (d / "DRT_TEST.output_carriersVehicleTypes.xml.gz").unlink()

    out = build(d, no_events=True, out_dir=tmp_path / "out")

    assert (out / "kpi_iterations.csv").exists()
    assert (out / "kpi_distributions.csv").exists()
    assert not (out / "kpis_provider.csv").exists()


def test_build_aborts_on_a_missing_column_instead_of_skipping(tmp_path):
    """H2 (handover point 3): an absent FILE still degrades (test above), but a file that
    exists and lacks a column the reader keys on aborts the build. The provider block's
    catch-all used to turn this into a "[build] provider KPIs skipped" print."""
    import pytest
    from parse_checks import MissingColumnError
    d = tmp_path / "drtrun_copy"
    shutil.copytree(FIX, d)
    tsv = d / "analysis" / "freight" / "TimeDistance_perCarrier.tsv"
    lines = tsv.read_text(encoding="utf-8").splitlines()
    # travelTimes[h] is read by the provider block only (extract_freight never touches it)
    k = lines[0].split("\t").index("travelTimes[h]")
    tsv.write_text("\n".join("\t".join(c for i, c in enumerate(line.split("\t")) if i != k)
                             for line in lines) + "\n", encoding="utf-8")

    with pytest.raises(MissingColumnError) as exc:
        build(d, no_events=True, out_dir=tmp_path / "out")
    assert "'travelTimes[h]'" in str(exc.value)
    assert "TimeDistance_perCarrier.tsv" in str(exc.value)


def test_build_writes_kpi_vehicles_csv_with_freight(tmp_path):
    """v2 Plan C Task 3: mini_lmd HAS real freight tours (unlike drtrun), so
    build() must wire extract_vehicles and write kpi_vehicles.csv with
    freight rows joined against TimeDistance_perVehicle.tsv."""
    d = tmp_path / "mini_lmd_copy"
    shutil.copytree(MINI_FIX, d)
    # mini_lmd has drt_customer_stats but lacks drt_vehicle_stats (that fixture
    # is freight-focused, not a full DRT fixture) -- drop it so is_drt is False
    # and the build stays on the freight-only path this test targets.
    (d / "MINI.drt_customer_stats_drt.csv").unlink()
    (d / "run_metadata.json").write_text(json.dumps({
        "run_id": "MINI", "run_dir_name": "mini_lmd_copy", "scenario": "LMD_TEST",
        "study_area": "lausitz_hoyerswerda", "operation_mode": "conventional",
        "tag": "", "matsim_iterations": 1, "jsprit_iterations": 1,
    }), encoding="utf-8")

    out = build(d, no_events=True, out_dir=tmp_path / "out")

    assert (out / "kpi_vehicles.csv").exists()
    veh_txt = (out / "kpi_vehicles.csv").read_text(encoding="utf-8")
    lines = veh_txt.splitlines()
    assert lines[0] == (
        "run_id;role;vehicle_id;provider;vehicle_type;distance_km;duration_h;"
        "travel_h;parcels;stops;load_factor;excluded;occupied_h;active_h;"
        "shift_h;ratio_active")
    assert ";freight;freight_dhl_veh_dhl_ct_cep_size_s_h8_v0_1;dhl;" in veh_txt
    assert not any(";drt;" in line for line in lines[1:])


def _make_mini_events_run(tmp_path):
    """Copy mini_events into tmp_path as a run dir with a minimal run_metadata.json
    (prefix "MINI"). Also drops any stray *_filtered.txt event caches that may sit
    next to the fixture (leftovers from earlier ad-hoc runs against the fixture dir
    itself) so events_cache.ensure_caches regenerates them fresh from the fixture's
    output_events.xml.gz.

    The fixture keeps its non-canonical "drt_veh_1" vehicle id ON PURPOSE: it is the
    regression guard for drt_service_time._veh_sort_key, whose predecessor
    (`int(v.split("_")[1])`) raised ValueError on exactly that shape and forced this
    helper to rewrite the id in its tmp_path copy (removed 2026-07-28).
    """
    d = tmp_path / "mini_events_copy"
    shutil.copytree(MINI_EVENTS_FIX, d,
                     ignore=shutil.ignore_patterns("_make_network_fixture.py"))
    for stray in ("MINI.drt_events_filtered.txt", "MINI.freight_events_filtered.txt"):
        p = d / stray
        if p.exists():
            p.unlink()
    (d / "run_metadata.json").write_text(json.dumps({
        "run_id": "MINI", "run_dir_name": "mini_events_copy", "scenario": "DRT_TEST",
        "study_area": "lausitz_hoyerswerda", "operation_mode": "conventional",
        "tag": "", "matsim_iterations": 1, "jsprit_iterations": 1,
    }), encoding="utf-8")
    return d


def test_build_geometry_block_emits_drt_tour_distance_with_network(tmp_path):
    """v2 Plan D Task 5 review-fix: build_kpis.build's network-geometry block
    (build_kpis.py:93-118) had zero coverage -- both build() tests above use
    no_events=True, which leaves drt_cache None and skips the block entirely.
    Here events are enabled (no_events=False) AND the network file is present,
    so reconstruct_drt_paths()/load_link_geometry() must run and feed
    veh_km/occ_km_shares into distributions.extract(). mini_events' DRT links
    ("d1", "l3") are NOT present in the mini network fixture ("l1"/"l2"/"l9"),
    so veh_km comes back {"...": 0.0, ...} and occ_km_shares {} -- that is
    EXPECTED (see geometry/distributions tests for the non-degenerate cases)
    and still proves the wiring here: drt_tour_distance rows are written and
    the degenerate all-zero km values don't crash binning."""
    d = _make_mini_events_run(tmp_path)

    out = build(d, no_events=False, out_dir=tmp_path / "out")

    dist_txt = (out / "kpi_distributions.csv").read_text(encoding="utf-8")
    rows = [line.split(";") for line in dist_txt.splitlines()[1:] if line]
    assert any(r[1] == "drt_tour_distance" for r in rows), dist_txt


def test_build_geometry_block_skips_gracefully_without_network(tmp_path, capsys):
    """Companion to the test above: with the network file absent, build() must
    not raise and must print the ASCII skip note (build_kpis.py:118) instead of
    computing veh_km/occ_km_shares, so kpi_distributions.csv still gets written
    without a drt_tour_distance series."""
    d = _make_mini_events_run(tmp_path)
    (d / "MINI.output_network.xml.gz").unlink()

    out = build(d, no_events=False, out_dir=tmp_path / "out")

    captured = capsys.readouterr()
    assert "network file absent" in captured.out
    dist_txt = (out / "kpi_distributions.csv").read_text(encoding="utf-8")
    assert "drt_tour_distance" not in dist_txt


def test_drt_less_run_still_gets_lmd_link_geometry(tmp_path):
    """A run with NO drt_ events (LMD_BASELINE shape) must still load link_geo, so
    the LMD map layers survive. Pins the `drt_cache is not None` gate as the
    events-present gate it actually is: ensure_streams builds every stream
    whenever the events file exists, so the DRT cache is an EMPTY FILE here, not None, and the
    geometry block runs with used=set() + freight_used. Retracts the BACKLOG
    finding that claimed LMD tours/stops/heat come back empty on such runs."""
    d = _make_mini_events_run(tmp_path)
    gz = d / "MINI.output_events.xml.gz"
    with gzip.open(gz, "rt", encoding="utf-8") as f:
        kept = [ln for ln in f.read().splitlines() if "drt_" not in ln]
    assert not any("drt_" in ln for ln in kept)
    with gzip.open(gz, "wt", encoding="utf-8") as f:
        f.write("\n".join(kept) + "\n")

    out = build(d, no_events=False, out_dir=tmp_path / "out")

    md = json.loads((out / "map_data.json").read_text(encoding="utf-8"))
    # heat needs only fev + link_geo -> non-empty proves link_geo was loaded from
    # the freight links alone (tours/stops additionally need the carriers XML,
    # which this fixture has no counterpart for).
    assert md["lmd"]["heat"], md["lmd"]


def _write_modular_stats(run_dir, prefix, budget=None):
    """A conforming modular_tour_stats.csv (every conservation identity holds) so
    extract_modular.extract runs clean -- the point of this fixture is exercising
    has_modular_stats()/build()'s marker wiring, not extract_modular's own
    identity checks."""
    lines = ["metric;value",
             "tours_planned;10", "tours_expired_pending;2", "tours_dispatched;7",
             "tours_completed;6", "tours_dispatched_incomplete;1", "tours_pending_eod;1",
             "parcels_planned;500", "parcels_expired_pending;80", "parcels_dispatched;400",
             "parcels_served;350", "parcels_dispatched_unserved;50", "parcels_pending_eod;20",
             "delta_parcels;150", "swaps_completed;13", "retooling_hours;1.516",
             "deadhead_km_planned;42.5", "service_km_planned;120.0",
             "freight_vehicle_hours;21.75",
             "tours_completed_late;1", "parcels_served_late;12",
             "tours_rejected_at_splice;3"]
    if budget is not None:
        lines.append("budget_active;1")
        lines.append("budget_blocked_dispatches;" + str(budget[0]))
        lines.append("budget_overrides_expiry;" + str(budget[1]))
    (Path(run_dir) / (prefix + ".modular_tour_stats.csv")).write_text("\n".join(lines))


def test_budget_rows_reach_the_canonical_kpis_long_csv(tmp_path):
    """Task 6 (plan 2026-09-04). The extractor-level tests prove the rows are BUILT; this
    proves they are WRITTEN -- the same "rows exist in memory and reach neither kpis_long.csv
    nor the dashboard" failure mode that once hid the whole `modular` group. A budget arm whose
    counters never leave the extractor is exactly as uninterpretable as one that never counted:
    a low freight throughput could then be the gate, the splicer or the budget, with nothing in
    the published CSV to separate them."""
    d = tmp_path / "drtrun_modular_budget"
    shutil.copytree(FIX, d)
    _write_modular_stats(d, "DRT_TEST", budget=(41, 2))

    out = build(d, no_events=True, out_dir=tmp_path / "out")

    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    assert ";modular;budget_active;" in long_txt
    blocked = [ln for ln in long_txt.splitlines()
               if ";modular;budget_blocked_dispatches;" in ln]
    overrides = [ln for ln in long_txt.splitlines()
                 if ";modular;budget_overrides_expiry;" in ln]
    assert len(blocked) == 1, long_txt
    assert len(overrides) == 1, long_txt
    # unequal values, so a transposition between the two names fails here too
    assert float(blocked[0].split(";")[6]) == 41.0, blocked
    assert float(overrides[0].split(";")[6]) == 2.0, overrides


def test_no_events_build_still_carries_the_modular_contamination_marker(tmp_path):
    """Review C1's exact reproduced failure, as an integration pin: a
    modular_tour_stats.csv on disk (has_modular_stats() -> True) makes this a 1d
    Modular run, and that fact must reach kpis_long.csv even when --no-events
    means build() never reconstructs a single event (recon stays None
    throughout). Before the fix, the marker lived only inside the
    recon-available branch of extract_drt.extract, so this exact build wrote
    every contaminated KPI (drt_vehicle_km, drt_empty_ratio, ...) with NO
    provenance row at all."""
    d = tmp_path / "drtrun_modular_copy"
    shutil.copytree(FIX, d)
    _write_modular_stats(d, "DRT_TEST")

    out = build(d, no_events=True, out_dir=tmp_path / "out")

    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    assert ";meta;modular_contaminated_kpis;" in long_txt
    assert ";meta;modular_secondary_contaminated;" in long_txt
    # events never ran -- the *_pax rows need recon and must stay absent
    assert "_pax;" not in long_txt


def test_control_arm_without_a_dispatched_tour_carries_no_contamination_marker(tmp_path):
    """ctrl1d (theta=1.0): modular_tour_stats.csv exists, but not a single excursion left
    the depot. The passenger vehicles never carried freight, so a "contains freight share"
    badge on six tiles is a false warning -- and it stood there without any *_pax companion
    row, because there was no freight window to subtract. Decided from the CSV alone, so the
    C1 guarantee above (marker independent of the event path) still holds for real 1d runs."""
    d = tmp_path / "drtrun_ctrl_arm"
    shutil.copytree(FIX, d)
    lines = ["metric;value",
             "tours_planned;10", "tours_expired_pending;10", "tours_dispatched;0",
             "tours_completed;0", "tours_dispatched_incomplete;0", "tours_pending_eod;0",
             "parcels_planned;500", "parcels_expired_pending;500", "parcels_dispatched;0",
             "parcels_served;0", "parcels_dispatched_unserved;0", "parcels_pending_eod;0",
             "delta_parcels;500", "swaps_completed;0", "retooling_hours;0.0",
             "deadhead_km_planned;0.0", "service_km_planned;0.0",
             "freight_vehicle_hours;0.0",
             "tours_completed_late;0", "parcels_served_late;0",
             "tours_rejected_at_splice;0"]
    (d / "DRT_TEST.modular_tour_stats.csv").write_text("\n".join(lines))

    out = build(d, no_events=True, out_dir=tmp_path / "out")

    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    assert ";meta;modular_contaminated_kpis;" not in long_txt
    assert ";meta;modular_secondary_contaminated;" not in long_txt
    # still a modular run: its own freight rows are published as before
    assert ";freight;tours_dispatched;0" in long_txt


def _fleet_xml(tmp_path):
    f = tmp_path / "fleet.xml"
    f.write_text(
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<vehicles>\n'
        '  <vehicle id="drt_0" start_link="1" t_0="0.0" t_1="86400.0" capacity="10"/>\n'
        '</vehicles>\n', encoding="utf-8")
    return f


def test_no_events_build_still_carries_the_fleet_file_flag(tmp_path):
    """Backlog parking P1, as an integration pin through build() -- the same shape as
    the marker pin above and for the same reason. `--no-events` omits every
    capacity/shift KPI regardless, so without the flag nothing in kpis_long.csv
    distinguished "this run has no fleet file" from "this build did not reconstruct
    events", and the flag was unreachable on exactly those builds because it lived
    inside extract_drt's recon-available branch. The drtrun fixture has no fleet file
    anywhere `_default_fleet_file` looks, so this build genuinely has none."""
    out = build(FIX, no_events=True, out_dir=tmp_path / "out")

    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    assert ";meta;fleet_file_missing;1;" in long_txt
    # and the named KPIs really are the ones absent from this same CSV
    for name in ("drt_vehicle_capacity", "fleet_utilisation_by_time",
                 "service_ratio_shift", "fleet_shift_hours"):
        assert ";" + name + ";" not in long_txt, name


def test_readable_fleet_file_leaves_no_flag_in_the_csv(tmp_path):
    """The other half: handing build() a readable fleet file must leave kpis_long.csv
    flag-free, so "recon-free" does not degrade into "always on"."""
    out = build(FIX, no_events=True, fleet_file=_fleet_xml(tmp_path),
                out_dir=tmp_path / "out")

    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    assert "fleet_file_missing" not in long_txt


# --- Task 8: emissions wiring (group "environment") -----------------------

_TD_HEADER = ("vehicleId\tcarrierId\tvehicleTypeId\ttourId\ttourDuration[s]\t"
              "tourDuration[h]\ttravelDistance[m]\ttravelDistance[km]\t"
              "travelTime[s]\ttravelTime[h]\tcostPerSecond[EUR/s]\t"
              "costPerMeter[EUR/m]\tfixedCosts[EUR]\tvarCostsTime[EUR]\t"
              "varCostsDist[EUR]\ttotalCosts[EUR]")


def _drtrun_with_per_vehicle_tsv(tmp_path, type_a="ct_cep_size_s",
                                 type_b="ct_cep_size_l"):
    """drtrun + the one file the emissions freight arm reads. The tracked
    fixture deliberately ships only TimeDistance_perCarrier.tsv (see
    test_build_writes_all_csvs), so the per-VEHICLE file is added here in a
    tmp copy: 90 km at 30 km/h on `type_a`, 60 km at 30 km/h on `type_b`."""
    d = tmp_path / "drtrun_emis"
    shutil.copytree(FIX, d)
    lines = [_TD_HEADER,
             "veh_a\tdhl\t" + type_a + "\t1\t10800\t3.0\t90000.0\t90.0\t"
             "10800\t3.0\t0\t3.6e-4\t154.41\t0\t32.4\t186.8",
             "veh_b\tdhl\t" + type_b + "\t2\t7200\t2.0\t60000.0\t60.0\t"
             "7200\t2.0\t0\t3.9e-4\t189.15\t0\t23.2\t212.4"]
    (d / "analysis" / "freight" / "TimeDistance_perVehicle.tsv").write_text(
        "\n".join(lines) + "\n", encoding="utf-8")
    return d


def test_build_emits_environment_rows_into_the_canonical_csvs(tmp_path):
    """The emissions call sits BEFORE kpi_writer.write_long -- otherwise the
    rows exist in memory and reach neither kpis_long.csv nor the dashboard,
    which is the same failure mode that hid the whole `modular` group
    (render.table_groups docstring). Assert the CSV and the HTML, not the
    return value."""
    d = _drtrun_with_per_vehicle_tsv(tmp_path)

    out = build(d, no_events=True, out_dir=tmp_path / "out")

    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    assert ";environment;freight_co2e_wtw;" in long_txt
    assert ";environment;freight_co2e_wtw_bev;" in long_txt
    assert ";environment;total_co2e_wtw;" in long_txt
    assert ";environment;freight_pm10_nonexhaust;" in long_txt
    # Mixflotte: 90 von 150 km auf size_s (N1-II) -- ohne diesen Kanal ist
    # ein CO2-Delta nicht in Mix- und Fahrleistungsanteil zerlegbar.
    share = [ln for ln in long_txt.splitlines()
             if ";environment;segment_km_share_n1_ii;" in ln]
    assert len(share) == 1, long_txt
    assert abs(float(share[0].split(";")[6]) - 0.6) < 1e-9, share

    # nicht stillschweigend uebersprungen
    assert "emissions_skipped" not in long_txt

    # Gruppe erscheint auch auf der Seite, die ein Leser oeffnet
    html = (out / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert "freight_co2e_wtw" in html


def test_build_writes_the_per_vehicle_emissions_detail_csv(tmp_path):
    d = _drtrun_with_per_vehicle_tsv(tmp_path)

    out = build(d, no_events=True, out_dir=tmp_path / "out")

    p = out / "kpi_emissions_vehicles.csv"
    assert p.exists()
    lines = [ln for ln in p.read_text(encoding="utf-8").splitlines() if ln]
    head = lines[0].split(";")
    assert head[:8] == ["run_id", "fleet", "entity", "vehicle_type",
                        "segment", "km", "v_kmh", "powertrain"]
    # 2 Fahrzeuge x 2 Antriebe -- der BEV-Arm ist keine Variante, sondern
    # eine eigene Zeile je Fahrzeug
    assert len(lines) == 5, lines
    segs = {ln.split(";")[4] for ln in lines[1:]}
    assert segs == {"N1-II", "N1-III"}


def test_build_records_an_emissions_failure_as_a_meta_row(tmp_path):
    """Rev.-B-Einwand gegen den Catch-all: ein unbekannter Fahrzeugtyp wirft
    ValueError aus segment_for_type, und ein blosser print haette den Lauf
    OHNE Umwelt-KPIs durchlaufen lassen, ohne dass die CSV das verraet. Der
    Fehlschlag muss in kpis_long.csv landen (und damit im Hinweis-Block),
    genau wie run_meta_degraded."""
    d = _drtrun_with_per_vehicle_tsv(tmp_path, type_a="ct_van_of_the_future")

    out = build(d, no_events=True, out_dir=tmp_path / "out")

    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    skipped = [ln for ln in long_txt.splitlines()
               if ";meta;emissions_skipped;" in ln]
    assert len(skipped) == 1, long_txt
    assert "ValueError" in skipped[0]
    assert "ct_van_of_the_future" in skipped[0]
    assert ";environment;" not in long_txt
    # graceful: der Rest des Builds bleibt vollstaendig
    assert ";passenger;drt_rides;9171;" in long_txt
    assert (out / "kpi_distributions.csv").exists()
    assert not (out / "kpi_emissions_vehicles.csv").exists()


def test_rebuild_drops_conditional_outputs_this_build_did_not_write(tmp_path):
    """Review 2026-10-02 #6: kpi_vehicles.csv, kpis_provider.csv,
    kpi_emissions_vehicles.csv and map_data.json are written only when their
    input exists. A rebuild with less input (--no-events after a full build, a
    failed provider parse) used to leave the previous build's file in place,
    and render.load_run_data showed it next to the fresh headline KPIs."""
    (tmp_path / "kpi_vehicles.csv").write_text("run_id;role\nOLD_BUILD;drt\n", encoding="utf-8")
    (tmp_path / "map_data.json").write_text("{}", encoding="utf-8")
    out = build(FIX, no_events=True, out_dir=tmp_path)
    # drtrun without events yields no vehicle rows and no maps ...
    assert not (out / "kpi_vehicles.csv").exists()
    assert not (out / "map_data.json").exists()
    # ... but does have freight, so THIS build's provider file stays
    assert (out / "kpis_provider.csv").exists()
    assert "OLD_BUILD" not in (out / "kpi_dashboard.html").read_text(encoding="utf-8")


def test_build_with_caches_but_without_the_events_file_still_has_event_kpis(tmp_path):
    """A pruned run (output_events deleted, caches kept) must still deliver the
    event-derived KPIs from the caches; the same build must not fall back to the
    no-events shape (audit sec. 7.3)."""
    d = _make_mini_events_run(tmp_path)
    full = build(d, no_events=False, out_dir=tmp_path / "out_full")
    assert (d / "MINI.drt_events_filtered.txt").exists()
    (d / "MINI.output_events.xml.gz").unlink()

    pruned = build(d, no_events=False, out_dir=tmp_path / "out_pruned")

    def event_rows(out):
        rows = [ln.split(";") for ln in
                (out / "kpis_long.csv").read_text(encoding="utf-8").splitlines()[1:]]
        return {(r[4], r[5]): r[6] for r in rows}
    full_rows, pruned_rows = event_rows(full), event_rows(pruned)
    assert ("drt", "drt_tour_distance") in full_rows or any(
        k[1].startswith(("drt_", "parcels_")) for k in full_rows), full_rows
    assert pruned_rows == full_rows
    # the distribution series built from the event caches survive too
    dist = lambda out: (out / "kpi_distributions.csv").read_text(encoding="utf-8")
    assert dist(pruned) == dist(full)
    assert ";meta;event_stream_missing;" not in (
        (pruned / "kpis_long.csv").read_text(encoding="utf-8"))


# --------------------------------------------------------------------- final review #2
# drt_service_time.reconstruct falls back silently-ish (stdout only) when run_metadata.json
# lacks homing_start_s / sim_end_s; the fallbacks change which bucket RELOCATE time lands
# in and where open tasks are closed, so they must travel with the CSV as meta rows.

def _fleet(**kw):
    base = {"rebalance_s": 0.0, "homing_s": 0.0, "homing_start_s": None,
            "open_tasks_closed": 0, "sim_end_source": "run_metadata"}
    base.update(kw)
    return {"fleet": base}


def _meta_by_name(rows):
    return {r["kpi_name"]: r for r in rows if r["kpi_group"] == "meta"}


def test_recon_meta_rows_flag_each_fallback():
    import build_kpis
    k = _meta_by_name(build_kpis._recon_meta_rows(_fleet(
        rebalance_s=600.0, sim_end_source="last_drt_event", open_tasks_closed=3)))
    assert k["homing_split_unavailable"]["value"] == 1
    assert k["sim_end_source"]["value"] == 1
    assert k["sim_end_source"]["source"].startswith("last_drt_event")
    assert k["open_tasks_closed"]["value"] == 3


def test_recon_meta_rows_stay_quiet_on_the_normal_path():
    import build_kpis
    assert build_kpis._recon_meta_rows(None) == []
    for src in ("run_metadata", "argument"):
        assert build_kpis._recon_meta_rows(_fleet(sim_end_source=src)) == []
    # no RELOCATE time at all: nothing was mis-booked, no flag
    assert build_kpis._recon_meta_rows(_fleet(homing_start_s=None)) == []
    # homing start known: the split is real
    assert build_kpis._recon_meta_rows(_fleet(rebalance_s=600.0, homing_s=300.0,
                                              homing_start_s=72000.0)) == []


def _write_events(d, extra):
    """Rewrite MINI.output_events.xml.gz with the fixture's events plus `extra` lines."""
    src = gzip.open(MINI_EVENTS_FIX / "MINI.output_events.xml.gz", "rt",
                    encoding="utf-8").read()
    src = src.replace("</events>", "".join(e + "\n" for e in extra) + "</events>")
    with gzip.open(d / "MINI.output_events.xml.gz", "wt", encoding="utf-8") as f:
        f.write(src)


_RELOCATE_AND_OPEN = [
    '<event time="21000.0" type="dvrpTaskStarted" dvrpVehicle="drt_veh_1" taskType="RELOCATE"/>',
    '<event time="22000.0" type="dvrpTaskEnded" dvrpVehicle="drt_veh_1" taskType="RELOCATE"/>',
    '<event time="26000.0" type="dvrpTaskStarted" dvrpVehicle="drt_veh_1" taskType="STAY"/>',
]


def _meta_lines(out):
    rows = [ln.split(";") for ln in
            (out / "kpis_long.csv").read_text(encoding="utf-8").splitlines()[1:]]
    return {r[5]: r for r in rows if r[4] == "meta"}


def test_build_publishes_the_reconstruction_fallbacks_as_meta_rows(tmp_path):
    d = _make_mini_events_run(tmp_path)
    _write_events(d, _RELOCATE_AND_OPEN)

    m = _meta_lines(build(d, no_events=False, out_dir=tmp_path / "out"))

    assert m["homing_split_unavailable"][6] == "1", m.keys()
    assert m["sim_end_source"][8].startswith("events_file"), m["sim_end_source"]
    assert m["open_tasks_closed"][6] == "1"


def test_build_has_no_fallback_rows_when_run_metadata_carries_both_times(tmp_path):
    d = _make_mini_events_run(tmp_path)
    _write_events(d, _RELOCATE_AND_OPEN)
    meta = json.loads((d / "run_metadata.json").read_text(encoding="utf-8"))
    meta.update({"homing_start_s": 72000, "sim_end_s": 30000})
    (d / "run_metadata.json").write_text(json.dumps(meta), encoding="utf-8")

    m = _meta_lines(build(d, no_events=False, out_dir=tmp_path / "out"))

    assert "homing_split_unavailable" not in m
    assert "sim_end_source" not in m
    # the open STAY task is still closed at the sim end: counted, from run_metadata's end
    assert m["open_tasks_closed"][6] == "1"


def test_build_writes_the_vehicle_km_by_category_rows(tmp_path):
    """Dashboard package part 2 (2026-11-25): the km twin of the vehicle hours must reach
    kpis_long.csv, i.e. be appended before kpi_writer.write_long. mini_events' DRT links
    are not in the mini network, so the values are 0 -- this pins the wiring, the values
    are pinned in test_service_peak."""
    d = _make_mini_events_run(tmp_path)

    out = build(d, no_events=False, out_dir=tmp_path / "out")

    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    for name in ("vehicle_km_passenger", "vehicle_km_mixed", "vehicle_km_parcel_only",
                 "vehicle_km_freight_task", "vehicle_km_empty_to_parcel",
                 "vehicle_km_empty_to_passenger", "vehicle_km_rebalancing",
                 "vehicle_km_homing", "vehicle_km_empty_other", "fleet_km_freight"):
        assert ";system;" + name + ";" in long_txt, name


def test_build_writes_the_vehicle_hours_by_use_rows(tmp_path):
    """2026-11-25: the hour twin of vehicle_km_*; needs the reconstruction only, not the
    network, so it must be there even when the links have no geometry."""
    d = _make_mini_events_run(tmp_path)

    out = build(d, no_events=False, out_dir=tmp_path / "out")

    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    for name in ("vehicle_hours_use_passenger", "vehicle_hours_use_idle",
                 "vehicle_hours_use_off_duty", "vehicle_hours_use_empty_to_parcel"):
        assert ";system;" + name + ";" in long_txt, name


def test_corrupt_detour_file_does_not_abort_the_build(tmp_path):
    """Policy of the chi-detour block: a detour file that exists but cannot be read is
    flagged (meta/chi_detour_skipped), never fatal. The parcel-deliveries series added on
    2026-11-25 reads the same file for the segment sizes and must follow that policy."""
    d = _make_mini_events_run(tmp_path)
    (d / "MINI.shareduse_detour_min.csv").write_text("not;the;right;columns\n1;2;3;4\n",
                                                     encoding="utf-8")

    out = build(d, no_events=False, out_dir=tmp_path / "out")

    assert ";meta;chi_detour_skipped;" in (out / "kpis_long.csv").read_text(encoding="utf-8")
    assert (out / "kpi_timeseries.csv").exists()


# Link to the run overview (2026-11-26) ---------------------------------------------------------

def test_board_in_the_run_dir_links_to_the_overview_two_levels_up(tmp_path):
    """<root>/<run>/analysis/kpi_dashboard.html -> <root>/kpi_overview.html, with this run
    pre-selected. A board written elsewhere (--out-dir) has no known way there: no link."""
    d = tmp_path / "DRT_BASELINE_13052025_x y_iter1_jsprit1"
    shutil.copytree(FIX, d)
    out = build(d, no_events=True)
    html = (out / "kpi_dashboard.html").read_text(encoding="utf-8")
    assert 'href="../../kpi_overview.html#sel=DRT_BASELINE_13052025_x%20y_iter1_jsprit1"' in html
    other = build(d, no_events=True, out_dir=tmp_path / "elsewhere")
    assert "kpi_overview" not in (other / "kpi_dashboard.html").read_text(encoding="utf-8")


# Review 2026-11-27 (I2, I4): wiring of the build that no test pinned ---------------------------

def _built_rows(out):
    import csv
    import coverage
    rows = []
    with open(out / "kpis_long.csv", encoding="utf-8") as fh:
        for r in csv.DictReader(fh, delimiter=";"):
            try:
                value = float(r["value"])
            except ValueError:
                continue
            rows.append({"kpi_name": r["kpi_name"], "value": value,
                         coverage.COVERAGE_KEY: r["coverage"]})
    return rows


def test_fleet_km_totals_finds_the_rows_the_extractors_really_write(tmp_path):
    """The freight share needs the van km and the DRT km of the final iteration, looked up by
    row name. Read from a real build, so a rename in an extractor shows here: with both names
    broken the Baseline share became 0 % on unscaled km and the suite stayed green."""
    import build_kpis
    d = tmp_path / "modularrun_copy"
    shutil.copytree(Path(__file__).parent / "fixtures" / "modularrun", d)
    out = build(d, no_events=True, out_dir=tmp_path / "out")

    lmd_km, drt_km = build_kpis.fleet_km_totals(_built_rows(out))

    assert lmd_km == pytest.approx(4047.69)
    # this run has no plateau window: drt_vehicle_km IS its final iteration, there is no twin
    assert drt_km == pytest.approx(48885.5)


def test_fleet_km_totals_takes_the_final_iteration_and_never_a_plateau_mean():
    import build_kpis
    import coverage
    key = coverage.COVERAGE_KEY
    plateau = {"kpi_name": "drt_vehicle_km", "value": 100.0, key: coverage.PLATEAU}
    twin = {"kpi_name": "drt_vehicle_km_final_iteration", "value": 90.0, key: coverage.FINAL_ITERATION}
    short = {"kpi_name": "drt_vehicle_km", "value": 80.0, key: coverage.FINAL_ITERATION}
    assert build_kpis.fleet_km_totals([plateau, twin]) == (None, 90.0)
    assert build_kpis.fleet_km_totals([short]) == (None, 80.0)       # run shorter than the window
    assert build_kpis.fleet_km_totals([plateau]) == (None, None)     # old CSV: a mean, no twin
    assert build_kpis.fleet_km_totals([]) == (None, None)


def test_build_writes_the_parcel_series_of_a_run_with_parcel_persons(tmp_path):
    """1c: segments loaded and dropped off per hour reach kpi_timeseries.csv."""
    import csv
    d = _make_mini_events_run(tmp_path)
    events = d / "MINI.output_events.xml.gz"
    with gzip.open(events, "rt", encoding="utf-8") as fh:
        text = fh.read()
    extra = ('<event time="30000.0" type="PersonEntersVehicle" person="parcel_x_1" vehicle="drt_veh_1"/>\n'
             '<event time="33000.0" type="PersonLeavesVehicle" person="parcel_x_1" vehicle="drt_veh_1"/>\n')
    assert text.count("</events>") == 1
    with gzip.open(events, "wt", encoding="utf-8") as fh:
        fh.write(text.replace("</events>", extra + "</events>"))

    out = build(d, no_events=False, out_dir=tmp_path / "out")

    with open(out / "kpi_timeseries.csv", encoding="utf-8") as fh:
        ts = {(r["series"], int(float(r["hour"]))): float(r["value"])
              for r in csv.DictReader(fh, delimiter=";")}
    assert ts[("parcel_segments_picked_up", 8)] == 1.0
    assert ts[("parcel_segments_delivered", 9)] == 1.0
