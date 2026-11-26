"""Archive the Hannover capacity sweep behind EWGT26 into <paper>/Simulation_Output.

    python -u archive_hannover_sweep.py --dest "<...>/0326_EWGT26/Simulation_Output"

The per-run Java LMD dashboards (one HTML per run, data embedded as SUMMARY/ROUT_EFF JSON) are the
only surviving per-run source of the sweep - events/carriers were not kept. This script
  * zips the 114 dashboards of series v2/v3/v4 (caps 30..400 step 10) -> dashboards_v2_v3_v4.zip
  * writes runs_manifest.csv (series, cap, file, bytes, sha256 of the original HTML)
  * copies the extract (sweep_data.json, sweep_kpis.csv) and the analysis scripts.
Fails if a dashboard is missing; never globs the run list.
"""
import argparse
import csv
import hashlib
import os
import shutil
import sys
import zipfile

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
SWEEP = os.path.join(REPO, "analysis", "hannover", "sweep")
DASH = r"C:\Users\Hendrik Bimmermann\Desktop\Sim_Results\0726\Run1\Dashboards"
SERIES = ("v2", "v3", "v4")
CAPS = range(30, 401, 10)
SCRIPTS = ["extract_sweep.py", "test_extract_sweep.py", "build_paper_analysis.py",
           "fleet_lowutil.py", "transition_robustness.py", "README.md"]


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dest", required=True)
    a = ap.parse_args()
    os.makedirs(a.dest, exist_ok=True)

    rows, missing = [], []
    for s in SERIES:
        for c in CAPS:
            name = f"HAGRID_Dashboard_BASECASE_13052025_{c}{s}_iter150_jsprit1000.html"
            p = os.path.join(DASH, name)
            if not os.path.exists(p):
                missing.append(name)
                continue
            rows.append({"series": s, "cap": c, "run_id": f"BASECASE_13052025_{c}{s}",
                         "file": name, "bytes": os.path.getsize(p), "sha256": sha256(p)})
    if missing:
        print("MISSING:", *missing, sep="\n  ")
        return 1

    zpath = os.path.join(a.dest, "dashboards_v2_v3_v4.zip")
    with zipfile.ZipFile(zpath, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for i, r in enumerate(rows, 1):
            z.write(os.path.join(DASH, r["file"]), arcname=f"{r['series']}/{r['file']}")
            if i % 20 == 0:
                print(f"  zipped {i}/{len(rows)}", flush=True)
    # read back: every member present with the original size and a passing CRC
    with zipfile.ZipFile(zpath) as z:
        bad = z.testzip()
        sizes = {i.filename: i.file_size for i in z.infolist()}
    for r in rows:
        if sizes.get(f"{r['series']}/{r['file']}") != r["bytes"]:
            bad = bad or r["file"]
    if bad:
        print("ZIP CHECK FAILED:", bad)
        return 1

    with open(os.path.join(a.dest, "runs_manifest.csv"), "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=list(rows[0]), delimiter=";")
        w.writeheader()
        w.writerows(rows)

    ext = os.path.join(a.dest, "extract")
    scr = os.path.join(a.dest, "scripts")
    os.makedirs(ext, exist_ok=True)
    os.makedirs(scr, exist_ok=True)
    for f in ("sweep_data.json", "sweep_kpis.csv"):
        shutil.copy2(os.path.join(SWEEP, f), ext)
    for f in SCRIPTS:
        shutil.copy2(os.path.join(SWEEP, f), scr)
    shutil.copytree(os.path.join(SWEEP, "provenance"), os.path.join(scr, "provenance"),
                    dirs_exist_ok=True)
    print(f"{len(rows)} dashboards -> {zpath} ({os.path.getsize(zpath) / 1e6:.0f} MB, "
          f"originals {sum(r['bytes'] for r in rows) / 1e6:.0f} MB)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
