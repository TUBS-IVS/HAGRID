#!/usr/bin/env python
"""Compare two legacy HAGRID dashboards (HAGRID_Dashboard_<run>.html) after normalisation.

usage: compare_dashboard.py A.html B.html [--run-id-a X --run-id-b Y]

Prints `NORMALIZED EQUAL` (exit 0) or `DIFFERENT` plus the first deviation (exit 1).
Malformed input (a map-data array missing, duplicated or not parseable) exits 2.
An info line `RAW EQUAL` / `RAW DIFFERENT` reports the byte comparison before normalisation.

Why normalise at all: two runs of the same code with the same seed and inputs write
dashboards that differ in a few places that carry no model information
Established by two same-seed Hannover runs (basecase, 160v2, maxIter=2) whose dashboards
differed only in these points (companion check: `tools/compare_run_outputs.py --arm freight`):

1. Generation timestamp. `DashboardGenerator.java:2278` formats `LocalDateTime.now()` as
   `yyyy-MM-dd HH:mm` into the header. Only the FIRST such match in the file is replaced
   by `<TS>`; any further timestamp stays and therefore shows up as a difference.
2. Order of the six map-data arrays `TOURS`, `STOPS`, `HEAT_ALL`, `HEAT_LMD`, `HEAT_SUP`,
   `LINK_VOL` (each written as one line `var NAME=<json>;`, `DashboardGenerator.java:2789-2803`).
   Their order comes from LinkedHashMaps in FreightEventHandler (first touch in the event
   stream); with qsim threads > 1 the events inside one time step arrive in varying order,
   so ties in the stable sorts flip. Only the order is released: each array is compared as a
   multiset of canonical JSON elements (`TOURS`, `STOPS`, `LINK_VOL` are GeoJSON
   FeatureCollections, so their `features` list is the multiset; `HEAT_*` are plain lists).
   Canonical JSON sorts object keys but keeps the number TEXT exactly as written
   (`1.000` != `1.0`), so a formatting change still counts as a difference.
3. Cut tie class of `HEAT_ALL`/`HEAT_LMD`. `buildLinkHeatJson` keeps the top 5000 links
   (`.limit(5000)`); at the cut there is a class of links with equal count, and which of them
   make it into the list can depend on the same event order. Only if a list has exactly 5000
   entries, the class with the minimal weight is reduced to (weight, count): the members are
   dropped, their number is kept. `HEAT_SUP` and shorter lists are never reduced. This rule is
   fail-safe and does not fire on current Hannover output: the heat lists are shorter than
   5000 after off-network links are dropped.
4. Run id. Only with `--run-id-a/--run-id-b`, every occurrence of the given id in A resp. B is
   replaced by `<RUN>` (needed only when comparing runs with different tags).

Everything else must be byte-identical.
"""
import argparse
import json
import re
import sys
from collections import Counter
from decimal import Decimal

ARRAYS = ("TOURS", "STOPS", "HEAT_ALL", "HEAT_LMD", "HEAT_SUP", "LINK_VOL")
TIE_REDUCED = ("HEAT_ALL", "HEAT_LMD")
HEAT_LIMIT = 5000
TS_RE = re.compile(r"\d{4}-\d{2}-\d{2} \d{2}:\d{2}")
ARRAY_RE = re.compile(r"^var (" + "|".join(ARRAYS) + r")=(.*);([ \t\r]*)$")


class Malformed(Exception):
    pass


class _Num:
    """A JSON number that remembers its exact source text."""
    __slots__ = ("text", "value")

    def __init__(self, text):
        self.text = text
        self.value = Decimal(text)


def _canon(o):
    if isinstance(o, dict):
        return "{" + ",".join(json.dumps(k) + ":" + _canon(o[k]) for k in sorted(o)) + "}"
    if isinstance(o, list):
        return "[" + ",".join(_canon(x) for x in o) + "]"
    if isinstance(o, _Num):
        return o.text
    return json.dumps(o)  # str, bool, None


def _reject_constant(c):
    raise ValueError(f"non-JSON constant {c}")


def _loads(text):
    return json.loads(text, parse_float=_Num, parse_int=_Num, parse_constant=_reject_constant)


def _normalize_array(name, payload):
    """Return (normalised text, multiset Counter) for one map-data array."""
    try:
        data = _loads(payload)
    except ValueError as e:
        raise Malformed(f"{name}: not parseable as JSON ({e})")
    if isinstance(data, dict):
        if not isinstance(data.get("features"), list):
            raise Malformed(f"{name}: object without a 'features' list")
        items = data["features"]
        shell = {k: v for k, v in data.items() if k != "features"}
    elif isinstance(data, list):
        items, shell = data, None
    else:
        raise Malformed(f"{name}: neither a list nor a FeatureCollection")
    elems = [_canon(x) for x in items]
    note = ""
    if name in TIE_REDUCED and len(items) == HEAT_LIMIT:
        try:
            weights = [x[2].value for x in items]
        except (TypeError, IndexError, KeyError, AttributeError):
            raise Malformed(f"{name}: heat entries are not [lat,lon,weight]")
        wmin = min(weights)
        keep = [e for e, w in zip(elems, weights) if w != wmin]
        n_tie = len(elems) - len(keep)
        wtext = next(x[2].text for x in items if x[2].value == wmin)
        elems = keep
        note = f'"<TIE weight={wtext} count={n_tie}>"'
    ms = Counter(elems)
    if note:
        ms[note] += 1
    body = ",".join(sorted(elems) + ([note] if note else []))
    if shell is None:
        text = "[" + body + "]"
    else:
        text = _canon(shell)[:-1] + (',' if shell else '') + '"features":[' + body + "]}"
    return text, ms


def normalize(text, run_id=None):
    """Return (list of normalised lines, {array name: multiset})."""
    if run_id:
        text = text.replace(run_id, "<RUN>")
    text = TS_RE.sub("<TS>", text, count=1)
    lines = text.split("\n")
    found = {}
    for i, line in enumerate(lines):
        m = ARRAY_RE.match(line)
        if not m:
            continue
        name = m.group(1)
        if name in found:
            raise Malformed(f"{name}: declared more than once")
        norm, ms = _normalize_array(name, m.group(2))
        found[name] = ms
        lines[i] = f"var {name}={norm};{m.group(3)}"
    missing = [n for n in ARRAYS if n not in found]
    if missing:
        raise Malformed("map-data array(s) not found: " + ", ".join(missing))
    return lines, found


def _snippet(s, pos, width=80):
    lo = max(0, pos - width)
    hi = min(len(s), pos + width)
    return ("..." if lo else "") + s[lo:hi] + ("..." if hi < len(s) else "")


def _first_diff(la, lb, msa, msb):
    for i in range(max(len(la), len(lb))):
        a = la[i] if i < len(la) else None
        b = lb[i] if i < len(lb) else None
        if a == b:
            continue
        print(f"DIFFERENT (first deviation at normalised line {i + 1})")
        if a is None or b is None:
            print(f"  A has {len(la)} lines, B has {len(lb)} lines")
            print(f"  {'A' if a is not None else 'B'}: {_snippet(a if a is not None else b, 0)}")
            return
        m = ARRAY_RE.match(a)
        if m and b.startswith(f"var {m.group(1)}="):
            name = m.group(1)
            only_a = msa[name] - msb[name]
            only_b = msb[name] - msa[name]
            print(f"  array {name}: {sum(only_a.values())} element(s) only in A, "
                  f"{sum(only_b.values())} only in B "
                  f"(A {sum(msa[name].values())}, B {sum(msb[name].values())} after reduction)")
            if only_a:
                print(f"  only in A: {_snippet(sorted(only_a)[0], 0, 120)}")
            if only_b:
                print(f"  only in B: {_snippet(sorted(only_b)[0], 0, 120)}")
            if not only_a and not only_b:
                print(f"  A: {_snippet(a, 0)}\n  B: {_snippet(b, 0)}")
            return
        p = 0
        while p < min(len(a), len(b)) and a[p] == b[p]:
            p += 1
        print(f"  at column {p + 1}")
        print(f"  A: {_snippet(a, p)}")
        print(f"  B: {_snippet(b, p)}")
        return


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("a")
    ap.add_argument("b")
    ap.add_argument("--run-id-a")
    ap.add_argument("--run-id-b")
    args = ap.parse_args(argv)
    if bool(args.run_id_a) != bool(args.run_id_b):
        print("ERROR --run-id-a and --run-id-b must be given together")
        return 2
    try:
        with open(args.a, "rb") as f:
            raw_a = f.read()
        with open(args.b, "rb") as f:
            raw_b = f.read()
    except OSError as e:
        print(f"ERROR cannot read input: {e}")
        return 2
    print("RAW EQUAL" if raw_a == raw_b else "RAW DIFFERENT")
    try:
        ta, tb = raw_a.decode("utf-8"), raw_b.decode("utf-8")
    except UnicodeDecodeError as e:
        print(f"ERROR not UTF-8: {e}")
        return 2
    out = []
    for side, t, rid in (("A", ta, args.run_id_a), ("B", tb, args.run_id_b)):
        try:
            out.append(normalize(t, rid))
        except Malformed as e:
            print(f"ERROR {side}: {e}")
            return 2
    (la, msa), (lb, msb) = out
    for name in ARRAYS:
        same = "same multiset" if msa[name] == msb[name] else "multiset differs"
        print(f"  {name}: A {sum(msa[name].values())} / B {sum(msb[name].values())} "
              f"elements, {same}")
    if la == lb:
        print("NORMALIZED EQUAL")
        return 0
    _first_diff(la, lb, msa, msb)
    return 1


if __name__ == "__main__":
    sys.exit(main())
