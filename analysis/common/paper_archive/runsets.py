"""Run sets behind the two Lausitz papers (CIRP LCE 2027, City Logistics 2027).

Source of truth for tags and seed sets: docs/PAPER-RUNS.md (state 2026-11-03/06).
Each entry: (run_dir_name, scenario label, group, fleet, seed, variant).
"""

FLEETS = (100, 110, 120, 130, 140, 150)
SEEDS5 = (1337, 1338, 1339, 1340, 1341)
SUFFIX = "_iter250_jsprit100"


def _row(prefix, tag, label, group, fleet, seed, variant, suffix=SUFFIX):
    return {
        "run_dir": f"{prefix}_13052025_{tag}{suffix}",
        "short": tag,
        "scenario": label,
        "group": group,
        "fleet": fleet,
        "seed": seed,
        "variant": variant,
    }


def fleet_curves():
    """S1/S2/S3 (S-BAS/S-CH/S-MOD) x DRT fleet 100..150 x five seeds = 90 runs."""
    rows = []
    for f in FLEETS:
        for s in SEEDS5:
            tag = f"b{f}rgs" if s == 1337 else f"b{f}rgs_s{s}"
            rows.append(_row("DRT_BASELINE", tag, "S1 baseline", "fleet", f, s, "operating point"))
    for f in FLEETS:
        for s in SEEDS5:
            rows.append(_row("DRT_SHAREDUSE", f"d1c_f{f}_c900_i250_s{s}", "S2 cargo-hitching",
                             "fleet", f, s, "chi=900 s"))
    for f in FLEETS:
        if f == 120:
            seeds = (1337, 1338, 1339, 1340, 3337)
        elif f == 130:
            seeds = (1337, 1338, 1339, 2337, 3337)
        else:
            seeds = SEEDS5
        for s in seeds:
            tag = "d1d_f130_d30_th02" if (f == 130 and s == 1337) else f"d1d_f{f}_d30_s{s}"
            rows.append(_row("DRT_MODULAR", tag, "S3 modular", "fleet", f, s, "tour 3 h"))
    return rows


def sensitivities():
    """City Logistics one-at-a-time sensitivities (chi in S-CH, tour duration in S-MOD)."""
    rows = []
    for chi, seeds in ((600, SEEDS5[:3]), (750, SEEDS5), (1200, SEEDS5[:3])):
        for s in seeds:
            rows.append(_row("DRT_SHAREDUSE", f"d1c_f140_c{chi}_i250_s{s}", "S2 cargo-hitching",
                             "sens_chi", 140, s, f"chi={chi} s"))
    for s in (1337, 1338, 1339, 2337, 3337):
        rows.append(_row("DRT_MODULAR", f"d1d_f130_d20_s{s}", "S3 modular", "sens_tour", 130, s,
                         "tour 2 h"))
    for s in SEEDS5[:3]:
        rows.append(_row("DRT_MODULAR", f"d1d_f130_d70_s{s}", "S3 modular", "sens_tour", 130, s,
                         "tour 7 h"))
    return rows


def counterfactuals():
    """Warm replays with (wp) / without (np) parcel agents for S-CH parcel-attributed km."""
    rows = []
    for plans, chi in (("c7", 900), ("x600", 600), ("x750", 750), ("x1200", 1200)):
        for s in SEEDS5[:3]:
            for side in ("wp", "np"):
                tag = f"cw_{plans}_s{s}_{side}"
                rows.append(_row("DRT_SHAREDUSE", tag, "S2 cargo-hitching", "counterfactual",
                                 140, s, f"chi={chi} s replay {side}", suffix="_iter3_jsprit100"))
    return rows


PAPERS = {
    "CIRP27": fleet_curves,
    "CL27": lambda: fleet_curves() + sensitivities() + counterfactuals(),
}
