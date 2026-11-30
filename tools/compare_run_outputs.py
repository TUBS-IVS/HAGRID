"""Compare the result files of two MATSim runs (jsprit cache gate, spec 2026-10-01 section 9.3).

Usage:
  python tools/compare_run_outputs.py --a DIR_A --run-a RUNID_A --b DIR_B --run-b RUNID_B
         [--routed-a FILE --routed-b FILE] [--modular]
         [--arm {baseline,shareduse,modular,freight}] [--same-file-set] [--allow-field FILE:KEY]... [--allow-file NAME]...
         [--allow-missing NAME]...

Criterion (decided 2026-10-02 after the first gate run, spec section 9.3):
- Every MATSim output file is compared with its own run id replaced by "<RUN>": the DRT CSVs
  carry the run id in their first column, so two otherwise identical runs differ there.
- output_events.xml.gz is compared as a multiset of events per time step. With
  qsim.numberOfThreads > 1 the order of events WITHIN one time step changes from run to run,
  even between two fresh runs with the same seed; the events themselves do not. Verdict
  REORDERED = same events in every time step, different order in some.
- Everything else, and the routed carriers file (compared raw), must be byte-identical.

One ASCII line per file; exit code 0 only if every compared file exists in both runs and is
EQUAL (or REORDERED, for the events file only).

Per-arm mode (Lausitz v2 identity gate, plan A, task A21b): `--arm {baseline,shareduse,modular}`
selects an arm-specific mandatory list (ARMS below). Without `--arm` the legacy lists above
apply unchanged (the jsprit cache gate depends on them); `--modular` stays an alias for the old
modular list. A mandatory file missing on EITHER side is MISSING (exit 1): the side that lacks
it is the side that should have it. Per arm:
- all arms: events, DRT stats, modestats, output_plans.xml.gz, output_trips.csv.gz,
  output_legs.csv.gz (legs are mandatory everywhere: v1 runs lacked them, so a reference run
  without legs is MISSING, not silently skipped; `--allow-missing NAME` downgrades one file
  to SKIPPED when the user decides that explicitly).
- baseline: + output_carriers.xml.gz (carrier plans; no Shared-Use statistics).
- shareduse: + shareduse_channel_stats.csv, shareduse_channel_stats_iterations.csv,
  shareduse_detour_min.csv (no carrier file).
- modular: + modular_tour_stats.csv.
- freight: events, modestats, output_plans, output_trips, output_legs, output_carriers (no DRT
  statistics files: LMD and Hannover runs never write them).
- shareduse additionally lists shareduse_accepted_insertions.csv (run-id prefixed like the other
  CSVs, no run-id column; compared whole, kpis_long.csv only aggregates single columns of it).
- --same-file-set: the sets of top-level FILE names (run id stripped, subdirectories ignored) of
  both directories must be equal, except names in --allow-file; a file on one side only is
  MISSING (exit 1).
- run_metadata.json (no run-id prefix) is optional: compared when present in either run, and
  normally exempted with `--allow-file run_metadata.json`.

Exceptions (everything else in the same file is still compared):
  --allow-field FILE:KEY    CSV only (FILE = name without the run prefix, e.g.
                            modular_tour_stats.csv). KEY matches (a) a header column name -> that
                            column is masked in every row, or (b) the first-column value of a row
                            -> that row is dropped on both sides, so rows that exist on only one
                            side (added rows) are covered as well as changed values. A KEY ending
                            in '*' is a prefix pattern (chain_ratio_*); no other wildcard. Repeat
                            the option for several keys.
  --allow-file NAME         whole file exempt (verdict ALLOWED), existence not required.
                            Intended for chi instrument files whose ROW SET may change, e.g.
                            shareduse_detour_min.csv (exact-stage only after A9), and for
                            run_metadata.json.
An allowed difference is reported as `EQUAL (allowed: column:KEY, row:KEY)`. Refused with an
error: a bare '*', --allow-field on a non-CSV file or on a file not compared in the chosen arm.
Verdict AMBIGUOUS (exit 1): a KEY hits both a header column and a row key of the same file.
`unused allow-field: FILE:KEY` is printed for a pattern that never matched.
"""
import argparse
import gzip
import hashlib
import re
import sys
from pathlib import Path

EVENTS = "output_events.xml.gz"
COMMON = [EVENTS, "drt_vehicle_stats_drt.csv", "drt_customer_stats_drt.csv",
          "output_drt_legs_drt.csv", "modestats.csv"]
BASELINE_ONLY = ["output_carriers.xml.gz"]
MODULAR_ONLY = ["modular_tour_stats.csv"]
V2_COMMON = COMMON + ["output_plans.xml.gz", "output_trips.csv.gz", "output_legs.csv.gz"]
ARMS = {
    "baseline": V2_COMMON + BASELINE_ONLY,
    "shareduse": V2_COMMON + ["shareduse_channel_stats.csv", "shareduse_channel_stats_iterations.csv",
                              "shareduse_detour_min.csv", "shareduse_accepted_insertions.csv"],
    "modular": V2_COMMON + MODULAR_ONLY,
    # LMD / Hannover freight runs write no DRT statistics files
    "freight": [EVENTS, "modestats.csv", "output_plans.xml.gz", "output_trips.csv.gz",
                "output_legs.csv.gz", "output_carriers.xml.gz"],
}
OPTIONAL = ["run_metadata.json"]   # never run-id prefixed
RUN = b"<RUN>"
TIME = re.compile(rb'time="([^"]+)"')
MOD = 1 << 160


def _read(path: Path) -> bytes:
    return gzip.open(path, "rb").read() if path.suffix == ".gz" else path.read_bytes()


def _mask_id(data: bytes, run_id: str) -> bytes:
    """Replace the run id by <RUN> at token boundaries only (an id like 'ra' must not eat
    the 'ra' inside 'iteration')."""
    return re.sub(rb"(?<![A-Za-z0-9])" + re.escape(run_id.encode()) + rb"(?![A-Za-z0-9])", RUN, data)


def _event_steps(path: Path, run_id: str):
    """Per time step: (count, order-independent multiset hash, order-dependent digest)."""
    steps = {}
    with gzip.open(path, "rb") as f:
        for line in f:
            if b"<event " not in line:
                continue
            ev = _mask_id(line.strip(), run_id)
            t = TIME.search(ev).group(1)
            h = int.from_bytes(hashlib.sha1(ev).digest(), "big")
            count, total, order = steps.get(t, (0, 0, hashlib.sha1()))
            order.update(ev + b"\n")
            steps[t] = (count + 1, (total + h) % MOD, order)
    return {t: (c, s, o.digest()) for t, (c, s, o) in steps.items()}


def events_verdict(a: Path, run_a: str, b: Path, run_b: str) -> str:
    sa, sb = _event_steps(a, run_a), _event_steps(b, run_b)
    if set(sa) != set(sb) or any(sa[t][:2] != sb[t][:2] for t in sa):
        return "DIFF"
    reordered = sum(1 for t in sa if sa[t][2] != sb[t][2])
    if reordered == 0:
        return "EQUAL"
    n = sum(v[0] for v in sa.values())
    return "REORDERED (%d events, %d of %d time steps in another order)" % (n, reordered, len(sa))


def _hit(key: str, pat: str) -> bool:
    return key.startswith(pat[:-1]) if pat.endswith("*") else key == pat


def _mask_csv(data: bytes, pats):
    """Apply allow-field patterns to CSV bytes: drop rows by first-column key, blank columns by
    header name. Returns (masked lines, set of 'column:KEY'/'row:KEY' that matched). Raises
    ValueError when one KEY matches both a header column and a row key."""
    lines = data.decode("latin-1").splitlines()
    if not lines:
        return lines, set()
    sep = ";" if ";" in lines[0] or "," not in lines[0] else ","
    header = lines[0].split(sep)
    cols = {i for i, h in enumerate(header) if any(_hit(h, p) for p in pats)}
    col_used = {p for p in pats if any(_hit(h, p) for h in header)}
    row_used = set()
    out = [lines[0]]
    for ln in lines[1:]:
        cells = ln.split(sep)
        hit = [p for p in pats if _hit(cells[0], p)]
        if hit:
            row_used.update(hit)
            continue
        for i in cols:
            if i < len(cells):
                cells[i] = ""
        out.append(sep.join(cells))
    both = col_used & row_used
    if both:
        raise ValueError("allow-field key hits a column and a row: %s" % ",".join(sorted(both)))
    return out, {"column:" + k for k in col_used} | {"row:" + k for k in row_used}


def verdict(name: str, a: Path, run_a: str, b: Path, run_b: str, pats=(), allowed_file=False,
            used_out=None) -> str:
    if allowed_file:
        return "ALLOWED"
    if not a.is_file() or not b.is_file():
        return "MISSING"
    if name == EVENTS:
        return events_verdict(a, run_a, b, run_b)
    da, db = _read(a), _read(b)
    if run_a is not None:
        da, db = _mask_id(da, run_a), _mask_id(db, run_b)
    if pats and ".csv" in name:
        try:
            (la, ua), (lb, ub) = _mask_csv(da, pats), _mask_csv(db, pats)
        except ValueError:
            return "AMBIGUOUS"
        if used_out is not None:
            used_out.update((name, u.split(":", 1)[1]) for u in ua | ub)
        if da == db:
            return "EQUAL"
        if la == lb:
            return "EQUAL (allowed: %s)" % ", ".join(sorted(ua | ub))
        return "DIFF"
    return "EQUAL" if da == db else "DIFF"


def _file_set(d: Path, run_id: str) -> set:
    """Top-level file names with the run-id prefix stripped (subdirectories ignored)."""
    pre = run_id + "."
    return {f.name[len(pre):] if f.name.startswith(pre) else f.name for f in d.iterdir() if f.is_file()}


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--a", required=True)
    p.add_argument("--run-a", required=True)
    p.add_argument("--b", required=True)
    p.add_argument("--run-b", required=True)
    p.add_argument("--routed-a")
    p.add_argument("--routed-b")
    p.add_argument("--modular", action="store_true")
    p.add_argument("--arm", choices=sorted(ARMS))
    p.add_argument("--allow-field", action="append", default=[], metavar="FILE:KEY")
    p.add_argument("--allow-file", action="append", default=[], metavar="NAME")
    p.add_argument("--same-file-set", action="store_true")
    p.add_argument("--allow-missing", action="append", default=[], metavar="NAME")
    args = p.parse_args(argv)

    if args.arm:
        names = ARMS[args.arm] + OPTIONAL
    else:
        names = COMMON + (MODULAR_ONLY if args.modular else BASELINE_ONLY)

    allow = {}
    for spec in args.allow_field:
        f, _, k = spec.partition(":")
        if not f or not k:
            p.error("--allow-field needs FILE:KEY, got %r" % spec)
        if k.rstrip("*") == "":
            p.error("--allow-field %r: a bare '*' (empty prefix) would allow everything" % spec)
        if ".csv" not in f:
            p.error("--allow-field %r: only CSV files support field exceptions (use --allow-file)" % spec)
        if f not in names:
            p.error("--allow-field %r: %s is not compared in this mode" % (spec, f))
        allow.setdefault(f, []).append(k)

    pairs = []
    for n in names:
        if n in OPTIONAL:
            fa, fb, ra, rb = Path(args.a) / n, Path(args.b) / n, None, None
            if not fa.is_file() and not fb.is_file():
                continue
        else:
            fa, fb = Path(args.a) / f"{args.run_a}.{n}", Path(args.b) / f"{args.run_b}.{n}"
            ra, rb = args.run_a, args.run_b
        pairs.append((n, fa, ra, fb, rb))
    if args.routed_a and args.routed_b:
        # raw: the routed carriers file must be byte-identical as it stands
        pairs.append(("lmd_carriers_routed.xml", Path(args.routed_a), None, Path(args.routed_b), None))

    bad = 0
    used = set()
    for name, fa, ra, fb, rb in pairs:
        v = verdict(name, fa, ra, fb, rb, allow.get(name, ()), name in args.allow_file, used)
        if v == "MISSING" and name in args.allow_missing:
            v = "SKIPPED"
        print(f"{v:8s} {name}")
        bad += not (v.startswith("EQUAL") or v in ("ALLOWED", "SKIPPED")
                    or (name == EVENTS and v.startswith("REORDERED")))
    for f, keys in sorted(allow.items()):
        for k in keys:
            if (f, k) not in used:
                print(f"unused allow-field: {f}:{k}")
    if args.same_file_set:
        sa, sb = _file_set(Path(args.a), args.run_a), _file_set(Path(args.b), args.run_b)
        for n in sorted((sa ^ sb) - set(args.allow_file)):
            print(f"{'MISSING':8s} {n} (only in {'A' if n in sa else 'B'})")
            bad += 1
    print("ALL EQUAL" if bad == 0 else f"{bad} file(s) not equal")
    return 0 if bad == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
