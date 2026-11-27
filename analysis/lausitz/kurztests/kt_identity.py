# -*- coding: utf-8 -*-
"""Are two short-test arms the same run? Compares the unpacked tables of two arm folders.

  iteration leg tables (iters/it<N>.drt_legs_drt.csv): byte for byte, and as a sorted set of rows
      when the bytes differ (event order inside a time step is not guaranteed)
  run tables (customer, vehicle, channel per iteration): row by row without the runId column

Timing is reported next to it (mobsim seconds per iteration from the stopwatch) but is not part
of the verdict. Stdlib only, ASCII output. Usage:
    python -I -u kt_identity.py <arm_dir_a> <arm_dir_b>
Exit code 0 = identical, 1 = different, 2 = nothing to compare.
"""
import csv
import hashlib
import sys
from pathlib import Path

RUN_TABLES = ("drt_customer_stats_drt.csv", "drt_vehicle_stats_drt.csv",
              "shareduse_channel_stats_iterations.csv")


def find(run_dir, suffix):
    hits = sorted(run_dir.glob("*." + suffix))
    return hits[0] if hits else None


def rows_without_run_id(path):
    with open(path, newline="", encoding="utf-8") as f:
        table = list(csv.reader(f, delimiter=";"))
    if table and table[0] and table[0][0] == "runId":
        table = [r[1:] for r in table]
    return table


def mobsim_seconds(run_dir):
    sw = find(run_dir, "stopwatch.csv")
    if sw is None:
        return {}
    with open(sw, newline="", encoding="utf-8") as f:
        table = list(csv.reader(f, delimiter=";"))
    col = table[0].index("mobsim")
    out = {}
    for row in table[1:]:
        if row and row[0].isdigit() and len(row) > col and row[col].count(":") == 2:
            h, m, s = row[col].split(":")
            out[int(row[0])] = int(h) * 3600 + int(m) * 60 + int(s)
    return out


def main():
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    a, b = Path(sys.argv[1]), Path(sys.argv[2])
    print("A = %s\nB = %s" % (a.name, b.name))
    compared = 0
    different = 0

    legs_a = {p.name: p for p in (a / "iters").glob("it*.drt_legs_drt.csv")}
    legs_b = {p.name: p for p in (b / "iters").glob("it*.drt_legs_drt.csv")}
    common = sorted(set(legs_a) & set(legs_b), key=lambda n: int(n[2:].split(".")[0]))
    only = sorted(set(legs_a) ^ set(legs_b))
    if only:
        print("  leg tables in one arm only: " + ", ".join(only))
    byte_same = sorted_same = 0
    rows_total = 0
    for name in common:
        ba, bb = legs_a[name].read_bytes(), legs_b[name].read_bytes()
        compared += 1
        rows_total += ba.count(b"\n")
        if hashlib.sha256(ba).digest() == hashlib.sha256(bb).digest():
            byte_same += 1
        elif sorted(ba.splitlines()) == sorted(bb.splitlines()):
            sorted_same += 1
        else:
            different += 1
            la, lb = ba.splitlines(), bb.splitlines()
            diff = len(set(la) ^ set(lb))
            print("  DIFFERENT %s: %d rows against %d, %d rows in one arm only" % (name, len(la), len(lb), diff))
    print("  iteration leg tables: %d compared (%d rows in A), %d byte-identical, %d identical as a"
          " set of rows, %d different" % (len(common), rows_total, byte_same, sorted_same,
                                          len(common) - byte_same - sorted_same))

    for suffix in RUN_TABLES:
        pa, pb = find(a, suffix), find(b, suffix)
        if pa is None or pb is None:
            print("  %s: missing in %s" % (suffix, "A" if pa is None else "B"))
            continue
        ta, tb = rows_without_run_id(pa), rows_without_run_id(pb)
        compared += 1
        if ta == tb:
            print("  %s: identical (%d rows)" % (suffix, len(ta)))
        else:
            different += 1
            bad = [i for i in range(min(len(ta), len(tb))) if ta[i] != tb[i]]
            print("  DIFFERENT %s: %d against %d rows, first differing row %s"
                  % (suffix, len(ta), len(tb), bad[0] if bad else "(length only)"))

    ma, mb = mobsim_seconds(a), mobsim_seconds(b)
    its = sorted(set(ma) & set(mb))
    if its:
        late = [i for i in its if i >= 8] or its
        sa, sb = sum(ma[i] for i in its), sum(mb[i] for i in its)
        print("  mobsim seconds, all %d iterations: A %d, B %d (B/A %.2f) ; iterations %d-%d: A %.1f, B %.1f"
              " per iteration (B/A %.2f)"
              % (len(its), sa, sb, sb / sa if sa else float("nan"), late[0], late[-1],
                 sum(ma[i] for i in late) / len(late), sum(mb[i] for i in late) / len(late),
                 sum(mb[i] for i in late) / max(1, sum(ma[i] for i in late))))
    if compared == 0:
        print("VERDICT: nothing to compare")
        return 2
    print("VERDICT: " + ("IDENTICAL" if different == 0 else "DIFFERENT (%d of %d tables)" % (different, compared)))
    return 0 if different == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
