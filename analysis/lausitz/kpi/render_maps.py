# -*- coding: utf-8 -*-
"""Leaflet map blocks for the run dashboard (v2 KPI dashboard, Plan D Task 8).

`build_blocks(map_data, uid)` turns the map_data dict (maps.build_map_data
output, Tasks 6/7) into the two per-tab `map_block` dicts consumed unchanged
by render_drt.build_tab / render_lmd.build_tab (each reads `.get("html")` /
`.get("js")`), plus a shared `head` string that render.render_page injects
into the HEAD region: the inlined vendored Leaflet CSS+JS (read once) followed
by `<script>const MAP_DATA_<uid> = {...};</script>`.

The vendor files are pre-vendored under kpi/vendor/ (leaflet 1.9.4 +
leaflet.heat 0.2.0 + leaflet.markercluster 1.5.3). Inline order matters:
leaflet.js FIRST, then leaflet-heat.js + leaflet.markercluster.js (both need
`L`). All map JS lives inside the returned blocks, so map-free pages (which
never call build_blocks) carry zero Leaflet bytes.

Colors are computed in JS on the page's theme tokens (the JS globals `V`,
`alphaSeq`, `CAT`, `DARK`, `OTHER` are shipped by render.JS_SETUP/JS_RESOLVE
in every page): DRT occupancy reuses the Plan-C alpha ramp on `--seq` (occ 0
gray), LMD provider colors resolve PROVIDER_SLOTS -> CAT (unknown -> gray).
Only the CARTO basemap tiles are an online dependency."""
import html
import json
from pathlib import Path

from render import PROVIDER_SLOTS

VENDOR = Path(__file__).parent / "vendor"
_CSS_FILES = ["leaflet.css", "MarkerCluster.css", "MarkerCluster.Default.css"]
# leaflet.js MUST come first (heat + markercluster both extend `L`).
_JS_FILES = ["leaflet.js", "leaflet-heat.js", "leaflet.markercluster.js"]

# map container height + rounded clip (leaflet needs an explicit height).
_MAP_STYLE = "height:480px;border-radius:10px;overflow:hidden;"
_CTRL_STYLE = ("margin-bottom:8px;display:flex;gap:14px;flex-wrap:wrap;"
               "align-items:center;font-size:13px;")


def _read(name):
    return (VENDOR / name).read_text(encoding="utf-8")


def build_head(map_data, uid):
    """Inlined vendor CSS+JS + the per-uid MAP_DATA constant, for render_page's
    `extra_head` (goes in the HEAD, before body_html, so L/MAP_DATA exist
    before the body_js map JS runs)."""
    css = "".join(_read(n) for n in _CSS_FILES)
    scripts = "".join("<script>" + _read(n) + "</script>" for n in _JS_FILES)
    data_js = ("<script>const MAP_DATA_" + uid + " = "
               + json.dumps(map_data, separators=(",", ":")) + ";</script>")
    return "<style>" + css + "</style>" + scripts + data_js


def _options(pairs, all_value, all_label):
    opts = ['<option value="' + all_value + '">' + all_label + "</option>"]
    for value in pairs:
        text = html.escape(str(value), quote=True)   # vehicle, carrier, tour ids of the run
        opts.append('<option value="' + text + '">' + text + "</option>")
    return "".join(opts)


#: Legend caption for the DRT vehicle layer on a 1d MODULAR run (Task 4,
#: METHODS-LOG 2.14): freight excursions are occupancy-0 throughout (D2's
#: passenger lockout), so on the map they are indistinguishable from an
#: ordinary empty DRT drive -- this line is the only place a reader is told so.
_MODULAR_MAP_CAPTION = "Frachtexkursionen erscheinen als leere Fahrten"


def _has_usage(drt):
    """True when at least one vehicle carries usage buckets, i.e. the detailed
    paths reached maps._build_vehicles. Baseline/LMD runs and runs built before
    the usage colouring simply keep occupancy-only maps."""
    for v in (drt.get("vehicles") or {}).values():
        if v.get("usegs"):
            return True
    return False


def _drt_html(drt, uid):
    veh_opts = _options(list((drt.get("vehicles") or {}).keys()), "__all__", "Alle")
    usage = _has_usage(drt)
    # The 1d caption was a stand-in for exactly the distinction the usage mode
    # now draws, so it is only shown when that mode is unavailable.
    caption = ('<div style="font-size:11px;color:var(--muted);margin:-4px 0 8px">'
               + _MODULAR_MAP_CAPTION + "</div>") if (
                   drt.get("modular_contaminated") and not usage) else ""
    mode_ctrl = ""
    if usage:
        mode_ctrl = (
            '<label>Färben nach '
            '<input type="radio" name="drt_color_' + uid + '" value="occ" checked> Belegung '
            '<input type="radio" name="drt_color_' + uid + '" value="usage"> Nutzungsart'
            "</label>")
    return (
        '<div class="panel">' + caption + '<div style="' + _CTRL_STYLE + '">'
        '<label>Fahrzeug <select id="drt_sel_' + uid + '">' + veh_opts + "</select></label>"
        + mode_ctrl +
        '<label><input type="checkbox" id="drt_depots_' + uid + '" checked> Depots</label>'
        '<label><input type="checkbox" id="drt_heatpu_' + uid + '"> Heatmap Einstiege</label>'
        '<label><input type="checkbox" id="drt_heatdo_' + uid + '"> Heatmap Ausstiege</label>'
        "</div>"
        + ('<div id="drt_legend_' + uid + '" style="display:none;font-size:11px;'
           'color:var(--muted);margin:0 0 6px"></div>' if usage else "")
        + '<div id="map_drt_' + uid + '" style="' + _MAP_STYLE + '"></div></div>')


def _lmd_html(lmd, uid):
    tours = lmd.get("tours") or []
    stops = lmd.get("stops") or []
    providers = sorted({t.get("provider") for t in tours if t.get("provider")}
                       | {s.get("provider") for s in stops if s.get("provider")})
    carriers = sorted({t.get("carrier") for t in tours if t.get("carrier")})
    vehicles = sorted({t.get("veh") for t in tours if t.get("veh")}
                      | {s.get("veh") for s in stops if s.get("veh")})
    name = "lmd_mode_" + uid
    return (
        '<div class="panel"><div style="' + _CTRL_STYLE + '">'
        "<span>"
        '<label><input type="radio" name="' + name + '" value="tours" checked> Touren</label> '
        '<label><input type="radio" name="' + name + '" value="stops"> Stopps</label> '
        '<label><input type="radio" name="' + name + '" value="heat"> Heatmap</label>'
        "</span>"
        '<label>Provider <select id="lmd_prov_' + uid + '">'
        + _options(providers, "all", "Alle") + "</select></label>"
        '<label>Carrier <select id="lmd_carr_' + uid + '">'
        + _options(carriers, "all", "Alle") + "</select></label>"
        '<label>Fahrzeug <select id="lmd_veh_' + uid + '">'
        + _options(vehicles, "all", "Alle") + "</select></label>"
        "</div>"
        '<div id="map_lmd_' + uid + '" style="' + _MAP_STYLE + '"></div></div>')


# Basemap: basemap.de web raster (BKG, CC BY 4.0), grey style. It needs neither an API key nor
# a Referer, and the boards are opened from file://, where the browser sends none. CARTO (used
# until 2026-11-25) answers every tile with an "API KEY REQUIRED" image, and
# tile.openstreetmap.org blocks requests without a Referer. WMTS path order is {z}/{y}/{x}.
# There is no dark style, so dark mode inverts the grey tiles with a CSS filter.
_TILE_JS = ("if (DARK && !document.getElementById('bm-dark-css')) {\n"
            "  var bmCss = document.createElement('style'); bmCss.id = 'bm-dark-css';\n"
            "  bmCss.textContent = '.bm-dark{filter:invert(1) hue-rotate(180deg) "
            "brightness(.85) contrast(.9);}';\n"
            "  document.head.appendChild(bmCss);\n"
            "}\n"
            "L.tileLayer('https://sgx.geodatenzentrum.de/wmts_basemapde/tile/1.0.0/"
            "de_basemapde_web_raster_grau/default/GLOBAL_WEBMERCATOR/{z}/{y}/{x}.png', "
            "{attribution: '&copy; basemap.de / BKG, CC BY 4.0', maxZoom: 19, "
            "maxNativeZoom: 18, className: DARK ? 'bm-dark' : 'bm-light'}).addTo(map);\n")


_DRT_JS = """
(function(){
  var ROOT = MAP_DATA___UID__ || {};
  var MD = ROOT.drt || {};
  var center = ROOT.center || [51.44, 14.24];
  var map = L.map('map_drt___UID__', {preferCanvas: true}).setView(center, 12);
  __TILE__
  var cap = MD.cap || 8;
  function occColor(occ){
    if (occ <= 0) return OTHER;
    var lvl = occ > cap ? cap : occ;
    return alphaSeq(0.25 + 0.75 * lvl / cap);
  }
  var USAGE_COLORS = {pax: CAT[0], freight: CAT[2], both: CAT[1], empty: OTHER};
  var USAGE_LABELS = {pax: 'nur Passagiere', freight: 'nur Fracht',
                      both: 'beides', empty: 'leer'};
  function usageColor(key){ return USAGE_COLORS[key] || OTHER; }
  function colorMode(){
    var r = document.querySelector('input[name="drt_color___UID__"]:checked');
    return r ? r.value : 'occ';
  }
  function stopBadge(n, kind){
    var bg = kind === 'pu' ? V('--seq') : OTHER;
    return L.divIcon({className: 'drt-badge', iconSize: [18, 18],
      html: '<div style="background:' + bg + ';color:#fff;border-radius:50%;width:18px;'
          + 'height:18px;line-height:18px;text-align:center;font-size:10px;font-weight:600;">'
          + n + '</div>'});
  }
  var tours = L.layerGroup().addTo(map);
  var depotG = L.layerGroup();
  var heatPu = null, heatDo = null;
  (MD.service_area || []).forEach(function(ring){
    L.polygon(ring, {color: V('--axis'), weight: 1, fill: false, dashArray: '4 3'}).addTo(map);
  });
  function addVehicle(vname, withStops){
    var v = (MD.vehicles || {})[vname];
    if (!v) return;
    var byUsage = colorMode() === 'usage' && v.usegs && Object.keys(v.usegs).length;
    var segs = byUsage ? v.usegs : (v.segs || {});
    Object.keys(segs).forEach(function(key){
      var color = byUsage ? usageColor(key) : occColor(parseInt(key, 10));
      (segs[key] || []).forEach(function(pts){
        if (pts && pts.length >= 2)
          L.polyline(pts, {color: color, weight: 3, opacity: 0.85}).addTo(tours);
      });
    });
    if (withStops)
      (v.stops || []).forEach(function(s){
        var m = L.marker([s.lat, s.lon], {icon: stopBadge(s.n, s.kind)}).addTo(tours);
        if (s.person)
          m.bindTooltip((s.kind === 'pu' ? 'Einstieg ' : 'Ausstieg ') + s.n + ': ' + s.person);
      });
  }
  function renderTours(sel){
    tours.clearLayers();
    if (sel === '__all__')
      Object.keys(MD.vehicles || {}).forEach(function(vn){ addVehicle(vn, false); });
    else
      addVehicle(sel, true);
  }
  renderTours('__all__');
  (MD.depots || []).forEach(function(d){
    L.circleMarker([d.lat, d.lon], {radius: 7, color: V('--ink2'), fillColor: V('--seq'),
      fillOpacity: 0.9, weight: 2}).bindPopup('Depot: ' + d.name).addTo(depotG);
  });
  depotG.addTo(map);
  function ensureHeat(which){
    var pts = MD[which] || [];
    return pts.length ? L.heatLayer(pts, {radius: 14, blur: 18, maxZoom: 15}) : null;
  }
  var elSel = document.getElementById('drt_sel___UID__');
  if (elSel) elSel.addEventListener('change', function(e){ renderTours(e.target.value); });
  var legend = document.getElementById('drt_legend___UID__');
  function updateLegend(){
    if (!legend) return;
    if (colorMode() !== 'usage'){ legend.style.display = 'none'; return; }
    // Only categories that actually occur are listed, so "beides" disappears by
    // itself on 1d (a capsule swap is exclusive) instead of being hardcoded away.
    var seen = {};
    Object.keys(MD.vehicles || {}).forEach(function(vn){
      Object.keys((MD.vehicles[vn] || {}).usegs || {}).forEach(function(k){ seen[k] = 1; });
    });
    legend.innerHTML = ['pax', 'freight', 'both', 'empty'].filter(function(k){ return seen[k]; })
      .map(function(k){
        return '<span style="display:inline-block;width:10px;height:10px;border-radius:2px;'
             + 'background:' + usageColor(k) + ';margin:0 4px 0 12px;vertical-align:middle">'
             + '</span>' + USAGE_LABELS[k];
      }).join('');
    legend.style.display = 'block';
  }
  Array.prototype.forEach.call(document.getElementsByName('drt_color___UID__'), function(el){
    el.addEventListener('change', function(){
      updateLegend();
      renderTours((elSel && elSel.value) || '__all__');
    });
  });
  updateLegend();
  var elDep = document.getElementById('drt_depots___UID__');
  if (elDep) elDep.addEventListener('change', function(e){
    if (e.target.checked) depotG.addTo(map); else map.removeLayer(depotG); });
  var elPu = document.getElementById('drt_heatpu___UID__');
  if (elPu) elPu.addEventListener('change', function(e){
    if (e.target.checked){ heatPu = heatPu || ensureHeat('pu'); if (heatPu) heatPu.addTo(map); }
    else if (heatPu) map.removeLayer(heatPu); });
  var elDo = document.getElementById('drt_heatdo___UID__');
  if (elDo) elDo.addEventListener('change', function(e){
    if (e.target.checked){ heatDo = heatDo || ensureHeat('do'); if (heatDo) heatDo.addTo(map); }
    else if (heatDo) map.removeLayer(heatDo); });
  window.addEventListener('resize', function(){ map.invalidateSize(); });
  setTimeout(function(){ map.invalidateSize(); }, 120);
})();
"""


_LMD_JS = """
(function(){
  var ROOT = MAP_DATA___UID__ || {};
  var MD = ROOT.lmd || {};
  var center = ROOT.center || [51.44, 14.24];
  var map = L.map('map_lmd___UID__', {preferCanvas: true}).setView(center, 12);
  __TILE__
  var PROVIDER_SLOTS = __PROVIDER_SLOTS__;
  function provColor(p){
    var s = PROVIDER_SLOTS[p];
    return (s === undefined || s === null) ? OTHER : CAT[s % CAT.length];
  }
  function pad2(n){ return (n < 10 ? '0' : '') + n; }
  function hhmm(t){ t = t || 0; return pad2(Math.floor(t / 3600)) + ':' + pad2(Math.floor((t % 3600) / 60)); }
  var tourG = L.layerGroup();
  var stopG = L.markerClusterGroup({spiderfyOnMaxZoom: true, disableClusteringAtZoom: 18,
                                    maxClusterRadius: 40});
  var heatLayer = null;
  function pass(o){
    var p = document.getElementById('lmd_prov___UID__').value;
    var c = document.getElementById('lmd_carr___UID__').value;
    var v = document.getElementById('lmd_veh___UID__').value;
    if (p !== 'all' && o.provider !== p) return false;
    if (c !== 'all' && o.carrier !== undefined && o.carrier !== c) return false;
    if (v !== 'all' && o.veh !== v) return false;
    return true;
  }
  function renderTours(){
    tourG.clearLayers();
    (MD.tours || []).forEach(function(t){
      if (!pass(t)) return;
      var col = provColor(t.provider);
      (t.runs || []).forEach(function(run){
        if (run && run.length >= 2)
          L.polyline(run, {color: col, weight: 3, opacity: 0.85})
            .bindPopup('Fzg: ' + t.veh + '<br>Provider: ' + t.provider + '<br>Carrier: ' + t.carrier)
            .addTo(tourG);
      });
    });
  }
  function renderStops(){
    stopG.clearLayers();
    (MD.stops || []).forEach(function(s){
      if (!pass(s)) return;
      var col = provColor(s.provider);
      L.circleMarker([s.lat, s.lon], {radius: 5, color: col, fillColor: col,
        fillOpacity: 0.85, weight: 1})
        .bindPopup('Provider: ' + s.provider + '<br>Fzg: ' + s.veh + '<br>' + hhmm(s.t)
                   + '<br>Nachfrage: ' + s.demand).addTo(stopG);
    });
  }
  function ensureHeat(){
    if (!heatLayer && (MD.heat || []).length)
      heatLayer = L.heatLayer(MD.heat, {radius: 14, blur: 18});
    return heatLayer;
  }
  function currentMode(){
    var r = document.querySelector('input[name="lmd_mode___UID__"]:checked');
    return r ? r.value : 'tours';
  }
  var SEL_IDS = ['lmd_prov___UID__', 'lmd_carr___UID__', 'lmd_veh___UID__'];
  // Leaves only the options that still have a tour under the selects to their left;
  // a selection that drops out falls back to "Alle".
  function narrow(el, keep){
    Array.prototype.forEach.call(el.options, function(opt){
      var ok = opt.value === 'all' || keep(opt.value);
      opt.hidden = !ok; opt.disabled = !ok;
    });
    var cur = el.options[el.selectedIndex];
    if (cur && cur.hidden) el.value = 'all';
  }
  function syncOptions(){
    var tours = MD.tours || [];
    var p = document.getElementById(SEL_IDS[0]).value;
    narrow(document.getElementById(SEL_IDS[1]), function(val){
      return tours.some(function(t){ return t.carrier === val && (p === 'all' || t.provider === p); });
    });
    var c = document.getElementById(SEL_IDS[1]).value;
    narrow(document.getElementById(SEL_IDS[2]), function(val){
      return tours.some(function(t){
        return t.veh === val && (p === 'all' || t.provider === p) && (c === 'all' || t.carrier === c);
      });
    });
  }
  function apply(){
    map.removeLayer(tourG); map.removeLayer(stopG);
    if (heatLayer) map.removeLayer(heatLayer);
    var mode = currentMode();
    // The link heat covers the whole freight fleet and cannot be filtered: lock the selects.
    SEL_IDS.forEach(function(id){
      var el = document.getElementById(id);
      if (el){ el.disabled = (mode === 'heat'); el.title = (mode === 'heat') ? 'Heatmap zeigt alle Fahrzeuge' : ''; }
    });
    if (mode === 'tours'){ renderTours(); tourG.addTo(map); }
    else if (mode === 'stops'){ renderStops(); stopG.addTo(map); }
    else { var h = ensureHeat(); if (h) h.addTo(map); }
  }
  Array.prototype.forEach.call(document.getElementsByName('lmd_mode___UID__'), function(el){
    el.addEventListener('change', apply);
  });
  SEL_IDS.forEach(function(id){
    var el = document.getElementById(id);
    if (el) el.addEventListener('change', function(){ syncOptions(); apply(); });
  });
  apply();
  window.addEventListener('resize', function(){ map.invalidateSize(); });
  setTimeout(function(){ map.invalidateSize(); }, 120);
})();
"""


#: Sections of a capsule tour as drawn: key (maps.TOUR_SECTIONS), label. Colours are the
#: first three categorical slots, in the order of the tab's stacked section bars.
_TOUR_SECTIONS = (("approach", "Anfahrt"), ("delivery", "Zustellung"), ("return", "Rückfahrt"))


def _modular_html(modular, uid):
    tours = modular.get("tours") or []
    districts = sorted({t.get("district") for t in tours if t.get("district")})
    legend = "".join(
        '<span data-sec="' + key + '" style="display:inline-block;width:14px;height:4px;'
        'border-radius:2px;margin:0 4px 0 12px;vertical-align:middle"></span>' + label
        for key, label in _TOUR_SECTIONS)
    return (
        '<div class="panel"><h3>Kapsel-Touren: Wege und Stopps</h3>'
        '<div style="' + _CTRL_STYLE + '">'
        '<label>Depot <select id="mod_depot_' + uid + '">'
        + _options(districts, "__all__", "Alle") + "</select></label>"
        '<label>Tour <select id="mod_tour_' + uid + '">'
        + _options([t.get("id") for t in tours], "__all__", "Alle") + "</select></label>"
        '<label><input type="checkbox" id="mod_stops_' + uid + '" checked> Stopps</label>'
        '<span id="mod_info_' + uid + '" style="color:var(--muted)"></span>'
        "</div>"
        '<div id="mod_legend_' + uid + '" style="font-size:11px;color:var(--muted);'
        'margin:0 0 6px">Weg des Fahrzeugs von der Disposition bis zum Absetzen der Kapsel:'
        + legend + "</div>"
        '<div id="map_mod_' + uid + '" style="' + _MAP_STYLE + '"></div></div>')


_MODULAR_JS = """
(function(){
  var ROOT = MAP_DATA___UID__ || {};
  var TOURS = (ROOT.modular || {}).tours || [];
  var DRT = ROOT.drt || {};
  var map = L.map('map_mod___UID__', {preferCanvas: true}).setView(ROOT.center || [51.44, 14.24], 11);
  __TILE__
  var SECTIONS = ['approach', 'delivery', 'return'];
  var SEC_COLOR = {approach: CAT[0], delivery: CAT[1], 'return': CAT[2]};
  Array.prototype.forEach.call(
    document.querySelectorAll('#mod_legend___UID__ [data-sec]'), function(el){
      el.style.background = SEC_COLOR[el.getAttribute('data-sec')];
    });
  (DRT.service_area || []).forEach(function(ring){
    L.polygon(ring, {color: V('--axis'), weight: 1, fill: false, dashArray: '4 3'}).addTo(map);
  });
  (DRT.depots || []).forEach(function(d){
    L.circleMarker([d.lat, d.lon], {radius: 7, color: V('--ink2'), fillColor: V('--seq'),
      fillOpacity: 0.9, weight: 2}).bindTooltip('Depot: ' + d.name).addTo(map);
  });
  var layer = L.layerGroup().addTo(map);
  var elDepot = document.getElementById('mod_depot___UID__');
  var elTour = document.getElementById('mod_tour___UID__');
  var elStops = document.getElementById('mod_stops___UID__');
  var elInfo = document.getElementById('mod_info___UID__');
  function clock(s){
    if (s === null || s === undefined) return '?';
    var h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60);
    return (h < 10 ? '0' : '') + h + ':' + (m < 10 ? '0' : '') + m;
  }
  function ofDepot(){
    var d = elDepot ? elDepot.value : '__all__';
    return TOURS.filter(function(t){ return d === '__all__' || t.district === d; });
  }
  function selected(){
    var id = elTour ? elTour.value : '__all__';
    return ofDepot().filter(function(t){ return id === '__all__' || t.id === id; });
  }
  function fillTours(){
    if (!elTour) return;
    elTour.textContent = '';
    elTour.appendChild(new Option('Alle', '__all__'));
    ofDepot().forEach(function(t){ elTour.appendChild(new Option(t.id, t.id)); });
  }
  function draw(fit){
    layer.clearLayers();
    var list = selected(), single = list.length === 1, pts = [], nStops = 0, nParcels = 0, nUndrawn = 0;
    list.forEach(function(t){
      SECTIONS.forEach(function(sec){
        ((t.segs || {})[sec] || []).forEach(function(run){
          if (!run || run.length < 2) return;
          L.polyline(run, {color: SEC_COLOR[sec], weight: single ? 4 : 3, opacity: 0.85})
            .bindTooltip(t.id + ' (' + t.veh + ')', {sticky: true}).addTo(layer);
          pts = pts.concat(run);
        });
      });
      nStops += (t.stops || []).length + (t.stops_missing || 0);
      nUndrawn += t.stops_missing || 0;
      nParcels += t.parcels || 0;
      if (elStops && elStops.checked)
        (t.stops || []).forEach(function(s){
          L.circleMarker([s.lat, s.lon], {radius: single ? 6 : 3.5, color: V('--ink2'), weight: 1,
            fillColor: SEC_COLOR.delivery, fillOpacity: 0.9})
            .bindTooltip(t.id + ' \u00b7 Stopp ' + s.n + ' \u00b7 ' + clock(s.t) + ' Uhr \u00b7 '
                         + s.p + (s.p === 1 ? ' Paket' : ' Pakete')).addTo(layer);
        });
    });
    if (elInfo){
      var text = list.length + (list.length === 1 ? ' Tour' : ' Touren') + ', ' + nStops
               + (nStops === 1 ? ' Stopp' : ' Stopps')
               + (nUndrawn ? ' (' + nUndrawn + ' ohne bekannten Ort, nicht gezeichnet)' : '')
               + ', ' + nParcels.toLocaleString('de-DE') + ' Pakete geplant';
      if (single)
        text = list[0].veh + ', ' + clock(list[0].t0) + '\u2013'
             + (list[0].t1 === null ? 'nicht zur\u00fcck' : clock(list[0].t1)) + ' Uhr, ' + text;
      elInfo.textContent = text;
    }
    if (fit && pts.length) map.fitBounds(L.latLngBounds(pts), {padding: [24, 24]});
  }
  if (elDepot) elDepot.addEventListener('change', function(){ fillTours(); draw(true); });
  if (elTour) elTour.addEventListener('change', function(){ draw(true); });
  if (elStops) elStops.addEventListener('change', function(){ draw(false); });
  draw(false);
  window.addEventListener('resize', function(){ map.invalidateSize(); });
  setTimeout(function(){ map.invalidateSize(); }, 120);
})();
"""


def _modular_js(uid):
    return _MODULAR_JS.replace("__TILE__", _TILE_JS).replace("__UID__", uid)


def _drt_js(uid):
    return _DRT_JS.replace("__TILE__", _TILE_JS).replace("__UID__", uid)


def _lmd_js(uid):
    return (_LMD_JS.replace("__TILE__", _TILE_JS)
            .replace("__PROVIDER_SLOTS__", json.dumps(PROVIDER_SLOTS))
            .replace("__UID__", uid))


def build_blocks(map_data, uid):
    """{"drt": {"html","js"}, "lmd": {"html","js"}, "head": "..."}, plus "modular" (the
    map of the capsule tours) when the map data carries tours (1d)."""
    drt = map_data.get("drt") or {}
    lmd = map_data.get("lmd") or {}
    blocks = {
        "drt": {"html": _drt_html(drt, uid), "js": _drt_js(uid)},
        "lmd": {"html": _lmd_html(lmd, uid), "js": _lmd_js(uid)},
        "head": build_head(map_data, uid),
    }
    modular = map_data.get("modular") or {}
    if modular.get("tours"):
        blocks["modular"] = {"html": _modular_html(modular, uid), "js": _modular_js(uid)}
    return blocks
