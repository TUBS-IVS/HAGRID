# -*- coding: utf-8 -*-
"""1d Modular tab renderer ("Kapsel-Tausch") -- board rework block 1.

Design: `docs/superpowers/specs/2026-08-17-1c-1d-board-rework-design.md` §4.2.

Before this module a DRT_MODULAR run rendered the LMD tab, which is built out of providers,
vehicle types and carriers -- none of which 1d has: it routes jsprit tours but runs no
CarrierModule (`SimulationRunnerUtils.runsCarrierModules`), so the tab was structurally empty
while all 30 modular KPIs sat unused in `kpis_long.csv`.

Every block is guarded by its KPIs being present, so a run predating a given KPI drops that block
instead of drawing a zero -- the `v is None -> continue` convention the other v2 renderers use.
No block invents a value: what the extractor did not export is not shown.

2026-11-26: the tab reads the tours one by one (`RunData.tours`, modular_tours) -- the day's
course, the depots side by side, every tour in a table -- and shows the fleet-use charts of
the Cargo-Hitching tab. A board built without events has no tour table and keeps to the
totals. Charts that had nothing to compare are gone: bars of zero losses, one bar of the
largest tour, swaps beside their own peak.
"""
import html

from render import _kpi, _tile, _fmt_de, _fmt_pct, _render_group, _series, _fold, note
# One definition of the fleet-use classes and their charts for both integrated arms.
from render_shareduse import (_KM_USE, _HOURS_BY_USE, _HOURS_USE, _nonzero, _grouped_bar,
                              _parcels_delivered_chart)

DASH = "–"
PEAK_PREFIX = "peak_concurrent_swaps_"
HIST_STEP_S = 1800


# ---------------------------------------------------------------------------
# Formats
# ---------------------------------------------------------------------------

def _clock(seconds):
    """Seconds of the day as HH:MM (cut, not rounded: 08:01:40 is still 08:01)."""
    if seconds is None:
        return DASH
    m = int(seconds) // 60
    return "{:02d}:{:02d}".format(m // 60, m % 60)


def _dur(seconds):
    """A duration as h:mm, to the nearest minute."""
    if seconds is None:
        return DASH
    m = int(round(seconds / 60.0))
    return "{}:{:02d} h".format(m // 60, m % 60)


def _num(v):
    """A table cell value that may be missing (NaN from the CSV)."""
    return None if v is None or v != v else float(v)


# ---------------------------------------------------------------------------
# Chart helpers. Deliberately local and minimal: render_lmd's chart helpers are
# provider/vehicle-type shaped and share nothing with these.
# ---------------------------------------------------------------------------

def _bar(title, cid, pairs, height=210, horizontal=False, unit=""):
    """`pairs` = [(label, value), ...]; None values are dropped. Returns the
    (title, cid, cfg, height) tuple `_render_group` expects, or None when no
    pair survives -- that is what makes each block self-guarding."""
    kept = [(lab, val) for lab, val in pairs if val is not None]
    if not kept:
        return None
    label = title + (" [" + unit + "]" if unit else "")
    cfg = {
        "type": "bar",
        "data": {"labels": [lab for lab, _ in kept],
                 "datasets": [{"label": label,
                               "data": [round(float(v), 3) for _, v in kept],
                               "__seq": True, "borderRadius": 4, "maxBarThickness": 28}]},
        "options": {"responsive": True, "maintainAspectRatio": False,
                    "plugins": {"legend": {"display": False}}},
    }
    if horizontal:
        cfg["options"]["indexAxis"] = "y"
    return (title, cid, cfg, height)


def _loss_bar(title, cid, pairs):
    """A loss chart only where something was lost: bars of zero on an axis from 0 to 1
    said less than the "0" tile above them."""
    if not any(v for _, v in pairs):
        return None
    return _bar(title, cid, pairs, horizontal=True)


def _stack100(title, cid, pairs, height=210):
    """One 100 % stacked bar -- for the delta decomposition, where the shares
    are the statement and the absolute total is already a tile.

    Each segment is its own dataset with its own categorical colour
    (`__slot`, by position in `pairs`): the segments are told apart by the
    legend alone, so they must not share the one sequential colour `__seq`
    stands for."""
    kept = [(i, lab, val) for i, (lab, val) in enumerate(pairs) if val is not None]
    if not kept:
        return None
    cfg = {
        "type": "bar",
        "data": {"labels": [""],
                 "datasets": [{"label": lab, "data": [round(float(v) * 100, 2)], "__slot": i}
                              for i, lab, v in kept]},
        "options": {"responsive": True, "maintainAspectRatio": False, "indexAxis": "y",
                    "scales": {"x": {"stacked": True, "max": 100}, "y": {"stacked": True}},
                    "plugins": {"legend": {"position": "bottom"}}},
    }
    return (title, cid, cfg, height)


def _stacked(title, cid, labels, series):
    """Horizontal stacked bars, one row per label. `series` = [(name, values), ...]; every
    part its own categorical colour by position, told apart by the legend."""
    if not labels:
        return None
    cfg = {
        "type": "bar",
        "data": {"labels": list(labels),
                 "datasets": [{"label": name, "data": [round(float(v), 2) for v in vals],
                               "__slot": i, "maxBarThickness": 26}
                              for i, (name, vals) in enumerate(series)]},
        "options": {"responsive": True, "maintainAspectRatio": False, "indexAxis": "y",
                    "scales": {"x": {"stacked": True}, "y": {"stacked": True}},
                    "plugins": {"legend": {"position": "bottom"}}},
    }
    return (title, cid, cfg, 90 + 30 * len(labels))


# ---------------------------------------------------------------------------
# Tours (RunData.tours): one dict per tour, grouped by depot
# ---------------------------------------------------------------------------

def _tour_list(tours):
    """The tour table as plain dicts, missing cells as None; [] without a table."""
    if tours is None or tours.empty:
        return []
    out = []
    for _, r in tours.iterrows():
        t = {"tour": str(r["tour"]), "district": str(r["district"]), "vehicle": str(r["vehicle"])}
        for c in ("dispatched_s", "capsule_on_s", "last_stop_s", "completed_s", "stops",
                  "parcels_planned", "parcels_served", "deadhead_km", "service_km",
                  "planned_duration_s", "routed_duration_s"):
            t[c] = _num(r[c])
        t["duration_s"] = (t["completed_s"] - t["dispatched_s"]
                           if t["completed_s"] is not None else None)
        out.append(t)
    return out


def _sections(t):
    """(approach, delivery, return) seconds of a completed tour -- modular_tours.sections."""
    if t["completed_s"] is None or t["capsule_on_s"] is None:
        return None
    on = t["capsule_on_s"]
    last = t["last_stop_s"] if t["last_stop_s"] is not None else on
    return (on - t["dispatched_s"], last - on, t["completed_s"] - last)


def _depots(tl):
    """{depot: totals} in the order of delivered parcels, largest first."""
    by = {}
    for t in tl:
        d = by.setdefault(t["district"], {"tours": 0, "stops": 0.0, "served": 0.0,
                                          "planned": 0.0, "dead": 0.0, "serv": 0.0,
                                          "dur": [], "sect": []})
        d["tours"] += 1
        d["stops"] += t["stops"] or 0.0
        d["served"] += t["parcels_served"] or 0.0
        d["planned"] += t["parcels_planned"] or 0.0
        d["dead"] += t["deadhead_km"] or 0.0
        d["serv"] += t["service_km"] or 0.0
        if t["duration_s"] is not None:
            d["dur"].append(t["duration_s"])
        if _sections(t) is not None:
            d["sect"].append(_sections(t))
    return dict(sorted(by.items(), key=lambda kv: (-kv[1]["served"], kv[0])))


def _mean(values):
    return sum(values) / float(len(values)) if values else None


# ---------------------------------------------------------------------------
# Tiles
# ---------------------------------------------------------------------------

def _tiles(data):
    k = data.kpis
    t = []

    v = _kpi(k, "delivery_rate")
    if v is not None:
        t.append(_tile(_fmt_pct(v), "Zustellquote (fristgerecht)",
                       tip="Fristgerecht zugestellt / angeboten (parcel_counts, in allen drei "
                           "Armen gleich definiert): fristgerecht = Beginn des "
                           "MODULAR_FREIGHT_STOP-Tasks <= 21:00, nicht das Ende der Standzeit. "
                           "Not-at-home-Overlay NICHT abgezogen "
                           "(armübergreifende Konvention, METHODS-LOG §2.21). Das gewürfelte "
                           "Overlay steht als parcels_missed_overlay in der KPI-Tabelle; eine "
                           "Netto-Quote weist 1d nicht aus."))

    delivered, planned = _kpi(k, "parcels_delivered"), _kpi(k, "parcels_planned")
    if delivered is not None:
        sub = (_fmt_de(planned) + " geplant") if planned is not None else ""
        t.append(_tile(_fmt_de(delivered), "Pakete zugestellt", sub,
                       tip="parcels_delivered (parcel_counts): Pakete aus STOP_SERVED, deren "
                           "Stopp tatsächlich begonnen hat -- dieselbe Zählung wie in den "
                           "anderen Armen."))

    v = _kpi(k, "delta_parcels")
    if v is not None:
        t.append(_tile(_fmt_de(v), "δ Pakete (nicht zugestellt)",
                       tip="delta_parcels: geplante minus zugestellte Pakete. Die Zerlegung in "
                           "'nie losgefahren' und 'losgefahren, nicht fertig' steht im Chart."))

    done, disp = _kpi(k, "tours_completed"), _kpi(k, "tours_dispatched")
    if done is not None:
        parts = [_fmt_de(disp) + " disponiert"] if disp is not None else []
        late = _kpi(k, "tours_completed_late")
        if late:
            parts.append(_fmt_de(late) + " verspätet")
        t.append(_tile(_fmt_de(done), "Touren abgeschlossen", ", ".join(parts),
                       tip="tours_completed gegen tours_dispatched. Verspätet "
                           "(tours_completed_late): abgeschlossen, aber mit mindestens einem "
                           "Stopp, der nach 21:00 begann."))

    v = _kpi(k, "tour_completion_rate")
    if v is not None:
        t.append(_tile(_fmt_pct(v), "Tour-Abschlussquote",
                       tip="tour_completion_rate: abgeschlossene / disponierte Touren."))

    v = _kpi(k, "tour_duration_mean_h")
    if v is not None:
        longest = _kpi(k, "tour_duration_max_h")
        sub = ("längste " + _dur(longest * 3600.0)) if longest is not None else ""
        t.append(_tile(_dur(v * 3600.0), "Ø Tourdauer", sub,
                       tip="tour_duration_mean_h: Mittel der abgeschlossenen Touren von der "
                           "Disposition bis zum Absetzen der Kapsel, also inklusive Anfahrt "
                           "zum Depot, beider Kapsel-Tausche und Rückfahrt. So lange fehlt das "
                           "Fahrzeug dem Fahrgastbetrieb. Letzte Iteration."))

    v = _kpi(k, "tour_duration_target_s")
    if v is not None:
        ceiling = _kpi(k, "tour_fold_ceiling_s")
        if ceiling is None:
            sub = ""
        elif ceiling > 0:
            sub = "Ziel; gefaltet bis " + _fmt_de(ceiling / 3600.0, 1) + " h"
        else:
            sub = "harte Grenze, kein Falten"
        t.append(_tile(_fmt_de(v / 3600.0, 1) + " h", "Tourdauer im Plan", sub,
                       tip="tour_duration_target_s / tour_fold_ceiling_s (run_metadata): die Regel, "
                           "unter der jsprit die Kapsel-Touren geplant hat. Ohne Falten ist der "
                           "Wert die harte Grenze je Tour. Mit Falten ist er das Ziel: Ein Depot "
                           "wird mit einer Tour weniger neu geplant, wenn das trotz Zuschlag für "
                           "die Zeit über dem Ziel günstiger ist; die Obergrenze gilt dann hart. "
                           "Geplante Dauer ab Depot, ohne Anfahrt des Fahrzeugs und ohne die "
                           "Kapsel-Tausche (anders als die Ø Tourdauer daneben)."))

    v = _kpi(k, "parcels_per_tour_mean")
    if v is not None:
        biggest = _kpi(k, "max_parcels_per_tour")
        sub = ("größte Tour " + _fmt_de(biggest)) if biggest is not None else ""
        t.append(_tile(_fmt_de(v), "Ø Pakete je Tour", sub,
                       tip="parcels_per_tour_mean: geplante Pakete der disponierten Touren. "
                           "max_parcels_per_tour ist die größte Tour im jsprit-Plan."))

    first, last = _kpi(k, "tour_first_dispatch_s"), _kpi(k, "tour_last_completion_s")
    if first is not None and last is not None:
        t.append(_tile(_clock(first) + DASH + _clock(last), "Tourfenster",
                       "erste Abfahrt bis letzte Rückkehr",
                       tip="tour_first_dispatch_s bis tour_last_completion_s: in diesem "
                           "Fenster sind Fahrzeuge der Flotte mit Kapsel unterwegs."))

    v = _kpi(k, "swaps_completed")
    if v is not None:
        peak = _kpi(k, "peak_concurrent_swaps")
        sub = ("Peak gleichzeitig: " + _fmt_de(peak)) if peak is not None else ""
        t.append(_tile(_fmt_de(v), "Kapsel-Tausche", sub,
                       tip="swaps_completed: abgeschlossene Kapsel-Tausche. peak_concurrent_swaps "
                           "ist die höchste Zahl gleichzeitiger Tausche und damit die "
                           "Dimensionierungsgröße der Wechselstation."))

    v = _kpi(k, "retooling_hours")
    if v is not None:
        t.append(_tile(_fmt_de(v, 1) + " h", "Rüstzeit gesamt",
                       tip="retooling_hours: Summe der Rüstzeiten für die Kapselwechsel."))

    v = _kpi(k, "freight_vehicle_hours")
    if v is not None:
        sub = ""
        if delivered is not None and v > 0:
            sub = _fmt_de(delivered / v, 1) + " Pakete je Stunde"
        t.append(_tile(_fmt_de(v, 1) + " h", "Fracht-Fahrzeugstunden", sub,
                       tip="freight_vehicle_hours: Flottenzeit im Frachtmodus. Basis für die "
                           "Kostenzurechnung Fracht/Pax. Pakete je Stunde: zugestellte Pakete "
                           "je Fracht-Fahrzeugstunde, das Gegenstück zur Kachel im "
                           "Cargo-Hitching-Tab."))

    # Same tile as on the Cargo-Hitching tab, so the three arms read on one definition.
    v = _kpi(k, "fleet_km_freight")
    if v is not None:
        share = _kpi(k, "fleet_km_freight_share")
        sub = (_fmt_pct(share) + " der Flotten-km") if share is not None else ""
        t.append(_tile(_fmt_de(v) + " km", "Fracht-km", sub,
                       tip="fleet_km_freight: gefahrene km in den Fracht-Aufgaben (Anfahrt zum "
                           "Tourdepot, beladene Tour, Rückfahrt): Klassen-km aus den Events, auf "
                           "die DRT-km aus drt_vehicle_stats skaliert (METHODS-LOG §2.100, "
                           "§2.112)."))

    dead, serv = _kpi(k, "deadhead_km_planned"), _kpi(k, "service_km_planned")
    if dead is not None and serv is not None and (dead + serv) > 0:
        t.append(_tile(_fmt_pct(dead / (dead + serv)), "Anfahrt und Rückfahrt",
                       sub=_fmt_de(dead) + " von " + _fmt_de(dead + serv)
                           + " km Tourstrecke (Plan)",
                       tip="deadhead_km_planned / (deadhead + service): Anteil der Anfahrt zum "
                           "Depot und der Rückfahrt an der Tourstrecke. Die Fahrt vom Depot "
                           "zum ersten Stopp zählt zur Zustellrunde. GEPLANTE Werte aus der "
                           "Disposition, nicht die im Mobsim gefahrenen km (die stehen in "
                           "der Kachel Fracht-km)."))

    late = _kpi(k, "parcels_late")
    if late is not None:
        sub = ""
        if delivered is not None and delivered > 0:
            sub = _fmt_pct(late / delivered) + " der zugestellten"
        t.append(_tile(_fmt_de(late), "Pakete verspätet", sub,
                       tip="parcels_late (parcel_counts): zugestellt, aber der Stopp begann "
                           "nach 21:00."))

    return "".join(t)


# ---------------------------------------------------------------------------
# Chart groups
# ---------------------------------------------------------------------------

def _lifecycle_charts(k, uid):
    return [
        _bar("Tour-Lebenszyklus", "c_m_funnel_" + uid, [
            ("geplant", _kpi(k, "tours_planned")),
            ("disponiert", _kpi(k, "tours_dispatched")),
            ("abgeschlossen", _kpi(k, "tours_completed")),
        ], horizontal=True),
        _loss_bar("Wo Touren verloren gehen", "c_m_outflow_" + uid, [
            ("nie disponiert (verfallen)", _kpi(k, "tours_expired_pending")),
            ("am Splice abgelehnt", _kpi(k, "tours_rejected_at_splice")),
            ("disponiert, unvollständig", _kpi(k, "tours_dispatched_incomplete")),
            ("offen bei Betriebsende", _kpi(k, "tours_pending_eod")),
        ]),
        _bar("Paket-Lebenszyklus", "c_m_parcels_" + uid, [
            ("geplant", _kpi(k, "parcels_planned")),
            ("disponiert", _kpi(k, "parcels_dispatched")),
            ("zugestellt", _kpi(k, "parcels_served")),
        ], horizontal=True),
        _loss_bar("Wo Pakete verloren gehen", "c_m_plost_" + uid, [
            ("jsprit unassigned", _kpi(k, "parcels_unassigned_jsprit")),
            ("nie disponiert", _kpi(k, "parcels_expired_pending")),
            ("disponiert, nicht zugestellt", _kpi(k, "parcels_dispatched_unserved")),
            ("offen bei Betriebsende", _kpi(k, "parcels_pending_eod")),
        ]),
    ]


def _delta_charts(k, uid):
    """"Never left" against "left but did not finish" -- two different failures
    with two different fixes, which is why the split is a chart, not a tile.
    Absent on a day without losses (the shares are undefined then)."""
    return [
        _stack100("δ-Zerlegung (Anteile an delta_parcels)", "c_m_delta_" + uid, [
            ("nie disponiert", _kpi(k, "delta_share_undispatched")),
            ("disponiert, unvollständig", _kpi(k, "delta_share_dispatched_incomplete")),
        ]),
    ]


def _tours_per_hour(ts, uid):
    if ts is None or ts.empty or "series" not in ts.columns:
        return None
    start = dict(zip(*_series(ts, "modular_tours_dispatched")))
    end = dict(zip(*_series(ts, "modular_tours_completed")))
    if not start and not end:
        return None
    hours = list(range(min(list(start) + list(end)), max(list(start) + list(end)) + 1))
    return _grouped_bar("Gestartete und beendete Touren je Stunde", "c_m_thour_" + uid,
                        [str(h) + ":00" for h in hours],
                        [("gestartet", [start.get(h, 0) for h in hours], 0),
                         ("beendet", [end.get(h, 0) for h in hours], 1)])


def _sections_chart(depots, uid):
    """Mean tour duration per depot, split where the capsule comes aboard and where the
    last stop is done. Depots without a completed tour have no bar."""
    rows = [(name, [_mean([s[i] for s in d["sect"]]) / 3600.0 for i in range(3)])
            for name, d in depots.items() if d["sect"]]
    rows.sort(key=lambda r: -sum(r[1]))
    return _stacked("Tourdauer nach Abschnitt je Depot (Mittel je Tour) [h]",
                    "c_m_sect_" + uid, [name for name, _ in rows],
                    [("Anfahrt und Kapsel aufnehmen", [v[0] for _, v in rows]),
                     ("Zustellung", [v[1] for _, v in rows]),
                     ("Rückfahrt und Kapsel absetzen", [v[2] for _, v in rows])])


def _duration_hist(tl, uid):
    """Completed tours by duration, half-hour bins named by their lower edge."""
    dur = [t["duration_s"] for t in tl if t["duration_s"] is not None]
    if not dur:
        return None
    lo, hi = int(min(dur) // HIST_STEP_S), int(max(dur) // HIST_STEP_S)
    counts = [0] * (hi - lo + 1)
    for d in dur:
        counts[int(d // HIST_STEP_S) - lo] += 1
    labels = ["{}:{:02d}".format((b * HIST_STEP_S) // 3600, ((b * HIST_STEP_S) % 3600) // 60)
              for b in range(lo, hi + 1)]
    title = "Touren nach Dauer (30-min-Klassen ab h:mm)"
    cfg = {"type": "bar",
           "data": {"labels": labels,
                    "datasets": [{"label": "Touren", "data": counts, "__seq": True,
                                  "borderRadius": 4}]},
           "options": {"responsive": True, "maintainAspectRatio": False,
                       "plugins": {"legend": {"display": False}}}}
    return (title, "c_m_dur_" + uid, cfg, 210)


def _day_charts(ts, tl, depots, uid):
    return [_tours_per_hour(ts, uid), _parcels_delivered_chart(ts, uid),
            _sections_chart(depots, uid), _duration_hist(tl, uid)]


def _planned_districts(k):
    """{depot: (parcels, stops)} of the routed carriers (extract_modular._district_rows),
    largest first -- what a board without tour table knows about the depots."""
    if k.empty:
        return {}
    pre = "district_parcels_"
    rows = k[k["kpi_name"].astype(str).str.startswith(pre)]
    pairs = sorted(((str(r["kpi_name"])[len(pre):], float(r["value"]))
                    for _, r in rows.iterrows()), key=lambda x: (-x[1], x[0]))
    return {n: (v, _kpi(k, "district_segments_" + n)) for n, v in pairs}


def _depot_parcels_chart(k, depots, uid):
    if depots:
        names = list(depots)
        parcels = [depots[n]["served"] for n in names]
        stops = [depots[n]["stops"] for n in names]
    else:
        plan = _planned_districts(k)
        names = list(plan)
        parcels, stops = [plan[n][0] for n in names], [plan[n][1] for n in names]
    if not names:
        return None
    return _grouped_bar("Pakete und Stopps je Depot", "c_m_depot_" + uid, names,
                        [("Pakete", parcels, 0), ("Stopps", stops, 1)])


def _fleet_charts(k, depots, uid):
    km = _nonzero(k, _KM_USE)
    hours = _nonzero(k, _HOURS_BY_USE) or _nonzero(k, _HOURS_USE)
    return [
        _bar("Fahrleistung nach Nutzung [km]", "c_m_kmuse_" + uid, km, horizontal=True)
        if km else None,
        _bar("Fahrzeugstunden nach Nutzung [h]", "c_m_vh_" + uid, hours, horizontal=True)
        if hours else None,
        _depot_parcels_chart(k, depots, uid),
    ]


def _swap_peaks(k):
    """{depot: peak of simultaneous swaps}, largest first."""
    if k.empty:
        return {}
    rows = k[k["kpi_name"].astype(str).str.startswith(PEAK_PREFIX)]
    pairs = sorted(((str(r["kpi_name"])[len(PEAK_PREFIX):], float(r["value"]))
                    for _, r in rows.iterrows()), key=lambda x: (-x[1], x[0]))
    return dict(pairs)


def _coupling_charts(k, depots, uid):
    if depots:
        names = sorted(depots, key=lambda n: -(depots[n]["dead"] + depots[n]["serv"]))
        km = _stacked("Geplante Tourstrecke je Depot [km]", "c_m_km_" + uid, names,
                      [("Anfahrt und Rückfahrt", [depots[n]["dead"] for n in names]),
                       ("Zustellrunde", [depots[n]["serv"] for n in names])])
    else:
        km = _bar("Geplante Tourstrecke", "c_m_km_" + uid, [
            ("Zustellrunde", _kpi(k, "service_km_planned")),
            ("Anfahrt und Rückfahrt", _kpi(k, "deadhead_km_planned")),
        ], unit="km")
    peaks = _swap_peaks(k)
    swaps = None
    if peaks:
        swaps = _bar("Gleichzeitige Kapsel-Tausche je Depot (Spitze)", "c_m_swaps_" + uid,
                     list(peaks.items()), horizontal=True)
        swaps[2]["options"]["scales"] = {"x": {"ticks": {"precision": 0}}}   # counted
    return [km, swaps]


# ---------------------------------------------------------------------------
# Tables
# ---------------------------------------------------------------------------

def _td(cells):
    # tour ids, depot and vehicle names come from the run's own output: escaped like any text
    return "<tr>" + "".join("<td>" + html.escape(str(c)) + "</td>" for c in cells) + "</tr>"


def _depot_row(name, d, peak):
    total = d["dead"] + d["serv"]
    return [name, _fmt_de(d["tours"]), _fmt_de(d["stops"]), _fmt_de(d["served"]),
            _fmt_de(d["planned"] / d["tours"]) if d["tours"] else DASH,
            _dur(_mean(d["dur"])), _fmt_de(d["dead"], 1), _fmt_de(d["serv"], 1),
            _fmt_pct(d["dead"] / total) if total else DASH,
            "" if peak is None else _fmt_de(peak)]


def _depot_table(k, depots):
    """The depots side by side: seven units in one row are a table, not a chart."""
    if not depots:
        return ""
    peaks = _swap_peaks(k)
    rows = [_td(_depot_row(n, d, peaks.get(n))) for n, d in depots.items()]
    total = {"tours": 0, "stops": 0.0, "served": 0.0, "planned": 0.0, "dead": 0.0,
             "serv": 0.0, "dur": [], "sect": []}
    for d in depots.values():
        for key in ("tours", "stops", "served", "planned", "dead", "serv"):
            total[key] += d[key]
        total["dur"] += d["dur"]
    foot = _td(_depot_row("Summe", total, None)).replace("<tr>", '<tr class="sum">', 1)
    head = ("<tr><th>Depot</th><th>Touren</th><th>Stopps</th><th>Pakete zugestellt</th>"
            "<th>Ø Pakete je Tour (Plan)</th><th>Ø Tourdauer</th>"
            "<th>Anfahrt und Rückfahrt [km]</th><th>Zustellrunde [km]</th>"
            "<th>Anteil Anfahrt und Rückfahrt</th>"
            "<th>Spitze gleichzeitiger Tausche</th></tr>")
    return ("<h2>Depots im Vergleich</h2>"
            '<div class="panel tablewrap"><table class="kpis">' + head + "".join(rows) + foot
            + "</table></div>")


def _tour_table(tl):
    if not tl:
        return ""
    rows = [_td([t["tour"], t["district"], t["vehicle"], _clock(t["dispatched_s"]),
                 _clock(t["capsule_on_s"]), _clock(t["last_stop_s"]), _clock(t["completed_s"]),
                 _dur(t["duration_s"]), _fmt_de(t["stops"] or 0), _fmt_de(t["parcels_served"] or 0),
                 _fmt_de(t["deadhead_km"] or 0, 1), _fmt_de(t["service_km"] or 0, 1),
                 _dur(t["routed_duration_s"])])
            for t in tl]
    head = ("<tr><th>Tour</th><th>Depot</th><th>Fahrzeug</th><th>Start</th>"
            "<th>Kapsel an Bord</th><th>Letzter Stopp</th><th>Ende</th><th>Dauer</th>"
            "<th>Stopps</th><th>Pakete zugestellt</th><th>Anfahrt und Rückfahrt [km]</th>"
            "<th>Zustellrunde [km]</th><th>Dauer laut Disposition</th></tr>")
    return _fold("Alle Touren",
                 '<div class="panel tablewrap"><table class="kpis">' + head + "".join(rows)
                 + "</table></div>",
                 str(len(tl)) + " Touren")


def _identity_note(k):
    """A visible note when the tours of the event stream do not add up to the day's
    Fracht-Fahrzeugstunden (modular_tours.identity_rows); "" otherwise."""
    gap = _kpi(k, "modular_tour_hours_gap_h")
    if gap is None:
        return ""
    return ('<p class="cov">' + note(
        "modular_tour_hours_gap_h: Die Dauern der abgeschlossenen Touren aus den Events ergeben "
        + _fmt_de(gap, 2) + " h " + ("mehr" if gap > 0 else "weniger") + " als die "
        "Fracht-Fahrzeugstunden aus modular_tour_stats.csv. Beides zählt dieselben Touren und "
        "stimmt in einem vollständigen Lauf überein. Tourtabelle, Karte und Tagesverlauf (aus den "
        "Events) und die Tagessummen der Kacheln beschreiben hier nicht denselben Tag.",
        label="Tourstunden passen nicht zur Tagessumme (" + _fmt_de(gap, 2) + " h)") + "</p>")


def build_tab(data, uid, compact=False, map_block=None):
    """1d mechanism tab. Signature matches render_drt/render_lmd.build_tab.

    `compact=True` (comparison page) renders the lifecycle and failure groups
    only -- the day's course, the depots and the coupling detail are per-run diagnosis."""
    k = data.kpis
    tl = [] if compact else _tour_list(getattr(data, "tours", None))
    depots = _depots(tl)

    map_html, map_js = "", ""
    if map_block is not None:
        map_html = map_block.get("html", "")
        map_js = map_block.get("js", "")

    groups = [("Tour- und Paket-Lebenszyklus", _lifecycle_charts(k, uid)),
              ("Ausfall", _delta_charts(k, uid))]
    if not compact:
        groups += [("Touren im Tagesverlauf", _day_charts(data.ts, tl, depots, uid)),
                   ("Fracht im Flottenbetrieb", _fleet_charts(k, depots, uid)),
                   ("Preis der Kopplung", _coupling_charts(k, depots, uid))]

    groups_html, groups_js = [], []
    for title, charts in groups:
        h, j = _render_group(title, charts)
        if h:
            groups_html.append(h)
            groups_js.append(j)
        if title == "Touren im Tagesverlauf":
            groups_html.append(_depot_table(k, depots))

    html = ('<div class="tiles">' + _tiles(data) + "</div>" + _identity_note(k) + map_html
            + "".join(groups_html) + _tour_table(tl))
    js = "\n".join(g for g in groups_js if g) + map_js
    return html, js
