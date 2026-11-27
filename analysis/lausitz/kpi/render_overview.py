# -*- coding: utf-8 -*-
"""Run overview page: every run of an output root in one list, the runs to compare are
ticked in the page, the comparison is drawn in the browser (build_overview.py, user
2026-11-26).

Two script blocks:

* LOGIC_JS -- what is compared and how (basis of a headline bar, colours, table, config
  check). No DOM, no Chart.js, so tests/test_render_overview.py runs it under node and holds
  it against render.render_comparison_page's Python rules.
* UI_JS -- list, filters, selection, drawing. Checked in a real browser.

Colour names the SCENARIO (render.SCENARIO_SLOTS), so it does not change when the selection
does. Several runs of one scenario share its colour: the bar labels tell them apart, the
line charts add a dash pattern.
"""
import html
import json

import render as board      # the module; `render` below is this page's entry point

TITLE = "HAGRID-Läufe: Übersicht und Vergleich"

#: Display names of the scenarios (the second-tab names of the run boards).
SCENARIO_NAMES = {"DRT_BASELINE": "Baseline", "DRT_SHAREDUSE": "Cargo-Hitching",
                  "DRT_MODULAR": "Kapsel-Tausch", "LMD_BASELINE": "LMD-Baseline",
                  "BASECASE": "Hannover"}

CSS = """
.ov-filter { display:flex; flex-wrap:wrap; gap:10px 16px; align-items:center; margin:0 0 10px;
  font-size:12.5px; color:var(--ink2); }
.ov-filter input[type=search] { width:240px; padding:6px 9px; border:1px solid var(--axis);
  border-radius:8px; background:var(--surface); color:var(--ink); font:inherit; }
.ov-filter label { display:inline-flex; align-items:center; gap:5px; cursor:pointer; }
.ov-filter button, .ov-chip button { border:1px solid var(--border); background:var(--surface);
  color:var(--ink2); border-radius:8px; padding:5px 10px; cursor:pointer; font:inherit; }
.ov-sw { display:inline-block; width:10px; height:10px; border-radius:3px; flex:none; }
.ov-list { max-height:340px; overflow:auto; padding:0; }
.ov-list table.kpis th { position:sticky; top:0; background:var(--surface); cursor:pointer;
  user-select:none; white-space:nowrap; z-index:1; }
.ov-list table.kpis td { white-space:nowrap; }
.ov-list tbody tr { cursor:pointer; }
.ov-list tbody tr:hover { background:rgba(127,127,127,0.08); }
.ov-list tbody tr.on { background:rgba(42,120,214,0.10); }
.ov-list td.num, .ov-list th.num { text-align:right; }
.ov-name { display:inline-flex; align-items:center; gap:7px; }
.ov-tag { font-size:10.5px; color:var(--muted); border:1px solid var(--border);
  border-radius:5px; padding:0 4px; }
.ov-chips { display:flex; flex-wrap:wrap; gap:8px; margin:12px 0 0; min-height:30px;
  align-items:center; }
.ov-chip { display:inline-flex; align-items:center; gap:7px; background:var(--surface);
  border:1px solid var(--border); border-radius:8px; padding:4px 6px 4px 9px; font-size:12.5px; }
.ov-chip a { color:var(--ink2); font-size:11.5px; }
.ov-chip button { padding:0 6px; line-height:18px; }
.ov-empty { color:var(--muted); font-size:13px; margin:10px 0; }
.ov-cfg details { margin:6px 0; } .ov-cfg summary { cursor:pointer; font-size:13px; }
.ov-cfg p { font-size:13px; margin:6px 0; }
.ov-chart { position:relative; }
.panel h3 + .ov-sub { margin:-4px 0 8px; }
"""

LOGIC_JS = r"""
// ---- overview logic: no DOM, no Chart.js (run under node by the tests) ----
var OV_TWIN = '_final_iteration';
var OV_DASHES = [[], [6, 4], [2, 3], [8, 3, 2, 3]];
var OV_CHANNEL_NOTE = 'Konfiguration (keine Packstationen im Szenario), kein Ergebnis';

function ovIndex(OV) {
  OV.byId = {};
  OV.runs.forEach(function (r) {
    r.byName = {}; r.byKey = {};
    r.k.forEach(function (e) {
      var name = OV.kpiKeys[e[0]][1];
      if (!(name in r.byName)) r.byName[name] = e;   // first row wins, as render._kpi
      r.byKey[e[0]] = e;
    });
    OV.byId[r.id] = r;
  });
}

// The chosen runs in the chosen order; ids the page does not know are dropped.
function ovPick(OV, ids) {
  var seen = {}, out = [];
  ids.forEach(function (id) {
    if (OV.byId[id] && !seen[id]) { seen[id] = 1; out.push(OV.byId[id]); }
  });
  return out;
}

// render.headline_value: [value, coverage label]. On the final-iteration basis a plateau
// row is replaced by its _final_iteration twin (null when the run has none).
function ovHeadValue(run, name, finalBasis) {
  var e = run.byName[name];
  if (!finalBasis || !e || e[2] !== 'plateau') return e ? [e[1], e[3]] : [null, ''];
  var t = run.byName[name + OV_TWIN];
  return t ? [t[1], t[3]] : [null, ''];
}

// render.vehicle_km_headline_row: [km, includes the homing residual, coverage label].
function ovVehicleKm(run) {
  var incl = run.byName['drt_vehicle_km_incl_homing_residual'];
  if (incl && incl[1] !== null) return [incl[1], true, incl[3]];
  var twin = run.byName['drt_vehicle_km' + OV_TWIN];
  if (twin) return [twin[1], false, twin[3]];
  var e = run.byName['drt_vehicle_km'];
  return e ? [e[1], false, e[3]] : [null, false, ''];
}

// One bar chart per headline KPI, one bar per run that has it. One basis per chart: when
// the runs' rows differ in coverage (plateau mean vs. final iteration), every run is shown
// for the final iteration; every bar label names its basis.
function ovHeadline(OV, runs) {
  var out = [];
  OV.headline.forEach(function (h) {
    var name = h[0], title = h[1], scale = h[2], unit = h[3];
    var covs = {};
    runs.forEach(function (r) { var e = r.byName[name]; if (e && e[2]) covs[e[2]] = 1; });
    var finalBasis = Object.keys(covs).length > 1;
    var labels = [], values = [], slots = [], names = [], covsOf = [], noTwin = [];
    var anyResidual = false, anyWithout = false;
    runs.forEach(function (r) {
      var v, cov, label = r.label, without = false;
      if (name === 'drt_vehicle_km') {
        var km = ovVehicleKm(r); v = km[0]; cov = km[2];
        if (v !== null && km[1]) anyResidual = true;
        if (v !== null && !km[1]) { label += ' (Restweg nicht verfügbar)'; without = true; }
      } else {
        var hv = ovHeadValue(r, name, finalBasis); v = hv[0]; cov = hv[1];
        // the run has the KPI, but only as a plateau mean without a final-iteration twin
        if ((v === null || v === undefined) && finalBasis && r.byName[name]) noTwin.push(r.label);
      }
      if (v === null || v === undefined) return;
      if (cov) label += ' \u00b7 ' + cov;
      labels.push(label); values.push(Math.round(v * scale * 1000) / 1000); slots.push(r.slot);
      names.push(r.label + (without ? ' *' : '')); covsOf.push(cov || '');
      anyWithout = anyWithout || without;
    });
    if (!values.length) return;
    // only where SOME run has the residual does its absence need a mark
    if (name === 'drt_vehicle_km' && !anyResidual) {
      title = 'DRT-Fahrzeug-km'; anyWithout = false;
      names = names.map(function (n) { return n.replace(/ \*$/, ''); });
    }
    // `labels` is the full text of a bar (tooltip). The axis (`ticks`, lines per bar) shows
    // the run; the basis stands once under the title (`sub`) when all bars share it, else
    // on a second line per bar.
    var sameCov = covsOf.every(function (c) { return c === covsOf[0]; });
    var sub = [];
    if (sameCov && covsOf[0]) sub.push(covsOf[0]);
    if (anyWithout) sub.push('* Restweg nicht verfügbar');
    if (noTwin.length) sub.push('Ohne Balken (KPI-Datei ohne Wert der letzten Iteration, ' +
                                'KPI-Build neu laufen lassen): ' + noTwin.join(', '));
    out.push({name: name, title: title + (unit ? ' [' + unit + ']' : ''),
              labels: labels, values: values, slots: slots, noTwin: noTwin,
              ticks: names.map(function (n, i) { return (sameCov || !covsOf[i]) ? [n] : [n, covsOf[i]]; }),
              sub: sub.join(' \u00b7 ')});
  });
  return out;
}

// Colour = scenario slot. The n-th run of the same slot gets the n-th dash pattern.
function ovStyle(runs) {
  var seen = {};
  return runs.map(function (r) {
    var n = seen[r.slot] || 0; seen[r.slot] = n + 1;
    return {slot: r.slot, dash: OV_DASHES[n % OV_DASHES.length]};
  });
}

function ovSeries(OV, runs) {
  var st = ovStyle(runs), out = [];
  OV.series.forEach(function (s) {
    var ds = [];
    runs.forEach(function (r, i) {
      var pts = r.ts[s[0]];
      if (pts && pts.length) {
        ds.push({label: r.label, slot: st[i].slot, dash: st[i].dash,
                 data: pts.map(function (p) { return {x: p[0], y: p[1]}; })});
      }
    });
    if (ds.length) out.push({name: s[0], title: s[1], datasets: ds});
  });
  return out;
}

// Union of the chosen runs' KPI rows in order of first appearance; a cell is [value, coverage
// label], '-' where the run has no such row, 'n/a' for a no-DRT control run.
function ovTable(OV, runs) {
  var order = [], seen = {};
  runs.forEach(function (r) {
    r.k.forEach(function (e) { if (!seen[e[0]]) { seen[e[0]] = 1; order.push(e[0]); } });
  });
  function val(r, name) { var e = r.byName[name]; return e ? e[1] : undefined; }
  var carrying = runs.filter(function (r) { return val(r, 'share_channel_door') !== undefined; });
  var echo = carrying.length > 0 && carrying.every(function (r) {
    return val(r, 'share_channel_door') === 1 && val(r, 'share_channel_locker') === 0;
  });
  return {
    header: runs.map(function (r) { return r.label; }),
    rows: order.map(function (ki) {
      var key = OV.kpiKeys[ki];
      var isShare = key[0] === 'channel' &&
          (key[1] === 'share_channel_door' || key[1] === 'share_channel_locker');
      return {group: key[0], name: key[1], unit: key[2],
              note: (echo && isShare) ? OV_CHANNEL_NOTE : '',
              cells: runs.map(function (r) {
                var e = r.byKey[ki];
                if (!e) return [r.drtOff ? 'n/a' : '-', ''];
                return [e[1] === null ? 'nan' : e[1], e[3]];
              })};
    })};
}

function ovNotes(runs) {
  var out = [];
  runs.forEach(function (r) {
    r.notes.forEach(function (n) { out.push([r.label + ': ' + n[0], n[1], n[2], n[3]]); });
  });
  return out;
}

// Every chosen run's config against the FIRST chosen run (METHODS-LOG 3.14): the parameters
// that differ, bookkeeping paths left out. The page carries only parameters that differ
// between at least two runs; cfgCommon counts the rest.
function ovConfig(OV, runs) {
  if (runs.length < 2) return [];
  var base = runs[0], cosmetic = OV.cfgCosmetic || [];
  function val(i) { return i < 0 ? '(fehlt)' : OV.cfgVals[i]; }
  return runs.slice(1).map(function (r) {
    var missing = [base, r].filter(function (x) { return !x.cfg; })
                           .map(function (x) { return x.label; });
    if (missing.length) {
      return {base: base.label, other: r.label, missing: missing, compared: 0, diffs: []};
    }
    var diffs = [], present = 0;
    OV.cfgKeys.forEach(function (k, i) {
      var a = base.cfg[i], b = r.cfg[i];
      if (a >= 0 || b >= 0) present++;
      if (a !== b && !cosmetic.some(function (c) { return k.indexOf(c) === 0; })) {
        diffs.push([k, val(a), val(b)]);
      }
    });
    return {base: base.label, other: r.label, missing: [], compared: OV.cfgCommon + present,
            diffs: diffs};
  });
}

// [short label, full text] per warning about the selection as a whole.
function ovWarnings(runs) {
  var out = [];
  var v1 = runs.some(function (r) { return r.v1; });
  var v2 = runs.some(function (r) { return !r.v1 && r.model !== ''; });
  if (v1 && v2) {
    out.push(['v1- und v2-Läufe gemischt',
              'Die Auswahl enthält Läufe vor und nach dem Lausitz-v2-Update. Deren Zahlen ' +
              'nicht ungekennzeichnet nebeneinander stellen (METHODS-LOG 2.81).']);
  }
  var oldKpi = runs.some(function (r) { return r.oldKpi; });
  var newKpi = runs.some(function (r) { return !r.oldKpi; });
  if (oldKpi && newKpi) {
    out.push(['KPI-Dateien verschiedenen Stands gemischt',
              'Bei den mit „KPI alt“ markierten Läufen stammt kpis_long.csv aus der Zeit vor der ' +
              'Kennzeichnung der Basis (Plateau / letzte Iteration). Einige Kennzahlen sind seither ' +
              'neu definiert. Diese Seite baut keine Boards neu: für einen sauberen Vergleich den ' +
              'KPI-Build dieser Läufe neu laufen lassen.']);
  }
  return out;
}

// The run list under the filters: text (every word, in label or dir name), scenarios
// (null = all), v1 runs hidden or not.
function ovFilter(OV, f) {
  var words = (f.text || '').toLowerCase().split(/\s+/).filter(Boolean);
  return OV.runs.filter(function (r) {
    if (f.hideV1 && r.v1) return false;
    if (f.scenarios && f.scenarios.indexOf(r.scenario) < 0) return false;
    var hay = (r.label + ' ' + r.id).toLowerCase();
    return words.every(function (w) { return hay.indexOf(w) >= 0; });
  });
}
"""

UI_JS = r"""
// ---- overview UI ----
ovIndex(OV);
var ovSel = [];                       // chosen run ids, in the order they were chosen
var ovSort = {col: 'date', dir: -1};
var ovScen = null;                    // null = all scenarios
var ovCharts = [];
var $ = function (id) { return document.getElementById(id); };

function el(tag, attrs, kids) {
  var n = document.createElement(tag);
  Object.keys(attrs || {}).forEach(function (k) {
    if (k === 'text') n.textContent = attrs[k];
    else if (k === 'on') Object.keys(attrs.on).forEach(function (ev) { n.addEventListener(ev, attrs.on[ev]); });
    else if (attrs[k] !== null && attrs[k] !== undefined) n.setAttribute(k, attrs[k]);
  });
  (kids || []).forEach(function (c) { if (c) n.appendChild(typeof c === 'string' ? document.createTextNode(c) : c); });
  return n;
}
function swatch(slot) { return el('span', {'class': 'ov-sw', style: 'background:' + CAT[slot % CAT.length]}); }
function scenName(s) { return SCEN[s] || s || '?'; }
function noteMark(text, label) {
  return el('span', {'class': 'note', tabindex: '0', 'data-tip': text},
            [el('span', {'class': 'notei', text: 'i'}), label ? el('span', {'class': 'notel', text: label}) : null]);
}

function readHash() {
  var m = /[#&]sel=([^&]*)/.exec(location.hash || '');
  if (!m) return [];
  return m[1].split(',').filter(Boolean).map(function (s) {
    try { return decodeURIComponent(s); } catch (e) { return s; }
  });
}
function writeHash() {
  try {
    history.replaceState(null, '', ovSel.length ? '#sel=' + ovSel.map(encodeURIComponent).join(',')
                                                : location.pathname + location.search);
  } catch (e) { /* file:// in some browsers: the selection simply is not kept in the URL */ }
}

function toggle(id) {
  var i = ovSel.indexOf(id);
  if (i >= 0) ovSel.splice(i, 1); else ovSel.push(id);
  writeHash(); drawList(); drawCompare();
}

function drawScenarioFilter() {
  var present = [];
  OV.runs.forEach(function (r) { if (present.indexOf(r.scenario) < 0) present.push(r.scenario); });
  var order = Object.keys(SCEN);
  present.sort(function (a, b) { return (order.indexOf(a) + 99) % 99 - (order.indexOf(b) + 99) % 99; });
  var box = $('ov-scen');
  present.forEach(function (s) {
    var run = OV.runs.filter(function (r) { return r.scenario === s && !r.drtOff; })[0];
    var cb = el('input', {type: 'checkbox', checked: 'checked', 'data-scen': s, on: {change: function () {
      var on = [].slice.call(box.querySelectorAll('input')).filter(function (c) { return c.checked; })
                 .map(function (c) { return c.getAttribute('data-scen'); });
      ovScen = on.length === present.length ? null : on;
      drawList();
    }}});
    box.appendChild(el('label', {}, [cb, run ? swatch(run.slot) : null, scenName(s)]));
  });
}

var COLS = [['label', 'Lauf', ''], ['scenario', 'Szenario', ''], ['model', 'Modell', ''],
            ['fleet', 'Flotte', 'num'], ['seed', 'Seed', 'num'], ['iterations', 'Iterationen', 'num'],
            ['date', 'Datum', ''], ['href', 'Board', '']];

function drawList() {
  var runs = ovFilter(OV, {text: $('ov-search').value, scenarios: ovScen, hideV1: $('ov-hidev1').checked});
  var c = ovSort.col, d = ovSort.dir;
  runs.sort(function (a, b) {
    var x = a[c], y = b[c];
    if (x === null || x === undefined) x = '';
    if (y === null || y === undefined) y = '';
    if (x < y) return -d; if (x > y) return d;
    return a.id < b.id ? -1 : 1;
  });
  var t = $('ov-runs'); t.textContent = '';
  var hr = el('tr', {}, [el('th', {})]);
  COLS.forEach(function (col) {
    hr.appendChild(el('th', {'class': col[2], text: col[1] + (c === col[0] ? (d > 0 ? ' \u25B2' : ' \u25BC') : ''),
      on: {click: function () {
        ovSort = {col: col[0], dir: (c === col[0]) ? -d : 1}; drawList();
      }}}));
  });
  t.appendChild(el('thead', {}, [hr]));
  var body = el('tbody', {});
  runs.forEach(function (r) {
    var on = ovSel.indexOf(r.id) >= 0;
    var cb = el('input', {type: 'checkbox', 'aria-label': r.label + ' vergleichen'});
    cb.checked = on;
    var tr = el('tr', {'class': on ? 'on' : '', title: r.id, on: {click: function (e) {
      if (e.target.tagName === 'A') return;
      toggle(r.id);
    }}}, [
      el('td', {}, [cb]),
      el('td', {}, [el('span', {'class': 'ov-name'}, [swatch(r.slot), r.label,
        r.oldKpi ? el('span', {'class': 'ov-tag', text: 'KPI alt',
                               title: 'kpis_long.csv ohne Basis-Kennzeichnung: KPI-Build ist älter als die heutigen Definitionen'}) : null])]),
      el('td', {text: scenName(r.scenario)}),
      el('td', {text: r.model || '\u2013'}),
      el('td', {'class': 'num', text: r.fleet === null ? '\u2013' : String(r.fleet)}),
      el('td', {'class': 'num', text: r.seed === null ? '\u2013' : String(r.seed)}),
      el('td', {'class': 'num', text: r.iterations === null ? '\u2013' : String(r.iterations)}),
      el('td', {text: r.date}),
      el('td', {}, [r.href ? el('a', {href: r.href, target: '_blank', rel: 'noopener', text: 'öffnen'}) : '\u2013'])
    ]);
    body.appendChild(tr);
  });
  t.appendChild(body);
  $('ov-count').textContent = runs.length + ' von ' + OV.runs.length + ' Läufen angezeigt \u00b7 '
    + ovSel.length + ' gewählt';
}

function panel(title, height, sub) {
  var canvas = el('canvas', {});
  var p = el('div', {'class': 'panel'}, [el('h3', {text: title}),
            sub ? el('div', {'class': 'cov ov-sub', text: sub}) : null,
            el('div', {'class': 'ov-chart', style: 'height:' + height + 'px'}, [canvas])]);
  return {node: p, canvas: canvas};
}

function drawChips(runs) {
  var box = $('ov-chips'); box.textContent = '';
  runs.forEach(function (r, i) {
    box.appendChild(el('span', {'class': 'ov-chip', title: r.id}, [
      swatch(r.slot), r.label,
      r.v1 ? el('span', {'class': 'ov-tag', text: 'v1'}) : null,
      r.oldKpi ? el('span', {'class': 'ov-tag', text: 'KPI alt'}) : null,
      (i === 0 && runs.length > 1) ? el('span', {'class': 'ov-tag', text: 'Referenz'}) : null,
      r.href ? el('a', {href: r.href, target: '_blank', rel: 'noopener', text: 'Board'}) : null,
      el('button', {'aria-label': r.label + ' entfernen', text: '\u00d7', on: {click: function () { toggle(r.id); }}})
    ]));
  });
  ovWarnings(runs).forEach(function (w) { box.appendChild(noteMark(w[1], w[0])); });
}

function drawConfig(runs) {
  var box = $('ov-config'); box.textContent = '';
  var checks = ovConfig(OV, runs);
  if (!checks.length) return;
  box.appendChild(el('h2', {text: 'Konfigurations-Abgleich'}));
  box.appendChild(el('p', {text: 'Geprüft wird output_config.xml gegen den zuerst gewählten Lauf (' +
    runs[0].label + '); Checkout-Pfade und Run-Tags sind herausgerechnet. Nicht enthalten ist der Inhalt ' +
    'der Eingabedateien: die Flottengröße steht in der Flottendatei, die Nachfrage in der Population.'}));
  checks.forEach(function (c) {
    var pair = c.other + ' gegen ' + c.base + ': ';
    if (c.missing.length) {
      box.appendChild(el('p', {text: pair + 'output_config.xml fehlt (' + c.missing.join(', ') + ') \u2013 nicht geprüft.'}));
      return;
    }
    if (!c.diffs.length) {
      box.appendChild(el('p', {text: pair + 'identisch in allen ' + c.compared + ' Parametern.'}));
      return;
    }
    var n = c.diffs.length;
    var table = el('table', {'class': 'kpis'}, [el('tr', {}, [el('th', {text: 'Parameter'}),
                  el('th', {text: c.base}), el('th', {text: c.other})])]);
    c.diffs.forEach(function (d) {
      table.appendChild(el('tr', {}, [el('td', {text: d[0]}), el('td', {text: d[1]}), el('td', {text: d[2]})]));
    });
    var det = el('details', {}, [
      el('summary', {}, [pair + n + ' substanzielle ' + (n === 1 ? 'Abweichung' : 'Abweichungen') +
        ' von ' + c.compared + ' Parametern.',
        noteMark('Der Vergleich trägt nur, wenn genau diese der untersuchte Unterschied sind (METHODS-LOG §3.14).')]),
      el('div', {'class': 'panel tablewrap'}, [table])]);
    // open only while the page stays readable: few runs, few differences
    if (n <= 15 && checks.length <= 3) det.setAttribute('open', 'open');
    box.appendChild(det);
  });
}

function drawCharts(runs) {
  ovCharts.forEach(function (c) { c.destroy(); });
  ovCharts = [];
  var box = $('ov-charts'); box.textContent = '';
  ovHeadline(OV, runs).forEach(function (h) {
    var lines = Math.max.apply(null, h.ticks.map(function (t) { return t.length; }));
    var p = panel(h.title, 60 + (lines > 1 ? 44 : 34) * h.values.length, h.sub);
    box.appendChild(p.node);
    ovCharts.push(new Chart(p.canvas, resolveColors({
      type: 'bar',
      data: {labels: h.ticks, datasets: [{label: h.title, data: h.values, __slots: h.slots,
                                          borderRadius: 4, maxBarThickness: 22}]},
      options: {indexAxis: 'y', responsive: true, maintainAspectRatio: false, animation: false,
                plugins: {legend: {display: false},
                          tooltip: {callbacks: {
                            title: function (items) { return items.length ? h.labels[items[0].dataIndex] : ''; },
                            label: function (ctx) { return ctx.formattedValue; }}}}}
    })));
  });
  ovSeries(OV, runs).forEach(function (s) {
    var p = panel(s.title, 250);
    box.appendChild(p.node);
    ovCharts.push(new Chart(p.canvas, resolveColors({
      type: 'line',
      data: {datasets: s.datasets.map(function (d) {
        return {label: d.label, data: d.data, __slot: d.slot, borderDash: d.dash,
                borderWidth: 2, pointRadius: 0, pointHitRadius: 8, tension: 0.25};
      })},
      options: {responsive: true, maintainAspectRatio: false, animation: false, parsing: false,
                interaction: {mode: 'nearest', axis: 'x', intersect: false},
                plugins: {legend: {position: 'bottom', labels: {usePointStyle: true, pointStyle: 'line'}},
                          tooltip: {callbacks: {title: function (items) {
                            return items.length ? items[0].parsed.x + ':00' : ''; }}}},
                scales: {x: {type: 'linear', min: 0, max: 30}}}
    })));
  });
}

function drawTable(runs) {
  var t = ovTable(OV, runs), table = $('ov-table');
  table.textContent = '';
  var hr = el('tr', {}, [el('th', {text: 'Gruppe'}), el('th', {text: 'KPI'}), el('th', {text: 'Einheit'})]);
  t.header.forEach(function (h) { hr.appendChild(el('th', {text: h})); });
  table.appendChild(hr);
  t.rows.forEach(function (r) {
    var tr = el('tr', {}, [el('td', {text: r.group}),
                           el('td', {text: r.name + (r.note ? ' \u2014 ' + r.note : '')}),
                           el('td', {text: r.unit})]);
    r.cells.forEach(function (c) {
      tr.appendChild(el('td', {}, [String(c[0]), c[1] ? ' ' : null,
                                   c[1] ? el('span', {'class': 'cov', text: c[1]}) : null]));
    });
    table.appendChild(tr);
  });
  $('ov-table-count').textContent = t.rows.length + ' Kennzahlen';
  $('ov-table-fold').style.display = runs.length ? '' : 'none';
}

function drawNotes(runs) {
  var notes = ovNotes(runs), ul = $('ov-notes');
  ul.textContent = '';
  notes.forEach(function (n) {
    ul.appendChild(el('li', {}, [el('b', {text: n[0]}), ': ' + n[1] + ' ' + n[2] + ' \u2014 ' + n[3]]));
  });
  $('ov-notes-count').textContent = notes.length + (notes.length === 1 ? ' Hinweis' : ' Hinweise');
  $('ov-notes-fold').style.display = notes.length ? '' : 'none';
}

function drawCompare() {
  var runs = ovPick(OV, ovSel);
  $('ov-empty').style.display = runs.length ? 'none' : '';
  drawChips(runs); drawConfig(runs); drawCharts(runs); drawTable(runs); drawNotes(runs);
}

ovSel = ovPick(OV, readHash()).map(function (r) { return r.id; });
drawScenarioFilter();
$('ov-search').addEventListener('input', drawList);
$('ov-hidev1').addEventListener('change', drawList);
$('ov-clear').addEventListener('click', function () { ovSel = []; writeHash(); drawList(); drawCompare(); });
window.addEventListener('hashchange', function () {
  ovSel = ovPick(OV, readHash()).map(function (r) { return r.id; }); drawList(); drawCompare();
});
drawList();
drawCompare();
"""


def _json_for_script(obj):
    """JSON that is safe inside a <script> block: a free-text KPI source containing
    "</script>" must not end the block. allow_nan=False: a NaN would not parse in the page."""
    return (json.dumps(obj, ensure_ascii=False, allow_nan=False, separators=(",", ":"))
            .replace("</", "<\\/").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029"))


def _skipped(payload):
    if not payload["skipped"]:
        return ""
    items = "; ".join(html.escape(s["id"]) + " (" + html.escape(s["why"]) + ")"
                      for s in payload["skipped"])
    n = len(payload["skipped"])
    return ('<p class="runnotes">' + board.note(
        "Nicht lesbar und deshalb nicht in der Liste: " + items,
        label=str(n) + (" Lauf" if n == 1 else " Läufe") + " übersprungen: "
        + ", ".join(html.escape(s["id"]) for s in payload["skipped"])) + "</p>")


def render_body(payload):
    n = len(payload["runs"])
    return (
        '<p class="cov">Stand ' + html.escape(payload["generated"]) + " &middot; " + str(n)
        + (" Lauf" if n == 1 else " Läufe") + " aus " + html.escape(payload["root"])
        + " &middot; neu erzeugen mit <code>python build_overview.py</code>, sobald Läufe "
        "dazugekommen sind</p>" + _skipped(payload)
        + "<h2>Läufe auswählen</h2>"
        '<div class="ov-filter">'
        '<input id="ov-search" type="search" placeholder="Lauf suchen (z. B. L2 f140)" '
        'aria-label="Lauf suchen">'
        '<span id="ov-scen" class="ov-filter" style="margin:0"></span>'
        '<label><input type="checkbox" id="ov-hidev1"> v1-Läufe ausblenden</label>'
        '<button id="ov-clear" type="button">Auswahl leeren</button>'
        '<span id="ov-count" class="cov"></span></div>'
        '<div class="panel ov-list"><table class="kpis" id="ov-runs"></table></div>'
        '<div class="ov-chips" id="ov-chips"></div>'
        "<h2>Vergleich</h2>"
        '<p class="ov-empty" id="ov-empty">Noch kein Lauf gewählt: oben Läufe ankreuzen. Die '
        "Auswahl steht in der Adresszeile und lässt sich als Link weitergeben.</p>"
        '<div class="ov-cfg" id="ov-config"></div>'
        '<div class="grid2" id="ov-charts"></div>'
        '<details class="fold" id="ov-table-fold"><summary><h2>Alle KPIs im Vergleich</h2> '
        '<span class="s" id="ov-table-count"></span></summary>'
        '<div class="panel tablewrap"><table class="kpis" id="ov-table"></table></div></details>'
        '<details class="fold" id="ov-notes-fold"><summary><h2>Hinweise</h2> '
        '<span class="s" id="ov-notes-count"></span></summary>'
        '<div class="panel"><ul id="ov-notes" style="margin:0;padding-left:18px"></ul></div>'
        "</details>")


def render(payload):
    js = (board.TAB_JS
          + "\nconst SCEN = " + json.dumps(SCENARIO_NAMES, ensure_ascii=False) + ";"
          + "\nconst OV = " + _json_for_script(payload) + ";\n" + LOGIC_JS + UI_JS)
    return board.render_page(TITLE, render_body(payload), js,
                                     extra_head="<style>" + CSS + "</style>")

