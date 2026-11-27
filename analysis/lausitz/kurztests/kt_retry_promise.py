# -*- coding: utf-8 -*-
"""Two short tests on finished v2 runs, final iteration only (BACKLOG 2026-11-26).

A) 1c retry loop: how many insertion attempts does a parcel segment need?
   Source: <prefix>.drt_events_filtered.txt ("DrtRequest submitted" against
   "PassengerRequest scheduled"), <prefix>.shareduse_detour_min.csv (exact-stage evaluations).
   attempts = floor(pending / retryInterval) + 1 is derived from the pending time, it is
   not logged: the retry queue emits no event.

B) Promise adherence: how often is a passenger picked up after latestDepartureTime or dropped
   off after latestArrivalTime? The dispatcher only schedules insertions that respect both
   under ITS travel-time estimate, so a violation in the simulation is estimate error (or stop
   time), not a later insertion. Source: <prefix>.output_drt_legs_drt.csv, and MATSim's own
   <prefix>.output_waitTimeComparison_drt.csv (wait estimated at scheduling against actual).

Stdlib only, ASCII output. Usage:
    python -I -u kt_retry_promise.py <data_dir>
with <data_dir>/<label>/<prefix>.<file> as copied from the run folders.
"""
import csv
import math
import re
import sys
from pathlib import Path

RETRY_INTERVAL_S = 300.0   # DrtConfigComposer: retry.setRetryInterval(300)
PARCEL_PREFIX = "parcel_"
ATTR = re.compile(r'(\w+)="([^"]*)"')


def quantile(values, q):
    if not values:
        return float("nan")
    s = sorted(values)
    pos = (len(s) - 1) * q
    lo = int(math.floor(pos))
    hi = int(math.ceil(pos))
    return s[lo] + (s[hi] - s[lo]) * (pos - lo)


def find(run_dir, suffix):
    hits = sorted(run_dir.glob("*." + suffix))
    return hits[0] if hits else None


def read_csv(path):
    with open(path, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f, delimiter=";"))


def retry_test(run_dir):
    ev = find(run_dir, "drt_events_filtered.txt")
    if ev is None:
        print("  no event extract, skipped")
        return
    submitted, scheduled, rejected = {}, {}, set()
    with open(ev, encoding="utf-8") as f:
        for line in f:
            if 'type="DrtRequest submitted"' in line:
                a = dict(ATTR.findall(line))
                submitted[a["request"]] = (float(a["time"]), a["person"])
            elif 'type="PassengerRequest scheduled"' in line:
                a = dict(ATTR.findall(line))
                scheduled.setdefault(a["request"], float(a["time"]))
            elif 'type="PassengerRequest rejected"' in line:
                a = dict(ATTR.findall(line))
                rejected.add(a["request"])
    pax = [r for r, (_, p) in submitted.items() if not p.startswith(PARCEL_PREFIX)]
    par = [r for r, (_, p) in submitted.items() if p.startswith(PARCEL_PREFIX)]
    pending = []
    attempts_by_person = {}
    unscheduled = 0
    for r in par:
        t0, person = submitted[r]
        if r not in scheduled:
            unscheduled += 1
            continue
        d = scheduled[r] - t0
        pending.append(d)
        attempts_by_person[person] = int(math.floor(d / RETRY_INTERVAL_S)) + 1
    attempts = list(attempts_by_person.values())
    retries = sum(a - 1 for a in attempts)
    first_try = sum(1 for a in attempts if a == 1)
    print("  requests submitted: passengers %d, parcel segments %d" % (len(pax), len(par)))
    print("  passenger requests rejected: %d" % len([r for r in pax if r in rejected]))
    print("  parcel segments never scheduled: %d" % unscheduled)
    print("  parcel pending time [s]: median %.0f, p90 %.0f, p99 %.0f, max %.0f"
          % (quantile(pending, 0.5), quantile(pending, 0.9), quantile(pending, 0.99),
             max(pending) if pending else float("nan")))
    print("  scheduled at first offer (pending < %d s): %d of %d = %.1f %%"
          % (RETRY_INTERVAL_S, first_try, len(attempts),
             100.0 * first_try / max(1, len(attempts))))
    print("  derived retries (all segments): %d" % retries)
    total = len(pax) + len(par) + retries
    print("  insertion searches: passengers %d + parcel first offers %d + parcel retries %d = %d"
          % (len(pax), len(par), retries, total))
    print("  share of searches that are parcel retries: %.2f %%" % (100.0 * retries / total))
    print("  share of searches that are parcel offers at all: %.1f %%"
          % (100.0 * (len(par) + retries) / total))

    det = find(run_dir, "shareduse_detour_min.csv")
    if det is not None:
        rows = read_csv(det)
        evals = [int(r["evaluations"]) for r in rows]
        print("  detour file: %d segments, exact-stage evaluations total %d, "
              "median %.0f, p90 %.0f, max %d"
              % (len(rows), sum(evals), quantile(evals, 0.5), quantile(evals, 0.9),
                 max(evals) if evals else 0))
        # Positive control for the join: every segment of the detour file must be known here.
        joined = [(attempts_by_person.get(r["segment"]), int(r["evaluations"])) for r in rows]
        unmatched = sum(1 for a, _ in joined if a is None)
        print("  join control: %d of %d detour segments without an attempt count"
              % (unmatched, len(rows)))
        multi = [(a, e) for a, e in joined if a is not None and a > 1]
        if multi:
            print("  segments with retries: %d, their evaluations: median %.0f"
                  % (len(multi), quantile([e for _, e in multi], 0.5)))
        # An attempt can only have run the path search if at least one candidate reached the
        # exact stage, and every such attempt adds at least one evaluation. So min(attempts,
        # evaluations) bounds the attempts WITH a path search from above, per segment.
        bound = sum(min(a, e) for a, e in joined if a is not None)
        print("  parcel attempts that can have run a path search: at most %d of %d "
              "(passenger requests: at most %d)" % (bound, len(par) + retries, len(pax)))
        print("  => parcel share of path-search rounds: at most %.1f %%"
              % (100.0 * bound / (bound + len(pax))))

    # Control for the derivation: retries fire on the 300 s grid, so pending mod 300 of a
    # retried segment must sit at the grid offset, not spread over the interval.
    mods = sorted(d % RETRY_INTERVAL_S for d in pending if d >= RETRY_INTERVAL_S)
    if mods:
        print("  grid control: pending mod 300 of retried segments: min %.0f, median %.0f, "
              "max %.0f" % (mods[0], quantile(mods, 0.5), mods[-1]))

    # Who waits: segment size and submission time of retried against first-offer segments.
    size = {}
    with open(ev, encoding="utf-8") as f:
        for line in f:
            if 'type="DrtRequest submitted"' in line and PARCEL_PREFIX in line:
                a = dict(ATTR.findall(line))
                m = re.search(r"parcels=(\d+)", a.get("load", ""))
                if m:
                    size[a["person"]] = (int(m.group(1)), float(a["time"]))
    first = [size[p] for p, a in attempts_by_person.items() if a == 1 and p in size]
    again = [size[p] for p, a in attempts_by_person.items() if a > 1 and p in size]
    if first and again:
        print("  parcels per segment: first offer mean %.1f (max %d), retried mean %.1f (max %d)"
              % (sum(s for s, _ in first) / len(first), max(s for s, _ in first),
                 sum(s for s, _ in again) / len(again), max(s for s, _ in again)))
        print("  parcels in retried segments: %d of %d"
              % (sum(s for s, _ in again), sum(s for s, _ in first) + sum(s for s, _ in again)))
        print("  retried share by submission half hour:")
        slots = {}
        for p, a in attempts_by_person.items():
            if p not in size:
                continue
            k = int(size[p][1] // 1800)
            n_all, n_re = slots.get(k, (0, 0))
            slots[k] = (n_all + 1, n_re + (1 if a > 1 else 0))
        for k in sorted(slots):
            n_all, n_re = slots[k]
            print("      %02d:%02d  %4d segments, %4d retried = %5.1f %%"
                  % (k // 2, 30 * (k % 2), n_all, n_re, 100.0 * n_re / n_all))
    ch = find(run_dir, "shareduse_channel_stats.csv")
    if ch is not None:
        kv = {r["metric"]: r["value"] for r in read_csv(ch)}
        for k in ("segments_submitted", "segments_delivered", "chi_blocked_segments",
                  "chi_blocked_insertion_attempts", "mean_time_to_delivery_s"):
            print("  channel stats %s = %s" % (k, kv.get(k, "n/a")))


def promise_test(run_dir):
    legs_path = find(run_dir, "output_drt_legs_drt.csv")
    if legs_path is None:
        print("  no legs file, skipped")
        return
    legs = [r for r in read_csv(legs_path) if not r["personId"].startswith(PARCEL_PREFIX)]
    n = len(legs)
    late_pick, late_arr, slack_pick = [], [], []
    for r in legs:
        pickup = float(r["departureTime"]) + float(r["waitTime"])
        dp = pickup - float(r["latestDepartureTime"])
        da = float(r["arrivalTime"]) - float(r["latestArrivalTime"])
        slack_pick.append(-dp)
        if dp > 0:
            late_pick.append(dp)
        if da > 0:
            late_arr.append(da)
    waits = [float(r["waitTime"]) for r in legs]
    print("  passenger rides: %d (control: mean wait %.1f s, median %.1f s)"
          % (n, sum(waits) / n, quantile(waits, 0.5)))
    for name, late in (("pickup after latestDepartureTime", late_pick),
                       ("arrival after latestArrivalTime", late_arr)):
        over60 = sum(1 for v in late if v > 60)
        over300 = sum(1 for v in late if v > 300)
        print("  %s: %d = %.2f %% (>60 s: %d = %.2f %%, >300 s: %d = %.2f %%)"
              % (name, len(late), 100.0 * len(late) / n, over60, 100.0 * over60 / n,
                 over300, 100.0 * over300 / n))
        if late:
            print("      lateness of those [s]: median %.0f, p90 %.0f, max %.0f"
                  % (quantile(late, 0.5), quantile(late, 0.9), max(late)))
    print("  remaining pickup slack [s] (latestDeparture - pickup): p5 %.0f, median %.0f"
          % (quantile(slack_pick, 0.05), quantile(slack_pick, 0.5)))

    wc = find(run_dir, "output_waitTimeComparison_drt.csv")
    if wc is None:
        return
    pax_requests = {r["requestId"] for r in legs}
    rows = [r for r in read_csv(wc) if r["RequestId"] in pax_requests]
    dev = [float(r["deviate"]) for r in rows]
    if not dev:
        return
    m = len(dev)
    print("  wait estimated at scheduling against actual, %d passenger requests "
          "(join control: %d rides without a row):" % (m, n - m))
    print("      deviation actual - estimate [s]: mean %.1f, median %.1f, p90 %.0f, p99 %.0f, "
          "max %.0f" % (sum(dev) / m, quantile(dev, 0.5), quantile(dev, 0.9),
                        quantile(dev, 0.99), max(dev)))
    for lim in (60, 180, 300):
        k = sum(1 for v in dev if v > lim)
        print("      later than estimated by more than %d s: %d = %.1f %%"
              % (lim, k, 100.0 * k / m))
    k = sum(1 for v in dev if v < -60)
    print("      earlier than estimated by more than 60 s: %d = %.1f %%" % (k, 100.0 * k / m))


def main():
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    data = Path(sys.argv[1])
    for run_dir in sorted(p for p in data.iterdir() if p.is_dir()):
        print("=== " + run_dir.name)
        print(" A) retry loop")
        retry_test(run_dir)
        print(" B) promise adherence (passengers only)")
        promise_test(run_dir)
    return 0


if __name__ == "__main__":
    sys.exit(main())
