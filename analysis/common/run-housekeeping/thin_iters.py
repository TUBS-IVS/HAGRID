# -*- coding: utf-8 -*-
"""
Thin the ITERS/ folders of MATSim runs: drop bulky per-iteration diagnostics, keep what analysis reads.

Rules (per run dir under ROOT that has ITERS/):
  * the LAST iteration (highest it.N) is kept completely
  * in every other iteration, delete only files whose type is in DROP
    (legdurations, plots, detours, waitTimeComparison, and the every-50-iterations
    events/plans/linkstats/legs/trips/activities dumps)
  * everything else stays -- in particular drt_legs / drt_rejections (it.1-3 are read by
    the counterfactual replay, see paper_archive/archive_lausitz_runs.py CF_EXTRA),
    sharingMetrics, waitStats, vehicleDistanceStats, occupancy/task profiles
  * SKIP dirs (archives) are never touched
KPI builders and verify_paper_numbers.py read the run-root output_* files only, not ITERS.

Default is a dry run: writes the file list to --list and prints totals. --apply deletes.
Uses \\\\?\\ paths because LongPathsEnabled=0 on the Dev machine.

Run:  python -u thin_iters.py --root <hagrid-matsim-output> --list <csv> [--apply]
"""
import argparse
import csv
import os
import re
import sys

DROP = re.compile(r"\.\d+\.(legdurations\.txt|.*\.png|drt_detours_drt\.csv|waitTimeComparison_drt\.csv"
                  r"|events\.xml\.gz|plans\.xml\.gz|linkstats\.txt\.gz|legs\.csv\.gz|trips\.csv\.gz"
                  r"|activities\.csv\.gz)$")
SKIP = {"_vm-archive", "logs", "comparison"}
IT = re.compile(r"^it\.(\d+)$")


def lp(p):
    p = os.path.abspath(p)
    return p if p.startswith("\\\\?\\") else "\\\\?\\" + p


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", required=True)
    ap.add_argument("--list", required=True)
    ap.add_argument("--apply", action="store_true")
    a = ap.parse_args()
    root = lp(a.root)
    rows, per_run = [], {}
    for run in sorted(os.listdir(root)):
        iters = os.path.join(root, run, "ITERS")
        if run in SKIP or not os.path.isdir(iters):
            continue
        its = {int(m.group(1)): d for d in os.listdir(iters) if (m := IT.match(d))}
        if not its:
            continue
        last = max(its)
        for n, d in sorted(its.items()):
            if n == last:
                continue
            for f in os.listdir(os.path.join(iters, d)):
                if DROP.search(f):
                    p = os.path.join(iters, d, f)
                    s = os.path.getsize(p)
                    rows.append((run, d, f, s))
                    per_run[run] = per_run.get(run, 0) + s
    with open(a.list, "w", newline="", encoding="utf-8") as fh:
        w = csv.writer(fh, delimiter=";")
        w.writerow(["run", "iter", "file", "bytes"])
        w.writerows(rows)
    tot = sum(r[3] for r in rows)
    print("runs %d, files %d, total %.1f GB%s" % (len(per_run), len(rows), tot / 1e9,
                                                   "" if a.apply else "  (DRY RUN, nothing deleted)"))
    for run, s in sorted(per_run.items(), key=lambda x: -x[1])[:10]:
        print("  %-75s %6.2f GB" % (run, s / 1e9))
    if a.apply:
        bad = 0
        for run, d, f, _ in rows:
            try:
                os.remove(os.path.join(root, run, "ITERS", d, f))
            except OSError as e:
                bad += 1
                print("FAIL", run, d, f, e)
        print("deleted %d, failed %d" % (len(rows) - bad, bad))
        return 1 if bad else 0
    return 0


if __name__ == "__main__":
    sys.exit(main())
