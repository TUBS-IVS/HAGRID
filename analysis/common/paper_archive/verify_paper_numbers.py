"""Recompute paper numbers from the archived runs in this folder.

    python verify_paper_numbers.py --paper CL27     (run inside Simulation_Output, or pass --root)
    python verify_paper_numbers.py --paper CIRP27

Reads only files below --root (runs/*, scripts/cost_model_c57e72f); needs pandas, no repository,
no network. Writes
  recomputed_means.csv  every scenario x fleet/variant cell, for all seeds and for the n=3 subsets
                        the papers used
  verification.csv      paper value vs recomputed value, one row per check
and prints the comparison.

Roles: 'paper' = the number as printed and the seed set it was actually computed on;
'probe' = the same number on another seed basis, kept to show which basis the paper used.
A 'probe' is expected to differ.

Conventions (docs/PAPER-RUNS.md, the CL Auswertung scripts and paper-figures/emissions-*):
  parcels     S1 = parcels_total (6,052, all delivered by the 41 LMD vans)
              S2 = parcels_delivered + parcels_walked (DRT-borne + walked, 5,946 + 91 at full service)
              S3 = parcels_served
  vehicle km  S1 = drt_vehicle_km + freight_vehicle_km; S2/S3 = drt_vehicle_km
  services    = drt_rides + parcels
  cost        = kpi cost_total; where a run's KPI build predates cost function C it is recomputed
                with the snapshot scripts/cost_model_c57e72f (same call as CL Auswertung/isomaps/iso_csv.py)
  detour_time = mean(inVehicleTravelTime / unsharedTime) over passenger DRT legs (CL paper);
                detour_factor (CIRP) is the KPI builder's distance-based ratio
"""
import argparse
import csv
import glob
import gzip
import os
import statistics as st
import sys
import types
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
NS = "{http://www.matsim.org/files/dtd}"


def load(root):
    runs = {}
    with open(os.path.join(root, "runs_manifest.csv"), encoding="utf-8") as fh:
        for r in csv.DictReader(fh, delimiter=";"):
            d = os.path.join(root, "runs", r["short"])
            p = os.path.join(d, "analysis", "kpis_long.csv")
            rows = []
            if os.path.exists(p):
                with open(p, encoding="utf-8") as kf:
                    rows = list(csv.DictReader(kf, delimiter=";"))
            k = {}
            for row in rows:
                try:
                    k[row["kpi_name"]] = float(row["value"])
                except ValueError:
                    pass
            r.update(dir=d, rows=rows, k=k)
            runs[r["short"]] = r
    return runs


# ---------------------------------------------------------------- cost function C (snapshot)
_COST = None


def cost_env(root):
    global _COST
    if _COST is None:
        sys.path.insert(0, os.path.join(root, "scripts", "cost_model_c57e72f"))
        import cost_model
        import economics
        params = cost_model.build()
        _COST = (economics, params)
    return _COST


def van_mix(run_dir):
    """One record per LMD tour with its van type (selected carrier plans) - what C prices."""
    f = glob.glob(os.path.join(run_dir, "*.output_carriers.xml.gz"))[0]
    root = ET.parse(gzip.open(f)).getroot()
    recs = []
    for cr in root.iter(NS + "carrier"):
        vtype = {v.get("id"): v.get("typeId") for v in cr.iter(NS + "vehicle")}
        plan = [pl for pl in cr.iter(NS + "plan") if pl.get("selected") == "true"]
        recs += [types.SimpleNamespace(excluded=False, type_id=vtype[t.get("vehicleId")])
                 for t in plan[0].iter(NS + "tour")]
    return types.SimpleNamespace(vehrecords=recs)


def cost_of(r, root):
    if "cost_total" in r["k"]:
        return r["k"]["cost_total"], "built"
    economics, params = cost_env(root)
    scen = r["run_dir"].split("_13052025_")[0]
    meta = types.SimpleNamespace(scenario=scen, study_area="lausitz_hoyerswerda")
    pf = van_mix(r["dir"]) if scen == "DRT_BASELINE" else None
    rows, problems = economics._direct_cost([dict(x) for x in r["rows"]], meta, pf, params)
    if problems:
        return None, "; ".join(problems)
    return [float(x["value"]) for x in rows if x["kpi_name"] == "cost_total"][0], "recomputed"


# ---------------------------------------------------------------- passenger legs
def legs_metrics(r):
    import pandas as pd
    lg = glob.glob(os.path.join(r["dir"], "*.output_drt_legs_drt.csv*"))
    dt = glob.glob(os.path.join(r["dir"], "*.output_drt_detours_drt.csv*"))
    if not lg or not dt:
        return {}
    legs = pd.read_csv(lg[0], sep=";", dtype={"personId": str})
    det = pd.read_csv(dt[0], sep=";", dtype={"person": str})
    if len(legs) != len(det) or not (legs["personId"].values == det["person"].values).all():
        return {}
    pax = ~legs["personId"].str.startswith("parcel")
    return {"detour_time": float((legs.loc[pax, "inVehicleTravelTime"] / det.loc[pax, "unsharedTime"]).mean()),
            "wait_mean_min_legs": float(legs.loc[pax, "waitTime"].mean() / 60)}


def derived(r, root):
    if "_d" in r:
        return r["_d"]
    k, sc = r["k"], r["scenario"]
    if not k:
        r["_d"] = {}
        return r["_d"]
    if sc.startswith("S1"):
        parcels = k.get("parcels_total")
        drt_parcels = parcels
        km = k.get("drt_vehicle_km", 0) + k.get("freight_vehicle_km", 0)
    elif sc.startswith("S2"):
        drt_parcels = k.get("parcels_delivered", 0)
        parcels = drt_parcels + k.get("parcels_walked", 0)
        km = k.get("drt_vehicle_km")
    else:
        parcels = drt_parcels = k.get("parcels_served")
        km = k.get("drt_vehicle_km")
    pax = k.get("drt_rides")
    cost, cost_src = cost_of(r, root)
    d = {"pax": pax, "parcels": parcels, "services": (pax or 0) + (parcels or 0),
         "vehicle_km": km,
         "km_per_service": km / ((pax or 0) + (parcels or 0)) if km else None,
         # CL Table 2 divides S-CH km by DRT-borne parcels only (5,946, without the 91 walked)
         "km_per_service_cl": km / ((pax or 0) + (drt_parcels or 0)) if km else None,
         "co2e_wtw": k.get("total_co2e_wtw"), "co2e_wtw_bev": k.get("total_co2e_wtw_bev"),
         "co2e_ctg": k.get("total_co2e_ctg"), "co2e_ctg_bev": k.get("total_co2e_ctg_bev"),
         "cost_total": cost,
         "wait_mean_min": k["wait_mean"] / 60 if "wait_mean" in k else None,
         "wait_median_s": k.get("wait_median"), "rejection_rate": k.get("drt_rejection_rate"),
         "detour_factor": k.get("detour_factor"),
         "lmd_km_share": (k.get("freight_vehicle_km", 0) / km) if (km and sc.startswith("S1")) else None,
         "km_per_parcel": None}
    if sc.startswith("S3") and parcels:
        d["km_per_parcel"] = (k.get("service_km_planned", 0) + k.get("deadhead_km_planned", 0)) / parcels
    d.update(legs_metrics(r))
    r["cost_source"] = cost_src
    r["_d"] = d
    return d


def select(runs, scenario, group, key, seeds):
    return [r for r in runs.values()
            if r["scenario"] == scenario and r["group"] == group
            and (r["fleet"] == str(key) or r["variant"] == key) and int(r["seed"]) in seeds]


def mean_of(rs, metric, root):
    xs = [derived(r, root).get(metric) for r in rs]
    xs = [x for x in xs if x is not None]
    return st.mean(xs) if len(xs) == len(rs) and xs else None


S5 = {1337, 1338, 1339, 1340, 1341}
S3 = {1337, 1338, 1339}
F120_5 = {1337, 1338, 1339, 1340, 3337}
F130_5 = {1337, 1338, 1339, 2337, 3337}
CIRP_S3 = {1337, 2337, 3337}       # S3 iso-service cell in CIRP Table 3 / Section 3.1

B, CH, MOD = "S1 baseline", "S2 cargo-hitching", "S3 modular"
# (role, label, scenario, group, fleet-or-variant, seed set, metric, paper value, abs tolerance)
CHECKS = {
    "CIRP27": [
        ("paper", "3.1 S1 served services", B, "fleet", 120, S5, "services", 15108, 0.5),
        ("paper", "3.1 S2 served services", CH, "fleet", 140, S5, "services", 15260, 0.5),
        ("paper", "3.1 S3 served services", MOD, "fleet", 130, CIRP_S3, "services", 15244, 0.5),
        ("probe", "3.1 S3 served services, n=5", MOD, "fleet", 130, F130_5, "services", 15244, 0.5),
        ("paper", "Tab.3 S1 CO2e T [kg]", B, "fleet", 120, S5, "co2e_wtw", 14129, 0.5),
        # Table 3 is zone-resolved (spatial_emissions.py, speed per sub-area); the run KPI differs
        # by ~1 kg for S2 -> the paper value is checked against the table below
        ("probe", "Tab.3 S2 CO2e T [kg] from run KPIs", CH, "fleet", 140, S5, "co2e_wtw", 14303, 0.5),
        ("paper", "Tab.3 S3 CO2e T [kg]", MOD, "fleet", 130, CIRP_S3, "co2e_wtw", 13892, 0.5),
        ("probe", "Tab.3 S3 CO2e T [kg], n=5", MOD, "fleet", 130, F130_5, "co2e_wtw", 13892, 0.5),
        # BEV and CtG: NOT from the runs' kpis_long (BEV factors differ between KPI-build vintages,
        # older builds have no CtG) but from the event-cache package with one factor set -> TABLE_CHECKS
        ("paper", "3.1 S1 LMD share of vehicle-km", B, "fleet", 120, S5, "lmd_km_share", 0.052, 0.0005),
        ("paper", "3.1 S1 detour factor", B, "fleet", 120, S5, "detour_factor", 1.43, 0.005),
        ("paper", "3.1 S2 detour factor", CH, "fleet", 140, S5, "detour_factor", 1.42, 0.005),
        ("paper", "3.1 S3 detour factor", MOD, "fleet", 130, CIRP_S3, "detour_factor", 1.43, 0.005),
    ],
    "CL27": [
        ("paper", "Tab.2 S-BAS pax trips", B, "fleet", 120, S3, "pax", 9055, 0.5),
        ("paper", "Tab.2 S-CH pax trips", CH, "fleet", 140, S3, "pax", 9218, 0.5),
        ("paper", "Tab.2 S-MOD pax trips", MOD, "fleet", 130, S3, "pax", 9208, 0.5),
        ("probe", "Tab.2 S-BAS pax trips, n=5", B, "fleet", 120, S5, "pax", 9055, 0.5),
        ("probe", "Tab.2 S-CH pax trips, n=5", CH, "fleet", 140, S5, "pax", 9218, 0.5),
        ("probe", "Tab.2 S-MOD pax trips, n=5", MOD, "fleet", 130, F130_5, "pax", 9208, 0.5),
        ("paper", "Tab.2 S-BAS cost [EUR/day]", B, "fleet", 120, S3, "cost_total", 88938, 0.5),
        ("paper", "Tab.2 S-CH cost [EUR/day]", CH, "fleet", 140, S3, "cost_total", 91717, 0.5),
        ("paper", "Tab.2 S-MOD cost [EUR/day]", MOD, "fleet", 130, S3, "cost_total", 86321, 0.5),
        ("paper", "Tab.2 S-BAS veh-km/service", B, "fleet", 120, S3, "km_per_service_cl", 3.46, 0.005),
        ("paper", "Tab.2 S-CH veh-km/service", CH, "fleet", 140, S3, "km_per_service_cl", 3.46, 0.005),
        ("probe", "Tab.2 S-CH veh-km/service incl. 91 walked", CH, "fleet", 140, S3, "km_per_service", 3.46, 0.005),
        ("paper", "Tab.2 S-MOD veh-km/service", MOD, "fleet", 130, S3, "km_per_service_cl", 3.35, 0.005),
        ("paper", "Tab.2 S-BAS mean wait [min]", B, "fleet", 120, S3, "wait_mean_min_legs", 11.7, 0.05),
        ("paper", "Tab.2 S-CH mean wait [min]", CH, "fleet", 140, S3, "wait_mean_min_legs", 11.6, 0.05),
        ("paper", "Tab.2 S-MOD mean wait [min]", MOD, "fleet", 130, S3, "wait_mean_min_legs", 11.8, 0.05),
        ("paper", "Tab.2 S-BAS rejection rate", B, "fleet", 120, S3, "rejection_rate", 0.0020, 0.00005),
        ("paper", "Tab.2 S-CH rejection rate", CH, "fleet", 140, S3, "rejection_rate", 0.0019, 0.00005),
        ("paper", "Tab.2 S-MOD rejection rate", MOD, "fleet", 130, S3, "rejection_rate", 0.0017, 0.00005),
        ("paper", "Fig.1 S-MOD served services f100", MOD, "fleet", 100, S5, "services", 11005, 0.5),
        ("paper", "Fig.1 S-MOD served services f130", MOD, "fleet", 130, F130_5, "services", 15260, 0.5),
        ("paper", "Sens chi=600 pax trips", CH, "sens_chi", "chi=600 s", S3, "pax", 9240, 0.5),
        ("paper", "Sens chi=750 pax trips", CH, "sens_chi", "chi=750 s", S3, "pax", 9201, 0.5),
        ("probe", "Sens chi=750 pax trips, n=5", CH, "sens_chi", "chi=750 s", S5, "pax", 9201, 0.5),
        ("paper", "Sens chi=600 detour (time)", CH, "sens_chi", "chi=600 s", S3, "detour_time", 1.760, 0.0005),
        ("paper", "Sens chi=1200 detour (time)", CH, "sens_chi", "chi=1200 s", S3, "detour_time", 1.784, 0.0005),
        ("paper", "Sens chi=600 rejection rate", CH, "sens_chi", "chi=600 s", S3, "rejection_rate", 0.0026, 0.00005),
        ("paper", "Sens chi=1200 rejection rate", CH, "sens_chi", "chi=1200 s", S3, "rejection_rate", 0.0013, 0.00005),
        ("paper", "Sens tour 2 h pax trips", MOD, "sens_tour", "tour 2 h", F130_5, "pax", 9303, 0.5),
        ("paper", "Sens tour 7 h pax trips", MOD, "sens_tour", "tour 7 h", S3, "pax", 9069, 0.5),
        ("paper", "Sens tour 2 h parcels (88.3 %)", MOD, "sens_tour", "tour 2 h", F130_5, "parcels", 5343.6, 0.05),
        ("paper", "Sens tour 2 h km/parcel", MOD, "sens_tour", "tour 2 h", F130_5, "km_per_parcel", 0.30, 0.005),
        ("paper", "Sens tour 7 h km/parcel", MOD, "sens_tour", "tour 7 h", S3, "km_per_parcel", 0.15, 0.005),
        ("paper", "Sens tour 7 h cost [EUR/day]", MOD, "sens_tour", "tour 7 h", S3, "cost_total", 85590, 0.5),
        ("paper", "Sens tour 2 h cost [EUR/day]", MOD, "sens_tour", "tour 2 h", F130_5, "cost_total", 86400, 0.5),
    ],
}

# Numbers the paper takes from an analysis table in this folder rather than from the run KPIs:
# (label, csv relative to root, {column: value} filter, value column, paper value, abs tolerance)
SOS = "analysis/emissions-sos/data/abs_by_fleet.csv"
PB = "analysis/emissions-sos/data/pb_budget.csv"
ENV = "analysis/emissions-services/table_environmental_impacts.csv"
_f = lambda sc, fl, pt, m: {"scenario": sc, "fleet_size": fl, "powertrain": pt, "metric": m}  # noqa: E731
TABLE_CHECKS = {
    "CIRP27": [
        ("Tab.3 S2 CO2e T [kg] (zone-resolved)", ENV, {"scenario": "S2", "area": "T"}, "co2e_kg", 14303, 0.5),
        ("Tab.3 S1 NOx T [g]", SOS, _f("Baseline", "120", "diesel", "NOx_WTW"), "mean", 9236, 2),
        ("Tab.3 S1 PM10 T [g]", SOS, _f("Baseline", "120", "diesel", "PM10_WTW"), "mean", 3758, 0.5),
        ("Tab.3 S2 PM10 T [g]", SOS, _f("1c", "140", "diesel", "PM10_WTW"), "mean", 3803, 2.5),
        ("3.2 S1 BEV WtW CO2e [kg]", SOS, _f("Baseline", "120", "bev", "CO2E_WTW"), "mean", 6489.7, 0.05),
        ("3.2 S2 BEV WtW CO2e [kg]", SOS, _f("1c", "140", "bev", "CO2E_WTW"), "mean", 6579.2, 0.05),
        ("3.2 S3 BEV WtW CO2e [kg]", SOS, _f("1d", "130", "bev", "CO2E_WTW"), "mean", 6385.2, 0.05),
        ("3.2 S1 BEV NOx WtW [g] (5,978.1-6,060.6)", SOS, _f("Baseline", "120", "bev", "NOx_WTW"), "mean", 5978.1, 0.05),
        ("3.2 S1 BEV PM10 WtW [g] (1,905.5-1,962.0)", SOS, _f("Baseline", "120", "bev", "PM10_WTW"), "mean", 1905.5, 0.05),
        ("3.3 S1 CtG ICEV [kg] (16.74-17.23 t)", SOS, _f("Baseline", "120", "diesel", "CO2E_CTG"), "mean", 17011, 0.5),
        ("3.3 S3 CtG ICEV [kg], low end 16.74 t", SOS, _f("1d", "130", "diesel", "CO2E_CTG"), "mean", 16740, 5),
        ("3.3 S2 CtG ICEV [kg], high end 17.23 t", SOS, _f("1c", "140", "diesel", "CO2E_CTG"), "mean", 17230, 5),
        ("3.3 S3 CtG BEV [kg], low end 11.05 t", SOS, _f("1d", "130", "bev", "CO2E_CTG"), "mean", 11050, 5),
        ("3.3 S2 CtG BEV [kg], high end 11.39 t", SOS, _f("1c", "140", "bev", "CO2E_CTG"), "mean", 11390, 5),
        ("Fig.3 S1 ICEV CtG / hybrid SOS", PB, {"scenario": "Baseline", "fleet_size": "120", "powertrain": "diesel", "metric": "CO2E_CTG", "function": "total"}, "assigned_sos_share", 2.97, 0.005),
        ("Fig.3 S2 BEV CtG / hybrid SOS", PB, {"scenario": "1c", "fleet_size": "140", "powertrain": "bev", "metric": "CO2E_CTG", "function": "total"}, "assigned_sos_share", 1.99, 0.005),
    ],
    "CL27": [],
}


def table_value(root, rel, flt, col):
    with open(os.path.join(root, rel), encoding="utf-8-sig") as fh:
        hits = [r for r in csv.DictReader(fh, delimiter=";") if all(r.get(k) == v for k, v in flt.items())]
    return float(hits[0][col]) if len(hits) == 1 else None


METRICS = ["pax", "parcels", "services", "vehicle_km", "km_per_service", "km_per_service_cl",
           "co2e_wtw", "co2e_wtw_bev", "co2e_ctg", "co2e_ctg_bev", "cost_total", "wait_mean_min",
           "wait_mean_min_legs", "wait_median_s", "rejection_rate", "detour_factor", "detour_time",
           "lmd_km_share", "km_per_parcel"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--paper", required=True, choices=sorted(CHECKS))
    ap.add_argument("--root", default=HERE)
    a = ap.parse_args()
    runs = load(a.root)

    cells = {}
    for r in runs.values():
        if r["group"] != "counterfactual":
            cells.setdefault((r["group"], r["scenario"], r["fleet"], r["variant"]), []).append(r)
    with open(os.path.join(a.root, "recomputed_means.csv"), "w", newline="", encoding="utf-8") as fh:
        w = csv.writer(fh, delimiter=";")
        w.writerow(["group", "scenario", "fleet", "variant", "seed_set", "n", "seeds", "cost_source"]
                   + METRICS)
        for key in sorted(cells, key=lambda k: (k[0], k[1], int(k[2]), k[3])):
            rs = cells[key]
            subsets = {"all": rs, "1337-1339": [r for r in rs if int(r["seed"]) in S3]}
            if key[0] == "fleet" and key[1] == MOD and key[2] == "130":
                subsets["1337+2337+3337"] = [r for r in rs if int(r["seed"]) in CIRP_S3]
            for name, sub in subsets.items():
                if not sub:
                    continue
                vals = [mean_of(sub, x, a.root) for x in METRICS]
                src = "/".join(sorted({r.get("cost_source", "") for r in sub}))
                w.writerow(list(key) + [name, len(sub), "+".join(sorted(r["seed"] for r in sub)), src]
                           + ["" if v is None else "%.4f" % v for v in vals])

    out = []
    for role, label, sc, grp, key, seeds, metric, paper, tol in CHECKS[a.paper]:
        rs = select(runs, sc, grp, key, seeds)
        val = mean_of(rs, metric, a.root)
        ok = val is not None and abs(val - paper) <= tol
        out.append({"role": role, "check": label, "n": len(rs),
                    "seeds": "+".join(sorted(r["seed"] for r in rs)), "metric": metric,
                    "paper": paper, "recomputed": "" if val is None else round(val, 4),
                    "status": "match" if ok else "DIFF"})
    for label, rel, flt, col, paper, tol in TABLE_CHECKS[a.paper]:
        val = table_value(a.root, rel, flt, col)
        ok = val is not None and abs(val - paper) <= tol
        out.append({"role": "paper", "check": label + " [table]", "n": "", "seeds": rel, "metric": col,
                    "paper": paper, "recomputed": "" if val is None else round(val, 4),
                    "status": "match" if ok else "DIFF"})
    with open(os.path.join(a.root, "verification.csv"), "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=list(out[0]), delimiter=";")
        w.writeheader()
        w.writerows(out)
    for o in out:
        print(f"{o['status']:5} {o['role']:5} {o['check']:44} n={o['n']} paper={o['paper']:<9} "
              f"recomputed={o['recomputed']}")
    pp = [o for o in out if o["role"] == "paper"]
    print(f"paper values reproduced: {sum(o['status'] == 'match' for o in pp)}/{len(pp)}; "
          f"probes differing as expected: {sum(o['status'] == 'DIFF' for o in out if o['role'] == 'probe')}"
          f"/{len(out) - len(pp)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
