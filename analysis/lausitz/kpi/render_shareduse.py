# -*- coding: utf-8 -*-
"""1c Shared-Use tab renderer ("Cargo-Hitching") -- board rework block 2.

Design: `docs/superpowers/specs/2026-08-17-1c-1d-board-rework-design.md` §4.1, with two
deviations recorded when the first post-fix run (`d1c_dep7_f140_chi150`, 2026-08-27) was
measured against it:

1. The spec made the histogram the lead chart. At `chi_detour.BIN_WIDTH_S = 100` a run at
   chi=150 produces TWO bins for the delivered bucket and four for the expired one -- the
   informative region is one bar wide. The QUANTILES carry the same comparison at full
   resolution (delivered 17/48/82/109 s vs. expired 67/115/170/232 s on that run), so the
   quantile comparison leads and the histogram follows. Once BACKLOG `[L]` BIN_WIDTH_S is
   fixed the histogram becomes useful again without a change here.
2. The spec proposed detecting the pre-2026-08-13 file vintage heuristically from the share
   of exact-zero segments. That does not work: the same bin holds legitimately small detours,
   and the run above sits at 84.6 % in bin [0,100) while being a valid post-fix file. Bin
   coarseness and the old clamp artefact are indistinguishable from the histogram, so the tab
   carries a STATIC caveat instead of a detector that would cry wolf on good data.

Everything is guarded by its KPIs being present (`v is None -> continue`), so a run without
the detour instrumentation (every 1c run before 2026-08-10) simply renders fewer blocks.
"""
from render import (_kpi, _tile, _fmt_de, _fmt_pct, _render_group, _series,
                    coverage_label, note)


_QUANTILES = [("p25_s", "p25"), ("median_s", "Median"), ("p75_s", "p75"), ("p90_s", "p90")]


# ---------------------------------------------------------------------------
# Chart helpers
# ---------------------------------------------------------------------------

def _bar(title, cid, pairs, height=210, horizontal=False, unit=""):
    kept = [(lab, val) for lab, val in pairs if val is not None]
    if not kept:
        return None
    cfg = {
        "type": "bar",
        "data": {"labels": [lab for lab, _ in kept],
                 "datasets": [{"label": title + (" [" + unit + "]" if unit else ""),
                               "data": [round(float(v), 3) for _, v in kept],
                               "__seq": True, "borderRadius": 4, "maxBarThickness": 28}]},
        "options": {"responsive": True, "maintainAspectRatio": False,
                    "plugins": {"legend": {"display": False}}},
    }
    if horizontal:
        cfg["options"]["indexAxis"] = "y"
    return (title, cid, cfg, height)


def _grouped_bar(title, cid, labels, series, height=230, ylabel=""):
    """`series` = [(name, [values...], slot), ...]; a series whose values are
    all None is dropped, and the chart itself disappears when none survives."""
    kept = [(n, v, s) for n, v, s in series if any(x is not None for x in v)]
    if not kept:
        return None
    cfg = {
        "type": "bar",
        "data": {"labels": labels,
                 "datasets": [{"label": n, "__slot": s, "borderRadius": 4,
                               "maxBarThickness": 26,
                               "data": [None if x is None else round(float(x), 2) for x in v]}
                              for n, v, s in kept]},
        "options": {"responsive": True, "maintainAspectRatio": False,
                    "plugins": {"legend": {"position": "bottom"}},
                    "scales": {"y": {"title": {"display": bool(ylabel), "text": ylabel}}}},
    }
    return (title, cid, cfg, height)


def _cumulative(title, cid, dist, height=230):
    """"How many segments would have needed a chi <= x" -- the single-run
    approximation of delta(chi) (chi_detour.py module docstring). Built from
    the histogram bins, so its resolution is BIN_WIDTH_S: see the module note.
    Returns None when the distribution rows are absent."""
    if dist is None or "series" not in dist.columns:
        return None
    datasets, labels = [], []
    for slot, (series, name) in enumerate([("chi_detour_min_delivered", "zugestellt"),
                                           ("chi_detour_min_expired", "verfallen")]):
        rows = dist[dist["series"] == series].sort_values("bin_lo")
        if not len(rows):
            continue
        run, pts = 0.0, []
        for _, r in rows.iterrows():
            run += float(r["value"])
            pts.append({"x": float(r["bin_hi"]), "y": run})
        labels = labels or [p["x"] for p in pts]
        datasets.append({"label": name, "__slot": slot, "data": pts,
                         "stepped": "before", "fill": False, "pointRadius": 3})
    if not datasets:
        return None
    cfg = {
        "type": "line",
        "data": {"datasets": datasets},
        "options": {"responsive": True, "maintainAspectRatio": False,
                    "plugins": {"legend": {"position": "bottom"}},
                    "scales": {"x": {"type": "linear",
                                     "title": {"display": True, "text": "Umweg-Minimum [s]"}},
                               "y": {"title": {"display": True, "text": "Segmente kumuliert"}}}},
    }
    return (title, cid, cfg, height)


def _hist(title, cid, dist, series, height=210):
    if dist is None or "series" not in dist.columns:
        return None
    rows = dist[dist["series"] == series].sort_values("bin_lo")
    if not len(rows):
        return None
    labels = [str(int(float(r["bin_lo"]))) + "-" + str(int(float(r["bin_hi"]))) + " s"
              for _, r in rows.iterrows()]
    cfg = {
        "type": "bar",
        "data": {"labels": labels,
                 "datasets": [{"label": title, "__seq": True, "borderRadius": 4,
                               "data": [round(float(v), 3) for v in rows["value"]]}]},
        "options": {"responsive": True, "maintainAspectRatio": False,
                    "plugins": {"legend": {"display": False}}},
    }
    return (title, cid, cfg, height)


# ---------------------------------------------------------------------------
# Caveat banner
# ---------------------------------------------------------------------------

def _caveats(k, dist):
    """Two standing reservations about the detour panel. Neither is a detector:
    the vintage cannot be read off the file (no version stamp), and the bin
    count is a fact of the export, not a defect of this run."""
    notes = []
    if _kpi(k, "chi_detour_segments_evaluated") is not None:
        # chi_detour marks a run whose metadata proves a code state after the gate fix
        # (chi_detour_post_fix); only without that proof does the vintage stay open.
        if _kpi(k, "chi_detour_post_fix") != 1:
            notes.append("Die Umweg-Datei trägt keinen Versionsstempel. Läufe von <b>vor dem "
                         "2026-08-13</b> (χ-Gate-Fix) unterschätzen den Umweg systematisch; aus "
                         "den Zahlen selbst ist das nicht erkennbar (METHODS-LOG §2.35).")
        if dist is not None and "series" in dist.columns:
            n = len(dist[dist["series"] == "chi_detour_min_delivered"])
            if 0 < n <= 4:
                notes.append("Das Histogramm hat hier nur <b>" + str(n) + " Bins</b> "
                             "(BIN_WIDTH_S = 100 s in chi_detour.py). Für die Rasterwahl sind "
                             "die Quantile links maßgeblich, nicht die Balken.")
    if not notes:
        return ""
    return "".join(note(t) for t in notes)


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
                           "Armen gleich definiert): fristgerecht = Dropoff der Paket-Person "
                           "<= 21:00, angeboten = Nachfrage vor dem Preprocessing. Ohne "
                           "Overlay-Abzug (METHODS-LOG §2.21); der 1c-Arm führt ohnehin kein "
                           "Not-at-home-Overlay (M10)."))

    deliv, inj = _kpi(k, "segments_delivered"), _kpi(k, "segments_injected")
    if deliv is not None:
        sub = (_fmt_de(inj) + " injiziert") if inj is not None else ""
        t.append(_tile(_fmt_de(deliv), "Segmente zugestellt", sub,
                       tip="segments_delivered gegen segments_injected. Ein Segment ist ein "
                           "Paket-Bein, nicht ein Paket."))

    v = _kpi(k, "segments_window_expired")
    if v is not None:
        sub = ""
        if inj:
            sub = _fmt_pct(v / inj) + " der injizierten"
        t.append(_tile(_fmt_de(v), "Segmente verfallen", sub,
                       tip="segments_window_expired: im Lieferfenster nie mitgenommen."))

    v = _kpi(k, "segments_never_submitted")
    if v is not None:
        t.append(_tile(_fmt_de(v), "nie eingereicht",
                       tip="segments_never_submitted: erreichte die Insertion-Suche gar nicht "
                           "(z. B. Walk-Fallback) und taucht deshalb auch in der Umweg-Datei "
                           "nicht auf."))

    dm, em = _kpi(k, "chi_detour_delivered_median_s"), _kpi(k, "chi_detour_expired_median_s")
    if dm is not None:
        t.append(_tile(_fmt_de(dm, 1) + " s", "Median-Umweg zugestellt",
                       tip="chi_detour_delivered_median_s: kleinster je angebotener Umweg der "
                           "zugestellten Segmente."))
    if em is not None:
        sub = ""
        if dm:
            sub = "{:.1f}x zugestellt".format(em / dm).replace(".", ",")
        t.append(_tile(_fmt_de(em, 1) + " s", "Median-Umweg verfallen", sub,
                       tip="chi_detour_expired_median_s. Liegt der Wert dicht über χ, bindet die "
                           "Schwelle; liegt er weit darüber, ist χ nicht der Engpass."))

    v = _kpi(k, "chi_detour_evaluations_total")
    if v is not None:
        seg = _kpi(k, "chi_detour_segments_evaluated")
        sub = ""
        if seg:
            sub = _fmt_de(v / seg) + " je Segment"
        t.append(_tile(_fmt_de(v), "Geprüfte Einfügungen", sub,
                       tip="chi_detour_evaluations_total: wie oft der Disponent über den Tag "
                           "eine mögliche Einfügung eines Paket-Segments in eine Fahrzeugroute "
                           "durchgerechnet und gegen die Umweg-Schwelle χ geprüft hat. Ein "
                           "Segment, das nicht sofort mitgenommen wird, wird immer wieder neu "
                           "versucht, und jeder Versuch prüft viele Fahrzeuge und Positionen - "
                           "daher die Größe. Viele Prüfungen je Segment heißen: Segmente warten "
                           "lange auf ein Fahrzeug. Kein Erfolgsmaß."))

    # parcels_delivered is the parcel_counts number (Task A13): DRT dropoffs plus the
    # confirmed walk channel of v1 runs -- the numerator family of delivery_rate.
    v = _kpi(k, "parcels_delivered")
    walked = _kpi(k, "parcels_walked")
    if v is not None and walked is not None:
        t.append(_tile(_fmt_de(v), "Pakete zugestellt",
                       "davon " + _fmt_de(walked) + " zu Fuß (Walk-Fallback)",
                       tip="parcels_delivered (parcel_counts) = DRT-Dropoffs + bestätigter "
                           "Fußweg-Kanal: der Router lehnt einige Stopps ab, MATSim setzt ein "
                           "Walk-Leg, das Paket kommt ohne Fahrzeug an (METHODS-LOG §2.50)."))
    elif v is not None:
        late = _kpi(k, "parcels_late")
        sub = (_fmt_de(late) + " davon nach 21:00") if late is not None else ""
        t.append(_tile(_fmt_de(v), "Pakete zugestellt", sub,
                       tip="parcels_delivered (parcel_counts): Dropoffs der Paket-Personen."))

    v = _kpi(k, "mean_time_to_delivery_s")
    if v is not None:
        t.append(_tile(_fmt_de(v / 60.0, 1) + " min", "Ø Zeit bis Zustellung",
                       tip="mean_time_to_delivery_s, ab Injektion."))

    v = _kpi(k, "parcel_depot_wait_median_s")
    if v is not None:
        p90, over = _kpi(k, "parcel_depot_wait_p90_s"), _kpi(k, "parcel_depot_wait_over_60min_share")
        subs = []
        if p90 is not None:
            subs.append("P90: " + _fmt_de(p90 / 60.0) + " min")
        if over is not None:
            subs.append(_fmt_pct(over) + " über 60 min")
        t.append(_tile(_fmt_de(v / 60.0) + " min", "Wartezeit am Depot (Median)",
                       " · ".join(subs),
                       tip="parcel_depot_wait_*: Zeit von der Einreichung eines Segments am "
                           "Depot (07:30-10:00) bis ein Fahrzeug es einlädt. Hier entsteht "
                           "eine späte Zustellung; die Fahrt selbst dauert Minuten. Nur "
                           "eingeladene Segmente.",
                       cov=coverage_label(k, "parcel_depot_wait_median_s")))

    # The freight side of the fleet, readable next to the Baseline's LMD tab (part 2 of the
    # dashboard package, 2026-11-25).
    parcels, segs = _kpi(k, "parcels_delivered"), _kpi(k, "segments_delivered")
    if parcels and segs:
        t.append(_tile(_fmt_de(parcels / segs, 1), "Ø Pakete je Segment",
                       tip="parcels_delivered / segments_delivered. Ein Segment ist ein "
                           "gebündelter Stopp: eine Abholung am Depot, eine Zustellung."))

    v = _kpi(k, "fleet_km_freight")
    if v is not None:
        share = _kpi(k, "fleet_km_freight_share")
        sub = (_fmt_pct(share) + " der Flotten-km") if share is not None else ""
        t.append(_tile(_fmt_de(v) + " km", "Fracht-km", sub,
                       tip="fleet_km_freight: km nur mit Paketen an Bord plus Leerfahrten zur "
                           "Paket-Abholung, ohne die km mit Fahrgast UND Paket (METHODS-LOG "
                           "§2.100). In der Baseline entspricht dem die Distanz der Vans.",
                       cov=coverage_label(k, "fleet_km_freight")))

    v = _kpi(k, "vehicle_hours_freight")
    if v is not None:
        sub = ((_fmt_de(parcels / v, 1) + " Pakete je Fracht-Fzg-h")
               if parcels is not None and v else "")
        t.append(_tile(_fmt_de(v, 1) + " h", "Fracht-Fahrzeugstunden", sub,
                       tip="vehicle_hours_freight: Fahrzeugzeit mit Paket an Bord oder auf der "
                           "Anfahrt zu einer Paket-Abholung, ohne Fahrgast (Bedienprofil). "
                           "Gegenstück zu den Tourstunden der Vans in der Baseline.",
                       cov=coverage_label(k, "vehicle_hours_freight")))

    t += _insertion_tiles(k)
    return "".join(t)


def _insertion_tiles(k):
    """What a parcel costs the vehicle and the passengers, from the accepted insertions
    (accepted_insertions; runs since 2026-11-26)."""
    t = []
    n = _kpi(k, "insertions_accepted")
    busy = _kpi(k, "insertion_vehicle_busy_s_per_parcel")
    if busy is not None:
        total = _kpi(k, "insertion_vehicle_busy_s_sum")
        sub = ""
        if total is not None and n is not None:
            sub = _fmt_de(total / 3600.0, 1) + " h über " + _fmt_de(n) + " Einfügungen"
        t.append(_tile(_fmt_de(busy / 60.0, 1) + " min", "Fahrzeugzeit je Paket", sub,
                       tip="insertion_vehicle_busy_s_per_parcel: um wie viel später das Fahrzeug "
                           "mit seinen geplanten Halten fertig ist, weil es ein Paket-Segment "
                           "mitnimmt, summiert über alle angenommenen Einfügungen und geteilt "
                           "durch deren Pakete. Lade- und Haustürzeit des Segments sind "
                           "enthalten. Aus dem Fahrplan vor und nach jeder Einfügung, letzte "
                           "Iteration."))
    delay = _kpi(k, "insertion_pax_delay_s_per_parcel")
    if delay is not None:
        idle = _kpi(k, "insertions_idle_vehicle_share")
        sub = ((_fmt_pct(idle) + " der Einfügungen auf ein Fahrzeug ohne Plan")
               if idle is not None else "")
        # seconds: the first real run has 5 s per parcel, which a tile in minutes showed as "0,1 min"
        t.append(_tile(_fmt_de(delay, 1) + " s", "Fahrgast-Verzögerung je Paket", sub,
                       tip="insertion_pax_delay_s_per_parcel: Summe der Ankunftsverzögerungen, "
                           "die die Einfügungen den Fahrgästen einplanen, geteilt durch die "
                           "Pakete. Gezählt sind Fahrgäste an Bord und bereits eingeplante, "
                           "die noch nicht abgeholt sind. Ein Fahrgast, den mehrere "
                           "Einfügungen treffen, zählt mit jeder. Geplante Verzögerung zum "
                           "Zeitpunkt der Einfügung, kein Vergleich mit einem Lauf ohne Pakete."))
    return t


# ---------------------------------------------------------------------------
# Chart groups
# ---------------------------------------------------------------------------

_BALANCE_PARTS = [("per DRT", "parcels_drt_borne"), ("zu Fuß", "parcels_walked"),
                  ("Hoftor-Verwurf", "parcels_dropped_at_depot_link"),
                  ("nicht zugestellt", "parcels_undelivered")]


def _balance_value(k, name):
    """One bar of the balance. parcels_drt_borne includes the parcels dropped off after
    their window (final review), and the handler's parcels_undelivered (submitted -
    in-window) counts them too: "nicht zugestellt" takes them out again."""
    v = _kpi(k, name)
    if name == "parcels_undelivered" and v is not None:
        v -= _kpi(k, "parcels_delivered_after_window") or 0
    return v


def _parcel_balance(k, uid):
    """Demand and the four channels it splits into (METHODS-LOG §2.50). Rendered only when
    the walk channel is confirmed -- without it the parts cannot add up."""
    if _kpi(k, "parcels_walked") is None or _kpi(k, "parcels_in_demand") is None:
        return None
    return _bar("Paket-Bilanz", "c_s_parcels_" + uid,
                [("Nachfrage", _kpi(k, "parcels_in_demand"))]
                + [(lab, _balance_value(k, name)) for lab, name in _BALANCE_PARTS],
                horizontal=True)


def _balance_warning(k):
    demand = _kpi(k, "parcels_in_demand")
    parts = [_balance_value(k, name) for _, name in _BALANCE_PARTS]
    if demand is None or any(p is None for p in parts) or sum(parts) == demand:
        return ""
    return note("Paketbilanz geht nicht auf: Nachfrage " + _fmt_de(demand)
                + ", Summe der Kanäle " + _fmt_de(sum(parts)) + ".",
                label="Paketbilanz geht nicht auf")


def _channel_charts(k, uid):
    return [
        _parcel_balance(k, uid),
        _bar("Segment-Bilanz", "c_s_funnel_" + uid, [
            ("injiziert", _kpi(k, "segments_injected")),
            ("eingereicht", _kpi(k, "segments_submitted")),
            ("zugestellt", _kpi(k, "segments_delivered")),
        ], horizontal=True),
        _lost_chart(k, uid),
    ]


def _lost_chart(k, uid):
    """Where segments drop out. Left out when nothing was lost: five bars of zero on an
    axis from 0 to 1 said less than the "0 verfallen" tile above."""
    pairs = [("nie eingereicht", _kpi(k, "segments_never_submitted")),
             ("Fenster verfallen", _kpi(k, "segments_window_expired")),
             ("final abgelehnt", _kpi(k, "segments_rejected_final")),
             ("offen bei Betriebsende", _kpi(k, "segments_pending_eod")),
             ("noch offen", _kpi(k, "segments_pending_open"))]
    if not any(v for _, v in pairs):
        return None
    return _bar("Wo Segmente verloren gehen", "c_s_lost_" + uid, pairs, horizontal=True)


# --- Fracht im Flottenbetrieb (part 2, 2026-11-25) -------------------------------------

_KM_USE = [("vehicle_km_passenger", "nur Fahrgäste"),
           ("vehicle_km_mixed", "Fahrgäste und Pakete"),
           ("vehicle_km_parcel_only", "nur Pakete"),
           ("vehicle_km_freight_task", "Fracht-Tour"),
           ("vehicle_km_empty_to_parcel", "leer zum Paket"),
           ("vehicle_km_empty_to_passenger", "leer zum Fahrgast"),
           ("vehicle_km_rebalancing", "Rebalancing"),
           ("vehicle_km_homing", "Heimfahrt"),
           ("vehicle_km_empty_other", "sonst leer")]

#: Vehicle hours by the classes of the km chart, incl. standing time (service_peak.
#: hours_by_use). Boards built before these rows exist fall back to _HOURS_USE.
_HOURS_BY_USE = [("vehicle_hours_use_passenger", "nur Fahrgäste"),
                 ("vehicle_hours_use_mixed", "Fahrgäste und Pakete"),
                 ("vehicle_hours_use_parcel_only", "nur Pakete"),
                 ("vehicle_hours_use_freight_task", "Fracht-Tour"),
                 ("vehicle_hours_use_empty_to_parcel", "Anfahrt und Halt Paket"),
                 ("vehicle_hours_use_empty_to_passenger", "Anfahrt und Halt Fahrgast"),
                 ("vehicle_hours_use_rebalancing", "Rebalancing"),
                 ("vehicle_hours_use_homing", "Heimfahrt"),
                 ("vehicle_hours_use_idle", "Leerlauf"),
                 ("vehicle_hours_use_off_duty", "außer Dienst")]

_HOURS_USE = [("vehicle_hours_passenger", "Fahrgastdienst"),
              ("vehicle_hours_freight", "Frachtdienst"),
              ("vehicle_hours_rebalancing", "Rebalancing"),
              ("vehicle_hours_homing", "Heimfahrt")]


def _nonzero(k, names):
    """(label, value) for the KPIs that exist and are not 0."""
    out = []
    for name, label in names:
        v = _kpi(k, name)
        if v:
            out.append((label, v))
    return out


def _parcel_flow_chart(ts, uid):
    """Parcel segments per hour through their three steps (final iteration):

    * Einreichung -- the request is placed at the depot: the hourly rides including parcel
      persons minus the passenger rides, both bucketed by departureTime. Mirrors the
      submission window 07:30-10:00 (SharedUse.SUBMIT_FROM_S/TO_S).
    * Abholung   -- a vehicle loads the segment (`parcel_segments_picked_up`).
    * Zustellung -- it is dropped off (`parcel_segments_delivered`).

    The gap between the first and the other two is the time a segment waits at the depot
    for a vehicle. A board built before the event series exist shows the submissions alone."""
    if ts is None or ts.empty or "series" not in ts.columns:
        return None
    hours, total = _series(ts, "drt_rides_incl_parcels")
    pax = dict(zip(*_series(ts, "drt_rides")))
    sub = {h: round(max(0.0, t - pax.get(h, 0.0)), 1) for h, t in zip(hours, total)}
    pick = {h: round(v, 1) for h, v in zip(*_series(ts, "parcel_segments_picked_up"))}
    drop = {h: round(v, 1) for h, v in zip(*_series(ts, "parcel_segments_delivered"))}
    if not (any(sub.values()) or any(pick.values()) or any(drop.values())):
        return None
    opts = {"responsive": True, "maintainAspectRatio": False}
    if not pick and not drop:
        title = "Paket-Segmente je Stunde (Einreichung)"
        cfg = {"type": "bar",
               "data": {"labels": [str(h) + ":00" for h in hours],
                        "datasets": [{"label": title, "__seq": True, "borderRadius": 4,
                                      "data": [sub[h] for h in hours]}]},
               "options": dict(opts, plugins={"legend": {"display": False}})}
        return (title, "c_s_pick_" + uid, cfg, 210)
    span = sorted(h for h in set(sub) | set(pick) | set(drop)
                  if sub.get(h) or pick.get(h) or drop.get(h))
    title = "Paket-Segmente je Stunde: Einreichung, Abholung, Zustellung"
    cfg = {"type": "bar",
           "data": {"labels": [str(h) + ":00" for h in span],
                    "datasets": [{"label": lab, "__slot": slot, "borderRadius": 3,
                                  "data": [d.get(h, 0.0) for h in span]}
                                 for slot, (lab, d) in enumerate(
                                     [("Einreichung", sub), ("Abholung", pick),
                                      ("Zustellung", drop)])]},
           "options": dict(opts, plugins={"legend": {"position": "bottom"}})}
    return (title, "c_s_pick_" + uid, cfg, 230)


def _parcels_delivered_chart(ts, uid):
    """Parcels dropped off per hour -- the counterpart of the LMD tab's parcels per hour."""
    if ts is None or ts.empty or "series" not in ts.columns:
        return None
    hours, vals = _series(ts, "parcels_delivered")
    if not hours:
        return None
    title = "Zugestellte Pakete je Stunde"
    cfg = {"type": "bar",
           "data": {"labels": [str(h) + ":00" for h in hours],
                    "datasets": [{"label": title, "__seq": True, "borderRadius": 4,
                                  "data": [round(v, 1) for v in vals]}]},
           "options": {"responsive": True, "maintainAspectRatio": False,
                       "plugins": {"legend": {"display": False}}}}
    return (title, "c_s_pdel_" + uid, cfg, 210)


def _district_chart(k, uid):
    """Parcels and segments per depot district, largest first."""
    if k.empty:
        return None
    rows = k[k["kpi_name"].astype(str).str.startswith("district_parcels_")]
    if not len(rows):
        return None
    pairs = sorted(((str(r["kpi_name"])[len("district_parcels_"):], float(r["value"]))
                    for _, r in rows.iterrows()), key=lambda x: -x[1])
    names = [n for n, _ in pairs]
    return _grouped_bar("Pakete und Segmente je Zustellbezirk", "c_s_dist_" + uid, names,
                        [("Pakete", [v for _, v in pairs], 0),
                         ("Segmente", [_kpi(k, "district_segments_" + n) for n in names], 1)])


def _fleet_charts(k, ts, uid):
    km = _nonzero(k, _KM_USE)
    hours = _nonzero(k, _HOURS_BY_USE) or _nonzero(k, _HOURS_USE)
    return [
        _bar("Fahrleistung nach Nutzung [km]", "c_s_km_" + uid, km, horizontal=True)
        if km else None,
        _bar("Fahrzeugstunden nach Nutzung [h]", "c_s_vh_" + uid, hours, horizontal=True)
        if hours else None,
        _parcel_flow_chart(ts, uid),
        _parcels_delivered_chart(ts, uid),
        _district_chart(k, uid),
    ]


def _insertion_charts(insertions, uid):
    """One point per accepted segment: the time it binds the vehicle against the delay it
    plans onto the passengers of that vehicle. Points on the x axis delayed nobody."""
    if insertions is None or insertions.empty:
        return []
    x = insertions["vehicle_busy_until_shift_s"].astype(float) / 60.0
    y = (insertions["pax_aboard_delay_s"].astype(float)
         + insertions["pax_scheduled_delay_s"].astype(float)) / 60.0
    title = "Je angenommenem Segment: Fahrzeugzeit gegen Fahrgast-Verzögerung"
    cfg = {"type": "scatter",
           "data": {"datasets": [{"label": "Segment", "__seq": True, "pointRadius": 3,
                                  "data": [{"x": round(a, 2), "y": round(b, 2)}
                                           for a, b in zip(x, y)]}]},
           "options": {"responsive": True, "maintainAspectRatio": False,
                       "plugins": {"legend": {"display": False}},
                       "scales": {"x": {"title": {"display": True,
                                                  "text": "Fahrzeug später fertig [min]"}},
                                  "y": {"title": {"display": True,
                                                  "text": "Fahrgäste zusammen später am Ziel "
                                                          "[min]"}}}}}
    return [(title, "c_s_ins_" + uid, cfg, 300)]


def _gate_charts(k, dist, uid):
    quant = _grouped_bar(
        "Umweg-Minimum: Quantile", "c_s_quant_" + uid,
        [lab for _, lab in _QUANTILES],
        [("zugestellt", [_kpi(k, "chi_detour_delivered_" + q) for q, _ in _QUANTILES], 0),
         ("verfallen", [_kpi(k, "chi_detour_expired_" + q) for q, _ in _QUANTILES], 1)],
        ylabel="Sekunden")
    return [
        quant,
        _cumulative("Segmente mit Umweg-Minimum ≤ x", "c_s_cum_" + uid, dist),
        # A bin holds SEGMENTS by the smallest detour any evaluated insertion offered them,
        # not insertions and not the detour of the insertion that was taken.
        _hist("Kleinster angebotener Umweg je Segment: zugestellt", "c_s_hd_" + uid, dist,
              "chi_detour_min_delivered"),
        _hist("Kleinster angebotener Umweg je Segment: verfallen", "c_s_he_" + uid, dist,
              "chi_detour_min_expired"),
    ]


def _context_charts(k, uid):
    """Both charts are comparisons and need their second bar: the locker channel is not a
    variable of the model (METHODS-LOG §2.10), and without expired segments the parcels
    aboard are the tile "Ø Pakete je Segment"."""
    charts = []
    if _kpi(k, "share_channel_locker"):
        charts.append(_bar("Kanal-Anteile", "c_s_chan_" + uid, [
            ("Haustür", _kpi(k, "share_channel_door")),
            ("Packstation", _kpi(k, "share_channel_locker")),
        ]))
    if _kpi(k, "chi_detour_expired_mean_parcels") is not None:
        charts.append(_bar("Mitnahme-Kontext", "c_s_ctx_" + uid, [
            ("Ø Pakete an Bord (zugestellt)", _kpi(k, "chi_detour_delivered_mean_parcels")),
            ("Ø Pakete an Bord (verfallen)", _kpi(k, "chi_detour_expired_mean_parcels")),
        ]))
    return charts


def build_tab(data, uid, compact=False, map_block=None):
    """1c mechanism tab. Signature matches render_drt/render_lmd.build_tab.

    `compact=True` (comparison page) renders the channel balance and the gate
    quantiles only -- histograms and context are per-run diagnosis."""
    k, dist = data.kpis, data.distributions

    map_html, map_js = "", ""
    if map_block is not None:
        map_html = map_block.get("html", "")
        map_js = map_block.get("js", "")

    gate = _gate_charts(k, dist, uid)
    groups = [("Kanal-Bilanz", _channel_charts(k, uid))]
    if not compact:
        groups.append(("Fracht im Flottenbetrieb", _fleet_charts(k, data.ts, uid)))
        groups.append(("Preis der Mitnahme",
                       _insertion_charts(getattr(data, "insertions", None), uid)))
    groups.append(("χ-Gate: Umweg-Diagnose", gate[:2] if compact else gate))
    if not compact:
        groups.append(("Kontext", _context_charts(k, uid)))

    groups_html, groups_js = [], []
    for title, charts in groups:
        h, j = _render_group(title, charts)
        if h:
            if title.startswith("χ-Gate"):
                h = h.replace("</h2>", _caveats(k, dist) + "</h2>", 1)
            elif title == "Kanal-Bilanz":
                h = h.replace("</h2>", _balance_warning(k) + "</h2>", 1)
            groups_html.append(h)
            groups_js.append(j)

    html = '<div class="tiles">' + _tiles(data) + "</div>" + map_html + "".join(groups_html)
    js = "\n".join(g for g in groups_js if g) + map_js
    return html, js
