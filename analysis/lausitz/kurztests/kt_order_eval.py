# -*- coding: utf-8 -*-
"""Evaluation of the 1c parcel-order short test (BACKLOG 2026-11-26).

Arms (12 cold iterations each, tag kt_<arm>_s<seed>):
    ref    L2r spec unchanged
    sweep  parcel segments submitted in angular order around the depot
    cap8   at most 8 parcels per segment instead of 20
    jfr    ref with the flight recorder on, same seed as ref_s1337 (repeat)

Per arm the script takes the mean over the iteration window (default 8-12) of:
  passengers only (iteration leg tables): rides, wait mean / median / p95, in-vehicle time,
      detour factor
  parcels (iteration leg tables + channel table): segments, wait at the depot, time from
      submission to drop-off, delivered / late / undelivered parcels
  fleet (vehicle table): total km, empty share
  runtime (stopwatch): mobsim seconds per iteration
and from the final iteration only (event extract): share of segments scheduled at the first
offer. The customer table of MATSim mixes passengers and parcel persons and is NOT used for
the comparison: cap8 changes the number of parcel "rides", so its means shift mechanically.

Reading rule, fixed before the data: an effect counts as visible if it has the same sign for
both seeds and the smaller of the two is larger than both noise references, the seed spread
of the reference (|ref_s1337 - ref_s1338|) and the same-seed repeat (|jfr_s1337 - ref_s1337|).
With two seeds this is a screen, not a test.

Stdlib only, ASCII output. Usage:
    python -I -u kt_order_eval.py <data_dir> [first_iter last_iter]
with <data_dir>/kt_<arm>_s<seed>/ as unpacked from kt_results.zip (sim/kt_pack.ps1).
"""
import csv
import math
import re
import sys
from pathlib import Path

PARCEL_PREFIX = "parcel_"
RETRY_INTERVAL_S = 300.0
ATTR = re.compile(r'(\w+)="([^"]*)"')
ARM_DIR = re.compile(r"^kt_([a-z0-9]+)_s(\d+)$")
NAN = float("nan")


def quantile(values, q):
    if not values:
        return NAN
    s = sorted(values)
    pos = (len(s) - 1) * q
    lo = int(math.floor(pos))
    hi = int(math.ceil(pos))
    return s[lo] + (s[hi] - s[lo]) * (pos - lo)


def mean(values):
    values = [v for v in values if not math.isnan(v)]
    return sum(values) / len(values) if values else NAN


def find(run_dir, suffix):
    hits = sorted(run_dir.glob("*." + suffix))
    return hits[0] if hits else None


def read_csv(path):
    with open(path, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f, delimiter=";"))


def hms(text):
    parts = text.strip().split(":")
    if len(parts) != 3:
        return NAN
    return int(parts[0]) * 3600 + int(parts[1]) * 60 + int(parts[2])


def legs_metrics(path):
    rows = read_csv(path)
    pax = [r for r in rows if not r["personId"].startswith(PARCEL_PREFIX)]
    par = [r for r in rows if r["personId"].startswith(PARCEL_PREFIX)]
    out = {}
    if pax:
        waits = [float(r["waitTime"]) for r in pax]
        out["pax rides"] = float(len(pax))
        out["pax wait mean [s]"] = mean(waits)
        out["pax wait median [s]"] = quantile(waits, 0.5)
        out["pax wait p95 [s]"] = quantile(waits, 0.95)
        out["pax in-vehicle mean [s]"] = mean([float(r["inVehicleTravelTime"]) for r in pax])
        direct = sum(float(r["directTravelDistance_m"]) for r in pax)
        out["pax detour factor"] = (sum(float(r["travelDistance_m"]) for r in pax) / direct
                                    if direct > 0 else NAN)
    if par:
        out["parcel segments picked up"] = float(len(par))
        out["parcel wait at depot mean [s]"] = mean([float(r["waitTime"]) for r in par])
        out["parcel submit to drop-off mean [s]"] = mean(
            [float(r["arrivalTime"]) - float(r["departureTime"]) for r in par])
    return out


def window_rows(path, first, last, key="iteration"):
    return [r for r in read_csv(path) if first <= int(r[key]) <= last]


def first_offer(run_dir):
    """Final iteration: share of parcel segments scheduled before the first retry."""
    ev = find(run_dir, "drt_events_filtered.txt")
    if ev is None:
        return {}
    submitted, scheduled = {}, {}
    with open(ev, encoding="utf-8") as f:
        for line in f:
            if 'type="DrtRequest submitted"' in line and PARCEL_PREFIX in line:
                a = dict(ATTR.findall(line))
                if a["person"].startswith(PARCEL_PREFIX):
                    m = re.search(r"parcels=(\d+)", a.get("load", ""))
                    submitted[a["request"]] = (float(a["time"]), int(m.group(1)) if m else 0)
            elif 'type="PassengerRequest scheduled"' in line:
                a = dict(ATTR.findall(line))
                scheduled.setdefault(a["request"], float(a["time"]))
    pending = [(scheduled[r] - t0, n) for r, (t0, n) in submitted.items() if r in scheduled]
    if not pending:
        return {}
    retried = [(d, n) for d, n in pending if d >= RETRY_INTERVAL_S]
    parcels = sum(n for _, n in pending)
    return {
        "final: segments submitted": float(len(submitted)),
        "final: segments never scheduled": float(len(submitted) - len(pending)),
        "final: scheduled at first offer [%]": 100.0 * (len(pending) - len(retried)) / len(pending),
        "final: parcels in retried segments [%]": (100.0 * sum(n for _, n in retried) / parcels
                                                   if parcels else NAN),
        "final: pending p90 [s]": quantile([d for d, _ in pending], 0.9),
    }


def arm_metrics(run_dir, first, last):
    """Returns (window means, per-iteration values of the window, notes)."""
    per_iter = {}
    notes = []

    def add(name, value):
        per_iter.setdefault(name, []).append(value)

    iters_dir = run_dir / "iters"
    leg_files = []
    for it in range(first, last + 1):
        p = iters_dir / ("it%d.drt_legs_drt.csv" % it)
        if p.exists():
            leg_files.append(p)
    if len(leg_files) != last - first + 1:
        notes.append("iteration leg tables: %d of %d" % (len(leg_files), last - first + 1))
    for p in leg_files:
        for k, v in legs_metrics(p).items():
            add(k, v)

    veh = find(run_dir, "drt_vehicle_stats_drt.csv")
    if veh is None:
        notes.append("no vehicle table")
    else:
        for r in window_rows(veh, first, last):
            add("fleet km", float(r["totalDistance"]) / 1000.0)
            add("fleet empty share [%]", 100.0 * float(r["totalEmptyDistance"])
                / float(r["totalDistance"]))

    ch = find(run_dir, "shareduse_channel_stats_iterations.csv")
    if ch is None:
        notes.append("no channel table")
    else:
        for r in window_rows(ch, first, last):
            add("segments submitted", float(r["segments_submitted"]))
            add("parcels submitted", float(r["parcels_submitted"]))
            add("parcels delivered", float(r["parcels_delivered"]))
            add("parcels delivered late", float(r["parcels_delivered_late"]))
            add("parcels undelivered", float(r["parcels_undelivered"]))
            add("chi-blocked insertion attempts", float(r["chi_blocked_insertion_attempts"]))

    sw = find(run_dir, "stopwatch.csv")
    if sw is None:
        notes.append("no stopwatch")
    else:
        # The stopwatch header names its first and its last column "iteration"; read by index.
        with open(sw, newline="", encoding="utf-8") as f:
            table = list(csv.reader(f, delimiter=";"))
        col = table[0].index("mobsim")
        for row in table[1:]:
            if row and row[0].isdigit() and first <= int(row[0]) <= last and len(row) > col:
                add("mobsim [s]", hms(row[col]))

    cs = find(run_dir, "drt_customer_stats_drt.csv")
    if cs is not None:
        done = [int(r["iteration"]) for r in read_csv(cs)]
        if not done or max(done) < last:
            notes.append("customer table ends at iteration %s" % (max(done) if done else "-"))
        for r in window_rows(cs, first, last):
            add("rejections (all requests)", float(r["rejections"]))

    means = {k: mean(v) for k, v in per_iter.items()}
    means.update(first_offer(run_dir))
    return means, per_iter, notes


def sd(values):
    values = [v for v in values if not math.isnan(v)]
    if len(values) < 2:
        return NAN
    m = sum(values) / len(values)
    return math.sqrt(sum((v - m) ** 2 for v in values) / (len(values) - 1))


def fmt(v):
    if v is None or math.isnan(v):
        return "n/a"
    if abs(v) >= 1000:
        return "%.0f" % v
    if abs(v) >= 100:
        return "%.1f" % v
    return "%.2f" % v


def main():
    if len(sys.argv) not in (2, 4):
        print(__doc__)
        return 2
    data = Path(sys.argv[1])
    first, last = (int(sys.argv[2]), int(sys.argv[3])) if len(sys.argv) == 4 else (8, 12)
    arms = {}
    for d in sorted(p for p in data.iterdir() if p.is_dir()):
        m = ARM_DIR.match(d.name)
        if m:
            arms[(m.group(1), m.group(2))] = d
    if not arms:
        print("no arm folders kt_<arm>_s<seed> below " + str(data))
        return 2
    print("window: iterations %d-%d ; arms: %s"
          % (first, last, ", ".join("%s_s%s" % k for k in arms)))
    results, spread = {}, {}
    for key, d in arms.items():
        means, per_iter, notes = arm_metrics(d, first, last)
        results[key] = means
        spread[key] = {k: sd(v) for k, v in per_iter.items()}
        for n in notes:
            print("  NOTE %s_s%s: %s" % (key[0], key[1], n))

    metrics = []
    for means in results.values():
        for k in means:
            if k not in metrics:
                metrics.append(k)

    print()
    print("== Arm means over the window (final-iteration rows marked 'final:')")
    cols = list(arms)
    print("%-38s" % "metric" + "".join("%14s" % ("%s_s%s" % c) for c in cols))
    for k in metrics:
        print("%-38s" % k + "".join("%14s" % fmt(results[c].get(k, NAN)) for c in cols))

    seeds = sorted({s for _, s in arms})
    ref_seeds = [s for s in seeds if ("ref", s) in results]
    print()
    print("== Effects against the reference of the same seed, with noise references")
    print("   seed spread = |ref - ref| across seeds ; repeat = |jfr - ref| at the same seed ;")
    print("   iter sd = standard deviation over the window inside the reference (mean of seeds)")
    head = "%-38s" % "metric"
    test_arms = [a for a in sorted({a for a, _ in arms}) if a not in ("ref", "jfr")]
    for a in test_arms:
        for s in ref_seeds:
            head += "%15s" % ("%s-ref s%s" % (a, s))
    head += "%12s%10s%10s" % ("seed spread", "repeat", "iter sd")
    for a in test_arms:
        head += "  %-14s" % (a + " verdict")
    print(head)
    for k in metrics:
        refs = [results[("ref", s)].get(k, NAN) for s in ref_seeds]
        seed_spread = abs(refs[0] - refs[1]) if len(refs) >= 2 else NAN
        repeats = [abs(results[("jfr", s)].get(k, NAN) - results[("ref", s)].get(k, NAN))
                   for s in ref_seeds if ("jfr", s) in results]
        repeat = repeats[0] if repeats else NAN
        iter_sd = mean([spread[("ref", s)].get(k, NAN) for s in ref_seeds])
        line = "%-38s" % k
        verdicts = []
        for a in test_arms:
            effs = []
            for s in ref_seeds:
                e = (results[(a, s)].get(k, NAN) - results[("ref", s)].get(k, NAN)
                     if (a, s) in results else NAN)
                effs.append(e)
                line += "%15s" % ("n/a" if math.isnan(e) else "%+.2f" % e)
            noise = [v for v in (seed_spread, repeat) if not math.isnan(v)]
            if len(effs) < 2 or any(math.isnan(e) for e in effs) or len(noise) < 2:
                verdicts.append("incomplete")
            elif all(e == 0 for e in effs):
                verdicts.append("no change")
            elif (effs[0] > 0) == (effs[1] > 0) and min(abs(e) for e in effs) > max(noise):
                verdicts.append("visible " + ("+" if effs[0] > 0 else "-"))
            else:
                verdicts.append("within noise")
        line += "%12s%10s%10s" % (fmt(seed_spread), fmt(repeat), fmt(iter_sd))
        for v in verdicts:
            line += "  %-14s" % v
        print(line)
    return 0


if __name__ == "__main__":
    sys.exit(main())
