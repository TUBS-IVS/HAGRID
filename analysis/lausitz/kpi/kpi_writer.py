# -*- coding: utf-8 -*-
"""Canonical KPI CSVs. Long format is the spec schema + source + coverage; wide format is
one row per run with kpi_group.kpi_name columns. Conventions: ';', dot
decimals, UTF-8 (matches RoutingStatistics + MATSim DRT CSVs).

`coverage` / `coverage_window` (Lausitz v2 C10a, see coverage.py): whether the value is
the plateau mean over iterations a-b or a diagnosis of the final iteration N. Appended
after `source`, so readers that address columns by name keep working."""
import csv

import coverage

COLUMNS = ["run_id", "study_area", "scenario", "operation_mode",
           "kpi_group", "kpi_name", "value", "unit", "source",
           "coverage", "coverage_window"]


def _fmt(v):
    if isinstance(v, float):
        return "{:.6g}".format(v)
    return str(v)


def write_long(rows, meta, out_file):
    """Raises KeyError for a KPI without a coverage mapping (coverage.COVERAGE) -- checked
    before the file is opened, so no half-written CSV is left behind."""
    resolved = [coverage.resolve(r, getattr(meta, "matsim_iterations", None)) for r in rows]
    with open(out_file, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter=";")
        w.writerow(COLUMNS)
        for r, (cov, win) in zip(rows, resolved):
            w.writerow([meta.run_id, meta.study_area, meta.scenario,
                        meta.operation_mode, r["kpi_group"], r["kpi_name"],
                        _fmt(r["value"]), r["unit"], r["source"], cov, win])


def write_wide(rows, meta, out_file):
    names = [r["kpi_group"] + "." + r["kpi_name"] for r in rows]
    with open(out_file, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter=";")
        w.writerow(["run_id", "study_area", "scenario", "operation_mode"] + names)
        w.writerow([meta.run_id, meta.study_area, meta.scenario, meta.operation_mode]
                   + [_fmt(r["value"]) for r in rows])
