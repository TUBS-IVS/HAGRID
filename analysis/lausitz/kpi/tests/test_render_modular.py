# -*- coding: utf-8 -*-
"""Kapsel-Tausch tab (render_modular)."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))


def test_freight_km_tile_shows_the_share_of_the_fleet_km():
    """Part 2 (2026-11-25): the same Fracht-km tile as on the Cargo-Hitching tab."""
    import pandas as pd
    import render
    import render_modular
    kpis = pd.DataFrame([{"kpi_group": "system", "kpi_name": n, "value": v, "unit": "",
                          "source": ""} for n, v in
                         [("fleet_km_freight", 937.0), ("fleet_km_freight_share", 0.036)]])
    empty = pd.DataFrame()
    data = render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=empty,
                          vehicles=empty)
    html, _ = render_modular.build_tab(data, uid="m")
    assert '<div class="v">937 km</div><div class="l">Fracht-km</div>' in html
    assert "3,6 % der Flotten-km" in html


# ------------------------------------------------------- tab rework (2026-11-26, "1d") ---

def _kpis(pairs):
    import pandas as pd
    return pd.DataFrame([{"kpi_group": "modular", "kpi_name": n, "value": v, "unit": "",
                          "source": ""} for n, v in pairs],
                        columns=["kpi_group", "kpi_name", "value", "unit", "source"])


#: A clean day: everything planned was dispatched, completed and delivered on time.
CLEAN = [("delivery_rate", 1.0), ("parcels_delivered", 6052), ("parcels_planned", 6052),
         ("delta_parcels", 0), ("tours_planned", 54), ("tours_dispatched", 54),
         ("tours_completed", 54), ("tour_completion_rate", 1.0),
         ("tours_expired_pending", 0), ("tours_rejected_at_splice", 0),
         ("tours_dispatched_incomplete", 0), ("tours_pending_eod", 0),
         ("parcels_dispatched", 6052), ("parcels_served", 6052),
         ("parcels_unassigned_jsprit", 0), ("parcels_expired_pending", 0),
         ("parcels_dispatched_unserved", 0), ("parcels_pending_eod", 0),
         ("tours_completed_late", 0), ("parcels_served_late", 0), ("parcels_late", 0),
         ("swaps_completed", 108), ("peak_concurrent_swaps", 4), ("retooling_hours", 12.6),
         ("freight_vehicle_hours", 178.0), ("deadhead_km_planned", 727.0),
         ("service_km_planned", 605.0), ("max_parcels_per_tour", 214)]

#: Three tours of two depots. hoy_nord: two complete tours; lauta: one that is still out.
#: tour, district, vehicle, dispatched, capsule aboard, last stop, completed, stops,
#: parcels planned, parcels served, approach+return km, round km, planned s, routed s
TOURS = [
    ("hoy_nord_t0", "hoy_nord", "drt_1", 25200, 26100, 28900, 30000, 20, 100, 100,
     4.0, 6.0, 3000, 4500),
    ("hoy_nord_t1", "hoy_nord", "drt_2", 27000, 27900, 32400, 34200, 30, 140, 140,
     4.0, 10.0, 6000, 7000),
    ("lauta_t0", "lauta", "drt_3", 28800, 29700, 30660, None, 5, 40, 12,
     20.0, 5.0, 4000, 5000),
]


def _tours(rows=TOURS):
    import pandas as pd
    import render
    return pd.DataFrame([("RUN",) + r for r in rows], columns=render._TOURS_COLUMNS)


def _ts(rows):
    import pandas as pd
    return pd.DataFrame([{"run_id": "RUN", "series": s, "hour": h, "value": v, "unit": ""}
                         for s, h, v in rows],
                        columns=["run_id", "series", "hour", "value", "unit"])


def _tab(pairs, tours=None, ts=None, compact=False):
    import pandas as pd
    import render
    import render_modular
    empty = pd.DataFrame()
    data = render.RunData(kpis=_kpis(pairs), ts=ts if ts is not None else _ts([]),
                          provider=empty, iterations=empty, distributions=empty,
                          vehicles=empty)
    if tours is not None:
        data.tours = tours
    return render_modular.build_tab(data, uid="m", compact=compact)


def _chart(js, cid):
    """The config of chart `cid` out of the tab's js."""
    import json
    start = 'mk("' + cid + '", resolveColors('
    assert start in js, cid + " not drawn"
    cfg, _ = json.JSONDecoder().raw_decode(js[js.index(start) + len(start):])
    return cfg


def test_a_clean_day_draws_no_empty_loss_charts():
    """Four bars of zero on an axis from 0 to 1 said less than the tiles "0" above them
    (same rule as on the Cargo-Hitching tab)."""
    html, _ = _tab(CLEAN)
    assert "Tour-Lebenszyklus" in html and "Paket-Lebenszyklus" in html
    for gone in ("Wo Touren verloren gehen", "Wo Pakete verloren gehen", "<h2>Ausfall",
                 "disponiert, "):          # no late tours: the tour tile names none
        assert gone not in html, gone


def test_losses_are_drawn_when_there_are_any():
    changed = ("tours_expired_pending", "parcels_expired_pending")
    pairs = [p for p in CLEAN if p[0] not in changed]
    html, _ = _tab(pairs + [("tours_expired_pending", 3), ("parcels_expired_pending", 280),
                            ("delta_share_undispatched", 1.0)])
    for there in ("Wo Touren verloren gehen", "Wo Pakete verloren gehen", "<h2>Ausfall</h2>",
                  "δ-Zerlegung"):
        assert there in html, there


def test_late_tours_stand_on_the_tour_tile_not_in_a_chart_of_two_units():
    """"Pünktlichkeit (C8)" drew late tours and late parcels as two bars on one axis."""
    pairs = [p for p in CLEAN if p[0] != "tours_completed_late"]
    html, _ = _tab(pairs + [("tours_completed_late", 2)])
    assert "54 disponiert, 2 verspätet" in html
    assert "Pünktlichkeit" not in html


def test_single_bar_and_mixed_unit_charts_are_gone():
    """"Paketdichte" was one bar; "Kapsel-Betrieb" set 108 swaps beside a peak of 4."""
    html, _ = _tab(CLEAN, tours=_tours())
    assert "Paketdichte" not in html and "Kapsel-Betrieb" not in html


def test_tiles_for_tour_duration_parcels_per_tour_and_the_tour_window():
    html, _ = _tab(CLEAN + [("tour_duration_mean_h", 3.4), ("tour_duration_max_h", 4.975),
                            ("parcels_per_tour_mean", 112.07),
                            ("tour_first_dispatch_s", 26160),
                            ("tour_last_completion_s", 50520)])
    assert '<div class="v">3:24 h</div><div class="l">Ø Tourdauer</div>' in html
    assert "längste 4:58 h" in html
    assert '<div class="v">112</div><div class="l">Ø Pakete je Tour</div>' in html
    assert "größte Tour 214" in html
    assert '<div class="v">07:16–14:02</div><div class="l">Tourfenster</div>' in html


def test_freight_hours_tile_says_parcels_per_freight_vehicle_hour():
    html, _ = _tab(CLEAN)
    assert "34,0 Pakete je Stunde" in html           # 6052 / 178


def test_deadhead_tile_says_what_it_counts():
    html, _ = _tab(CLEAN)
    assert '<div class="l">Anfahrt und Rückfahrt</div>' in html
    assert "727 von 1.332 km Tourstrecke (Plan)" in html
    assert '<div class="l">Deadhead-Anteil</div>' not in html


def test_tours_per_hour_chart_shows_started_and_finished_tours():
    ts = _ts([("modular_tours_dispatched", 7, 2), ("modular_tours_dispatched", 8, 1),
              ("modular_tours_completed", 8, 1), ("modular_tours_completed", 9, 1),
              ("parcels_delivered", 7, 30), ("parcels_delivered", 8, 5)])
    html, js = _tab(CLEAN, tours=_tours(), ts=ts)
    assert "Touren im Tagesverlauf" in html
    cfg = _chart(js, "c_m_thour_m")
    assert cfg["data"]["labels"] == ["7:00", "8:00", "9:00"]
    assert [(d["label"], d["data"]) for d in cfg["data"]["datasets"]] \
        == [("gestartet", [2, 1, 0]), ("beendet", [0, 1, 1])]
    assert "Zugestellte Pakete je Stunde" in html


def test_duration_by_section_per_depot_is_the_mean_of_the_completed_tours():
    _, js = _tab(CLEAN, tours=_tours())
    cfg = _chart(js, "c_m_sect_m")
    # lauta has no completed tour: no bar.
    # hoy_nord: (900+900)/2 s, (2800+4500)/2 s, (1100+1800)/2 s
    assert cfg["data"]["labels"] == ["hoy_nord"]
    got = {d["label"]: d["data"] for d in cfg["data"]["datasets"]}
    assert got == {"Anfahrt und Kapsel aufnehmen": [0.25],
                   "Zustellung": [round(3650 / 3600, 2)],
                   "Rückfahrt und Kapsel absetzen": [round(1450 / 3600, 2)]}
    assert cfg["options"]["scales"]["x"]["stacked"] and cfg["options"]["indexAxis"] == "y"
    # three sections, three colours, told apart by the legend
    assert [d["__slot"] for d in cfg["data"]["datasets"]] == [0, 1, 2]


def test_planned_km_per_depot_replace_the_two_bar_chart_when_tours_are_known():
    _, js = _tab(CLEAN, tours=_tours())
    cfg = _chart(js, "c_m_km_m")
    assert cfg["data"]["labels"] == ["lauta", "hoy_nord"]       # largest total first
    got = {d["label"]: d["data"] for d in cfg["data"]["datasets"]}
    assert got == {"Anfahrt und Rückfahrt": [20.0, 8.0], "Zustellrunde": [5.0, 16.0]}
    # a board built without events keeps the plain two bars
    _, js_plain = _tab(CLEAN)
    assert _chart(js_plain, "c_m_km_m")["data"]["labels"]         == ["Zustellrunde", "Anfahrt und Rückfahrt"]


def test_duration_histogram_bins_completed_tours_by_half_hours():
    _, js = _tab(CLEAN, tours=_tours())
    cfg = _chart(js, "c_m_dur_m")
    # 4800 s = 1:20 -> bin from 1:00; 7200 s = 2:00 -> bin from 2:00; the one between is empty
    assert cfg["data"]["labels"] == ["1:00", "1:30", "2:00"]
    assert cfg["data"]["datasets"][0]["data"] == [1, 0, 1]


def test_depot_table_compares_the_depots_and_sums_them():
    html, _ = _tab(CLEAN + [("peak_concurrent_swaps_hoy_nord", 4),
                            ("peak_concurrent_swaps_lauta", 1)], tours=_tours())
    assert "Depots im Vergleich" in html
    assert ("<tr><td>hoy_nord</td><td>2</td><td>50</td><td>240</td><td>120</td>"
            "<td>1:40 h</td><td>8,0</td><td>16,0</td><td>33,3 %</td><td>4</td></tr>") in html
    # the tour still out has no duration yet
    assert ("<tr><td>lauta</td><td>1</td><td>5</td><td>12</td><td>40</td>"
            "<td>–</td><td>20,0</td><td>5,0</td><td>80,0 %</td><td>1</td></tr>") in html
    assert ("<td>Summe</td><td>3</td><td>55</td><td>252</td><td>93</td>"
            "<td>1:40 h</td><td>28,0</td><td>21,0</td><td>57,1 %</td><td></td>") in html


def test_all_tours_are_listed_folded_away():
    html, _ = _tab(CLEAN, tours=_tours())
    assert "<h2>Alle Touren</h2>" in html and "3 Touren" in html
    assert ("<tr><td>hoy_nord_t0</td><td>hoy_nord</td><td>drt_1</td><td>07:00</td>"
            "<td>07:15</td><td>08:01</td><td>08:20</td><td>1:20 h</td><td>20</td>"
            "<td>100</td><td>4,0</td><td>6,0</td><td>1:15 h</td></tr>") in html
    assert ("<td>lauta_t0</td><td>lauta</td><td>drt_3</td><td>08:00</td><td>08:15</td>"
            "<td>08:31</td><td>–</td><td>–</td>") in html


def test_fleet_use_charts_are_the_ones_of_the_cargo_hitching_tab():
    html, js = _tab(CLEAN + [("vehicle_km_passenger", 42963.0),
                             ("vehicle_km_freight_task", 1293.0), ("vehicle_km_mixed", 0),
                             ("vehicle_hours_use_freight_task", 178.0),
                             ("vehicle_hours_use_idle", 1338.0)], tours=_tours())
    assert "Fracht im Flottenbetrieb" in html
    assert _chart(js, "c_m_kmuse_m")["data"]["labels"] == ["nur Fahrgäste", "Fracht-Tour"]
    assert _chart(js, "c_m_vh_m")["data"]["labels"] == ["Fracht-Tour", "Leerlauf"]
    cfg = _chart(js, "c_m_depot_m")
    assert cfg["data"]["labels"] == ["hoy_nord", "lauta"]
    assert [(d["label"], d["data"]) for d in cfg["data"]["datasets"]] \
        == [("Pakete", [240, 12]), ("Stopps", [50, 5])]


def test_swap_peak_per_depot_is_a_chart_of_its_own():
    _, js = _tab(CLEAN + [("peak_concurrent_swaps_hoy_nord", 4),
                          ("peak_concurrent_swaps_lauta", 1)])
    cfg = _chart(js, "c_m_swaps_m")
    assert cfg["data"]["labels"] == ["hoy_nord", "lauta"]
    assert cfg["data"]["datasets"][0]["data"] == [4.0, 1.0]
    # swaps are counted: no ticks at 0,5
    assert cfg["options"]["scales"]["x"]["ticks"]["precision"] == 0


def test_compact_tab_keeps_to_the_lifecycle():
    html, _ = _tab(CLEAN, tours=_tours(), compact=True)
    assert "Tour-Lebenszyklus" in html
    for gone in ("Touren im Tagesverlauf", "Fracht im Flottenbetrieb", "Preis der Kopplung",
                 "Alle Touren", "Depots im Vergleich"):
        assert gone not in html, gone


def test_sections_chart_puts_the_depot_with_the_longest_tours_first():
    rows = TOURS + [("witt_t0", "witt", "drt_4", 30000, 31000, 45000, 46000, 9, 50, 50,
                     3.0, 3.0, 9000, 9500)]
    _, js = _tab(CLEAN, tours=_tours(rows))
    assert _chart(js, "c_m_sect_m")["data"]["labels"] == ["witt", "hoy_nord"]


def test_depot_chart_of_a_board_without_tour_table_reads_the_planned_districts():
    """A board built without events: parcels and stops per depot from the routed carriers.
    district_segments_* are pooled stops in this arm, not parcel segments."""
    _, js = _tab(CLEAN + [("district_parcels_lauta", 338), ("district_segments_lauta", 81),
                          ("district_parcels_hoy_nord", 1886),
                          ("district_segments_hoy_nord", 252)])
    cfg = _chart(js, "c_m_depot_m")
    assert cfg["data"]["labels"] == ["hoy_nord", "lauta"]
    assert [(d["label"], d["data"]) for d in cfg["data"]["datasets"]] \
        == [("Pakete", [1886, 338]), ("Stopps", [252, 81])]
