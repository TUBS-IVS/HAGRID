"""Structural comparison of two run_metadata.json files.

Usage:
  python tools/compare_run_metadata.py --a FILE --b FILE [--allow KEY]...

Objects are walked as dotted key paths (jspritCache.key); lists and scalars compare as whole
values. Both files must have the same key set; every key not named by --allow must carry an
equal value. One ASCII line per key: EQUAL, ALLOWED (differs, but allowed), DIFF, MISSING (key on
one side only, also when allowed). Exit code 0 iff no DIFF and no MISSING.
"""
import argparse
import json
import sys


def flatten(obj, prefix=()):
    """Tuple paths internally, so a literal key "a.b" and the nesting a -> b never collide;
    the dotted form is for display and --allow only."""
    out = {}
    if isinstance(obj, dict) and obj:
        for k, v in obj.items():
            out.update(flatten(v, prefix + (k,)))
    else:
        out[prefix] = obj
    return out


def _canon(v):
    return json.dumps(v, sort_keys=True)   # 1, 1.0 and true stay distinct


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--a", required=True)
    p.add_argument("--b", required=True)
    p.add_argument("--allow", action="append", default=[], metavar="KEY")
    args = p.parse_args(argv)
    with open(args.a, encoding="utf-8") as f:
        fa = flatten(json.load(f))
    with open(args.b, encoding="utf-8") as f:
        fb = flatten(json.load(f))
    bad = 0
    for t in sorted(set(fa) | set(fb)):
        k = ".".join(t)
        if t not in fa or t not in fb:
            v = "MISSING"
        elif _canon(fa[t]) == _canon(fb[t]):
            v = "EQUAL"
        elif k in args.allow:
            v = "ALLOWED"
        else:
            v = "DIFF"
        bad += v in ("MISSING", "DIFF")
        print(f"{v:8s} {k}".encode("ascii", "replace").decode())
    print("ALL EQUAL" if bad == 0 else f"{bad} key(s) not equal")
    return 0 if bad == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
