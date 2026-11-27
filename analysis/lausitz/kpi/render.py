# -*- coding: utf-8 -*-
"""Lean self-contained HTML dashboard rendered EXCLUSIVELY from the canonical
KPI CSVs (kpis_long.csv + kpi_timeseries.csv). No maps, no per-vehicle
geometry, no plotly — Chart.js 4 (vendored, ~205 KB) is the only script.

Palette = validated dataviz reference palette (categorical slots fixed order;
sequential blue; ink/grid tokens), light + dark via prefers-color-scheme."""
import html
import importlib
import json
import re
from dataclasses import dataclass, field
from pathlib import Path

import pandas as pd

import common
import coverage

VENDOR = Path(__file__).parent / "vendor" / "chart.umd.min.js"

# categorical slots (fixed order, never cycled) — light / dark steps
CAT_LIGHT = ["#2a78d6", "#1baf7a", "#eda100", "#008300",
             "#4a3aa7", "#e34948", "#e87ba4", "#eb6834"]
CAT_DARK = ["#3987e5", "#199e70", "#c98500", "#008300",
            "#9085e9", "#e66767", "#d55181", "#d95926"]
SEQ_LIGHT, SEQ_DARK = "#2a78d6", "#3987e5"   # sequential blue (magnitude charts)
SIZE_LIGHT, SIZE_DARK = "#0f8a86", "#17a39d"  # teal size ramp (S/M/L vtype bars + fleet donut)

# fixed mode->slot assignment (color follows the entity)
MODE_SLOTS = {"car": 0, "ride": 1, "walk": 2, "bike": 3, "drt": 4, "pt": 5}
# fixed scenario->slot assignment for the comparison view (1c/1d extend here)
SCENARIO_SLOTS = {"DRT_BASELINE": 0, "DRT_SHAREDUSE": 1, "DRT_MODULAR": 2, "LMD_BASELINE": 3}

# fixed provider->slot assignment (color follows the entity); unknown/"other" -> None -> gray
OTHER_COLOR = "#8a8f98"
PROVIDER_SLOTS = {"dhl": 0, "amazon": 1, "hermes": 2, "dpd": 3,
                  "gls": 4, "ups": 5, "fedex": 6, "dp/dhl": 7}


def provider_slot(name):
    """int slot for a known provider, else None (rendered gray via OTHER_COLOR)."""
    return PROVIDER_SLOTS.get(name)


def size_marker(indices):
    """__sizes color marker: a list of size-rank ints (0=smallest .. n-1=largest)
    aligned by index to a dataset's data[]. Consumed by resolveColors' teal size
    ramp (alphaSize) -- the same marker/colors are used by D3's LMD vtype bars
    and the fleet composition donut, so both paint with identical shades."""
    return {"__sizes": list(indices)}

CSS = """
:root { color-scheme: light dark; }
body { margin:0; font-family: system-ui, -apple-system, "Segoe UI", sans-serif;
       background: var(--page); color: var(--ink); }
.viz-root {
  --page:#f9f9f7; --surface:#fcfcfb; --ink:#0b0b0b; --ink2:#52514e;
  --muted:#898781; --grid:#e1e0d9; --axis:#c3c2b7;
  --border:rgba(11,11,11,0.10); --seq:#2a78d6; --size:#0f8a86;
}
@media (prefers-color-scheme: dark) { .viz-root {
  --page:#0d0d0d; --surface:#1a1a19; --ink:#ffffff; --ink2:#c3c2b7;
  --muted:#898781; --grid:#2c2c2a; --axis:#383835;
  --border:rgba(255,255,255,0.10); --seq:#3987e5; --size:#17a39d;
}}
.wrap { max-width: min(1680px, 96vw); margin: 0 auto; padding: 24px; }
h1 { font-size: 20px; } h2 { font-size: 15px; color: var(--ink2); margin: 28px 0 10px; }
.tiles { display:grid; grid-template-columns: repeat(auto-fill,minmax(170px,1fr)); gap:10px; }
.tile { background:var(--surface); border:1px solid var(--border); border-radius:10px; padding:12px 14px; }
.tile .v { font-size:26px; font-weight:600; }
.tile .l { font-size:12px; color:var(--ink2); margin-top:2px; }
.tile .s { font-size:11px; color:var(--muted); margin-top:2px; }
.cov { font-size:10.5px; color:var(--muted); }
.grid2 { display:grid; grid-template-columns:repeat(auto-fit,minmax(420px,1fr)); gap:14px; }
.panel { background:var(--surface); border:1px solid var(--border); border-radius:10px; padding:14px; }
.panel h3 { margin:0 0 8px; font-size:13px; color:var(--ink2); font-weight:600; }
details.fold > summary { cursor:pointer; margin:28px 0 10px; color:var(--ink2); }
details.fold > summary h2 { display:inline; margin:0; }
details.fold > summary .s { font-size:11px; color:var(--muted); margin-left:8px; }
table.kpis { border-collapse:collapse; width:100%; font-size:12.5px; }
table.kpis td, table.kpis th { padding:4px 8px; border-bottom:1px solid var(--grid);
  text-align:left; font-variant-numeric: tabular-nums; }
table.kpis th { color:var(--muted); font-weight:600; }
table.kpis tr.sum td { font-weight:600; }
.tablewrap { overflow-x:auto; }
.note { position:relative; display:inline-flex; align-items:center; gap:5px; margin-left:8px;
  vertical-align:middle; cursor:help; font-weight:400; }
.notei { display:inline-flex; align-items:center; justify-content:center; width:16px;
  height:16px; border-radius:50%; background:rgba(237,161,0,0.18); border:1px solid #eda100;
  color:#b97a00; font-size:11px; font-weight:700; }
.notel { font-size:11.5px; color:var(--ink2); }
.note:hover::after, .note:focus::after { content:attr(data-tip); position:absolute; left:0;
  top:calc(100% + 6px); z-index:1000; width:max-content; max-width:min(520px,80vw);
  background:var(--surface); color:var(--ink); border:1px solid #eda100; border-radius:8px;
  padding:8px 10px; font-size:12px; font-weight:400; line-height:1.4; white-space:normal;
  text-align:left; box-shadow:0 4px 14px rgba(0,0,0,0.18); }
.note.note-left:hover::after, .note.note-left:focus::after { left:auto; right:0; }
.runnotes { margin:0 0 10px; } .runnotes .note { margin:0 14px 0 0; }
"""

TAB_CSS = """
.tabbar { display:flex; gap:6px; margin:14px 0; flex-wrap:wrap; }
.tabbar button { border:1px solid var(--border); background:var(--surface);
  color:var(--ink2); border-radius:8px; padding:6px 12px; cursor:pointer; font-size:13px; }
.tabbar button.on { color:var(--ink); font-weight:600; border-color:var(--axis); }
.tab { display:none; } .tab.on { display:block; }
tr.vehrow { display:none; } tr.vehrow.show { display:table-row; }
"""

CSS = CSS + TAB_CSS

TAB_JS = """
function showTab(i) {
  document.querySelectorAll('.tab').forEach((t, j) => t.classList.toggle('on', i === j));
  document.querySelectorAll('.tabbar button').forEach((b, j) => b.classList.toggle('on', i === j));
  window.dispatchEvent(new Event('resize'));
}
// A note mark (render.note) close to the right edge opens its tooltip to the left.
['mouseover', 'focusin'].forEach(function(ev){
  document.addEventListener(ev, function(e){
    var n = e.target && e.target.closest ? e.target.closest('.note') : null;
    if (!n) return;
    n.classList.toggle('note-left', n.getBoundingClientRect().left > window.innerWidth - 560);
  });
});
"""

HEADLINE_KPIS = [
    ("modal_share_drt", "DRT-Modal-Share", 100.0, "%"),
    ("drt_rides", "DRT-Fahrten", 1.0, ""),
    ("wait_median", "Wartezeit Median", 1.0, "s"),
    # C10a (B6a carry): every rejection incl. outside_drt_service_window, the label says so
    ("drt_rejection_rate", "Ablehnungsquote (alle Ablehnungen)", 100.0, "%"),
    ("service_ratio_shift", "Service-Zeit (Schicht)", 100.0, "%"),
    # B6b review I2: resolved by vehicle_km_headline -- drt_vehicle_km_incl_homing_residual on v2,
    # MATSim's drt_vehicle_km (bar marked "Restweg nicht verfügbar") on v1.
    ("drt_vehicle_km", "DRT-Fahrzeug-km inkl. Restweg", 1.0, "km"),
    # Task A13 (audit EMI-05/KPI-05/RND-04): these three come from parcel_counts and
    # carry ONE definition in all three arms -- delivery_rate = fristgerecht zugestellt
    # (Stoppbeginn <= 21:00) / angeboten, non_delivery_rate = 1 - delivery_rate,
    # parcels_delivered = Stopps, die tatsaechlich begonnen haben. Overlay nirgends
    # abgezogen (METHODS-LOG 2.21). The 1c handler's own `undelivered_rate` (window-
    # expired share of the injected segments) stays in the table, not on this chart:
    # it exists in one arm only and measures something else.
    ("delivery_rate", "Zustellquote (fristgerecht)", 100.0, "%"),
    ("non_delivery_rate", "Nichtzustellquote", 100.0, "%"),
    ("parcels_delivered", "Pakete zugestellt", 1.0, ""),
    ("freight_vehicle_km", "Freight-km", 1.0, "km"),
    ("freight_cost_per_parcel", "Kosten je Paket", 1.0, "EUR"),
    # 1d Modular "cost of modularity" (kpi_group `modular`). A theta sweep is the
    # study's main 1d instrument and these are the curves it is swept FOR, so they
    # belong on the comparison page, not only in the table. Runs without them
    # (baseline, Shared-Use, LMD) skip the bar via the same `v is None -> continue`
    # guard the Shared-Use rows above rely on.
    ("swaps_completed", "Kapsel-Tausche", 1.0, ""),
    ("retooling_hours", "Ruestzeit", 1.0, "h"),
    ("freight_vehicle_hours", "Fahrzeug-h Fracht", 1.0, "h"),
    ("deadhead_km_planned", "Leerfahrt-km (geplant)", 1.0, "km"),
    ("service_km_planned", "Zustell-km (geplant)", 1.0, "km"),
]


def _scenario_slot(scenario, fallback_index):
    return SCENARIO_SLOTS.get(scenario, 4 + (fallback_index % 4))


JS_SETUP = """
const css = getComputedStyle(document.querySelector('.viz-root'));
const V = n => css.getPropertyValue(n).trim();
const DARK = matchMedia('(prefers-color-scheme: dark)').matches;
const CAT = DARK ? %s : %s;
const OTHER = '#8a8f98';
Chart.defaults.font.family = 'system-ui, -apple-system, "Segoe UI", sans-serif';
Chart.defaults.color = V('--ink2');
Chart.defaults.borderColor = V('--grid');
Chart.defaults.plugins.legend.labels.boxWidth = 10;
function mk(id, cfg) { new Chart(document.getElementById(id), cfg); }
"""


# canonical empty-with-columns schemas (used when a CSV is missing) — keeps
# downstream .empty checks and column indexing safe regardless of which of
# the 6 canonical CSVs a given run actually produced.
_KPIS_LONG_COLUMNS = ["run_id", "study_area", "scenario", "operation_mode",
                      "kpi_group", "kpi_name", "value", "unit", "source"]
_TS_COLUMNS = ["run_id", "series", "hour", "value", "unit"]
_PROVIDER_COLUMNS = ["run_id", "provider", "kpi_name", "value", "unit", "source"]
_ITERATIONS_COLUMNS = ["run_id", "series", "iteration", "value", "unit"]
_DISTRIBUTIONS_COLUMNS = ["run_id", "series", "bin_lo", "bin_hi", "value", "unit"]
_VEHICLES_COLUMNS = ["run_id", "role", "vehicle_id", "provider", "vehicle_type",
                      "distance_km", "duration_h", "travel_h", "parcels", "stops",
                      "load_factor", "excluded", "occupied_h", "active_h", "shift_h",
                      "ratio_active"]
#: service_peak.COLUMNS (spec 4.9 Bedienspitze); written by build_kpis.
_TOURS_COLUMNS = ["run_id", "tour", "district", "vehicle", "dispatched_s", "capsule_on_s",
                  "last_stop_s", "completed_s", "stops", "parcels_planned", "parcels_served",
                  "deadhead_km", "service_km", "planned_duration_s", "routed_duration_s"]
_INSERTIONS_COLUMNS = ["run_id", "time_s", "segment", "vehicle", "parcels", "stops_ahead",
                       "vehicle_extra_s", "vehicle_detour_s", "vehicle_busy_until_shift_s",
                       "pax_aboard", "pax_aboard_delay_s", "pax_scheduled",
                       "pax_scheduled_delay_s", "pax_scheduled_wait_delay_s", "segments_other",
                       "segments_other_delay_s"]
_SERVICE_PROFILE_COLUMNS = ["slot_start_s", "slot_end_s", "passenger", "freight",
                            "rebalancing", "homing", "idle", "off_duty", "mixed_diag"]


def _read_csv_or_empty(path, columns):
    return pd.read_csv(path, sep=";") if path.exists() else pd.DataFrame(columns=columns)


@dataclass
class RunData:
    kpis: pd.DataFrame
    ts: pd.DataFrame
    provider: pd.DataFrame
    iterations: pd.DataFrame
    distributions: pd.DataFrame
    vehicles: pd.DataFrame
    #: 5-min service profile (service_profile_5min.csv). Defaulted so callers that
    #: build a RunData by hand (tests, the comparison view) need not pass it.
    service_profile: pd.DataFrame = field(
        default_factory=lambda: pd.DataFrame(columns=_SERVICE_PROFILE_COLUMNS))
    #: 1d only: one row per dispatched capsule tour (kpi_modular_tours.csv, modular_tours).
    tours: pd.DataFrame = field(default_factory=lambda: pd.DataFrame(columns=_TOURS_COLUMNS))
    #: 1c only: one row per accepted parcel insertion (kpi_insertions.csv, accepted_insertions).
    insertions: pd.DataFrame = field(
        default_factory=lambda: pd.DataFrame(columns=_INSERTIONS_COLUMNS))


def load_run_data(analysis_dir):
    """Read all 6 canonical KPI CSVs for one run directory. Each missing CSV
    (including kpis_long.csv itself) falls back to an empty DataFrame with the
    right columns, so callers can always do `.empty` checks and column access."""
    analysis_dir = Path(analysis_dir)
    return RunData(
        kpis=_read_csv_or_empty(analysis_dir / "kpis_long.csv", _KPIS_LONG_COLUMNS),
        ts=_read_csv_or_empty(analysis_dir / "kpi_timeseries.csv", _TS_COLUMNS),
        provider=_read_csv_or_empty(analysis_dir / "kpis_provider.csv", _PROVIDER_COLUMNS),
        iterations=_read_csv_or_empty(analysis_dir / "kpi_iterations.csv", _ITERATIONS_COLUMNS),
        distributions=_read_csv_or_empty(
            analysis_dir / "kpi_distributions.csv", _DISTRIBUTIONS_COLUMNS),
        vehicles=_read_csv_or_empty(analysis_dir / "kpi_vehicles.csv", _VEHICLES_COLUMNS),
        service_profile=_read_csv_or_empty(
            analysis_dir / "service_profile_5min.csv", _SERVICE_PROFILE_COLUMNS),
        tours=_read_csv_or_empty(analysis_dir / "kpi_modular_tours.csv", _TOURS_COLUMNS),
        insertions=_read_csv_or_empty(analysis_dir / "kpi_insertions.csv", _INSERTIONS_COLUMNS),
    )


def _kpi(kpis, name, default=None):
    m = kpis[kpis["kpi_name"] == name]
    return float(m.iloc[0]["value"]) if len(m) else default


def _kpi_source(kpis, name):
    """The `source` column of a KPI row ("" when the row is absent). Tile
    tooltips must cite THIS, not a hardcoded string: on a Shared-Use run
    pax_only.apply_overrides swaps the canonical row for its pax-only
    correction, so e.g. drt_rides' source becomes "output_drt_legs pax-filter"
    and a literal "drt_customer_stats" citation would be stale exactly when
    the distinction matters."""
    m = kpis[kpis["kpi_name"] == name]
    if not len(m):
        return ""
    src = m.iloc[0]["source"]
    return "" if pd.isna(src) else str(src)


#: B6b review I2: the vehicle-km HEADLINE (comparison bar, DRT tile) includes the homing residual
#: (drive home owed at the sim end) when the run has it; drt_vehicle_km itself stays MATSim's
#: authoritative value. A v1 run (homing_residual_km nan, or no row) falls back to drt_vehicle_km
#: and says the residual is not available.
VEHICLE_KM_INCL_RESIDUAL = "drt_vehicle_km_incl_homing_residual"
RESIDUAL_NOT_AVAILABLE = "Restweg nicht verfügbar"
#: Comparison-panel title when NO run has the residual row (HEADLINE_KPIS carries the "inkl. Restweg" one).
VEHICLE_KM_PLAIN_TITLE = "DRT-Fahrzeug-km"


#: Suffix of the final-iteration twins of plateau statistics (extract_drt, C10a fix round 1).
FINAL_TWIN_SUFFIX = "_final_iteration"
#: Note under a comparison headline chart on the final-iteration basis for the runs whose
#: kpis_long.csv has the KPI but no twin (built before C10a fix round 1): no bar for them.
NO_TWIN_NOTE = ("Ohne Balken (kpis_long.csv vor C10a ohne Wert der letzten Iteration, "
                "Basis hier die letzte Iteration &ndash; KPI-Build neu laufen lassen): ")


def vehicle_km_headline_row(kpis):
    """(km, includes_residual, kpi_name) of the vehicle-km HEADLINE, on ONE basis: the final
    iteration (C10a fix round 1, review I1). drt_vehicle_km_incl_homing_residual (final-
    iteration km + residual) when present and finite; else the final-iteration twin
    drt_vehicle_km_final_iteration; else drt_vehicle_km (then final_iteration anyway, or a
    CSV without twins -- its marker says which). (None, False, None) without a row."""
    incl = _kpi(kpis, VEHICLE_KM_INCL_RESIDUAL)
    if incl is not None and incl == incl:
        return incl, True, VEHICLE_KM_INCL_RESIDUAL
    twin = _kpi(kpis, "drt_vehicle_km" + FINAL_TWIN_SUFFIX)
    if twin is not None:
        return twin, False, "drt_vehicle_km" + FINAL_TWIN_SUFFIX
    v = _kpi(kpis, "drt_vehicle_km")
    return v, False, ("drt_vehicle_km" if v is not None else None)


def vehicle_km_headline(kpis):
    """(km, includes_residual) -- see vehicle_km_headline_row."""
    v, incl, _name = vehicle_km_headline_row(kpis)
    return v, incl


def _coverage_of_row(kpis, name):
    """The `coverage` column of a KPI row ("" when absent or the CSV predates it)."""
    if kpis.empty or "coverage" not in kpis.columns:
        return ""
    m = kpis[kpis["kpi_name"] == name]
    if not len(m) or pd.isna(m.iloc[0]["coverage"]):
        return ""
    return str(m.iloc[0]["coverage"])


def headline_value(kpis, name, final_basis=False):
    """(value, coverage marker) of one headline KPI. `final_basis`: the like-for-like
    final-iteration value -- the canonical row when it already is final_iteration, else its
    `<name>_final_iteration` twin; (None, "") when the run has neither (review I3)."""
    if not final_basis or _coverage_of_row(kpis, name) != coverage.PLATEAU:
        return _kpi(kpis, name), coverage_label(kpis, name)
    twin = name + FINAL_TWIN_SUFFIX
    v = _kpi(kpis, twin)
    return (v, coverage_label(kpis, twin)) if v is not None else (None, "")


#: E5: door==1 / locker==0 is true BY CONSTRUCTION in this study phase (no
#: Packstationen staged), so the channel-share rows are a config echo, not a
#: finding -- every place they render appends this note.
CHANNEL_CONFIG_NOTE = "Konfiguration (keine Packstationen im Szenario), kein Ergebnis"
_CHANNEL_SHARE_NAMES = ("share_channel_door", "share_channel_locker")


def _channel_config_echo(kpis):
    """True when the channel-share rows merely echo the scenario config:
    locker share exactly 0 AND door share exactly 1."""
    return (_kpi(kpis, "share_channel_door") == 1.0
            and _kpi(kpis, "share_channel_locker") == 0.0)


def _tile(value, label, sub="", tip="", cov=""):
    """`cov`: the coverage marker of the tile's KPI (coverage_label), one muted line."""
    title_attr = (' title="' + tip.replace('"', "&quot;") + '"') if tip else ""
    cov_html = ('<div class="s cov">' + cov + '</div>') if cov else ""
    return ('<div class="tile"' + title_attr + '><div class="v">' + value + '</div><div class="l">'
            + label + '</div><div class="s">' + sub + '</div>' + cov_html + '</div>')


def coverage_label(kpis, name):
    """Board marker of one KPI (C10a): "Plateau It. a-b" or "Iteration N", read from the
    coverage / coverage_window columns of kpis_long.csv; "" for a CSV written before them
    or a KPI the run does not have."""
    if kpis.empty or "coverage" not in kpis.columns:
        return ""
    m = kpis[kpis["kpi_name"] == name]
    if not len(m):
        return ""
    return _row_coverage_label(m.iloc[0])


def _row_coverage_label(r):
    cov = r.get("coverage") if hasattr(r, "get") else None
    if cov is None or (isinstance(cov, float) and cov != cov):
        return ""
    win = r.get("coverage_window")
    if win is None or (isinstance(win, float) and win != win):
        win = ""
    elif isinstance(win, float) and win.is_integer():
        win = int(win)   # pandas reads an all-number column as float
    return coverage.label(str(cov), str(win))


#: The drtOff control run (C9) carries this meta row (build_kpis._run_provenance_rows).
DRT_OFF_KPI = "drt_off_control"
DRT_OFF_SUFFIX = " (ohne DRT)"
#: Comparison-table cell of a KPI a drtOff run does not have: DRT KPIs are n/a there, not 0.
DRT_OFF_NA = "n/a"
#: Colour slot of a drtOff run on the comparison page (SCENARIO_SLOTS keeps 0-3 for the arms).
DRT_OFF_SLOT = 7


def is_drt_off(kpis):
    return (not kpis.empty) and _kpi(kpis, DRT_OFF_KPI) == 1.0


def _run_banner(kpis):
    """Run-level labels above the tabs: the v1-model marker (`model_v1`, C11), the drtOff
    control and the background traffic (C10a). "" when the run carries none of these rows."""
    if kpis.empty:
        return ""
    parts = []
    if (kpis["kpi_name"] == "model_v1").any():
        parts.append('<p class="runnotes">' + note(
            "v1-Modell: Lauf vor dem Lausitz-v2-Update. Zahlen nicht ungekennzeichnet neben "
            "v2-L&auml;ufe stellen.", label="v1-Modell") + "</p>")
    if is_drt_off(kpis):
        parts.append('<p class="runnotes">' + note(
            "Kontrolllauf ohne DRT (drtOff): keine DRT-Flotte, DRT-Kennzahlen n/a (nicht 0).",
            label="Kontrolllauf ohne DRT") + "</p>")
    bg = kpis[kpis["kpi_name"] == "background_traffic"]
    if len(bg):
        on = float(bg.iloc[0]["value"]) == 1.0
        src = "" if pd.isna(bg.iloc[0]["source"]) else str(bg.iloc[0]["source"])
        parts.append('<p class="s">Hintergrundverkehr: ' + ("an" if on else "aus")
                     + ((" &mdash; " + html.escape(src)) if on else "") + "</p>")
    return "".join(parts)


def _fmt_pct(v, digits=1):
    if v != v:   # nan: a KPI that is undefined (e.g. share of zero trips)
        return "–"
    return ("{:." + str(digits) + "f}").format(v * 100).replace(".", ",") + " %"


def _fmt_de(v, digits=0):
    s = ("{:,." + str(digits) + "f}").format(v)
    return s.replace(",", "X").replace(".", ",").replace("X", ".")


def _panel(title, canvas_id, height=210):
    return ('<div class="panel"><h3>' + title + '</h3>'
            '<div style="height:' + str(height) + 'px"><canvas id="' + canvas_id
            + '"></canvas></div></div>')


def _series(ts, name):
    m = ts[ts["series"] == name].sort_values("hour")
    return list(m["hour"].astype(int)), list(m["value"].astype(float))


def chart_js(cid, cfg):
    """One `mk(id, resolveColors(cfg));` statement for a chart config."""
    return "mk(" + json.dumps(cid) + ", resolveColors(" + json.dumps(cfg) + "));"


def _render_group(title_h2, charts):
    """Wrap a list of (title, cid, cfg, height) chart tuples (Nones allowed
    and filtered out) in a `<h2>` + `.grid2` section. Empty groups render
    nothing.

    Moved here from `render_lmd` when `render_modular` became its second
    caller (board rework block 1). `render_drt` keeps its own variant: that
    one takes additional `toggle`/`badge_titles` arguments, so unifying the
    two would change the DRT tab for no gain here."""
    charts = [c for c in charts if c]
    if not charts:
        return "", ""
    panels = [_panel(t, cid, h) for t, cid, _cfg, h in charts]
    js = [chart_js(cid, cfg) for _, cid, cfg, _h in charts]
    html = "<h2>" + title_h2 + '</h2><div class="grid2">' + "".join(panels) + "</div>"
    return html, "\n".join(js)


def _donut(cid, title, labels, values, color_marker, height=200, center_label=None):
    """Shared Chart.js doughnut chart for `_render_group` -- returns the same
    `(title, cid, cfg, height)` tuple shape as `render_drt._modal_chart` /
    `_iter_chart`, so D2/D3 can drop it straight into a `_render_group(...,
    charts)` list (panel + `chart_js` wiring is unchanged).

    Per the 2026-07-16 user override, pie/donut is allowed ONLY for the
    modal-split (D2, colored via `{"__slots": [...]}`) and fleet-composition
    (D3, colored via `size_marker([...])`) charts -- `color_marker` is a dict
    merged into the single dataset so resolveColors assigns the fixed colors
    plus the 2px `--surface` segment gap; legend is always shown at the
    bottom; hover shows value + percentage (resolveColors injects the tooltip
    callback for any `type: "doughnut"` cfg). `center_label`, if given,
    overrides the hole text (default: the raw sum of `values`), drawn by the
    `centerTotal` afterDraw plugin registered in DONUT_JS."""
    ds = {"data": list(values), "borderWidth": 2}
    ds.update(color_marker)
    total_text = center_label if center_label is not None else str(sum(values))
    # No in-canvas plugins.title: `_render_group` renders the title as an <h3>
    # panel header (the convention every other chart follows), so an in-canvas
    # title would double-label the donut. Title is returned as tuple[0] for the h3.
    options = {
        "responsive": True,
        "maintainAspectRatio": False,
        "cutout": "62%",
        "plugins": {
            "legend": {"display": True, "position": "bottom"},
            "centerTotal": {"text": total_text},
        },
    }
    cfg = {"type": "doughnut", "data": {"labels": list(labels), "datasets": [ds]},
           "options": options}
    return (title, cid, cfg, height)


_TAG = re.compile(r"<[^>]+>")


def note(text_html, label=""):
    """A note as a small yellow (i) mark; the full text is its tooltip (user 2026-11-25: the
    yellow banner boxes were too dominant). `label`: a few visible words beside the mark,
    for notes that must not be missed (v1 model, control run, a balance that does not add
    up). The tooltip is plain text: tags are dropped and entities resolved. Hover or
    keyboard focus shows it (CSS `.note::after`)."""
    tip = html.escape(html.unescape(_TAG.sub("", text_html)), quote=True)
    lab = ('<span class="notel">' + label + "</span>") if label else ""
    return ('<span class="note" tabindex="0" data-tip="' + tip + '">'
            '<span class="notei">i</span>' + lab + "</span>")


def _fold(title, inner_html, count=""):
    """A section folded away by default (user 2026-11-25: "Hinweise" and "Alle KPIs" on
    every dashboard). The <h2> sits inside the <summary>, so the heading stays on the page
    and is the click target; `count` says how much is behind it."""
    hint = (' <span class="s">' + count + "</span>") if count else ""
    return ('<details class="fold"><summary><h2>' + title + "</h2>" + hint + "</summary>"
            + inner_html + "</details>")


def _meta_notes(kpis):
    """Provenance rows (kpi_group == "meta", e.g. parcel_contaminated_kpis,
    run_meta_degraded, fleet_file_missing) as a small "Hinweise" block -- they
    never fit the ["passenger", ..., "channel"] table loop, so before this
    block they were written to the CSV but invisible on the page. Baseline
    runs carry no meta rows -> empty string, page byte-identical.

    Review M11: name/value/unit/source are all `html.escape`d -- a `source`
    string is free text (e.g. a hand-written correction recipe) and was
    previously interpolated raw, so an untrusted/typo'd row containing "<" or
    "&" would have broken the "Hinweise" markup instead of just displaying
    oddly."""
    if kpis.empty:
        return ""
    meta = kpis[kpis["kpi_group"] == "meta"]
    if not len(meta):
        return ""
    items = []
    for _, r in meta.iterrows():
        items.append("<li><b>" + html.escape(str(r["kpi_name"])) + "</b>: "
                     + html.escape(str(r["value"])) + " " + html.escape(str(r["unit"]))
                     + " &mdash; " + html.escape(str(r["source"])) + "</li>")
    return _fold("Hinweise", '<div class="panel"><ul style="margin:0;padding-left:18px">'
                 + "".join(items) + "</ul></div>",
                 str(len(items)) + (" Hinweis" if len(items) == 1 else " Hinweise"))


#: READING order of the KPI table. This literal fixes only the order of the groups
#: that already had one; it is deliberately NOT the whole list -- see table_groups().
_TABLE_GROUP_ORDER = ("passenger", "system", "freight", "economic", "channel")

#: Groups rendered separately and therefore never in the table body.
#: "meta" is the "Hinweise" block written by _meta_notes above.
_TABLE_GROUP_EXCLUDED = ("meta",)


def table_groups():
    """Every KPI group the table renders, in reading order.

    Enumerating a hardcoded literal here is what hid Task 13's whole `modular`
    group: `swaps_completed`, `retooling_hours`, `deadhead_km_planned`,
    `service_km_planned` and `freight_vehicle_hours` -- every "cost of modularity"
    metric, i.e. the point of scenario 1d -- reached kpis_long.csv but appeared
    nowhere on the page a reader actually opens. Anything in common.KPI_GROUPS that
    the literal does not name is therefore APPENDED rather than dropped, so adding a
    group to the canonical tuple can never again publish KPIs into the CSV that the
    dashboard silently swallows. The literal is kept for the groups that have an
    established order, so existing pages stay byte-identical."""
    known = tuple(_TABLE_GROUP_ORDER) + tuple(_TABLE_GROUP_EXCLUDED)
    return list(_TABLE_GROUP_ORDER) + [g for g in common.KPI_GROUPS if g not in known]


def render_kpi_table(kpis):
    """Full KPI table (grouped, tabular-nums) — the "table view" accessibility
    fallback. Shared by the DRT/LMD tab pages (appended once, below the tabs).
    Prefixed by the meta-group "Hinweise" block (absent on baseline runs)."""
    rows_html = []
    # C10a: one "Abdeckung" column ("Plateau It. a-b" / "Iteration N"); a kpis_long.csv
    # written before the coverage columns renders as before
    has_cov = "coverage" in kpis.columns
    config_echo = (not kpis.empty) and _channel_config_echo(kpis)
    for grp in table_groups():
        for _, r in kpis[kpis["kpi_group"] == grp].iterrows():
            source = str(r["source"])
            if (config_echo and grp == "channel"
                    and r["kpi_name"] in _CHANNEL_SHARE_NAMES):
                source += " &mdash; " + CHANNEL_CONFIG_NOTE
            cov_cell = ("<td>" + _row_coverage_label(r) + "</td>") if has_cov else ""
            rows_html.append("<tr><td>" + grp + "</td><td>" + str(r["kpi_name"])
                             + "</td><td>" + str(r["value"]) + "</td><td>"
                             + str(r["unit"]) + "</td>" + cov_cell + "<td>" + source + "</td></tr>")
    return (_meta_notes(kpis)
            + _fold("Alle KPIs",
                    '<div class="panel tablewrap"><table class="kpis">'
                    '<tr><th>Gruppe</th><th>KPI</th><th>Wert</th><th>Einheit</th>'
                    + ("<th>Abdeckung</th>" if has_cov else "") + '<th>Quelle</th></tr>'
                    + "".join(rows_html) + "</table></div>",
                    str(len(rows_html)) + " Kennzahlen"))


JS_RESOLVE = """
function alphaSeq(a) {
  const hex = V('--seq').replace('#', '');
  const r = parseInt(hex.substring(0, 2), 16);
  const g = parseInt(hex.substring(2, 4), 16);
  const b = parseInt(hex.substring(4, 6), 16);
  return 'rgba(' + r + ',' + g + ',' + b + ',' + a + ')';
}
function alphaSize(a) {
  const hex = V('--size').replace('#', '');
  const r = parseInt(hex.substring(0, 2), 16);
  const g = parseInt(hex.substring(2, 4), 16);
  const b = parseInt(hex.substring(4, 6), 16);
  return 'rgba(' + r + ',' + g + ',' + b + ',' + a + ')';
}
function resolveColors(cfg) {
  const isDonut = cfg.type === 'doughnut';
  for (const ds of cfg.data.datasets) {
    if (ds.__seq) { ds.backgroundColor = V('--seq'); ds.borderColor = V('--seq'); }
    else if (ds.__slot !== undefined) {
      ds.backgroundColor = CAT[ds.__slot %% CAT.length];
      ds.borderColor = ds.backgroundColor;
    }
    else if (ds.__slots !== undefined) {
      ds.backgroundColor = ds.__slots.map(s => s === null ? OTHER : CAT[s %% CAT.length]);
      ds.borderColor = ds.backgroundColor;
    }
    else if (ds.__sizes !== undefined) {
      const maxIdx = Math.max(ds.__sizes.length - 1, 1);
      ds.backgroundColor = ds.__sizes.map(i => alphaSize(0.4 + 0.6 * i / maxIdx));
      ds.borderColor = ds.backgroundColor;
    }
    else if (ds.__ramp !== undefined) {
      const level = ds.__ramp[0], cap = ds.__ramp[1];
      ds.backgroundColor = level === 0 ? OTHER : alphaSeq(0.25 + 0.75 * level / cap);
      ds.borderColor = ds.backgroundColor;
    }
    if (isDonut) { ds.borderColor = V('--surface'); if (ds.borderWidth === undefined) ds.borderWidth = 2; }
    delete ds.__seq; delete ds.__slot; delete ds.__slots; delete ds.__sizes; delete ds.__ramp;
  }
  if (isDonut) {
    cfg.options = cfg.options || {};
    cfg.options.plugins = cfg.options.plugins || {};
    const tt = cfg.options.plugins.tooltip || {};
    tt.callbacks = tt.callbacks || {};
    tt.callbacks.label = function(ctx) {
      const v = ctx.parsed;
      const sum = ctx.dataset.data.reduce((a, b) => a + b, 0);
      const pct = sum ? Math.round(1000 * v / sum) / 10 : 0;
      return ctx.label + ': ' + v + ' (' + pct + '%%)';
    };
    cfg.options.plugins.tooltip = tt;
  }
  return cfg;
}
"""

VLINE_JS = """
const vlinePlugin = { id: 'vlines',
  afterDraw(chart, args, opts) {
    if (!opts || !opts.lines) return;
    const {ctx, chartArea, scales} = chart; const x = scales.x;
    opts.lines.forEach((ln, i) => {
      const px = x.getPixelForValue(ln.x);
      if (px < chartArea.left || px > chartArea.right) return;
      ctx.save(); ctx.strokeStyle = V('--axis'); ctx.setLineDash([4, 3]);
      ctx.beginPath(); ctx.moveTo(px, chartArea.top); ctx.lineTo(px, chartArea.bottom); ctx.stroke();
      ctx.restore();
      // stagger each line's label vertically so Median/O/P95 chips don't overlap,
      // and draw on a small filled chip (high-contrast --ink, not faint --ink2)
      ctx.save();
      ctx.font = '11px system-ui';
      const ty = chartArea.top + 10 + i * 15;
      const tw = ctx.measureText(ln.label).width;
      const padX = 4, bx = px + 4, by = ty - 10, bw = tw + padX * 2, bh = 14;
      ctx.fillStyle = V('--surface'); ctx.strokeStyle = V('--border'); ctx.lineWidth = 1;
      if (ctx.roundRect) {
        ctx.beginPath(); ctx.roundRect(bx, by, bw, bh, 3); ctx.fill(); ctx.stroke();
      } else {
        ctx.fillRect(bx, by, bw, bh); ctx.strokeRect(bx, by, bw, bh);
      }
      ctx.fillStyle = V('--ink');
      ctx.fillText(ln.label, bx + padX, ty);
      ctx.restore();
    });
  }};
Chart.register(vlinePlugin);
"""

DONUT_JS = """
const centerTotalPlugin = { id: 'centerTotal',
  afterDraw(chart, args, opts) {
    if (!opts || opts.text === undefined) return;
    const {ctx, chartArea} = chart;
    ctx.save();
    ctx.fillStyle = V('--ink'); ctx.font = '600 15px system-ui';
    ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
    ctx.fillText(String(opts.text), (chartArea.left + chartArea.right) / 2,
                 (chartArea.top + chartArea.bottom) / 2);
    ctx.restore();
  }};
Chart.register(centerTotalPlugin);
"""

TOGGLE_JS = """
function mkToggle(btnId, canvasId, cfgA, cfgB, labelA, labelB) {
  const resolvedA = resolveColors(cfgA), resolvedB = resolveColors(cfgB);
  const chart = new Chart(document.getElementById(canvasId), resolvedA);
  let showingA = true;
  document.getElementById(btnId).addEventListener('click', () => {
    showingA = !showingA;
    const cfg = showingA ? resolvedA : resolvedB;
    chart.data = cfg.data; chart.options = cfg.options; chart.update();
    document.getElementById(btnId).textContent = showingA ? labelA : labelB;
  });
}
"""

DRILL_JS = """
function toggleVeh(key) {
  document.querySelectorAll('tr[data-drill="' + key + '"]').forEach(r => r.classList.toggle('show'));
}
"""


def render_page(title, body_html, body_js, extra_head=""):
    # `extra_head` (Task 8: the vendored Leaflet CSS+JS + MAP_DATA_<uid> block)
    # is injected into the HEAD region -- right after the page CSS and BEFORE
    # body_html -- so `L` (Leaflet) and MAP_DATA are defined before the final
    # body_js <script> (the tab builders' map JS runs there) executes. Map-free
    # pages pass extra_head="" and carry zero Leaflet bytes.
    vendor = VENDOR.read_text(encoding="utf-8")
    # The "analysis/kpi" in the marker below is the OLD path and stays: it is written
    # into every dashboard, and repointing it would change the output bytes of boards
    # that are already published. The module itself lives in analysis/lausitz/kpi/.
    return ("<!-- generated by analysis/kpi -->\n<meta charset='utf-8'>"
            "<title>" + title + "</title><style>" + CSS + "</style>" + extra_head
            + '<div class="viz-root"><div class="wrap"><h1>' + title + "</h1>"
            + body_html + "</div></div>"
            "<script>" + vendor + "</script>"
            "<script>" + (JS_SETUP % (json.dumps(CAT_DARK), json.dumps(CAT_LIGHT)))
            + (JS_RESOLVE % ()) + body_js + "</script>")


def _scenario_of(kpis):
    """The run's scenario, from the `scenario` column of kpis_long (every row
    carries the same value). "" when the column or the frame is missing, which
    makes `_second_tab` fall back to the pre-rework behaviour."""
    if kpis.empty or "scenario" not in kpis.columns:
        return ""
    vals = kpis["scenario"].dropna().unique()
    return str(vals[0]) if len(vals) else ""


#: Scenario -> (tab label, renderer module). These arms carry freight on the
#: DRT fleet and run no CarrierModule, so they have no providers, vehicle types
#: or carriers -- render_lmd would draw an empty tab for them (board rework).
#: Everything not listed keeps the LMD tab.
_MECHANISM_TABS = {
    "DRT_SHAREDUSE": ("Cargo-Hitching", "render_shareduse"),
    "DRT_MODULAR": ("Kapsel-Tausch", "render_modular"),
}


def _second_tab(data, uid, compact=False, map_block=None, modular_block=None):
    """The tab beside DRT, as (label, html, js): the LMD tab for arms with
    their own van fleet, a mechanism tab for the integrated scenarios.

    The renderer is imported at call time, not at module level, for the same
    circular-import reason as render_run_page's imports (every tab renderer
    imports names back out of this module).

    `map_block` is the LMD map (van tours, stops, link heat) and goes to the
    LMD tab only. The integrated arms have no van fleet, so their map data is
    empty: handed to a mechanism tab it drew a blank map under provider /
    carrier / vehicle selectors with nothing to select.

    `modular_block` is the map of the capsule tours (render_maps, 1d only) and goes to the
    Kapsel-Tausch tab only."""
    label, module = _MECHANISM_TABS.get(_scenario_of(data.kpis), ("LMD", "render_lmd"))
    renderer = importlib.import_module(module)
    block = {"render_lmd": map_block, "render_modular": modular_block}.get(module)
    h, j = renderer.build_tab(data, uid, compact=compact, map_block=block)
    return label, h, j


def overview_link(href):
    """One muted line that leads from a run board to the run overview (build_overview.py),
    where runs are compared. "" without `href`."""
    if not href:
        return ""
    tip = ("Öffnet die Laufübersicht (kpi_overview.html im Ausgabeordner) mit diesem "
           "Lauf vorausgewählt. Die Seite wird von Hand mit build_overview.py erzeugt; "
           "solange sie fehlt oder älter ist als dieser Lauf, führt der Link ins Leere.")
    return ('<p class="cov"><a href="' + html.escape(href, quote=True) + '" title="' + tip
            + '">Mit anderen Läufen vergleichen</a></p>')


def render_run_page(data, title, maps=None, overview_href=None):
    """Full run dashboard: DRT tab + a second tab (LMD or, for the integrated
    scenarios, a mechanism tab -- see _second_tab) + KPI table.

    `data`: RunData (see load_run_data). `maps`: optional {"drt": block,
    "lmd": block} passed through to the tab builders as map_block.

    render_drt.build_tab (Task 5) and the renderer _second_tab picks are the
    real renderers -- no fallback, no placeholder (v2 Plan C Task 10). Imported
    here (not at module level) since both import names back out of this
    module -- a module-level import would be circular."""
    import render_drt

    maps = maps or {}
    kpis = data.kpis

    has_drt = (not kpis.empty) and (kpis["kpi_group"] == "passenger").any()
    has_freight_tab = (not data.provider.empty) or (
        (not kpis.empty) and (kpis["kpi_group"] == "freight").any())

    tab_defs = []          # (label, html, js)

    if has_drt:
        html, js = render_drt.build_tab(data, "rd", map_block=maps.get("drt"))
        tab_defs.append(("DRT", html, js))

    if has_freight_tab:
        tab_defs.append(_second_tab(data, "rl", map_block=maps.get("lmd"),
                                    modular_block=maps.get("modular")))

    banner = overview_link(overview_href) + _run_banner(kpis)
    if not tab_defs:
        body = banner + render_kpi_table(kpis)
        body_js = TAB_JS + VLINE_JS + DONUT_JS + TOGGLE_JS + DRILL_JS
        return render_page(title, body, body_js, extra_head=maps.get("head", ""))

    tabbar = ('<div class="tabbar">' + "".join(
        '<button class="' + ("on" if i == 0 else "") + '" onclick="showTab(' + str(i)
        + ')">' + label + "</button>" for i, (label, _, _) in enumerate(tab_defs))
        + "</div>")
    tabs_html = "".join(
        '<div class="tab' + (" on" if i == 0 else "") + '">' + html + "</div>"
        for i, (_, html, _) in enumerate(tab_defs))
    joined_js = "\n".join(js for _, _, js in tab_defs if js)

    body = banner + tabbar + tabs_html + render_kpi_table(kpis)
    body_js = TAB_JS + VLINE_JS + DONUT_JS + TOGGLE_JS + DRILL_JS + joined_js
    return render_page(title, body, body_js, extra_head=maps.get("head", ""))


def _meta_notes_for_runs(runs):
    """Union of every run's meta rows, each `kpi_name` prefixed with "<run
    label>: " (Task 4, review I4): before this, a contamination marker (e.g.
    `meta/modular_contaminated_kpis`) only ever surfaced on that RUN's own
    page via `_meta_notes` -- the comparison page (the page that actually
    produces the cross-scenario figures a reader/paper cites) had no
    provenance channel of its own. Reuses `_meta_notes` verbatim (same
    escaping, same "Hinweise" markup) by renaming rows before concatenation,
    rather than teaching it a second, per-run code path. "" when no run
    carries any meta row (every baseline-only comparison)."""
    frames = []
    for r in runs:
        kpis = r["data"].kpis
        if kpis.empty:
            continue
        meta = kpis[kpis["kpi_group"] == "meta"].copy()
        if not len(meta):
            continue
        meta["kpi_name"] = r["label"] + ": " + meta["kpi_name"].astype(str)
        frames.append(meta)
    if not frames:
        return ""
    return _meta_notes(pd.concat(frames, ignore_index=True))


def _config_block(checks):
    """"Konfigurations-Abgleich": every run's substantive config differences against the
    first run (build_comparison.config_checks). "" when there is nothing to compare."""
    if not checks:
        return ""
    parts = []
    for c in checks:
        pair = html.escape(c["other"]) + " gegen " + html.escape(c["base"])
        if c["missing"]:
            parts.append("<p>" + pair + ": output_config.xml fehlt ("
                         + html.escape(", ".join(c["missing"])) + ") &ndash; nicht geprüft.</p>")
            continue
        res = c["result"]
        real = res["real"]
        if not real:
            parts.append("<p>" + pair + ": identisch in allen " + str(res["compared"])
                         + " Parametern.</p>")
            continue
        n = len(real)
        parts.append("<p>" + pair + ": " + str(n) + " substanzielle "
                     + ("Abweichung" if n == 1 else "Abweichungen") + " von " + str(res["compared"])
                     + " Parametern." + note("Der Vergleich trägt nur, wenn genau diese der "
                                             "untersuchte Unterschied sind (METHODS-LOG §3.14).")
                     + "</p>")
        rows = "".join(
            "<tr><td>" + html.escape(k) + "</td><td>" + html.escape(_one(a)) + "</td><td>"
            + html.escape(_one(b)) + "</td></tr>" for k, a, b in real)
        parts.append('<div class="panel tablewrap"><table class="kpis"><tr><th>Parameter</th><th>'
                     + html.escape(c["base"]) + "</th><th>" + html.escape(c["other"])
                     + "</th></tr>" + rows + "</table></div>")
    scope = ("<p>Geprüft wird output_config.xml gegen den ersten Lauf; Checkout-Pfade und Run-Tags "
             "sind herausgerechnet. Nicht enthalten ist der Inhalt der Eingabedateien: die "
             "Flottengröße steht in der Flottendatei, die Nachfrage in der Population (POPHASH).</p>")
    return "<h2>Konfigurations-Abgleich</h2>" + scope + "".join(parts)


def _one(vals):
    if vals is None:
        return "(fehlt)"
    return vals[0] if len(vals) == 1 else " | ".join(vals)


def render_comparison_page(runs, title, config_checks=None):
    """runs: list of dicts {label, scenario, data (RunData)}.

    Tab 0 (comparison: headline grouped bars + timeseries overlays + full
    KPI comparison table) sources kpis/ts off `r["data"]` but is otherwise
    byte-for-byte the same logic as before Task 10. Per-run tabs are the
    real compact tab builders -- render_drt plus whatever _second_tab picks
    (imported there, not at module level, for the same circular-import reason
    as render_run_page)."""
    import render_drt

    # C10a (C9 review M3): a drtOff control run is a DRT_BASELINE run without DRT. It is
    # labelled as such and gets its own colour slot instead of passing for a Baseline arm.
    runs = [dict(r, label=r["label"] + DRT_OFF_SUFFIX, drt_off=True)
            if is_drt_off(r["data"].kpis) else r for r in runs]

    def _slot(r, i):
        return DRT_OFF_SLOT if r.get("drt_off") else _scenario_slot(r["scenario"], i)

    charts, js = [], []

    # headline grouped horizontal bars: one chart per KPI, one bar per run
    for idx, (name, label, scale, unit) in enumerate(HEADLINE_KPIS):
        labels, values, slots = [], [], []
        any_residual = False
        # C10a fix round 1 (review I3): one basis per chart. When the runs' rows differ in
        # coverage (1c pax-only = final iteration, Baseline/1d = plateau), every run is shown
        # on the final-iteration basis (its twin); every bar label names its basis.
        covs = {_coverage_of_row(r["data"].kpis, name) for r in runs
                if _kpi(r["data"].kpis, name) is not None}
        final_basis = len(covs - {""}) > 1
        no_twin = []   # runs with the row but without a final-iteration twin (old kpis_long)
        for i, r in enumerate(runs):
            run_label = r["label"]
            if name == "drt_vehicle_km":
                v, with_residual, vname = vehicle_km_headline_row(r["data"].kpis)
                cov = coverage_label(r["data"].kpis, vname) if vname else ""
                any_residual = any_residual or (v is not None and with_residual)
                if v is not None and not with_residual:
                    run_label += " (" + RESIDUAL_NOT_AVAILABLE + ")"
            else:
                v, cov = headline_value(r["data"].kpis, name, final_basis)
                if v is None and final_basis and _kpi(r["data"].kpis, name) is not None:
                    no_twin.append(r["label"])
            if v is None:
                continue
            if cov:
                run_label += " \u00b7 " + cov
            labels.append(run_label)
            values.append(round(v * scale, 3))
            slots.append(_slot(r, i))
        # C10a re-review R1: a run whose kpis_long predates the twins has no value on the
        # final-iteration basis; say so under the chart instead of dropping its bar silently.
        note = ('<p class="s">' + NO_TWIN_NOTE + html.escape(", ".join(no_twin)) + "</p>"
                if no_twin else "")
        if name == "drt_vehicle_km" and not any_residual:
            label = VEHICLE_KM_PLAIN_TITLE   # no run has the residual row: no "inkl. Restweg" in the title
        title = label + ((" [" + unit + "]") if unit and unit != "%" else
                         (" [%]" if unit == "%" else ""))
        if not values:
            if note:
                charts.append('<div class="panel"><h3>' + title + "</h3>" + note + "</div>")
            continue
        cid = "cmp_" + str(idx)
        panel = _panel(title, cid, height=60 + 34 * len(values))
        if note:
            panel = panel[:-len("</div>")] + note + "</div>"
        charts.append(panel)
        js.append("mk(" + json.dumps(cid) + ", resolveColors(" + json.dumps({
            "type": "bar",
            "data": {"labels": labels, "datasets": [{
                "label": label, "data": values,
                "__slots": slots, "borderRadius": 4, "maxBarThickness": 22}]},
            "options": {"indexAxis": "y", "responsive": True,
                        "maintainAspectRatio": False,
                        "plugins": {"legend": {"display": False}}},
        }) + "));")

    # timeseries overlays: one line per run (color = scenario slot)
    for sname, slabel in [("drt_rides", "DRT-Fahrten je Stunde"),
                          ("drt_wait_mean", "Mittlere Wartezeit je Stunde [s]"),
                          ("freight_service_stops", "Freight-Stopps je Stunde")]:
        datasets = []
        for i, r in enumerate(runs):
            hrs, vals = _series(r["data"].ts, sname)
            if hrs:
                datasets.append({"label": r["label"],
                                 "data": [{"x": h, "y": v} for h, v in zip(hrs, vals)],
                                 "__slot": _slot(r, i),
                                 "borderWidth": 2, "pointRadius": 0, "tension": 0.25})
        if datasets:
            cid = "cmpts_" + sname
            charts.append(_panel(slabel, cid, height=230))
            js.append("mk(" + json.dumps(cid) + ", resolveColors(" + json.dumps({
                "type": "line", "data": {"datasets": datasets},
                "options": {"responsive": True, "maintainAspectRatio": False,
                            "parsing": False,
                            "scales": {"x": {"type": "linear", "min": 0, "max": 30}}},
            }) + "));")

    # full comparison table: KPI rows, runs as columns
    all_names = []
    for r in runs:
        for _, k in r["data"].kpis.iterrows():
            key = (k["kpi_group"], k["kpi_name"], k["unit"])
            if key not in all_names:
                all_names.append(key)
    header = "<tr><th>Gruppe</th><th>KPI</th><th>Einheit</th>" + "".join(
        "<th>" + r["label"] + "</th>" for r in runs) + "</tr>"
    # E5: the channel-share rows are a config echo (no lockers staged) when
    # EVERY run that carries them shows door==1/locker==0 exactly.
    carrying = [r for r in runs
                if _kpi(r["data"].kpis, "share_channel_door") is not None]
    share_echo = bool(carrying) and all(
        _channel_config_echo(r["data"].kpis) for r in carrying)
    body_rows = []
    for grp, name, unit in all_names:
        cells = ""
        for r in runs:
            kpis = r["data"].kpis
            m = kpis[(kpis["kpi_name"] == name) & (kpis["kpi_group"] == grp)]
            if len(m):
                cov = _row_coverage_label(m.iloc[0])
                cells += ("<td>" + str(m.iloc[0]["value"])
                          + ((' <span class="cov">' + cov + "</span>") if cov else "") + "</td>")
            else:
                cells += "<td>" + (DRT_OFF_NA if r.get("drt_off") else "-") + "</td>"
        name_cell = name
        if share_echo and grp == "channel" and name in _CHANNEL_SHARE_NAMES:
            name_cell += " &mdash; " + CHANNEL_CONFIG_NOTE
        body_rows.append("<tr><td>" + grp + "</td><td>" + name_cell + "</td><td>"
                         + str(unit) + "</td>" + cells + "</tr>")
    table = _fold("Alle KPIs im Vergleich",
                  '<div class="panel tablewrap"><table class="kpis">' + header
                  + "".join(body_rows) + "</table></div>",
                  str(len(body_rows)) + " Kennzahlen")

    # Task 4 (review I4): the marker payload belongs on the page that produces
    # the cross-scenario figures -- below the union table, not buried in a
    # per-run tab a reader may never open.
    notes = _meta_notes_for_runs(runs)

    cmp_tab = (_config_block(config_checks) + '<div class="grid2">' + "".join(charts) + "</div>"
               + table + notes)

    # per-run tabs: real compact DRT/LMD tab builders, gated by presence
    # exactly like render_run_page's has_drt/has_freight_tab.
    tabs_html = ['<div class="tab on">' + cmp_tab + "</div>"]
    run_js = []
    for i, r in enumerate(runs):
        data = r["data"]
        kpis = data.kpis
        uid = "run" + str(i)
        has_drt = (not kpis.empty) and (kpis["kpi_group"] == "passenger").any()
        has_freight_tab = (not data.provider.empty) or (
            (not kpis.empty) and (kpis["kpi_group"] == "freight").any())

        body_parts, js_parts = [], []
        if has_drt:
            h, j = render_drt.build_tab(data, uid, compact=True)
            body_parts.append(h)
            js_parts.append(j)
        if has_freight_tab:
            _label, h, j = _second_tab(data, uid, compact=True)
            body_parts.append(h)
            js_parts.append(j)

        tabs_html.append('<div class="tab">' + "".join(body_parts) + "</div>")
        run_js.append("\n".join(p for p in js_parts if p))
    tabbar = ('<div class="tabbar"><button class="on" onclick="showTab(0)">Vergleich</button>'
              + "".join('<button onclick="showTab(' + str(i + 1) + ')">' + r["label"]
                        + "</button>" for i, r in enumerate(runs)) + "</div>")

    # __slots (per-bar colors) needs a tiny resolver extension.
    # The per-run compact tabs are built by render_drt and _second_tab's
    # renderer (build_tab) and
    # can emit a modal donut (centerTotal), vlines, feeder toggles or drilldowns,
    # so this page must DEFINE those plugins too -- same set render_run_page ships
    # (otherwise e.g. the modal donut's centerTotal plugin is undefined here and
    # its hole total silently never draws).
    body_js = (TAB_JS + VLINE_JS + DONUT_JS + TOGGLE_JS + DRILL_JS
               + "\n" + "\n".join(js) + "\n" + "\n".join(run_js))
    return render_page(title, tabbar + "".join(tabs_html), body_js)
