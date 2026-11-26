"""Copy the KPI tier of every Lausitz run behind a paper into <paper>/Simulation_Output/runs.

    python -u archive_lausitz_runs.py --paper CL27 --dest "<...>/0726_CityLogistics27/Simulation_Output"
    python -u archive_lausitz_runs.py --paper CIRP27 --dest "<...>/0626_CIRP27/Simulation_Output"

Per run it copies run_metadata.json, analysis/*.csv, analysis/freight/*.tsv and the small MATSim/DRT
statistics files (WHITELIST), plus the DRT passenger legs/detours. Events, plans, network,
output_trips/legs and ITERS stay where they are. Counterfactual replays additionally keep
ITERS/it.1-3 drt_legs + drt_rejections (input of cf_eval_warm.py). output_config_reduced.xml and
the two DRT leg tables are stored gzipped (pandas reads .csv.gz directly).

Sources: local Dev checkouts first (a run counts as local only if run_metadata, kpis_long and
drt_vehicle_stats are present), else Sim / IVS100 over sftp (read-only).

Writes runs_manifest.csv (one row per run incl. key KPIs and consistency checks) and
file_inventory.csv (path, bytes, sha256). Exit code 1 if any run is missing or inconsistent.
"""
import argparse
import base64
import csv
import fnmatch
import glob
import gzip
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from runsets import PAPERS  # noqa: E402

HOME = r"C:\Users\Hendrik Bimmermann\Documents\GitHub"
LOCAL_ROOTS = [
    HOME + r"\HAGRID\hagrid\simulation\hagrid-matsim-output",
    r"C:\h1c\parcel-demand-2-matsim-pipeline\hagrid-matsim-output",
    r"C:\h1c_vm\hagrid-matsim-output",
    r"C:\h1d_ivs\hagrid-matsim-output",
    HOME + r"\HAGRID-sens\hagrid\hagrid-matsim-output",
]
REMOTE_ROOTS = {
    "sim": [
        r"C:\Users\Simrechner\Documents\GitHub\HAGRID\parcel-demand-2-matsim-pipeline\hagrid-matsim-output",
        r"C:\Users\Simrechner\Documents\GitHub\HAGRID-n5\hagrid\hagrid-matsim-output",
    ],
    "ivs100": [
        r"C:\Users\Simulationsrechner\Documents\GitHub\HAGRID-1d\parcel-demand-2-matsim-pipeline\hagrid-matsim-output",
        r"C:\Users\Simulationsrechner\Documents\GitHub\HAGRID-101e093\parcel-demand-2-matsim-pipeline\hagrid-matsim-output",
        r"C:\h1d\parcel-demand-2-matsim-pipeline\hagrid-matsim-output",
    ],
}

# relative to the run directory; '*' never crosses a directory
WHITELIST = [
    "run_metadata.json",
    "analysis/*.csv",
    "analysis/freight/*.tsv",
    "*.drt_customer_stats_drt.csv",
    "*.drt_vehicle_stats_drt.csv",
    "*.drt_detailed_distanceStats_drt.csv",
    "*.drt_sharing_metrics_drt.csv",
    "*.output_drt_rejections_drt.csv",
    "*.output_waitStats_drt.csv",
    "*.output_vehicleDistanceStats_drt.csv",
    "*.modular_tour_stats.csv",
    "*.shareduse_*.csv",
    "*.modestats.csv",
    "*.ph_modestats.csv",
    "*.pkm_modestats.csv",
    "*.scorestats.csv",
    "*.traveldistancestats.csv",
    "*.output_carriers.xml.gz",
    "*.output_carriersVehicleTypes.xml.gz",
    "*.output_config_reduced.xml",
    # passenger legs + detours: time-based detour factor, wait by area (CL Table 2, maps)
    "*.output_drt_legs_drt.csv",
    "*.output_drt_detours_drt.csv",
]
GZIP_AFTER_COPY = ["*.output_config_reduced.xml", "*.output_drt_legs_drt.csv",
                   "*.output_drt_detours_drt.csv"]
CF_EXTRA = [f"ITERS/it.{i}/*.{i}.{n}" for i in (1, 2, 3)
            for n in ("drt_legs_drt.csv", "drt_rejections_drt.csv")]
REQUIRED = ["run_metadata.json", "*.drt_vehicle_stats_drt.csv"]
REQUIRED_KPI = "analysis/kpis_long.csv"   # not for counterfactual replays (no KPI build)

KEY_KPIS = ["drt_rides", "drt_rejection_rate", "wait_mean", "wait_median", "detour_factor",
            "parcels_delivered", "parcels_served", "parcels_handled", "delivery_rate",
            "drt_vehicle_km", "freight_vehicle_km", "total_co2e_wtw", "total_co2e_wtw_bev",
            "total_co2e_ctg", "total_co2e_ctg_bev", "total_nox", "total_pm10_total",
            "cost_total", "emission_factor_set"]


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def patterns_for(row):
    return WHITELIST + (CF_EXTRA if row["group"] == "counterfactual" else [])


def local_complete(d, row):
    if not os.path.isdir(d):
        return False
    need = REQUIRED + ([] if row["group"] == "counterfactual" else [REQUIRED_KPI])
    return all(glob.glob(os.path.join(d, p)) for p in need)


def remote_listing(host, roots):
    """{run_dir: root} for every run dir under the remote roots that has run_metadata.json."""
    ps = ("$r=@(" + ",".join("'%s'" % r for r in roots) + "); foreach($x in $r){ if(Test-Path $x){ "
          "Get-ChildItem $x -Directory | Where-Object { Test-Path (Join-Path $_.FullName "
          "'run_metadata.json') } | ForEach-Object { $x + '|' + $_.Name } } }")
    enc = base64.b64encode(ps.encode("utf-16-le")).decode("ascii")   # default shell differs per host
    out = subprocess.run(["ssh", host, "powershell -NoProfile -EncodedCommand " + enc],
                         capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=300)
    found = {}
    for line in out.stdout.splitlines():
        if "|" in line:
            root, name = line.strip().split("|", 1)
            found.setdefault(name, root)
    return found


def copy_local(src, dst, pats):
    for p in pats:
        for f in glob.glob(os.path.join(src, p)):
            rel = os.path.relpath(f, src)
            out = os.path.join(dst, rel)
            os.makedirs(os.path.dirname(out), exist_ok=True)
            shutil.copy2(f, out)


def to_sftp(p):
    return "/" + p.replace("\\", "/")


def copy_remote(host, jobs):
    """jobs: list of (remote_run_dir, local_dst, patterns). One sftp session per host."""
    lines = []
    for rdir, dst, pats in jobs:
        for p in pats:
            sub = os.path.dirname(p)
            ldir = os.path.join(dst, sub) if sub else dst
            os.makedirs(ldir, exist_ok=True)
            # remote path unquoted: Windows sftp-server escapes globs inside quotes ("not found");
            # remote run paths contain no spaces, the local destination does
            if " " in rdir:
                raise ValueError("remote path with space breaks unquoted sftp glob: " + rdir)
            lines.append('-get -p %s/%s "%s/"' % (to_sftp(rdir), p, ldir.replace("\\", "/")))
    with tempfile.NamedTemporaryFile("w", suffix=".sftp", delete=False, encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")
        batch = fh.name
    try:
        r = subprocess.run(["sftp", "-q", "-b", batch, host], capture_output=True, text=True, encoding="utf-8", errors="replace",
                           timeout=3600)
        if r.returncode != 0:
            print("  sftp rc", r.returncode, r.stderr[-500:])
    finally:
        os.unlink(batch)


def gzip_config(dst):
    for pat in GZIP_AFTER_COPY:
        for f in glob.glob(os.path.join(dst, pat)):
            with open(f, "rb") as a, gzip.open(f + ".gz", "wb", compresslevel=9) as b:
                shutil.copyfileobj(a, b)
            os.remove(f)


def read_kpis(dst):
    p = os.path.join(dst, "analysis", "kpis_long.csv")
    if not os.path.exists(p):
        return {}, ""
    vals, src = {}, ""
    with open(p, encoding="utf-8") as fh:
        for r in csv.DictReader(fh, delimiter=";"):
            vals[r["kpi_name"]] = r["value"]
            if r["kpi_name"] == "parcels_per_vehicle_km":
                src = r["source"]
    return vals, src


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--paper", required=True, choices=sorted(PAPERS))
    ap.add_argument("--dest", required=True)
    ap.add_argument("--dry-run", action="store_true")
    a = ap.parse_args()

    rows = PAPERS[a.paper]()
    runs_root = os.path.join(a.dest, "runs")
    os.makedirs(runs_root, exist_ok=True)

    # 1) resolve sources
    for row in rows:
        row["source_host"], row["source_path"] = "", ""
        for root in LOCAL_ROOTS:
            d = os.path.join(root, row["run_dir"])
            if local_complete(d, row):
                row["source_host"], row["source_path"] = "dev", d
                break
    remote_needed = [r for r in rows if not r["source_host"]]
    if remote_needed:
        for host, roots in REMOTE_ROOTS.items():
            listing = remote_listing(host, roots)
            for row in remote_needed:
                if not row["source_host"] and row["run_dir"] in listing:
                    row["source_host"] = host
                    row["source_path"] = listing[row["run_dir"]] + "\\" + row["run_dir"]
    missing = [r["run_dir"] for r in rows if not r["source_host"]]
    for host in ("dev", "sim", "ivs100"):
        print(f"{host}: {sum(r['source_host'] == host for r in rows)} runs")
    if missing:
        print("NOT FOUND:", *missing, sep="\n  ")
    if a.dry_run:
        return 1 if missing else 0

    # 2) copy (fresh run dir each time so a rerun never mixes vintages)
    jobs = {"sim": [], "ivs100": []}
    for row in rows:
        if not row["source_host"]:
            continue
        dst = os.path.join(runs_root, row["short"])
        if os.path.isdir(dst):
            shutil.rmtree(dst)
        os.makedirs(dst)
        row["dst"] = dst
        if row["source_host"] == "dev":
            copy_local(row["source_path"], dst, patterns_for(row))
        else:
            jobs[row["source_host"]].append((row["source_path"], dst, patterns_for(row)))
    for host, j in jobs.items():
        if j:
            print(f"sftp {host}: {len(j)} runs ...", flush=True)
            copy_remote(host, j)

    # 3) post-process, checks, manifest + inventory
    inv, bad = [], []
    for row in rows:
        dst = row.get("dst")
        if not dst:
            continue
        gzip_config(dst)
        problems = []
        need = REQUIRED + ([] if row["group"] == "counterfactual" else [REQUIRED_KPI])
        for p in need:
            if not glob.glob(os.path.join(dst, p)):
                problems.append("missing " + p)
        if row["group"] == "counterfactual" and len(glob.glob(os.path.join(dst, "ITERS", "*", "*"))) != 6:
            problems.append("ITERS it.1-3 incomplete")
        meta = {}
        mp = os.path.join(dst, "run_metadata.json")
        if os.path.exists(mp):
            with open(mp, encoding="utf-8") as fh:
                meta = json.load(fh)
            if meta.get("tag") != row["short"]:
                problems.append(f"meta tag {meta.get('tag')}")
            if meta.get("fleet_size") not in (None, row["fleet"]):
                problems.append(f"meta fleet {meta.get('fleet_size')}")
            if meta.get("matsim_seed") not in (None, row["seed"]):
                problems.append(f"meta seed {meta.get('matsim_seed')}")
        kpis, vintage = read_kpis(dst)
        files = sorted(os.path.relpath(f, dst) for f in glob.glob(os.path.join(dst, "**", "*"), recursive=True)
                       if os.path.isfile(f))
        nbytes = 0
        for rel in files:
            fp = os.path.join(dst, rel)
            size = os.path.getsize(fp)
            nbytes += size
            inv.append({"run": row["short"], "file": rel.replace("\\", "/"), "bytes": size,
                        "sha256": sha256(fp)})
        row.update({
            "matsim_iterations": meta.get("matsim_iterations", ""),
            "meta_created": meta.get("created", ""),
            "chi_threshold_meta": meta.get("chi_threshold", ""),
            "max_tour_duration_s": meta.get("max_tour_duration_s", ""),
            "kpi_builder_vintage": vintage,
            "n_files": len(files), "bytes": nbytes,
            "checks": "ok" if not problems else "; ".join(problems),
        })
        for k in KEY_KPIS:
            row["kpi_" + k] = kpis.get(k, "")
        if problems:
            bad.append((row["short"], problems))

    cols = ["short", "run_dir", "scenario", "group", "fleet", "seed", "variant", "source_host",
            "source_path", "matsim_iterations", "meta_created", "chi_threshold_meta",
            "max_tour_duration_s", "kpi_builder_vintage", "n_files", "bytes", "checks"] + \
           ["kpi_" + k for k in KEY_KPIS]
    with open(os.path.join(a.dest, "runs_manifest.csv"), "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=cols, delimiter=";", extrasaction="ignore")
        w.writeheader()
        w.writerows(rows)
    with open(os.path.join(a.dest, "file_inventory.csv"), "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=["run", "file", "bytes", "sha256"], delimiter=";")
        w.writeheader()
        w.writerows(inv)
    total = sum(r.get("bytes", 0) or 0 for r in rows)
    print(f"{len(rows) - len(missing)}/{len(rows)} runs archived, {total / 1e6:.1f} MB, "
          f"{len(inv)} files")
    for s, p in bad:
        print("CHECK", s, p)
    return 1 if (missing or bad) else 0


if __name__ == "__main__":
    sys.exit(main())
