# -*- coding: utf-8 -*-
"""Run overview: ONE page with the KPI values of every run under an output root. The runs to
compare are ticked in the page and the comparison is drawn in the browser (user 2026-11-26).

Usage (from analysis/lausitz/kpi/), by hand whenever runs were added:
    python -u build_overview.py [--root <hagrid-matsim-output>] [--out <file>]

Reads only what build_kpis.py already wrote (<run>/analysis/kpis_long.csv, kpi_timeseries.csv)
plus run_metadata.json and output_config.xml; it never builds a run board itself. A run
without analysis/kpis_long.csv is not listed; a run whose files cannot be read is skipped
and named on the page.
"""
import argparse
import datetime
from pathlib import Path

import pandas as pd

import config_diff
import render
import render_overview
from run_meta import parse_legacy_dir_name, read_metadata_json

OUT_NAME = "kpi_overview.html"
BOARD = "kpi_dashboard.html"

#: Hourly series overlaid on the page (the three of render_comparison_page).
SERIES = [("drt_rides", "DRT-Fahrten je Stunde"),
          ("drt_wait_mean", "Mittlere Wartezeit je Stunde [s]"),
          ("freight_service_stops", "Freight-Stopps je Stunde")]

#: Colour slot of a scenario outside render.SCENARIO_SLOTS (the Hannover base case). One
#: fixed slot: the colour names the scenario and must not depend on the run's position.
OTHER_SLOT = 4


class Keys:
    """The (group, kpi_name, unit) triples of all runs, each stored once; a run's rows refer
    to them by index (15,000 rows over 100 runs name the same few hundred KPIs)."""

    def __init__(self):
        self.items = []
        self._index = {}

    def index(self, group, name, unit):
        key = (group, name, unit)
        if key not in self._index:
            self._index[key] = len(self.items)
            self.items.append(list(key))
        return self._index[key]


def find_runs(root):
    """Run dirs directly under `root` that carry analysis/kpis_long.csv, by name. One level
    only: a recursive search would walk every run's ITERS tree."""
    return sorted(p.parent.parent for p in Path(root).glob("*/analysis/kpis_long.csv"))


def _text(v):
    return "" if v is None or (isinstance(v, float) and v != v) else str(v)


def _number(v):
    """A JSON-safe value: float, None for nan/empty, the text itself when not numeric."""
    try:
        f = float(v)
    except (TypeError, ValueError):
        return _text(v)
    return None if f != f or f in (float("inf"), float("-inf")) else f


def _identity(run_dir):
    """Label, scenario, fleet, seed, iterations, creation date and model generation from
    run_metadata.json, else from the dir name. Deliberately not run_meta.load_run_meta: its
    missing-file warning is for a KPI build, where the fallback changes numbers; here it
    only shortens a label.

    `model`: "v1" / "v2" for a Lausitz run, "" otherwise -- the rule of build_kpis.
    is_v1_model (v2 code writes `code_commit` into the metadata), read from the metadata and
    not from the board's `model_v1` row, which boards built before C11 do not have."""
    j = read_metadata_json(run_dir)
    if j is not None:
        lausitz = str(j.get("study_area", "")).startswith("lausitz")
        return {"label": j.get("tag") or j.get("run_id") or run_dir.name,
                "scenario": j.get("scenario", ""), "fleet": j.get("fleet_size"),
                "seed": j.get("matsim_seed"), "iterations": j.get("matsim_iterations"),
                "date": _text(j.get("created"))[:10],
                "model": ("v2" if "code_commit" in j else "v1") if lausitz else ""}
    try:
        m = parse_legacy_dir_name(run_dir.name)
    except ValueError:
        return {"label": run_dir.name, "scenario": "", "fleet": None, "seed": None,
                "iterations": None, "date": "", "model": ""}
    return {"label": m.tag or m.run_id, "scenario": m.scenario, "fleet": None, "seed": None,
            "iterations": m.matsim_iterations, "date": "",
            "model": "v1" if m.study_area.startswith("lausitz") else ""}


def _series(analysis):
    path = analysis / "kpi_timeseries.csv"
    if not path.exists():
        return {}
    ts = pd.read_csv(path, sep=";")
    out = {}
    for name, _label in SERIES:
        m = ts[ts["series"] == name].sort_values("hour")
        pts = [[int(h), float(v)] for h, v in zip(m["hour"], m["value"]) if v == v]
        if pts:
            out[name] = pts
    return out


def _output_config(run_dir):
    """The run's output_config.xml: the only one in the dir, else None."""
    found = list(run_dir.glob("*.output_config.xml"))
    return found[0] if len(found) == 1 else None


def run_entry(run_dir, root, keys):
    """One run as the page carries it. Raises when the KPI file is not a KPI file."""
    run_dir, root = Path(run_dir), Path(root)
    analysis = run_dir / "analysis"
    kpis = pd.read_csv(analysis / "kpis_long.csv", sep=";")
    ident = _identity(run_dir)
    scenario = ident["scenario"]
    if len(kpis) and "scenario" in kpis.columns and _text(kpis["scenario"].iloc[0]):
        scenario = str(kpis["scenario"].iloc[0])

    has_cov = "coverage" in kpis.columns
    rows, notes = [], []
    for _, r in kpis.iterrows():
        group, name = str(r["kpi_group"]), str(r["kpi_name"])
        rows.append([keys.index(group, name, _text(r["unit"])), _number(r["value"]),
                     _text(r["coverage"]) if has_cov else "",
                     render._row_coverage_label(r) if has_cov else ""])
        if group == "meta":
            notes.append([name, _text(r["value"]), _text(r["unit"]), _text(r["source"])])

    drt_off = render.is_drt_off(kpis)
    # no creation stamp in the metadata: the date the KPI file was written
    created = ident["date"] or datetime.datetime.fromtimestamp(
        (analysis / "kpis_long.csv").stat().st_mtime).strftime("%Y-%m-%d")
    return {
        "id": run_dir.name,
        "label": ident["label"] + (render.DRT_OFF_SUFFIX if drt_off else ""),
        "scenario": scenario,
        "slot": render.DRT_OFF_SLOT if drt_off else render.SCENARIO_SLOTS.get(scenario, OTHER_SLOT),
        "date": created, "fleet": ident["fleet"], "seed": ident["seed"],
        "iterations": ident["iterations"],
        "model": ident["model"], "v1": ident["model"] == "v1",
        # a KPI file without the basis columns predates the plateau / final-iteration layer
        # and several KPI redefinitions; this page never rebuilds it, so it marks it
        "oldKpi": not has_cov,
        "drtOff": bool(drt_off),
        "href": (run_dir.relative_to(root) / "analysis" / BOARD).as_posix()
                if (analysis / BOARD).exists() else None,
        "k": rows, "ts": _series(analysis), "notes": notes,
    }


def _one(vals):
    return vals[0] if len(vals) == 1 else " | ".join(vals)


def _configs(run_dirs):
    """Per run the flattened output_config.xml, reduced to the parameters that differ between
    at least two runs: (keys, values, per-run index lists or None, number of parameters that
    are identical in every run). The page diffs any two runs from that."""
    params = {}
    for d in run_dirs:
        cfg = _output_config(d)
        try:
            params[d.name] = None if cfg is None else {
                k: _one(v) for k, v in config_diff.params(cfg).items()}
        except Exception as e:      # an unreadable config is "not checked", never fatal
            print("[overview] config unreadable, not compared: " + d.name + " ("
                  + type(e).__name__ + ")")
            params[d.name] = None
    have = [p for p in params.values() if p is not None]
    all_keys = sorted(set().union(*have)) if have else []
    differing = [k for k in all_keys
                 if any(p.get(k) != have[0].get(k) for p in have)]
    vals, vindex = [], {}

    def vi(v):
        if v is None:
            return -1
        if v not in vindex:
            vindex[v] = len(vals)
            vals.append(v)
        return vindex[v]

    per_run = {rid: (None if p is None else [vi(p.get(k)) for k in differing])
               for rid, p in params.items()}
    return differing, vals, per_run, len(all_keys) - len(differing)


def payload(root):
    root = Path(root)
    keys, runs, skipped, dirs = Keys(), [], [], []
    for d in find_runs(root):
        try:
            runs.append(run_entry(d, root, keys))
            dirs.append(d)
        except Exception as e:
            why = type(e).__name__ + ": " + str(e)[:120]
            skipped.append({"id": d.name, "why": why})
            print("[overview] skipped " + d.name + " (" + type(e).__name__ + ")")
    cfg_keys, cfg_vals, per_run, common = _configs(dirs)
    for r in runs:
        r["cfg"] = per_run[r["id"]]
    return {"generated": datetime.datetime.now().strftime("%Y-%m-%d %H:%M"),
            "root": str(root),
            "headline": [list(h) for h in render.HEADLINE_KPIS],
            "series": [list(s) for s in SERIES],
            "kpiKeys": keys.items, "runs": runs,
            "cfgKeys": cfg_keys, "cfgVals": cfg_vals, "cfgCommon": common,
            "cfgCosmetic": list(config_diff.COSMETIC),
            "skipped": skipped}


def build_overview(root, out_file=None):
    root = Path(root)
    p = payload(root)
    out_file = Path(out_file) if out_file else root / OUT_NAME
    html = render_overview.render(p)
    out_file.write_text(html, encoding="utf-8")
    print("overview: %d runs, %d skipped, %.1f MB -> %s"
          % (len(p["runs"]), len(p["skipped"]), len(html.encode("utf-8")) / 1e6, out_file))
    return out_file


def default_root():
    return Path(__file__).resolve().parents[3] / "hagrid" / "simulation" / "hagrid-matsim-output"


def main():
    ap = argparse.ArgumentParser(description="Run overview with in-page comparison")
    ap.add_argument("--root", default=None,
                    help="folder holding the run dirs (default: the repo's hagrid-matsim-output)")
    ap.add_argument("--out", default=None, help="output file (default: <root>/" + OUT_NAME + ")")
    a = ap.parse_args()
    build_overview(a.root or default_root(), out_file=a.out)


if __name__ == "__main__":
    main()
