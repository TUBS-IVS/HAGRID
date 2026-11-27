# -*- coding: utf-8 -*-
"""DRT tab renderer -- HAGRID Run-Dashboard v2 Plan C (Task 5 + 6).

Task 5 delivered the module skeleton and the 22-tile headline set
(`_tiles`). Task 6 fills the chart seam: Tagesverlauf (hourly profile),
Verteilungen (wait/tour-duration/tour-distance histograms), Besetzung &
Modal Split (occupancy decomposition + modal split), Konvergenz
(iteration series) and Service-Zeit Detail (per-vehicle occupied hours).
The map block (Plan D) is inserted after the tiles when supplied by the
caller.

Tile spec: see `.superpowers/sdd/task-5-brief.md` ("THE 22-TILE DRT SET").
Chart spec: see `.superpowers/sdd/task-6-brief.md` (exact 15-chart list).
Every tile/chart is guarded by its source KPI/series/rows being absent, so
runs without event reconstruction (no_events) or without Plan-D-only
series (drt_tour_distance/occ_km) simply render fewer tiles/charts."""
import json

import extract_drt
import pax_only
import render
from render import (_kpi, _kpi_source, _tile, _fmt_de, _fmt_pct, _panel, _series,
                     chart_js, MODE_SLOTS, _donut)

# German labels for the modal-split donut segments (chart 10); unknown mode
# ids fall back to the raw kpi_name suffix.
_MODE_LABELS_DE = {"car": "Pkw", "ride": "Mitfahrt", "walk": "Fuß",
                    "bike": "Rad", "drt": "DRT", "pt": "ÖV"}

# Bottom-up placeholder cost rate (kept in sync with economics.py: 20 EUR/h
# labour + 5 EUR/h vehicle = 25 EUR/veh-shift-h, Rudolph ~80/20 split).
_COST_TIP = (
    "PLATZHALTER-Kostenfunktion (Beschluss 2026-07-02, noch zu praezisieren): "
    "25 EUR je Flotten-Schichtstunde (20 EUR/h Personal + 5 EUR/h Fahrzeug, "
    "Rudolph ~80/20 Personal/Fahrzeug). Nur direkte Kosten, KEIN Overhead. "
    "Literatur-Benchmark: Currie & Fournier (2020, Transport Policy), "
    "DRT-Vollkosten je Fahrzeug-Stunde. 3. Aera (2009-2019) Median ~110 AU$2019 "
    "= 68 EUR/h (2. Aera ~60 AU$ = 37 EUR/h). Vollkosten inkl. "
    "Overhead/Verwaltung - Obergrenze zum Bottom-up-Platzhalter. "
    "Studie: hohe Kosten je Fzg-h korrelieren signifikant mit DRT-Einstellung."
)

# Unified cost model (Lausitz). Every caveat here is load-bearing: the tile
# shows one euro figure, and each of these sentences is a reason it is not
# the number a reader might assume it is.
_COST_TIP_UNIFIED = (
    "DIREKTE BETRIEBSKOSTEN aus cost_parameters.csv v0.7-draft: Personal, "
    "Fahrzeugkapital, Verschleiss, Energie. NICHT Systemgesamtkosten - ohne "
    "Leitstelle, Buchungsplattform, Werkstatt, Depot und Verwaltung "
    "(overhead_factor = 0, kuerzt sich in jedem Verhaeltnis zwischen Armen "
    "exakt heraus). Personal = c_time x durH, durH = Spanne erste bis letzte "
    "Aufgabe inkl. Standzeit (Nutzerentscheidung 2026-08-28); die Wahl der "
    "Basis dreht das Vorzeichen des Armvergleichs. VORBEHALT: Fahrzeuge sind "
    "im Mittel 16 h aktiv, also ueber dem ArbZG-Maximum von 10 h - der Satz "
    "unterstellt freien Fahrerwechsel ohne Mindestschicht und ohne bezahlte "
    "Uebergabe. Ueberstundenzuschlag und Abendzuschlag sind NICHT "
    "instrumentiert (Faktor 0 bzw. fehlende Tageszeitaufloesung). "
    "In 1c/1d gibt es kein EUR/Fahrt oder EUR/Paket: ein Fahrzeug traegt "
    "beide Dienste, die Aufteilung braucht die Massenzuteilung aus "
    "METHODS-LOG 2.26. Arme sind ueber die Tagessumme bei gleicher "
    "Aufgabe zu vergleichen."
)


def _tip_src(desc, kpis, name):
    """Tooltip text plus the row's ACTUAL `source` column (E4). On a
    Shared-Use run pax_only.apply_overrides swaps the canonical row for its
    pax-only correction, so hardcoding "drt_customer_stats" here would cite
    the wrong basis exactly on the runs where the basis matters. Rows without
    a source (reduced test fixtures) get the plain description."""
    src = _kpi_source(kpis, name)
    return desc + ((" Quelle: " + src + ".") if src else "")


# ---------------------------------------------------------------------------
# 1d MODULAR contamination banner (Task 4, review I1/I8/I4 -- METHODS-LOG
# 2.14 points 3-4). Same note mark (render.note, a small "(i)" with tooltip since
# 2026-11-25) as the Konvergenz group below, reused rather than re-invented: on a run
# without either meta marker row (baseline/Shared-Use/LMD/no-events builds
# that predate Task 3) both helpers return "" and every affected tile/chart
# renders byte-identical to before.
# ---------------------------------------------------------------------------
_MODULAR_BADGE_HTML = render.note("enthaelt Frachtanteil, s. METHODS-LOG 2.14")


def _noted_tile(tile_html, note_html):
    """The tile with its note mark beside the label ("" -> unchanged)."""
    if not note_html:
        return tile_html
    return tile_html.replace('</div><div class="s">', note_html + '</div><div class="s">', 1)


def _noted_panel(panel_html, note_html):
    """The chart panel with its note mark inside the <h3> ("" -> unchanged)."""
    if not note_html:
        return panel_html
    return panel_html.replace("</h3>", note_html + "</h3>", 1)

#: Exactly the tiles review found publishing 1d MODULAR freight-contaminated
#: values with no marker: extract_drt.MODULAR_UNCORRECTABLE's drt_vehicle_km
#: (its tile, #7 "Fahrzeug-km", also carries drt_empty_ratio as a sub-line --
#: one tile, one call site, so only the tile's own KPI name is listed here;
#: drt_dp_over_dt has no tile at all) and fleet_utilisation_by_trips, plus
#: extract_drt.MODULAR_FREIGHT_IN_WINDOW in full. Kept as its own literal here
#: (not derived from those two extract_drt tuples): which KPIs get a DASHBOARD
#: badge is a render decision, not extract_drt's correction bookkeeping, even
#: though today the two happen to agree.
_MODULAR_BADGE_KPIS = frozenset((
    "drt_vehicle_km", "fleet_utilisation_by_trips",
    "service_ratio_active", "fleet_utilisation_by_time", "mean_pax_aboard",
    "drt_tour_hours_total",
))


def _contamination_badge(kpis, kpi_name):
    """The contamination badge for one tile's KPI, or "" when either the tile's
    KPI is not one of the affected `_MODULAR_BADGE_KPIS` (a coding mistake at
    the call site should never leak a badge onto an unrelated tile) or the
    `meta/modular_contaminated_kpis` marker row (Task 3, extract_drt) is
    absent from this run's kpis (baseline/Shared-Use/LMD runs, or a 1d run
    whose CSVs predate Task 3)."""
    if kpi_name not in _MODULAR_BADGE_KPIS:
        return ""
    if _kpi(kpis, extract_drt.MODULAR_CONTAMINATION_KPI) is None:
        return ""
    return _MODULAR_BADGE_HTML


def _secondary_contamination_badge(kpis):
    """Same badge, gated on the SECONDARY marker (meta/modular_secondary_contaminated,
    Task 3) instead of the primary one -- for the chart/table consumers
    (kpi_distributions.csv's occupancy decomposition + tour-duration series,
    kpi_vehicles.csv's per-vehicle occupied time) that carry no provenance
    channel of their own (METHODS-LOG 2.14 point 4)."""
    if _kpi(kpis, "modular_secondary_contaminated") is None:
        return ""
    return _MODULAR_BADGE_HTML


def _tiles(data):
    kpis = data.kpis
    t = []

    def _ctile(name, *args, **kw):
        # C10a: every tile carries its KPI's coverage marker (Plateau It. a-b / Iteration N)
        return _tile(*args, cov=render.coverage_label(kpis, name), **kw)

    # 1. DRT-Modal-Anteil
    v = _kpi(kpis, "modal_share_drt")
    if v is not None:
        t.append(_ctile("modal_share_drt", _fmt_pct(v), "DRT-Modal-Anteil",
                        tip=_tip_src("Anteil DRT an allen Wegen (letzte Iteration).",
                                     kpis, "modal_share_drt")))

    # 2. DRT-Fahrten [sub: drt_passengers Pax]
    v = _kpi(kpis, "drt_rides")
    if v is not None:
        pax = _kpi(kpis, "drt_passengers")
        sub = (_fmt_de(pax) + " Pax") if pax is not None else ""
        t.append(_ctile("drt_rides", _fmt_de(v), "DRT-Fahrten", sub,
                        tip=_tip_src("Bediente DRT-Legs (Abdeckung: s. Zeile unter dem Wert).",
                                     kpis, "drt_rides")))

    # 3. Wartezeit (Median) [sub: wait_p95]
    v = _kpi(kpis, "wait_median")
    if v is not None:
        p95 = _kpi(kpis, "wait_p95")
        sub = ("P95: " + _fmt_de(p95 / 60.0, 1) + " min") if p95 is not None else ""
        t.append(_ctile("wait_median", _fmt_de(v / 60.0, 1) + " min", "Wartezeit (Median)", sub,
                        tip=_tip_src("Fahrgast-Wartezeit von Anfrage-Submission bis "
                                     "Einstieg, Median.", kpis, "wait_median")))

    # 4. Wartezeit (Ø) [sub: wait_below_15min "< 15 min"]
    v = _kpi(kpis, "wait_mean")
    if v is not None:
        w15 = _kpi(kpis, "wait_below_15min")
        sub = (_fmt_pct(w15) + " < 15 min") if w15 is not None else ""
        t.append(_ctile("wait_mean", _fmt_de(v / 60.0, 1) + " min", "Wartezeit (Ø)", sub,
                        tip=_tip_src("Fahrgast-Wartezeit von Anfrage-Submission bis "
                                     "Einstieg, arithmetisches Mittel.", kpis, "wait_mean")))

    # 5. Ablehnungsquote [sub: drt_rejections abs.]
    v = _kpi(kpis, "drt_rejection_rate")
    if v is not None:
        rej = _kpi(kpis, "drt_rejections")
        sub = (_fmt_de(rej) + " abgelehnt") if rej is not None else ""
        # C10a (B6a carry): the rate counts ALL rejections; the operating-window ones apart
        outside = _kpi(kpis, "drt_rejections_outside_window")
        if outside is not None:
            sub += " · davon " + _fmt_de(outside) + " außerhalb Betriebsfenster"
            # review I3: on 1c the rate is pax-only (final iteration) while the window count
            # is the stock plateau mean incl. parcel requests -- the sub-line names its basis
            out_cov = render.coverage_label(kpis, "drt_rejections_outside_window")
            mixed = _kpi(kpis, pax_only.CONTAMINATION_KPI) is not None
            if mixed or out_cov != render.coverage_label(kpis, "drt_rejection_rate"):
                sub += (" (" + ", ".join(x for x in (out_cov, "inkl. Paketanfragen" if mixed
                                                     else "") if x) + ")")
        t.append(_ctile("drt_rejection_rate", _fmt_pct(v, 2), "Ablehnungsquote (alle Ablehnungen)",
                        sub,
                        tip=_tip_src("rejections/(rides+rejections) ueber ALLE Ablehnungen: "
                                     "Anfragen ohne machbare Einfuegung und, mit Betriebsfenster, "
                                     "Anfragen ausserhalb des Fensters (outside_drt_service_window)"
                                     ".", kpis, "drt_rejection_rate")))

    # 6. Fahrzeuge
    v = _kpi(kpis, "drt_vehicles")
    if v is not None:
        t.append(_ctile("drt_vehicles", _fmt_de(v), "Fahrzeuge",
                        tip="DVRP-Flotte (drt_vehicle_stats vehicles; Abdeckung: s. Zeile "
                            "unter dem Wert)."))

    # 6b. Bedienspitze (spec 4.9, Task A16) -- events only. Replaces v1's
    # MATSim idle-vehicle minimum, which is deliberately not shown anywhere.
    v = _kpi(kpis, "service_peak_vehicles")
    if v is not None:
        at = _kpi(kpis, "service_peak_time_s")
        sub = (_fmt_clock(at) + " Uhr") if at is not None else ""
        t.append(_ctile("service_peak_vehicles", _fmt_de(v, 1) + " Fzg", "Bedienspitze (Fahrgast)",
                        sub,
                        tip="Maximum ueber 5-min-Intervalle der mittleren Zahl Fahrzeuge "
                            "mit Fahrgast an Bord oder auf Anfahrt zu einem Fahrgast "
                            "(ohne Rebalancing, ohne Heimfahrt, ohne reinen Paket"
                            "betrieb). Aus Tasks und Fahrgast-IDs der Event-"
                            "Rekonstruktion; Untertitel = Intervallbeginn."))

    # 6c. the fleet's own peak: with freight on the fleet (1c, 1d) it is not the passenger peak
    v = _kpi(kpis, "fleet_in_use_peak_vehicles")
    if v is not None:
        at = _kpi(kpis, "fleet_in_use_peak_time_s")
        fleet = _kpi(kpis, "drt_vehicles")
        subs = [_fmt_clock(at) + " Uhr"] if at is not None else []
        if fleet is not None:
            subs.append("von " + _fmt_de(fleet))
        t.append(_ctile("fleet_in_use_peak_vehicles", _fmt_de(v, 1) + " Fzg",
                        "Fahrzeuge im Einsatz (Spitze)", " \u00b7 ".join(subs),
                        tip="Maximum ueber 5-min-Intervalle der mittleren Zahl Fahrzeuge im "
                            "Einsatz: Fahrgastbetrieb, Fracht und Rebalancing (ohne Heimfahrt "
                            "zum Betriebsende, ohne Leerlauf). Mit Fracht auf der Flotte "
                            "liegt diese Spitze nicht bei der Bedienspitze der Fahrgaeste."))

    # 7. Fahrzeug-km [sub: drt_empty_ratio Leeranteil] -- B6b review I2: incl. the homing
    # residual when the run has it (v2), MATSim's drt_vehicle_km with "nicht verfügbar" on v1.
    # C10a fix round 1 (review I1): one basis -- the final iteration (twin km + residual).
    v, with_residual, vkm_name = render.vehicle_km_headline_row(kpis)
    if v is not None:
        empty_ratio = _kpi(kpis, "drt_empty_ratio")
        subs = [(_fmt_pct(empty_ratio) + " Leeranteil")] if empty_ratio is not None else []
        km_final = _kpi(kpis, "drt_vehicle_km" + render.FINAL_TWIN_SUFFIX,
                        _kpi(kpis, "drt_vehicle_km", float("nan")))
        if with_residual:
            label = "Fahrzeug-km inkl. Restweg"
            tip = ("Fahrzeugkm aus MATSim drt_vehicle_stats der letzten Iteration (totalDistance, "
                   "autoritativ: " + _fmt_de(km_final, 1) + " km) plus "
                   "Heimfahrt-Restweg zum eigenen Depot bei Simulationsende ("
                   + _fmt_de(_kpi(kpis, "homing_residual_km", float("nan")), 1) + " km, nur noch "
                   "nicht befahrene Links, Freifluss: Untergrenze bei Stau).")
        else:
            label = "Fahrzeug-km"
            subs.append(render.RESIDUAL_NOT_AVAILABLE)
            tip = ("Fahrzeugkm aus MATSim drt_vehicle_stats (totalDistance, autoritativ). "
                   "Heimfahrt-Restweg bei Simulationsende: nicht verfügbar (v1-Lauf ohne "
                   "drt_homing_residual.csv).")
        t.append(_noted_tile(_ctile(vkm_name, _fmt_de(v, 1) + " km", label, " · ".join(subs), tip=tip),
                             _contamination_badge(kpis, "drt_vehicle_km")))

    # 8. Personen-km
    v = _kpi(kpis, "drt_passenger_km")
    if v is not None:
        t.append(_ctile("drt_passenger_km", _fmt_de(v, 1) + " km", "Personen-km",
                        tip="Summe travelDistance_m = tatsaechlich gefahrene In-Vehicle-"
                            "Distanz aller Fahrgaeste inkl. Pooling-Umweg "
                            "(drt_vehicle_stats totalPassengerDistanceTraveled)."))

    # 9. Service-Zeit (aktiv) -- events only [sub: service_ratio_active_pax]
    v = _kpi(kpis, "service_ratio_active")
    if v is not None:
        pax_v = _kpi(kpis, "service_ratio_active_pax")
        sub = ("pax-bereinigt: " + _fmt_pct(pax_v)) if pax_v is not None else ""
        t.append(_noted_tile(_ctile("service_ratio_active", _fmt_pct(v), "Service-Zeit (aktiv)", sub,
                        tip="Zeit mit >=1 Fahrgast an Bord / aktive Dienstzeit (erste "
                            "Abfahrt bis letzte Aufgabe je Fzg), aus Event-Rekonstruktion."),
                             _contamination_badge(kpis, "service_ratio_active")))

    # 10. Service-Zeit (Schicht) -- events only
    v = _kpi(kpis, "service_ratio_shift")
    if v is not None:
        t.append(_ctile("service_ratio_shift", _fmt_pct(v), "Service-Zeit (Schicht)",
                        tip="Zeit mit >=1 Fahrgast an Bord / Dienstfenster aus der "
                            "Flottendatei (Schicht), aus Event-Rekonstruktion."))

    # 11. Auslastung (Fahrten) (T1) -- not correctable (MODULAR_UNCORRECTABLE)
    v = _kpi(kpis, "fleet_utilisation_by_trips")
    if v is not None:
        t.append(_noted_tile(_ctile("fleet_utilisation_by_trips", _fmt_pct(v), "Auslastung (Fahrten)",
                        tip="Mittel von (Passagiere/Kapazitaet) ueber alle Konstant-"
                            "Besetzungs-Segmente, je Segment gleich gewichtet, aus "
                            "Event-Rekonstruktion."),
                             _contamination_badge(kpis, "fleet_utilisation_by_trips")))

    # 12. Auslastung (Zeit) -- events only [sub: fleet_utilisation_by_time_pax]
    v = _kpi(kpis, "fleet_utilisation_by_time")
    if v is not None:
        pax_v = _kpi(kpis, "fleet_utilisation_by_time_pax")
        sub = ("pax-bereinigt: " + _fmt_pct(pax_v)) if pax_v is not None else ""
        t.append(_noted_tile(_ctile("fleet_utilisation_by_time", _fmt_pct(v), "Auslastung (Zeit)", sub,
                        tip="Zeitgewichtetes Mittel der Besetzung ueber Segmente "
                            "konstanter Belegung, aus Event-Rekonstruktion."),
                             _contamination_badge(kpis, "fleet_utilisation_by_time")))

    # 13. Ø Pax an Bord -- events only [sub: mean_pax_aboard_pax]
    v = _kpi(kpis, "mean_pax_aboard")
    if v is not None:
        pax_v = _kpi(kpis, "mean_pax_aboard_pax")
        sub = ("pax-bereinigt: " + _fmt_de(pax_v, 2)) if pax_v is not None else ""
        t.append(_noted_tile(_ctile("mean_pax_aboard", _fmt_de(v, 2), "Ø Pax an Bord (Fzg-Sicht)", sub,
                        tip="FAHRZEUG-Sicht: zeitgewichtetes Mittel der Fahrgaeste an Bord "
                            "ueber die aktive Tourzeit INKL. Leerfahrten (Belegung 0) -- "
                            "daher systematisch niedrig. Nicht mit dem Sharing-Faktor "
                            "(Fahrgast-Sicht, nur besetzte Zeit) verwechseln. Aus "
                            "Event-Rekonstruktion."),
                             _contamination_badge(kpis, "mean_pax_aboard")))

    # 14. Umwegfaktor
    v = _kpi(kpis, "detour_factor")
    if v is not None:
        # ride_cap.py (task DC): share of capped passenger rides over their own maxRideDuration
        over_real = _kpi(kpis, "ride_over_cap_share_realized")
        over_sched = _kpi(kpis, "ride_over_cap_share_scheduled")
        sub = ("über Schranke: " + _fmt_de(100.0 * over_real, 1) + " % (geplant "
               + _fmt_de(100.0 * over_sched, 1) + " %)") if over_real is not None and over_sched is not None else ""
        t.append(_ctile("detour_factor", _fmt_de(v, 2), "Umwegfaktor", sub,
                        tip=_tip_src("Tatsaechlich gefahrene In-Vehicle-Distanz / "
                                     "direkte Netz-Distanz. 1,0 = umwegfrei. Die Umweg-Schranke "
                                     "ist eine Einfüge-Bedingung der geplanten Fahrt; realisierte "
                                     "Fahrten koennen sie ueberschreiten (Gate B: 33 % der Fahrten "
                                     "im Umweg-Arm, 42 % ohne Schranke).",
                                     kpis, "detour_factor")))

    # 15. Ø Fahrtlänge (T1)
    v = _kpi(kpis, "drt_trip_distance_mean")
    if v is not None:
        t.append(_ctile("drt_trip_distance_mean", _fmt_de(v, 1) + " km", "Ø Fahrtlänge",
                        tip=_tip_src("Mittlere Fahrtdistanz je Fahrgast.",
                                     kpis, "drt_trip_distance_mean")))

    # 16. Tourdauer gesamt (T1) -- events only [sub: drt_tour_hours_total_pax]
    v = _kpi(kpis, "drt_tour_hours_total")
    if v is not None:
        pax_v = _kpi(kpis, "drt_tour_hours_total_pax")
        sub = ("pax-bereinigt: " + _fmt_de(pax_v, 1) + " h") if pax_v is not None else ""
        t.append(_noted_tile(_ctile("drt_tour_hours_total", _fmt_de(v, 1) + " h", "Tourdauer gesamt", sub,
                        tip="Summe der aktiven Tourzeit ueber die Flotte (erste Abfahrt "
                            "bis letzte Aufgabe je Fzg; naechtliches Depot-Parken "
                            "ausgeklammert), aus Event-Rekonstruktion."),
                             _contamination_badge(kpis, "drt_tour_hours_total")))

    # 17. Fahrzeit gesamt (T1) -- events only
    v = _kpi(kpis, "drt_drive_hours_total")
    if v is not None:
        t.append(_ctile("drt_drive_hours_total", _fmt_de(v, 1) + " h", "Fahrzeit gesamt",
                        tip="Summe der DRIVE-Task-Zeiten (Fahrzeug bewegt sich, mit oder "
                            "ohne Fahrgast) ueber die Flotte, aus Event-Rekonstruktion."))

    # 18. Wartedauer gesamt (T1) -- events only
    v = _kpi(kpis, "drt_wait_hours_total")
    if v is not None:
        t.append(_ctile("drt_wait_hours_total", _fmt_de(v, 1) + " h", "Wartedauer gesamt",
                        tip="Summe der Leerlaufzeiten zwischen Auftraegen ueber die "
                            "Flotte (Warten auf naechsten Fahrgast), aus Event-"
                            "Rekonstruktion."))

    # 19. Servicedauer gesamt (T1) -- events only
    v = _kpi(kpis, "drt_service_hours_total")
    if v is not None:
        t.append(_ctile("drt_service_hours_total", _fmt_de(v, 1) + " h", "Servicedauer gesamt",
                        tip="Summe der STOP-Task-Zeiten (Ein-/Ausstieg an Pickup/"
                            "Dropoff) ueber die Flotte, aus Event-Rekonstruktion."))

    # 20. Bahnwege mit DRT-Zubringer [sub: rail_trips_drt_fed_share] (audit KPI-07/RND-13:
    # Nenner nur Wege mit Bahn-Etappe, nicht alle pt-Wege)
    v = _kpi(kpis, "rail_trips_drt_fed")
    if v is not None:
        share = _kpi(kpis, "rail_trips_drt_fed_share", float("nan"))
        sub = (_fmt_pct(share) + " der Bahnwege") if share == share else ""  # nan: no rail trips
        t.append(_ctile("rail_trips_drt_fed", _fmt_de(v), "Bahnwege mit DRT-Zubringer", sub,
                        tip="Wege mit mindestens einer Bahn-Etappe (Linie ueber den "
                            "Fahrplan des Laufs aufgeloest), die auch eine DRT-Etappe "
                            "enthalten. Kein Kettennachweis am Bahnsteig - Naehe-Proxy."))

    # 21. Kosten -- unified model (Lausitz) or the legacy placeholder (Hannover).
    # Only ever ONE cost tile: showing both would put two different euro
    # figures for the same run side by side with nothing to tell them apart.
    v = _kpi(kpis, "cost_total")
    if v is not None:
        per_ride = _kpi(kpis, "cost_per_ride")
        share = _kpi(kpis, "cost_labour_share")
        if per_ride is not None:
            sub = _fmt_de(per_ride, 2) + " EUR/Fahrt"
        elif share is not None:
            # integrated arm: no EUR/Fahrt without an allocation rule
            sub = _fmt_pct(share) + " Personalanteil"
        else:
            sub = ""
        label = "Direkte Betriebskosten"
        # Two-fleet run: cost_total is DRT + vans, cost_per_ride is the DRT cost alone over
        # the rides (economics.py). Name both, or one tile shows two different sums.
        cost_drt, cost_lmd = _kpi(kpis, "cost_drt_total"), _kpi(kpis, "cost_lmd_total")
        if cost_drt is not None and cost_lmd:
            label += " (DRT + Vans)"
            sub = "DRT " + _fmt_de(cost_drt) + " EUR" + ((" · " + sub) if sub else "")
        t.append(_ctile("cost_total", _fmt_de(v) + " EUR", label, sub,
                        tip=_COST_TIP_UNIFIED))
    else:
        v = _kpi(kpis, "drt_cost_bottom_up_placeholder")
        if v is not None:
            per_ride = _kpi(kpis, "drt_cost_per_ride_placeholder")
            sub = ((_fmt_de(per_ride, 2) + " EUR/Fahrt • Currie/Fournier-Benchmark")
                   if per_ride is not None else "")
            t.append(_ctile("drt_cost_bottom_up_placeholder", _fmt_de(v) + " EUR",
                            "Kosten (Platzhalter)", sub, tip=_COST_TIP))

    # 22. Pooling-Quote [sub: sharing_factor]
    v = _kpi(kpis, "pooling_rate")
    if v is not None:
        sf = _kpi(kpis, "sharing_factor")
        sub = (_fmt_de(sf, 2) + " Sharing-Faktor") if sf is not None else ""
        t.append(_ctile("pooling_rate", _fmt_pct(v), "Pooling-Quote", sub,
                        tip="FAHRGAST-Sicht (nur besetzte Zeit). Pooling-Quote = Anteil der "
                            "Fahrten, die IRGENDWANN mit >=1 weiterem Fahrgast geteilt wurden "
                            "(binaer je Fahrt -- saettigt daher nahe 100%). Sharing-Faktor "
                            "(Untertitel) = zeitgewichtete, fahrgast-erlebte Belegung waehrend "
                            "der eigenen Fahrt (harmon. Mittel: 1,0=durchweg allein, "
                            "2,0=durchweg zu zweit), gemittelt ueber alle Fahrgaeste. Beide "
                            "NICHT mit 'Ø Pax an Bord' (Fahrzeug-Sicht inkl. Leerfahrten) "
                            "vergleichbar. Aus drt_sharing_metrics."))

    return "".join(t)


# ---------------------------------------------------------------------------
# Chart builders (Task 6). Each returns (title, canvas_id, cfg, height) or
# None when its source series/rows are absent -- callers just skip Nones.
# ---------------------------------------------------------------------------

def _fmt_num(v):
    v = float(v)
    s = str(int(v)) if v == int(v) else str(round(v, 2))
    return s.replace(".", ",")   # German decimals (presentation-only); whole nums unaffected


def _bin_label(lo, hi, div=1):
    return _fmt_num(lo / div) + "-" + _fmt_num(hi / div)


def _fmt_clock(seconds):
    """Sim seconds -> "HH:MM" (hours past 24 keep counting: 25:10)."""
    m = int(round(float(seconds))) // 60
    return "%02d:%02d" % (m // 60, m % 60)


#: Service-profile categories drawn in the 5-min chart (label, __slot). Idle and
#: off-duty are left out: they are the complement and would flatten the scale.
_PROFILE_SERIES = (("passenger", "Fahrgastbetrieb", 0), ("freight", "Fracht", 1),
                   ("rebalancing", "Rebalancing", 2), ("homing", "Heimfahrt", 3))


def _service_profile_chart(profile, cid, title="Bedienprofil (5-min-Mittel) [Fzg]",
                           height=230):
    """Line chart of the 5-min service profile (service_profile_5min.csv). A
    category that is zero all day is skipped; no profile -> None."""
    if profile is None or profile.empty or "passenger" not in profile.columns:
        return None
    labels = [_fmt_clock(x) for x in profile["slot_start_s"]]
    datasets = []
    for col, label, slot in _PROFILE_SERIES:
        if col not in profile.columns or not (profile[col].astype(float) > 0).any():
            continue
        datasets.append({"label": label, "__slot": slot, "borderWidth": 2,
                         "pointRadius": 0, "tension": 0,
                         "data": [round(float(x), 2) for x in profile[col]]})
    if not datasets:
        return None
    cfg = {"type": "line", "data": {"labels": labels, "datasets": datasets},
           "options": {"responsive": True, "maintainAspectRatio": False,
                       "plugins": {"legend": {"display": True}}}}
    return (title, cid, cfg, height)


def _hours_0_23(ts, series, fill=0.0):
    """Reindex `_series(ts, series)` onto a fixed 0..23 hour axis so every
    Tagesverlauf chart spans the full day regardless of which hours actually
    have data; missing hours -> `fill` (does not itself decide whether a chart
    should render at all -- callers still guard on the raw `_series` result
    being non-empty).

    `fill=0.0` is right for COUNTS: an hour without a row had no ride, no
    request, no rejection. It is wrong for a MEAN: an hour without a ride has
    no mean wait, and 0 would read as "nobody waited" -- pass `fill=None`
    there, which reaches the chart as JSON null."""
    hrs, vals = _series(ts, series)
    by_hr = dict(zip(hrs, vals))
    return list(range(24)), [by_hr.get(h, fill) for h in range(24)]


def _ts_chart(ts, series, title, cid, kind, transform=None, height=210, fill=0.0):
    """Bar/line chart over `data.ts`, reindexed onto 0..23 (`_hours_0_23`).
    `transform`, if given, is applied to every value (e.g. seconds ->
    minutes) after the fill.

    `fill=None` leaves hours without a row EMPTY: Chart.js draws a null as a
    gap in the line (spanGaps is off). A value with a gap on both sides has no
    line segment to show it, so those points get a visible radius."""
    hrs, _vals = _series(ts, series)
    if not hrs:
        return None
    hours, vals = _hours_0_23(ts, series, fill=fill)
    if transform is not None:
        vals = [None if v is None else transform(v) for v in vals]
    ds = {"label": title, "data": vals, "__seq": True}
    if kind == "bar":
        ds["borderRadius"] = 4
        ds["maxBarThickness"] = 18
    else:
        ds["borderWidth"] = 2
        ds["pointRadius"] = 0
        ds["tension"] = 0.25
        isolated = [v is not None
                    and (i == 0 or vals[i - 1] is None)
                    and (i == len(vals) - 1 or vals[i + 1] is None)
                    for i, v in enumerate(vals)]
        if any(isolated):
            ds["pointRadius"] = [3 if iso else 0 for iso in isolated]
    cfg = {"type": kind, "data": {"labels": hours, "datasets": [ds]},
           "options": {"responsive": True, "maintainAspectRatio": False,
                       "plugins": {"legend": {"display": False}}}}
    return (title, cid, cfg, height)


def _requests_chart(ts, cid, title="Anfragen & bediente Abfahrten je Stunde",
                     height=210):
    """Combined Tagesverlauf chart (merges the former separate served/bedient
    and submitted-requests charts, #4+#5): served rides (bar) and submitted
    requests (line) on ONE shared y-axis -- both series are requests/h, the
    same unit and scale, so a second axis would mislead rather than clarify.
    Skipped only when NEITHER series has any data; each series is
    independently reindexed onto 0..23 via `_hours_0_23` (missing hours -> 0).

    Colors: the served-rides bar uses the standard `__seq` sequential blue.
    The submitted-requests line uses `__ramp: [0, 1]`, which resolveColors
    (render.py) resolves to the fixed neutral OTHER gray -- the same
    muted/context color used elsewhere for unclassified series -- giving a
    contrasting-but-recessive line without introducing a new color marker
    (out of scope: only render_drt.py/tests are touched by this task)."""
    hrs_r, _ = _series(ts, "drt_rides")
    hrs_s, _ = _series(ts, "drt_requests_submitted")
    if not hrs_r and not hrs_s:
        return None
    hours, rides = _hours_0_23(ts, "drt_rides")
    _, submitted = _hours_0_23(ts, "drt_requests_submitted")
    ds_rides = {"type": "bar", "label": "bediente Abfahrten", "data": rides,
                "__seq": True, "borderRadius": 4, "maxBarThickness": 18}
    ds_subm = {"type": "line", "label": "Anfragen", "data": submitted,
               "__ramp": [0, 1], "borderWidth": 2, "pointRadius": 0,
               "tension": 0.25, "fill": False}
    cfg = {"type": "bar", "data": {"labels": hours, "datasets": [ds_rides, ds_subm]},
           "options": {"responsive": True, "maintainAspectRatio": False,
                       "plugins": {"legend": {"display": True}}}}
    return (title, cid, cfg, height)


def _feeder_toggle(ts, cid, btn_id, title="Feeder-Fahrten je Stunde", height=210):
    """Feeder-trips-per-hour bar chart with an Absolut/Anteil toggle (chart
    5), reindexed onto 0..23 (`_hours_0_23`). cfgB's share is feeder/rides
    for that hour, 0 when rides is 0/absent."""
    hrs_f, _ = _series(ts, "drt_feeder_trips")
    if not hrs_f:
        return None
    hours, feed = _hours_0_23(ts, "drt_feeder_trips")
    _, rides = _hours_0_23(ts, "drt_rides")
    shares = [round((f / r * 100.0) if r else 0.0, 2) for f, r in zip(feed, rides)]
    cfgA = {"type": "bar", "data": {"labels": hours, "datasets": [{
                "label": "Feeder-Fahrten", "data": feed, "__seq": True,
                "borderRadius": 4, "maxBarThickness": 18}]},
            "options": {"responsive": True, "maintainAspectRatio": False,
                        "plugins": {"legend": {"display": False}}}}
    cfgB = {"type": "bar", "data": {"labels": hours, "datasets": [{
                "label": "Feeder-Anteil [%]", "data": shares, "__seq": True,
                "borderRadius": 4, "maxBarThickness": 18}]},
            "options": {"responsive": True, "maintainAspectRatio": False,
                        "plugins": {"legend": {"display": False}}}}
    return (title, cid, btn_id, cfgA, cfgB, height)


def _dist_chart(dist, series, title, cid, unit_div=1, height=210):
    """Bar chart over `data.distributions` bins (chart 6/7/8). bin_lo/bin_hi
    are divided by `unit_div` for the "lo-hi" labels; value is the raw
    bin count."""
    if "series" not in dist.columns:
        return None
    rows = dist[dist["series"] == series].sort_values("bin_lo")
    if not len(rows):
        return None
    labels = [_bin_label(r["bin_lo"], r["bin_hi"], unit_div) for _, r in rows.iterrows()]
    vals = [round(float(v), 3) for v in rows["value"]]
    cfg = {"type": "bar", "data": {"labels": labels, "datasets": [{
                "label": title, "data": vals, "__seq": True,
                "borderRadius": 4, "maxBarThickness": 24}]},
           "options": {"responsive": True, "maintainAspectRatio": False,
                       "plugins": {"legend": {"display": False}}}}
    return (title, cid, cfg, height)


def _category_x(bins, v):
    """x position of the value `v`, in category-index units, on a bar chart
    whose categories are `bins` = [(lo, hi), ...] sorted by lo. Bar i is centred
    on i and spans i - 0.5 .. i + 0.5.

    The index is looked up in the bins that are actually drawn, not computed as
    v / width: distributions.bin_fixed writes only populated bins, so a
    histogram can start above 0 or have holes, and every missing bin shifts the
    bars one category to the left of where v / width expects them. A value that
    falls into such a hole sits on the boundary after the last drawn bin below
    it; a value below the first bin sits on the left edge."""
    idx = -1
    for i, (lo, _hi) in enumerate(bins):
        if lo <= v:
            idx = i
    if idx < 0:
        return -0.5
    lo, hi = bins[idx]
    frac = (v - lo) / (hi - lo) if hi > lo else 0.5
    return idx - 0.5 + min(1.0, max(0.0, frac))


def _occ_chart(dist, cid, title="Besetzungs-Dekomposition", height=210):
    """Horizontal 100%-stacked bar (chart 9): rows = whichever of
    occ_segments/occ_time/occ_km exist, one dataset per occupancy level
    (__ramp), values = shares (as percent)."""
    if "series" not in dist.columns:
        return None
    mapping = [("occ_segments", "Segmente"), ("occ_time", "Zeit"), ("occ_km", "Distanz")]
    present = [(s, lbl) for s, lbl in mapping if len(dist[dist["series"] == s])]
    if not present:
        return None
    labels = [lbl for _, lbl in present]
    levels = sorted({int(v) for s, _ in present for v in dist[dist["series"] == s]["bin_lo"]})
    if not levels:
        return None
    max_level = max(levels)
    datasets = []
    for lv in levels:
        row = []
        for s, _ in present:
            sub = dist[(dist["series"] == s) & (dist["bin_lo"] == lv)]
            row.append(round(float(sub.iloc[0]["value"]) * 100, 2) if len(sub) else 0.0)
        datasets.append({"label": str(lv), "data": row, "stack": "s", "__ramp": [lv, max_level]})
    cfg = {"type": "bar", "data": {"labels": labels, "datasets": datasets},
           "options": {"indexAxis": "y", "responsive": True, "maintainAspectRatio": False,
                       "scales": {"x": {"stacked": True, "max": 100, "grid": {"display": False}},
                                  "y": {"stacked": True}}}}
    return (title, cid, cfg, height)


def _modal_chart(kpis, cid, title="Modal Split", height=220):
    """Modal-split donut (chart 10) via the shared `render._donut` helper --
    one segment per modal_share_* mode, color follows the fixed MODE_SLOTS
    assignment (`__slots`, null-safe), German labels.
    Pie/donut is allowed here per the 2026-07-16 user override.

    The `*_incl_parcels` rows are left out: on a Shared-Use run kpis_long
    carries every mode twice -- the pax-only share under the canonical name
    and the parcel-contaminated modestats share under `<name>_incl_parcels`
    (pax_only.apply_overrides) -- and drawing both gave twelve segments
    adding up to 200 %.

    The hole text is the SUM of the drawn segments, not a constant: a set of
    shares that does not add up to 100 % (a mode missing from the CSV, or a
    second set drawn on top) then reads "60 %" or "200 %" in the hole instead
    of being labelled complete."""
    names = kpis["kpi_name"].astype(str)
    modes_df = kpis[names.str.startswith("modal_share_")
                    & ~names.str.endswith(pax_only.INCL_SUFFIX)]
    if not len(modes_df):
        return None
    modes = [r["kpi_name"].replace("modal_share_", "") for _, r in modes_df.iterrows()]
    values = [round(float(r["value"]) * 100, 2) for _, r in modes_df.iterrows()]
    labels = [_MODE_LABELS_DE.get(m, m) for m in modes]
    color_marker = {"__slots": [MODE_SLOTS.get(m, 6) for m in modes]}
    return _donut(cid, title, labels, values, color_marker, height=height,
                  center_label=_fmt_num(round(sum(values), 1)) + " %")


def _iter_series(it, name):
    if "series" not in it.columns:
        return [], []
    m = it[it["series"] == name].sort_values("iteration")
    return list(m["iteration"].astype(int)), list(m["value"].astype(float))


def _iter_chart(it, series_list, title, cid, slots=None, transform=None,
                legend=False, height=210):
    """Line chart over `data.iterations` (charts 11-14). `series_list` is a
    list of (series_name, label); entries whose series is absent are
    skipped individually. `slots`, if given, is a list of __slot ints
    aligned by index to `series_list` (else every dataset gets __seq)."""
    datasets = []
    labels = None
    for i, (name, label) in enumerate(series_list):
        iters, vals = _iter_series(it, name)
        if not iters:
            continue
        if transform is not None:
            vals = [transform(v) for v in vals]
        if labels is None:
            labels = iters
        ds = {"label": label, "data": vals, "borderWidth": 2, "pointRadius": 0, "tension": 0.25}
        if slots is not None:
            ds["__slot"] = slots[i]
        else:
            ds["__seq"] = True
        datasets.append(ds)
    if not datasets:
        return None
    cfg = {"type": "line", "data": {"labels": labels, "datasets": datasets},
           "options": {"responsive": True, "maintainAspectRatio": False,
                       "plugins": {"legend": {"display": legend}}}}
    return (title, cid, cfg, height)


def _vehicle_chart(vehicles, cid, title="Besetzte Zeit je Fahrzeug [h]", height=260):
    """Per-vehicle bar (chart 15): DRT vehicles sorted by occupied_h desc."""
    if "role" not in vehicles.columns:
        return None
    veh = vehicles[vehicles["role"] == "drt"].sort_values("occupied_h", ascending=False)
    if not len(veh):
        return None
    labels = [str(v) for v in veh["vehicle_id"]]
    vals = [round(float(v), 2) for v in veh["occupied_h"]]
    cfg = {"type": "bar", "data": {"labels": labels, "datasets": [{
                "label": title, "data": vals, "__seq": True,
                "borderRadius": 4, "maxBarThickness": 24}]},
           "options": {"responsive": True, "maintainAspectRatio": False,
                       "plugins": {"legend": {"display": False}}}}
    return (title, cid, cfg, height)


def _render_group(title_h2, charts, toggle=None, badge_titles=None):
    """Wrap a list of (title, cid, cfg, height) chart tuples (+ optional
    toggle spec from `_feeder_toggle`) in a `<h2>` + `.grid2` section. Empty
    groups (no charts, no toggle) render nothing.

    `badge_titles` (Task 4 secondary contamination, review I1): an optional
    set of chart titles that get `_MODULAR_BADGE_HTML` appended right after
    their own panel -- unlike the primary-marker tiles, secondary
    contamination does not affect every chart in a group (e.g. Verteilungen
    also has the uncontaminated wait-time chart), so the badge is attached
    per-panel here rather than once after the `<h2>` the way the existing
    Konvergenz banner works. None/empty (the default) -> no change, so every
    existing call site stays byte-identical."""
    badge_titles = badge_titles or frozenset()
    panels = [_noted_panel(_panel(t, cid, h), _MODULAR_BADGE_HTML if t in badge_titles else "")
              for t, cid, _cfg, h in charts]
    js = [chart_js(cid, cfg) for _, cid, cfg, _h in charts]
    if toggle is not None:
        ttitle, cid, btn_id, cfgA, cfgB, height = toggle
        panels.append(
            '<div class="panel"><h3>' + ttitle + '</h3>'
            '<button id="' + btn_id + '" class="tglbtn">Absolut</button>'
            '<div style="height:' + str(height) + 'px"><canvas id="' + cid + '"></canvas></div></div>')
        js.append("mkToggle(" + json.dumps(btn_id) + ", " + json.dumps(cid) + ", "
                   + json.dumps(cfgA) + ", " + json.dumps(cfgB) + ', "Absolut", "Anteil");')
    if not panels:
        return "", ""
    html = "<h2>" + title_h2 + '</h2><div class="grid2">' + "".join(panels) + "</div>"
    return html, "\n".join(js)


def build_tab(data, uid, compact=False, map_block=None):
    """DRT tab body: 22-tile headline set + optional map block + charts.

    Returns (html, js). `compact=True` renders only the Tagesverlauf
    charts 1-4 (no feeder toggle) plus the Modal Split (chart 10) -- no
    distributions, occupancy, convergence, or per-vehicle charts. Every
    chart is skipped individually when its source series/rows are absent
    (e.g. runs without event reconstruction, or without the Plan-D-only
    drt_tour_distance/occ_km series)."""
    tiles = _tiles(data)

    map_html, map_js = "", ""
    if map_block is not None:
        map_html = map_block.get("html", "")
        map_js = map_block.get("js", "")

    kpis, ts = data.kpis, data.ts
    dist, iters, vehicles = data.distributions, data.iterations, data.vehicles

    # Task 4 secondary contamination (review I1, METHODS-LOG 2.14 point 4):
    # the occupancy decomposition chart, the tour-duration distribution chart
    # and the per-vehicle chart all read kpi_distributions.csv/kpi_vehicles.csv,
    # which carry no provenance channel of their own -- see
    # `_secondary_contamination_badge`. "" (marker absent) -> empty set below
    # -> every panel unchanged.
    secondary_titles = (
        {"Aktive Tourdauer je Fahrzeug [h]", "Besetzungs-Dekomposition",
         "Besetzte Zeit je Fahrzeug [h]"}
        if _secondary_contamination_badge(kpis) else frozenset())

    groups_html, groups_js = [], []

    # --- Tagesverlauf (charts 1-5; #4+#5 merged into one combined chart) ---
    tag_charts = []
    c = _requests_chart(ts, "c_req_" + uid)
    if c:
        tag_charts.append(c)
    # fill: a count is 0 in an hour without a row, a mean does not exist there.
    for series, title, cid, kind, transform, fill in [
        ("drt_rejections", "Ablehnungen je Stunde", "c_rej_" + uid, "bar", None, 0.0),
        ("drt_wait_mean", "Mittlere Wartezeit je Stunde [min]", "c_wait_" + uid, "line",
         lambda v: round(v / 60.0, 2), None),
    ]:
        c = _ts_chart(ts, series, title, cid, kind, transform=transform, fill=fill)
        if c:
            tag_charts.append(c)
    if not compact:
        c = _service_profile_chart(getattr(data, "service_profile", None), "c_prof_" + uid)
        if c:
            tag_charts.append(c)
    toggle = None if compact else _feeder_toggle(ts, "c_feed_" + uid, "btn_feed_" + uid)
    h, j = _render_group("Tagesverlauf", tag_charts, toggle)
    if h:
        groups_html.append(h)
        groups_js.append(j)

    if not compact:
        # --- Verteilungen (charts 6-8) ---
        dist_charts = []
        c = _dist_chart(dist, "drt_wait", "Wartezeit-Verteilung [min]", "c_wdist_" + uid, unit_div=60)
        if c:
            title, cid, cfg, height = c
            wait_rows = dist[dist["series"] == "drt_wait"].sort_values("bin_lo")
            wait_bins = [(float(lo), float(hi))
                         for lo, hi in zip(wait_rows["bin_lo"], wait_rows["bin_hi"])]
            markers = []
            for kpi_name, label in [("wait_median", "Median"), ("wait_mean", "Ø"),
                                     ("wait_p95", "P95")]:
                v = _kpi(kpis, kpi_name)
                if v is not None:
                    markers.append({"x": round(_category_x(wait_bins, v), 3), "label": label})
            if markers:
                cfg["options"]["plugins"]["vlines"] = {"lines": markers}
            dist_charts.append((title, cid, cfg, height))
        c = _dist_chart(dist, "drt_tour_duration", "Aktive Tourdauer je Fahrzeug [h]",
                         "c_tdur_" + uid)
        if c:
            dist_charts.append(c)
        c = _dist_chart(dist, "drt_tour_distance", "Tourdistanz je Fahrzeug [km]",
                         "c_tdist_" + uid)   # Plan D series -- guarded, absent until then
        if c:
            dist_charts.append(c)
        h, j = _render_group("Verteilungen", dist_charts, badge_titles=secondary_titles)
        if h:
            groups_html.append(h)
            groups_js.append(j)

    # --- Besetzung & Modal Split (charts 9-10; occ only outside compact) ---
    occ_modal_charts = []
    if not compact:
        c = _occ_chart(dist, "c_occ_" + uid)
        if c:
            occ_modal_charts.append(c)
    c = _modal_chart(kpis, "c_modal_" + uid)
    if c:
        occ_modal_charts.append(c)
    h, j = _render_group("Besetzung & Modal Split", occ_modal_charts, badge_titles=secondary_titles)
    if h:
        groups_html.append(h)
        groups_js.append(j)

    if not compact:
        # --- Konvergenz (charts 11-14) ---
        conv_charts = []
        c = _iter_chart(iters, [("drt_rides", "Fahrten")], "Fahrten über Iterationen",
                         "c_it_rides_" + uid)
        if c:
            conv_charts.append(c)
        c = _iter_chart(iters, [("drt_rejection_rate", "Ablehnungsquote")],
                         "Ablehnungsquote über Iterationen [%]", "c_it_rej_" + uid,
                         transform=lambda v: round(v * 100, 2))
        if c:
            conv_charts.append(c)
        c = _iter_chart(iters, [("wait_mean", "Ø"), ("wait_p95", "P95")],
                         "Wartezeit über Iterationen [min]", "c_it_wait_" + uid,
                         slots=[0, 1], transform=lambda v: round(v / 60.0, 2), legend=True)
        if c:
            conv_charts.append(c)
        modal_series = [("modal_share_" + m, m) for m in MODE_SLOTS]
        modal_slots = [MODE_SLOTS[m] for m in MODE_SLOTS]
        c = _iter_chart(iters, modal_series, "Modal Shares über Iterationen [%]",
                         "c_it_modal_" + uid, slots=modal_slots,
                         transform=lambda v: round(v * 100, 2), legend=True)
        if c:
            conv_charts.append(c)
        h, j = _render_group("Konvergenz", conv_charts)
        if h:
            # E2: kpi_iterations.csv reads drt_customer_stats for EVERY iteration
            # unfiltered (there is no per-iteration parcel identity to filter on,
            # see pax_only's KNOWN-GAP note), so on a Shared-Use run these series
            # include parcel-agents and their LEVELS contradict the pax-only tiles
            # above. The note mark sits between the <h2> and the charts; its text is a
            # tooltip (user 2026-11-25), so a screenshot shows the mark, not the text.
            # Baseline runs carry no CONTAMINATION_KPI row -> no mark, page unchanged.
            if _kpi(kpis, pax_only.CONTAMINATION_KPI) is not None:
                banner = render.note('Iterationsreihen enthalten '
                                     'Paket-Agenten (drt_customer_stats, nicht pax-bereinigt) '
                                     '&mdash; Niveaus sind mit den pax-bereinigten Kacheln oben '
                                     'nicht vergleichbar.')
                h = h.replace("</h2>", banner + "</h2>", 1)
            groups_html.append(h)
            groups_js.append(j)

        # --- Service-Zeit Detail (chart 15) ---
        veh_charts = []
        c = _vehicle_chart(vehicles, "c_veh_" + uid)
        if c:
            veh_charts.append(c)
        h, j = _render_group("Service-Zeit Detail", veh_charts, badge_titles=secondary_titles)
        if h:
            groups_html.append(h)
            groups_js.append(j)

    charts_html = "".join(groups_html)
    charts_js = "\n".join(g for g in groups_js if g)

    html = '<div class="tiles">' + tiles + "</div>" + map_html + charts_html
    js = charts_js + map_js
    return html, js
