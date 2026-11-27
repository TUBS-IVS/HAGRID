# -*- coding: utf-8 -*-
"""1c tab: the parcel balance. Numbers are the real f140 chi900 s1337 run (2026-09-04)."""
import json
import sys
from pathlib import Path

import pandas as pd

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import render  # noqa: E402
import render_shareduse  # noqa: E402


def _data(pairs):
    kpis = pd.DataFrame([{"kpi_group": "freight", "kpi_name": n, "value": v, "unit": "",
                          "source": ""} for n, v in pairs])
    empty = pd.DataFrame()
    return render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=empty, vehicles=empty)


_REAL = [("parcels_in_demand", 6052), ("parcels_drt_borne", 5946), ("parcels_delivered", 6037),
         ("parcels_delivered_after_window", 0), ("parcels_walked", 91),
         ("parcels_dropped_at_depot_link", 15), ("parcels_undelivered", 0),
         ("delivery_rate", 0.997521)]


def test_delivered_tile_matches_the_delivery_rate_and_names_the_walk_channel():
    """Until 2026-09-29 the tile showed the DRT-borne 5,946 right next to a rate of 99.75 %
    (= 6,037 / 6,052), so the two tiles did not agree and the 91 walked parcels were nowhere."""
    html, _ = render_shareduse.build_tab(_data(_REAL), uid="s")
    assert "6.037" in html
    assert "91 zu Fuß" in html


def test_parcel_balance_chart_shows_every_channel():
    html, js = render_shareduse.build_tab(_data(_REAL), uid="s")
    assert "Paket-Bilanz" in html
    line = next(l for l in js.splitlines() if "c_s_parcels_s" in l)
    for label in ("Nachfrage", "per DRT", "zu Fuß", "Hoftor-Verwurf", "nicht zugestellt"):
        assert json.dumps(label) in line   # the chart config is JSON (ß -> ß)
    # a balance that adds up carries no warning (the broken twin is the next test)
    assert "Paketbilanz geht nicht auf" not in html


def test_parcel_balance_that_does_not_add_up_is_flagged():
    broken = [(n, 5900 if n == "parcels_drt_borne" else v) for n, v in _REAL]
    html, _ = render_shareduse.build_tab(_data(broken), uid="s")
    assert "Paketbilanz geht nicht auf" in html


def test_parcel_balance_with_after_window_drops_still_adds_up():
    """Final review: parcels_drt_borne now includes the parcels dropped off after their
    window, and the handler's parcels_undelivered (submitted - in-window) counts them too.
    The "nicht zugestellt" bar must take them out again, or a run with late drop-offs
    shows a balance that does not add up (and counts the late parcels twice)."""
    late = 46
    pairs = [(n, v + late if n == "parcels_undelivered" else v) for n, v in _REAL
             if n != "parcels_delivered_after_window"] + [("parcels_delivered_after_window", late)]
    html, _ = render_shareduse.build_tab(_data(pairs), uid="s")
    assert "Paketbilanz geht nicht auf" not in html


def test_run_without_walk_channel_keeps_the_old_tile():
    """Pre-2026-08-26 CSVs (or an unconfirmed walk channel) have no parcels_walked row."""
    old = [(n, 5946 if n == "parcels_delivered" else v) for n, v in _REAL
           if n != "parcels_walked"]
    html, _ = render_shareduse.build_tab(_data(old), uid="s")
    assert "5.946" in html
    assert "zu Fuß" not in html.split("Paket-Bilanz")[0]


def test_vintage_caveat_is_dropped_when_the_run_proves_it_is_post_fix():
    """The caveat about pre-2026-08-13 detour files appeared on every 1c board, also on a run
    of 2026-11-23. chi_detour now marks runs whose metadata proves a later code state."""
    rows = _REAL + [("chi_detour_segments_evaluated", 956), ("chi_detour_post_fix", 1)]
    assert "Versionsstempel" not in render_shareduse._caveats(_data(rows).kpis, None)


def test_vintage_caveat_stays_without_that_proof():
    rows = _REAL + [("chi_detour_segments_evaluated", 956)]
    assert "Versionsstempel" in render_shareduse._caveats(_data(rows).kpis, None)


# Dashboard package part 2 (2026-11-25): the freight side of 1c, readable next to the LMD tab.
# Numbers are L2 (v2_L2_1c_f140, 2026-11-23) where they exist.

_L2 = [("delivery_rate", 0.998843), ("parcels_delivered", 6045), ("parcels_late", 0),
       ("segments_delivered", 956), ("segments_injected", 956), ("segments_submitted", 956),
       ("segments_window_expired", 0), ("segments_never_submitted", 0),
       ("segments_rejected_final", 0), ("segments_pending_eod", 0),
       ("segments_pending_open", 0), ("share_channel_door", 1), ("share_channel_locker", 0),
       ("vehicle_hours_passenger", 634.785), ("vehicle_hours_freight", 271.188),
       ("vehicle_hours_rebalancing", 71.8031), ("vehicle_hours_homing", 37.1972),
       ("vehicle_km_mixed", 456.0), ("vehicle_km_passenger", 20000.0),
       ("vehicle_km_parcel_only", 1921.0), ("vehicle_km_freight_task", 0.0),
       ("vehicle_km_empty_to_parcel", 1568.0), ("vehicle_km_empty_to_passenger", 2000.0),
       ("vehicle_km_rebalancing", 900.0), ("vehicle_km_homing", 400.0),
       ("vehicle_km_empty_other", 0.0),
       ("fleet_km_freight", 3489.0), ("fleet_km_freight_share", 0.1198),
       ("fleet_km_freight_share_incl_mixed", 0.1355),
       ("district_parcels_hoy_nord", 1886), ("district_segments_hoy_nord", 274),
       ("district_parcels_spreetal", 89), ("district_segments_spreetal", 27)]


def _tab(rows, ts=None):
    data = _data(rows)
    if ts is not None:
        data.ts = pd.DataFrame(ts, columns=["series", "hour", "value"])
    return render_shareduse.build_tab(data, uid="s")


def test_freight_km_tile_shows_the_km_and_their_share_of_the_fleet_km():
    html, _ = _tab(_L2)
    assert '<div class="v">3.489 km</div><div class="l">Fracht-km</div>' in html
    assert "12,0 % der Flotten-km" in html


def test_freight_hours_tile_carries_parcels_per_freight_vehicle_hour():
    """6.045 parcels / 271,2 h = 22,3 -- the figure to read next to the Baseline's parcels
    per tour hour."""
    html, _ = _tab(_L2)
    assert '<div class="v">271,2 h</div><div class="l">Fracht-Fahrzeugstunden</div>' in html
    assert "22,3 Pakete je Fracht-Fzg-h" in html


def test_parcels_per_segment_is_a_tile_not_a_one_bar_chart():
    html, js = _tab(_L2)
    assert '<div class="v">6,3</div><div class="l">Ø Pakete je Segment</div>' in html
    assert "Mitnahme-Kontext" not in html


def test_fleet_use_group_charts_km_and_hours_by_use():
    html, js = _tab(_L2)
    assert "<h2>Fracht im Flottenbetrieb</h2>" in html
    assert "Fahrleistung nach Nutzung [km]" in html
    assert "Fahrzeugstunden nach Nutzung [h]" in html
    assert '"nur Pakete"' in js and '"leer zum Paket"' in js
    assert '"sonst leer"' not in js            # a class with 0 km is left out


def test_submissions_per_hour_are_the_rides_with_parcels_minus_the_passenger_rides():
    """The hourly rides are bucketed by departureTime, i.e. the hour the segment is
    SUBMITTED at the depot -- not the hour a vehicle loads it. Until 2026-11-25 the chart
    called this "Abholung", which read as "loaded at 10:00, delivered at 18:00"."""
    ts = [("drt_rides_incl_parcels", 8, 400.0), ("drt_rides", 8, 250.0),
          ("drt_rides_incl_parcels", 9, 300.0), ("drt_rides", 9, 300.0)]
    html, js = _tab(_L2, ts)
    assert "Paket-Segmente je Stunde (Einreichung)" in html
    assert "(Abholung)" not in html
    assert '"data": [150.0, 0.0]' in js


def test_districts_chart_lists_parcels_and_segments_per_depot_district():
    html, js = _tab(_L2)
    assert "Pakete und Segmente je Zustellbezirk" in html
    assert '"hoy_nord"' in js and '"spreetal"' in js


def test_loss_chart_is_left_out_when_nothing_was_lost():
    html, _ = _tab(_L2)
    assert "Wo Segmente verloren gehen" not in html


def test_loss_chart_stays_when_segments_were_lost():
    rows = [(n, 12 if n == "segments_window_expired" else v) for n, v in _L2]
    html, _ = _tab(rows)
    assert "Wo Segmente verloren gehen" in html


def test_channel_share_chart_needs_a_second_channel():
    """share_channel_locker is not a variable of the model (METHODS-LOG 2.10): with 100 %
    door delivery the chart was a single full bar."""
    html, _ = _tab(_L2)
    assert "Kanal-Anteile" not in html
    rows = [(n, {"share_channel_door": 0.8, "share_channel_locker": 0.2}.get(n, v))
            for n, v in _L2]
    html, _ = _tab(rows)
    assert "Kanal-Anteile" in html


def test_a_run_without_the_new_rows_renders_the_old_tab():
    """Boards built before part 2 have no vehicle_km_* rows: no new tile, no new group."""
    html, _ = _tab(_REAL)
    assert "Fracht-km" not in html
    assert "Fracht im Flottenbetrieb" not in html


def test_tab_notes_are_marks_not_banner_boxes():
    """User 2026-11-25: the yellow boxes were too dominant."""
    rows = _REAL + [("chi_detour_segments_evaluated", 956)]
    assert 'class="warnbanner"' not in render_shareduse._caveats(_data(rows).kpis, None)
    assert 'class="note"' in render_shareduse._caveats(_data(rows).kpis, None)
    broken = [(n, v + 5 if n == "parcels_walked" else v) for n, v in _REAL]
    warn = render_shareduse._balance_warning(_data(broken).kpis)
    assert 'class="warnbanner"' not in warn
    assert '<span class="notel">Paketbilanz geht nicht auf</span>' in warn


# The three small changes of 2026-11-25 ---------------------------------------------------------

_USE_HOURS = [("vehicle_hours_use_passenger", 600.0), ("vehicle_hours_use_mixed", 14.0),
              ("vehicle_hours_use_parcel_only", 120.0), ("vehicle_hours_use_freight_task", 0.0),
              ("vehicle_hours_use_empty_to_parcel", 150.0),
              ("vehicle_hours_use_empty_to_passenger", 90.0),
              ("vehicle_hours_use_rebalancing", 71.8), ("vehicle_hours_use_homing", 37.2),
              ("vehicle_hours_use_idle", 1912.3), ("vehicle_hours_use_off_duty", 2112.8)]


def test_hours_chart_uses_the_km_classes_and_shows_idle_when_the_rows_exist():
    html, js = _tab(_L2 + _USE_HOURS)
    assert '"Leerlauf"' in js and '"nur Pakete"' in js and '"Anfahrt und Halt Paket"' in js
    assert '"Frachtdienst"' not in js          # the four profile categories are replaced


def test_hours_chart_falls_back_to_the_profile_categories_on_older_boards():
    html, js = _tab(_L2)
    assert '"Frachtdienst"' in js and '"Leerlauf"' not in js


def _dist(series):
    return pd.DataFrame([{"series": series, "bin_lo": 0.0, "bin_hi": 100.0, "value": 5.0,
                          "unit": "segments"}])


def test_detour_histogram_title_says_what_the_bins_hold():
    """"Verteilung zugestellt" read like a distribution over insertions. A bin holds
    segments by the SMALLEST detour any evaluated insertion offered them."""
    data = _data(_L2 + [("chi_detour_segments_evaluated", 956)])
    data.distributions = _dist("chi_detour_min_delivered")
    html, _ = render_shareduse.build_tab(data, uid="s")
    assert "Kleinster angebotener Umweg je Segment: zugestellt" in html
    assert "Verteilung zugestellt" not in html


def test_parcel_flow_chart_shows_submission_pickup_and_delivery_per_hour():
    ts = [("drt_rides_incl_parcels", 8, 400.0), ("drt_rides", 8, 250.0),
          ("parcel_segments_picked_up", 8, 30.0), ("parcel_segments_picked_up", 11, 120.0),
          ("parcel_segments_delivered", 8, 20.0), ("parcel_segments_delivered", 11, 130.0),
          ("parcels_delivered", 8, 100.0), ("parcels_delivered", 11, 800.0)]
    html, js = _tab(_L2, ts)
    assert "Paket-Segmente je Stunde: Einreichung, Abholung, Zustellung" in html
    assert '"Einreichung"' in js and '"Abholung"' in js and '"Zustellung"' in js
    assert '"labels": ["8:00", "11:00"]' in js
    assert '"data": [150.0, 0.0]' in js          # submitted
    assert '"data": [30.0, 120.0]' in js         # loaded
    assert '"data": [20.0, 130.0]' in js         # dropped off
    assert "Zugestellte Pakete je Stunde" in html


def test_depot_wait_tile_shows_median_and_p90():
    rows = _L2 + [("parcel_depot_wait_median_s", 1140.0), ("parcel_depot_wait_p90_s", 13920.0),
                  ("parcel_depot_wait_over_60min_share", 0.27)]
    html, _ = _tab(rows)
    assert '<div class="v">19 min</div><div class="l">Wartezeit am Depot (Median)</div>' in html
    assert "P90: 232 min" in html and "27,0 % über 60 min" in html


def test_gate_evaluations_tile_says_what_it_counts():
    """User 2026-11-25: "1.688.422 Gate-Auswertungen" did not say what is counted. It is
    the number of candidate insertions checked against chi over the day; a waiting segment
    is retried again and again, hence the size."""
    rows = _L2 + [("chi_detour_evaluations_total", 1688422),
                  ("chi_detour_segments_evaluated", 945)]
    html, _ = _tab(rows)
    assert '<div class="l">Geprüfte Einfügungen</div>' in html
    assert "1.787 je Segment" in html
    assert "Gate-Auswertungen" not in html
    assert "immer wieder neu versucht" in html        # the tooltip explains the size
