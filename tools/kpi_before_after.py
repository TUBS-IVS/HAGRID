# -*- coding: ascii -*-
"""Compare two kpis_long.csv files (old code vs new code on the same run).

Usage:  python -u tools/kpi_before_after.py <old> <new> [--out FILE]

<old>/<new> are a kpis_long.csv file or a directory holding one. Rows are
matched on (kpi_group, kpi_name); a name that occurs more than once is
matched by its occurrence index (with a WARNING on stderr). The `source`
column is not compared (the output header says so). Printed (';'-separated, ASCII only):
every row whose value or unit differs ("changed"), every row only in <old>
("only_old") and every row only in <new> ("only_new"), with old value, new
value, difference new-old and relative difference (new-old)/|old| where
both values are numbers. Numbers are compared as floats, so 709.39 and
709.390 are the same value. Exit code 0 (it is a report, not a gate).
"""
import argparse
import csv
import math
import sys
from pathlib import Path

LONG_NAME = "kpis_long.csv"
NOTE = "# value and unit compared; the source column is not compared"
COLUMNS = ["status", "kpi_group", "kpi_name", "old", "new", "diff", "rel", "unit"]


def _ascii(s):
    return str(s).encode("ascii", "replace").decode("ascii")


def read_long(path):
    """{(kpi_group, kpi_name, occurrence): row dict} of a kpis_long.csv."""
    p = Path(path)
    if p.is_dir():
        p = p / LONG_NAME
    out = {}
    seen = {}
    with open(p, encoding="utf-8", newline="") as f:
        for r in csv.DictReader(f, delimiter=";"):
            k = (r["kpi_group"], r["kpi_name"])
            i = seen.get(k, 0)
            seen[k] = i + 1
            out[k + (i,)] = r
    return out


def duplicates(rows):
    """{(kpi_group, kpi_name): count} for keys that occur more than once."""
    out = {}
    for (g, n, i) in rows:
        if i >= 1:
            out[(g, n)] = max(out.get((g, n), 1), i + 1)
    return out


def _num(s):
    try:
        v = float(s)
    except (TypeError, ValueError):
        return None
    return v


def _same(a, b):
    if a == b:
        return True
    x, y = _num(a), _num(b)
    if x is None or y is None:
        return False
    if math.isnan(x) and math.isnan(y):
        return True
    return x == y


def _entry(status, key, o, n):
    ov = o["value"] if o else ""
    nv = n["value"] if n else ""
    x, y = _num(ov), _num(nv)
    diff = rel = None
    if x is not None and y is not None and not (math.isnan(x) or math.isnan(y)):
        diff = y - x
        rel = diff / abs(x) if x != 0 else None
    unit = (o or n)["unit"]
    if o and n and o["unit"] != n["unit"]:
        unit = o["unit"] + " -> " + n["unit"]
    return {"status": status, "kpi_group": key[0], "kpi_name": key[1],
            "old": ov, "new": nv, "diff": diff, "rel": rel, "unit": unit}


def compare(old, new):
    """Differing rows, in the order of <old>, then rows only in <new>."""
    res = []
    for k, o in old.items():
        n = new.get(k)
        if n is None:
            res.append(_entry("only_old", k, o, None))
        elif not _same(o["value"], n["value"]) or o["unit"] != n["unit"]:
            res.append(_entry("changed", k, o, n))
    for k, n in new.items():
        if k not in old:
            res.append(_entry("only_new", k, None, n))
    return res


def _fmt(v):
    if v is None:
        return ""
    return "{:.6g}".format(v)


def format_rows(res):
    lines = [";".join(COLUMNS)]
    for r in res:
        lines.append(";".join(_ascii(x) for x in [
            r["status"], r["kpi_group"], r["kpi_name"], r["old"], r["new"],
            _fmt(r["diff"]), _fmt(r["rel"]), r["unit"]]))
    return lines


def main(argv=None):
    ap = argparse.ArgumentParser(description="Before/after diff of two kpis_long.csv")
    ap.add_argument("old")
    ap.add_argument("new")
    ap.add_argument("--out", help="also write the table to this file")
    a = ap.parse_args(argv)
    old, new = read_long(a.old), read_long(a.new)
    for label, rows in (("old", old), ("new", new)):
        for (g, n), c in sorted(duplicates(rows).items()):
            sys.stderr.write("WARNING: %s file has %s.%s %d times; matched by "
                             "occurrence index\n" % (label, _ascii(g), _ascii(n), c))
    res = compare(old, new)
    lines = format_rows(res)
    counts = {}
    for r in res:
        counts[r["status"]] = counts.get(r["status"], 0) + 1
    summary = ("# %d rows differ (changed %d, only_old %d, only_new %d) of %d old / %d new rows"
               % (len(res), counts.get("changed", 0), counts.get("only_old", 0),
                  counts.get("only_new", 0), len(old), len(new)))
    print(NOTE)
    for line in lines:
        print(line)
    print(summary)
    if a.out:
        Path(a.out).write_text("\n".join([NOTE] + lines + [summary]) + "\n", encoding="ascii")
    return 0


if __name__ == "__main__":
    sys.exit(main())
