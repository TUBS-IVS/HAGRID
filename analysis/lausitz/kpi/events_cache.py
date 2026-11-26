# -*- coding: utf-8 -*-
"""Single pass over output_events.xml.gz producing per-run line caches, one
file per STREAM:
- drt              <prefix>.drt_events_filtered.txt      (same name + filter as
                   build_drt_dashboard.py)
- freight          <prefix>.freight_events_filtered.txt  (freight 'entered link'
                   + actstart/actend lines -- richer than just service-actstarts,
                   see _freight_wanted() below, for structured freight parsing /
                   maps)
- money            <prefix>.money_events_filtered.txt    (every `personMoney`
                   event: fares and refunds, read by revenue.py; audit KPI-04.
                   The drt_ filter does not keep them reliably: a fare event
                   names the person and the tariff zone, not the vehicle)
- freight_service  <prefix>.freight_service_events.txt   (`Freight service
                   starts` = CarrierServiceStartEvent: carrierId, serviceId,
                   capacityDemand, time; the line is kept verbatim, see
                   read_freight_service_starts())
The predicates are evaluated independently per line (no elif), so a line
matching several (e.g. a shared drt_/freight_ vehicle id) lands in each.

A stamp file, <prefix>.events_cache_stamp.json, records which events file
(size, mtime) the caches were built from and the filter VERSION of each
stream ({"streams": {"drt": 1, ...}}). It is written LAST, after every cache
was renamed into place. With the events file present, a stream is reused only
under a stamp that matches the events file and names the stream at its current
version; every other stream is (re)built in one pass while the valid ones are
left alone (review 2026-10-02 #10: caches used to be reused whenever the files
existed, which includes a half-written pair from an aborted build and a pair
from an events file that was since replaced).

A stamp from before the streams existed ({"cache_version": 1, ...}) counts as
{"drt": 1, "freight": 1}: a v1 run keeps its two caches and only gets the new
streams added. Without the events file (pruned/archived runs) nothing can be
rebuilt: streams the stamp vouches for are reused unverified, every other
stream is reported MISSING with a reason -- never rebuilt, never an empty
file standing in for it (plan Review Focus 4: an old cache without money
events must make the revenue KPIs say "missing", not 0)."""
from pathlib import Path
import gzip
import json
import os
import re
from xml.sax.saxutils import unescape as xml_unescape

DRT_SUFFIX = ".drt_events_filtered.txt"
FREIGHT_SUFFIX = ".freight_events_filtered.txt"
MONEY_SUFFIX = ".money_events_filtered.txt"
FREIGHT_SERVICE_SUFFIX = ".freight_service_events.txt"
STAMP_SUFFIX = ".events_cache_stamp.json"
EVENTS_SUFFIX = ".output_events.xml.gz"

#: Filter version per stream. Bump ONE entry when that stream's predicate
#: changes: its cache is then rebuilt (events present) or refused (events
#: gone); the other streams are untouched.
STREAMS = {"drt": 1, "freight": 1, "money": 1, "freight_service": 1}
SUFFIXES = {"drt": DRT_SUFFIX, "freight": FREIGHT_SUFFIX, "money": MONEY_SUFFIX,
            "freight_service": FREIGHT_SERVICE_SUFFIX}
#: What a stamp WITHOUT `streams` vouches for: the global cache_version 1 of
#: the two-cache era covered exactly these two. Caches older than the stamp
#: itself (no stamp file at all) are trusted for the same two streams when the
#: events file is gone, as before.
LEGACY_CACHE_VERSION = 1
LEGACY_STREAMS = {"drt": 1, "freight": 1}

FREIGHT_SERVICE_START_TYPE = "Freight service starts"


def _freight_wanted(line):
    if "freight" not in line:
        return False
    if 'type="entered link"' in line:
        return True
    return 'type="actstart"' in line or 'type="actend"' in line


def _drt_wanted(line):
    return "drt_" in line


def _money_wanted(line):
    return 'type="personMoney"' in line


def _freight_service_wanted(line):
    return ('type="' + FREIGHT_SERVICE_START_TYPE + '"') in line


# Resolved at call time through the module globals, so a test can patch one.
_PREDICATES = {"drt": "_drt_wanted", "freight": "_freight_wanted",
               "money": "_money_wanted", "freight_service": "_freight_service_wanted"}


class CacheStreams:
    """Result of ensure_streams(): `paths[name]` is the stream's cache file, or
    None when the stream is unavailable; `missing[name]` then says why (ASCII)."""

    def __init__(self, paths, missing):
        self.paths = paths
        self.missing = missing

    def __repr__(self):
        return "CacheStreams(paths=%r, missing=%r)" % (self.paths, self.missing)


def _source_id(events):
    st = events.stat()
    return {"events_size": st.st_size, "events_mtime_ns": st.st_mtime_ns}


def _read_stamp(stamp):
    try:
        return json.loads(stamp.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def _stamped_streams(stamp_data):
    """{stream: version} the stamp vouches for ({} for an unknown stamp)."""
    if not isinstance(stamp_data, dict):
        return {}
    streams = stamp_data.get("streams")
    if isinstance(streams, dict):
        return dict(streams)
    if stamp_data.get("cache_version") == LEGACY_CACHE_VERSION:
        return dict(LEGACY_STREAMS)
    return {}


def _same_source(stamp_data, events):
    if not isinstance(stamp_data, dict):
        return False
    return all(stamp_data.get(k) == v for k, v in _source_id(events).items())


def has_any_cache(run_dir, prefix):
    """True when at least one stream's cache file exists: a pruned run (events
    file deleted) that still carries caches is worth an ensure_streams() call."""
    run_dir = Path(run_dir)
    return any((run_dir / (prefix + s)).exists() for s in SUFFIXES.values())


def _pruned(paths, stamp_data, prefix):
    # Pruned run (events deleted to save disk): the caches cannot be checked
    # against anything any more, and they are all that is left. The stamp still
    # proves each stream's filter version; a stream written by another version
    # holds different lines and cannot be rebuilt here, so it is refused, not
    # reused. No stamp at all (caches older than the stamp) keeps the two
    # legacy streams reusable.
    trusted = _stamped_streams(stamp_data) if stamp_data is not None else dict(LEGACY_STREAMS)
    out, missing = {}, {}
    for n, p in paths.items():
        out[n] = None
        if not p.exists():
            missing[n] = ("no " + n + " cache and the events file is gone -- "
                          "cannot build it")
        elif n not in trusted:
            missing[n] = ("the " + n + " cache is not covered by the stamp and "
                          "the events file is gone -- cannot verify it")
        elif trusted[n] != STREAMS[n]:
            missing[n] = ("the " + n + " cache was built with stream version "
                          + str(trusted[n]) + ", this code expects "
                          + str(STREAMS[n]) + ", and the events file is gone "
                          "-- cannot rebuild")
        else:
            out[n] = p
    print("[events_cache] " + prefix + ": events file absent, reusing caches "
          "unverified; missing: " + (", ".join(sorted(missing)) or "none"))  # ASCII
    return CacheStreams(out, missing)


def ensure_streams(run_dir, prefix):
    """Make every stream available that can be, in at most one pass over the
    events file. Returns CacheStreams. Raises FileNotFoundError when neither
    the events file nor any cache file exists."""
    run_dir = Path(run_dir)
    paths = {n: run_dir / (prefix + s) for n, s in SUFFIXES.items()}
    stamp = run_dir / (prefix + STAMP_SUFFIX)
    events = run_dir / (prefix + EVENTS_SUFFIX)
    stamp_data = _read_stamp(stamp)

    if not events.exists():
        if not any(p.exists() for p in paths.values()):
            raise FileNotFoundError(str(events))
        return _pruned(paths, stamp_data, prefix)

    if _same_source(stamp_data, events):
        have = _stamped_streams(stamp_data)
        valid = {n for n in STREAMS if have.get(n) == STREAMS[n] and paths[n].exists()}
    else:
        valid = set()
        if any(p.exists() for p in paths.values()):
            print("[events_cache] " + prefix + ": caches unstamped or from another "
                  "events file -> rebuilding")  # ASCII only
    todo = [n for n in STREAMS if n not in valid]
    if todo:
        if valid:
            print("[events_cache] " + prefix + ": adding stream(s) "
                  + ", ".join(todo) + " to the existing caches")  # ASCII only
        source = _build(events, {n: paths[n] for n in todo}, stamp)
        source["streams"] = {n: STREAMS[n] for n in STREAMS}
        stamp.write_text(json.dumps(source), encoding="utf-8")
    return CacheStreams(dict(paths), {})


def _build(events, targets, stamp):
    """One pass writing the `targets` streams to temporary names, renamed into
    place only once the pass is complete. Returns the events file's identity
    taken BEFORE the pass; the stamp is removed before it too (a file changing
    under the pass leaves a stamp that no longer matches) and rewritten by the
    caller after the renames."""
    source = _source_id(events)
    stamp.unlink(missing_ok=True)
    tmps = {n: p.with_name(p.name + ".tmp") for n, p in targets.items()}
    preds = [(n, globals()[_PREDICATES[n]]) for n in targets]
    handles = {}
    try:
        for n, t in tmps.items():
            handles[n] = open(t, "w", encoding="utf-8")
        with gzip.open(events, "rt", encoding="utf-8") as f:
            for line in f:
                for n, pred in preds:
                    if pred(line):
                        handles[n].write(line)
    except BaseException:
        for h in handles.values():
            h.close()
        for t in tmps.values():
            t.unlink(missing_ok=True)
        raise
    for h in handles.values():
        h.close()
    for n, t in tmps.items():
        os.replace(t, targets[n])
    return source


def ensure_caches(run_dir, prefix):
    """Two-stream interface for callers that need only DRT + freight (the
    paper-figure scripts). Returns (drt_cache, freight_cache); raises
    RuntimeError when either is unavailable, with the stream's reason (it names
    the stream version on a refused cache)."""
    cs = ensure_streams(run_dir, prefix)
    for n in ("drt", "freight"):
        if cs.paths[n] is None:
            raise RuntimeError("[events_cache] " + prefix + ": " + cs.missing[n])
    return cs.paths["drt"], cs.paths["freight"]


_ATTR = re.compile(r'([\w:.-]+)="([^"]*)"')
_ENTITIES = {"&quot;": '"', "&apos;": "'"}   # &amp; &lt; &gt; are unescape()'s default


def parse_attrs(line):
    """Attributes of one cached `<event .../>` line as {name: str}, XML
    entities unescaped (MATSim's writer escapes & < > " ' in ids and purposes,
    e.g. a carrier id "a&amp;b" is the id "a&b")."""
    return {k: xml_unescape(v, _ENTITIES) for k, v in _ATTR.findall(line)}


def read_freight_service_starts(path):
    """The freight_service stream as a list of dicts, one per `Freight service
    starts` event: every attribute as MATSim wrote it (carrierId, serviceId,
    capacityDemand, vehicle, link, serviceDuration, as strings, XML entities
    unescaped) plus `time` as float."""
    out = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            if not _freight_service_wanted(line):
                continue
            d = parse_attrs(line)
            d["time"] = float(d["time"])
            out.append(d)
    return out
