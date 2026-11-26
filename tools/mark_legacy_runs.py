"""List (and optionally mark) finished MATSim run folders that have no run_metadata.json.

The Java overwrite guard (FinishedRunDetector) refuses to start over a run folder that holds a
finished run. Runs finished before run_metadata.json existed have no such file, so they get a
LEGACY_FINISHED.marker instead. Criteria mirror the Java detector for folders WITHOUT
run_metadata.json and WITHOUT marker: a *output_plans.xml.gz file, or the last iteration folder
ITERS/it.<N> (N parsed from the folder name part "_iter<N>_"; without that part only output_plans counts). Aborted runs (lower iteration only) are listed separately and never marked.

Usage: python -u tools/mark_legacy_runs.py <outputRoot> [--apply]
Without --apply nothing is written.
"""
import argparse
import re
import sys
from pathlib import Path

MARKER = "LEGACY_FINISHED.marker"
METADATA = "run_metadata.json"


def reason(run_dir):
    """Return the reason a folder would be marked, or None. Mirrors FinishedRunDetector."""
    if (run_dir / METADATA).exists() or (run_dir / MARKER).exists():
        return None
    if any(p.name.endswith("output_plans.xml.gz") for p in run_dir.iterdir() if p.is_file()):
        return "output_plans"
    iters = run_dir / "ITERS"
    if not iters.is_dir():
        return None
    m = re.search(r"_iter(\d+)_", run_dir.name)
    if not m:
        return None  # last iteration unknown (e.g. ABORTED_/CRASHED_ renames): never guess
    last = "it." + m.group(1)
    return "ITERS/" + last if (iters / last).is_dir() else None


def scan(output_root):
    """Return (to_mark, unfinished): lists of (path, reason) / path for run folders under root."""
    to_mark, unfinished = [], []
    for run_dir in sorted(p for p in Path(output_root).iterdir() if p.is_dir()):
        if (run_dir / METADATA).exists() or (run_dir / MARKER).exists():
            continue
        r = reason(run_dir)
        if r:
            to_mark.append((run_dir, r))
        elif (run_dir / "ITERS").is_dir():
            unfinished.append(run_dir)
    return to_mark, unfinished


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("output_root")
    ap.add_argument("--apply", action="store_true", help="write the marker files")
    args = ap.parse_args(argv)
    root = Path(args.output_root)
    if not root.is_dir():
        print("not a directory: %s" % root, file=sys.stderr)
        return 2
    to_mark, unfinished = scan(root)
    for path, why in to_mark:
        print("%s\t%s\t%s" % ("MARK" if args.apply else "WOULD MARK", path, why))
        if args.apply:
            (path / MARKER).write_text(
                "finished run without run_metadata.json; written by tools/mark_legacy_runs.py\n",
                encoding="ascii")
    for path in unfinished:
        print("SKIP (ITERS but last iteration missing)\t%s" % path)
    print("%d folder(s) %s, %d skipped" % (
        len(to_mark), "marked" if args.apply else "would be marked", len(unfinished)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
