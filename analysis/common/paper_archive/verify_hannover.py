"""Re-derive the EWGT26 paper tables from the archived dashboards (full chain, no Desktop needed).

    python verify_hannover.py            (run inside Simulation_Output)

1. Re-extracts every dashboard in dashboards_v2_v3_v4.zip with scripts/extract_sweep.py and
   compares each run's KPIs with extract/sweep_data.json.
2. Feeds the zip-derived extract to scripts/build_paper_analysis.py (output redirected to a
   temporary folder) and compares kpi_v2_v3_v4.csv, regressions_v2_v3_v4.csv and
   utilization_distribution_v2.csv with ../Analysis_v2_v3_v4 (the files the paper figures use).
Writes verification_hannover.txt.
"""
import csv
import json
import os
import sys
import tempfile
import types
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE / "scripts"))
import extract_sweep as ex  # noqa: E402
import build_paper_analysis as bpa  # noqa: E402

PAPER_TABLES = HERE.parent / "Analysis_v2_v3_v4"
TABLES = ["kpi_v2_v3_v4.csv", "regressions_v2_v3_v4.csv", "utilization_distribution_v2.csv"]


def num_equal(a, b, rel=1e-9):
    try:
        x, y = float(a), float(b)
    except ValueError:
        return a == b
    return abs(x - y) <= rel * max(1.0, abs(x), abs(y))


def compare_csv(p, q):
    with open(p, encoding="utf-8") as f1, open(q, encoding="utf-8") as f2:
        a, b = list(csv.reader(f1)), list(csv.reader(f2))
    if len(a) != len(b):
        return f"rows {len(a)} vs {len(b)}"
    bad = 0
    for ra, rb in zip(a, b):
        if len(ra) != len(rb) or not all(num_equal(x, y) for x, y in zip(ra, rb)):
            bad += 1
    return "identical" if bad == 0 else f"{bad} rows differ"


def main():
    log = []
    ref = json.loads((HERE / "extract" / "sweep_data.json").read_text(encoding="utf-8"))
    ref_runs = {(r["series"], r["cap"]): r for r in ref["runs"] if r["series"] in ("v2", "v3", "v4")}

    runs, mismatches = [], []
    with zipfile.ZipFile(HERE / "dashboards_v2_v3_v4.zip") as z:
        for series in ("v2", "v3", "v4"):
            for cap in range(30, 401, 10):
                name = f"{series}/HAGRID_Dashboard_BASECASE_13052025_{cap}{series}_iter150_jsprit1000.html"
                text = z.read(name).decode("utf-8")
                src = types.SimpleNamespace(read_text=lambda encoding="utf-8", t=text: t, name=name)
                r = ex.extract_run(series, cap, None, src)
                r["file"] = ref_runs[(series, cap)]["file"]
                runs.append(r)
                for part in ("kpis", "limits", "stem"):
                    if r[part] != ref_runs[(series, cap)][part]:
                        mismatches.append(f"{series} {cap} {part}")
    log.append(f"1) re-extracted {len(runs)} dashboards from the zip; "
               f"{len(runs) - len(set(m.rsplit(' ', 1)[0] for m in mismatches))} identical to "
               f"extract/sweep_data.json" + (f"; MISMATCH {mismatches}" if mismatches else ""))

    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        v1 = [r for r in ref["runs"] if r["series"] == "v1"]   # v1 is not part of the paper tables
        data = dict(ref, runs=v1 + runs)
        (tmp / "sweep_data.json").write_text(json.dumps(data, indent=1), encoding="utf-8")
        bpa.HERE, bpa.OUT = tmp, tmp / "out"
        bpa.main()
        for t in TABLES:
            log.append(f"2) {t}: {compare_csv(tmp / 'out' / t, PAPER_TABLES / t)} "
                       f"(zip-derived vs Analysis_v2_v3_v4)")
    txt = "\n".join(log)
    print("\n" + txt)
    (HERE / "verification_hannover.txt").write_text(txt + "\n", encoding="utf-8")
    return 1 if mismatches else 0


if __name__ == "__main__":
    sys.exit(main())
