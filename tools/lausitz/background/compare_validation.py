"""Validation of the residual-capacity approximation (Teilplan C, Task C4, spec 4.10).

A one-iteration mobsim on the VSP network replays the frozen VSP plans of our residents on the
residual capacity (ResidualCapacityValidation.java). This script compares that replay with the
VSP run itself, for the same residents.

Two steps:

  aggregate  streams an events file (the VSP events, or the replay events as a cross-check) and
             writes the resident traversals per link and entry hour plus counters:
               python -u compare_validation.py aggregate --events <events.xml.gz>
                   --bg-dir <C2 validation output> --out <dir>
  compare    compares the VSP aggregate with the replay output and checks the tolerances:
               python -u compare_validation.py compare --vsp <aggregate dir> --replay <replay dir>
                   --bg-dir <C2 validation output> --out <dir> [--crosscheck <aggregate dir>]

Conventions (the same as extract_background.py, and as the Java tool writes them):
  * driver from 'vehicle enters traffic' (person in the residents file), dropped at
    'vehicle leaves traffic' / 'vehicle aborts'; bikes are left out (the extractor's predicate:
    networkMode of the event OR networkMode of the vehicle type == bike; types from the C2 inputs).
  * traversal = complete 'entered link' -> 'left link' pair on the same link, binned at the
    entry hour (hours are not wrapped at 24:00).
  * an entry still open when its vehicle aborts (or when the file ends) is a censored traversal:
    tt = abort time (or last event time) - entry time. It counts like a traversal, so a vehicle
    stuck in the replay cannot drop out of the comparison.
  * free flow = floor(length / freespeed) + 1 s.
  * trips = 'actstart' of a resident whose actType does not end in ' interaction'.

Checks (Task C4 brief):
  * area-wide (service-area car links, the 3,058 of the pre-check), every hour 06-20: traversal-
    weighted mean of tt / free flow, |replay - VSP| <= 0.01;
  * bottlenecks -25971409, -128990803, -180243114: mean travel time over the peak 15-17 h
    (the spec's "Spitze 15-17 h" = entry hours 15, 16 and 17, pooled) within +-25 % of VSP;
  * traversals per hour (area-wide, 06-20 h) within +-2 % of VSP;
  * completed trips >= 99.5 % of the VSP trips;
  * every reported value finite.
  Missing traversals must not improve the fit: a link whose replay has fewer traversals over the
  whole day than VSP (traversals that never happened, e.g. a vehicle aborted) gets that deficit
  imputed, spread over the hours in proportion to its VSP traversals, at both ends of the link's own
  range (free flow up to the largest link-hour mean of the day on either side); the worse deviation
  is the one checked. A traversal that only moves to another hour is no deficit; the +-2 % count
  check covers hour shifts.
  The replay's provenance (background manifest and change-event file, residents, network) must match
  --bg-dir, else input error before anything else.

Exit codes: 0 all checks pass, 1 a check fails (outputs written), 2 input error.
ASCII only.
"""
import argparse
import gzip
import importlib.util
import io
import json
import math
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))


def _load_extractor():
    spec = importlib.util.spec_from_file_location('extract_background', os.path.join(HERE, 'extract_background.py'))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


eb = _load_extractor()

CV_VERSION = 'cv-1'
BOTTLENECKS = ('-25971409', '-128990803', '-180243114')
HOURS = tuple(range(6, 21))       # 06-20 h, both ends included
PEAK = (15, 16, 17)               # 15-17 h, both ends included (as in the 17.11. pre-check table)
TOL_RATIO = 0.01
TOL_COUNT = 0.02
MIN_TRIP_SHARE = 0.995
TOL_BOTTLENECK = 0.25
LINK_HOUR_FILE = 'resident_link_hour.csv'
SUMMARY_FILE = 'summary.json'
LINK_HOUR_HEADER = 'link;hour;n;sum_tt_s;n_open;sum_open_tt_s'


class InputError(Exception):
    pass


def log(msg):
    print('[compare_validation] ' + msg, flush=True)


# ------------------------------------------------------------------ inputs from the C2 output

def c2_inputs(bg_dir):
    """Network, service-area links and residents exactly as the C2 extraction used them."""
    mpath = os.path.join(bg_dir, 'manifest.json')
    if not os.path.isfile(mpath):
        raise InputError('no manifest.json in %s' % bg_dir)
    with open(mpath, encoding='ascii') as f:
        m = json.load(f)
    if m.get('bg_version') != eb.BG_VERSION or m.get('mode') != 'validation' or m.get('status') != 'ok':
        raise InputError('%s: need bg_version %s, mode validation, status ok; got %s, %s, %s'
                         % (mpath, eb.BG_VERSION, m.get('bg_version'), m.get('mode'), m.get('status')))
    inp = m['inputs']
    for key in ('network', 'area', 'residents'):
        p = inp[key]['path']
        if eb.sha256_file(p) != inp[key]['sha256']:
            raise InputError('%s changed since the C2 extraction: %s' % (key, p))
    net = eb.load_network(inp['network']['path'])
    area = eb.ServiceArea(inp['area']['path'])
    nodes = net['nodes']
    inside = {}

    def node_in(nid):
        v = inside.get(nid)
        if v is None:
            x, y = nodes[nid]
            v = inside[nid] = area.contains(x, y)
        return v
    area_links = set(lid for lid, L in net['links'].items()
                     if 'car' in L[5] and node_in(L[0]) and node_in(L[1]))
    if len(area_links) != m['area']['n_links']:
        raise InputError('service area: %d links, the C2 manifest says %d' % (len(area_links), m['area']['n_links']))
    for b in BOTTLENECKS:
        if b not in net['links']:
            raise InputError('bottleneck link %s not in the network' % b)
    residents = eb.load_residents(inp['residents']['path'])
    if len(residents) != inp['residents']['n_persons']:
        raise InputError('residents: %d persons, the C2 manifest says %d'
                         % (len(residents), inp['residents']['n_persons']))
    return {'manifest': m, 'net': net, 'area_links': area_links, 'residents': residents}


def bike_vehicles(manifest):
    """Vehicles whose type has networkMode bike, from the vehicle files of the C2 extraction (checked)."""
    paths = []
    for v in manifest['inputs']['vehicles']:
        if eb.sha256_file(v['path']) != v['sha256']:
            raise InputError('vehicles changed since the C2 extraction: %s' % v['path'])
        paths.append(v['path'])
    types, veh2type = eb.load_vehicles(paths)
    return frozenset(v for v, t in veh2type.items() if types.get(t, {}).get('mode') == 'bike')


def check_provenance(replay_dir, bg_dir):
    """The replay's summary.json must name the --bg-dir background (manifest and change-event file as
    they are on disk) and the residents and network of its manifest."""
    sp = os.path.join(replay_dir, SUMMARY_FILE)
    mp = os.path.join(bg_dir, 'manifest.json')
    for p in (sp, mp):
        if not os.path.isfile(p):
            raise InputError('missing %s' % p)
    with open(sp, encoding='ascii') as f:
        s = json.load(f)
    with open(mp, encoding='ascii') as f:
        m = json.load(f)
    bg = s.get('background') or {}
    inp = s.get('inputs') or {}
    pairs = {
        'background manifest': (bg.get('manifest_sha256'), eb.sha256_file(mp)),
        'change events': (bg.get('nce_sha256'), eb.sha256_file(os.path.join(bg_dir, 'background_nce.xml.gz'))),
        'residents': ((inp.get('residents') or {}).get('sha256'), m['inputs']['residents']['sha256']),
        'network': ((inp.get('network') or {}).get('sha256'), m['inputs']['network']['sha256']),
    }
    bad = ['%s (replay %s, bg-dir %s)' % (k, a, b) for k, (a, b) in pairs.items() if a != b]
    if bad:
        raise InputError('replay %s was not made with --bg-dir %s: %s' % (replay_dir, bg_dir, '; '.join(bad)))


def free_flow(L):
    """floor(length / freespeed) + 1 s (the extractor's and the pre-check's free flow)."""
    return math.floor(L[2] / L[3]) + 1.0


# ------------------------------------------------------------------ aggregate

class Agg(object):
    """Resident traversals per (link, entry hour) on the kept links, plus counters."""

    def __init__(self, residents, keep_links, bike_vehicles=frozenset()):
        self.residents = residents
        self.keep = keep_links
        self.bike_vehicles = bike_vehicles   # vehicles whose type has networkMode bike (extractor predicate)
        self.lh = {}          # (link, hour) -> [n, sum_tt, n_open, sum_open_tt]
        self.driver = {}      # vehicle -> networkMode of the current resident trip
        self.open = {}        # vehicle -> (link, t_enter)
        self.by_hour = {}     # entry hour -> traversals on all links (complete + censored)
        self.c = dict(departures=0, arrivals=0, trips=0, stuck=0, vehicle_enters_traffic=0,
                      vehicle_leaves_traffic=0, vehicle_aborts=0, censored_at_abort=0, censored_at_end=0,
                      traversals_complete=0, last_event_time=0.0)
        self.enters_by_mode = {}
        self.aborts_by_hour = {}

    def _add(self, link, t_in, tt, censored):
        h = int(t_in // 3600.0)
        self.by_hour[h] = self.by_hour.get(h, 0) + 1
        if link not in self.keep:
            return
        a = self.lh.get((link, h))
        if a is None:
            a = self.lh[(link, h)] = [0, 0.0, 0, 0.0]
        if censored:
            a[2] += 1
            a[3] += tt
        else:
            a[0] += 1
            a[1] += tt

    def enters_traffic(self, person, veh, mode):
        if person not in self.residents or mode == 'bike' or veh in self.bike_vehicles:
            self.driver.pop(veh, None)
            self.open.pop(veh, None)
            return
        self.c['vehicle_enters_traffic'] += 1
        self.enters_by_mode[mode] = self.enters_by_mode.get(mode, 0) + 1
        self.driver[veh] = mode
        self.open.pop(veh, None)

    def leaves_traffic(self, t, veh):
        if self.driver.pop(veh, None) is None:
            return
        self.c['vehicle_leaves_traffic'] += 1
        self.open.pop(veh, None)   # the last link of a trip is entered, not traversed

    def aborts(self, t, veh):
        if self.driver.pop(veh, None) is None:
            return
        self.c['vehicle_aborts'] += 1
        h = int(t // 3600.0)
        self.aborts_by_hour[h] = self.aborts_by_hour.get(h, 0) + 1
        o = self.open.pop(veh, None)
        if o is not None:
            self.c['censored_at_abort'] += 1
            self._add(o[0], o[1], t - o[1], True)

    def entered(self, t, link, veh):
        if veh in self.driver:
            self.open[veh] = (link, t)

    def left(self, t, link, veh):
        if veh not in self.driver:
            return
        o = self.open.pop(veh, None)
        if o is not None and o[0] == link:
            self.c['traversals_complete'] += 1
            self._add(link, o[1], t - o[1], False)

    def person_event(self, typ, person, line):
        if person not in self.residents:
            return
        if typ == 'departure':
            self.c['departures'] += 1
        elif typ == 'arrival':
            self.c['arrivals'] += 1
        elif typ == 'stuckAndAbort':
            self.c['stuck'] += 1
        elif typ == 'actstart':
            act = eb.attrs_of(line).get('actType', '')
            if not act.endswith(' interaction'):
                self.c['trips'] += 1

    def finish(self, t_end):
        self.c['last_event_time'] = t_end
        for veh, (link, t_in) in self.open.items():
            self.c['censored_at_end'] += 1
            self._add(link, t_in, t_end - t_in, True)
        self.open = {}


PERSON_TYPES = ('departure', 'arrival', 'stuckAndAbort', 'actstart')


def stream(path, agg):
    """One pass over an events file (same fast split as extract_background.stream_events)."""
    reader = eb.HashingReader(path)
    t0 = time.time()
    n = 0
    t_last = 0.0
    with gzip.GzipFile(fileobj=reader, mode='rb') as gz:
        f = io.TextIOWrapper(io.BufferedReader(gz, buffer_size=1 << 22), encoding='utf-8')
        for line in f:
            n += 1
            if n % 50000000 == 0:
                log('%d M lines, %.0f s' % (n // 1000000, time.time() - t0))
            p = line.split('"')
            if len(p) < 4:
                continue
            if p[0].lstrip().startswith('<event ') and p[0].rstrip().endswith('time='):
                t_last = float(p[1])
            if p[2] != ' type=':
                a = eb.attrs_of(line)
                typ = a.get('type')
                if typ is None:
                    continue
                p = None
            else:
                typ = p[3]
            if typ == 'left link' or typ == 'entered link':
                if p is not None and len(p) >= 8 and p[4] == ' link=' and p[6] == ' vehicle=':
                    t, link, veh = float(p[1]), p[5], p[7]
                else:
                    a = eb.attrs_of(line)
                    t, link, veh = float(a['time']), a['link'], a['vehicle']
                if typ == 'left link':
                    agg.left(t, link, veh)
                else:
                    agg.entered(t, link, veh)
            elif typ in PERSON_TYPES:
                if p is not None and len(p) >= 6 and p[4] == ' person=':
                    agg.person_event(typ, p[5], line)
                else:
                    a = eb.attrs_of(line)
                    agg.person_event(typ, a.get('person'), line)
            elif typ == 'vehicle enters traffic':
                a = eb.attrs_of(line)
                agg.enters_traffic(a.get('person'), a['vehicle'], a.get('networkMode', 'car'))
            elif typ == 'vehicle leaves traffic':
                a = eb.attrs_of(line)
                agg.leaves_traffic(float(a['time']), a['vehicle'])
            elif typ == 'vehicle aborts':
                a = eb.attrs_of(line)
                agg.aborts(float(a['time']), a['vehicle'])
        f.detach()
    agg.finish(t_last)
    digest = reader.finish()
    log('events streamed: %d lines in %.0f s' % (n, time.time() - t0))
    return digest, reader.n


def write_aggregate(out, agg, extra):
    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, LINK_HOUR_FILE), 'w', encoding='ascii', newline='') as f:
        f.write('# CV_VERSION=%s\n%s\n' % (CV_VERSION, LINK_HOUR_HEADER))
        for (link, h) in sorted(agg.lh):
            a = agg.lh[(link, h)]
            f.write('%s;%d;%d;%.3f;%d;%.3f\n' % (link, h, a[0], a[1], a[2], a[3]))
    s = {'cv_version': CV_VERSION, 'counters': agg.c,
         'vehicle_enters_traffic_by_mode': agg.enters_by_mode,
         'traversals_by_entry_hour_all_links': {'%02d' % h: v for h, v in sorted(agg.by_hour.items())},
         'vehicle_aborts_by_hour': {'%02d' % h: v for h, v in sorted(agg.aborts_by_hour.items())}}
    s.update(extra)
    with open(os.path.join(out, SUMMARY_FILE), 'w', encoding='ascii') as f:
        json.dump(s, f, indent=1)
    return s


def cmd_aggregate(a):
    tool_sha = eb.sha256_file(os.path.abspath(__file__))   # at start: the code that runs
    head = eb.git_head()
    c2 = c2_inputs(a.bg_dir)
    keep = set(c2['area_links']) | set(BOTTLENECKS)
    bikes = bike_vehicles(c2['manifest'])
    log('aggregating %s: %d residents, %d kept links, %d bike-type vehicles'
        % (a.events, len(c2['residents']), len(keep), len(bikes)))
    agg = Agg(c2['residents'], keep, bikes)
    digest, nbytes = stream(a.events, agg)
    write_aggregate(a.out, agg, {'tool': 'tools/lausitz/background/compare_validation.py aggregate',
                                 'tool_sha256': tool_sha, 'git_head': head,
                                 'events': {'path': os.path.abspath(a.events), 'sha256': digest, 'bytes': nbytes},
                                 'bg_dir': os.path.abspath(a.bg_dir), 'n_kept_links': len(keep)})
    log('done: %d link-hours, %d complete traversals' % (len(agg.lh), agg.c['traversals_complete']))
    return 0


# ------------------------------------------------------------------ compare

def read_link_hour(path, keep=None):
    """(link, hour) -> [n, sum_tt, n_open, sum_open_tt]; rows outside `keep` are skipped."""
    out = {}
    version = None
    header = False
    with open(path, encoding='ascii') as f:
        for ln, line in enumerate(f, 1):
            line = line.rstrip('\n')
            if line.startswith('#'):
                if line.startswith('# CV_VERSION='):
                    version = line.split('=', 1)[1].strip()
                continue
            if not line:
                continue
            if not header:
                if version != CV_VERSION:
                    raise InputError('%s: CV_VERSION %r, this script reads %s' % (path, version, CV_VERSION))
                if line != LINK_HOUR_HEADER:
                    raise InputError('%s: header %r, expected %r' % (path, line, LINK_HOUR_HEADER))
                header = True
                continue
            p = line.split(';')
            if keep is not None and p[0] not in keep:
                continue
            row = [int(p[2]), float(p[3]), int(p[4]), float(p[5])]
            if not all(math.isfinite(x) for x in row) or row[0] < 0 or row[2] < 0:
                raise InputError('%s:%d: not finite or negative: %r' % (path, ln, line))
            key = (p[0], int(p[1]))
            if key in out:
                raise InputError('%s:%d: link-hour %r listed twice' % (path, ln, key))
            out[key] = row
    if not header:
        raise InputError('%s: no header' % path)
    return out


def read_side(d, keep):
    lh = read_link_hour(os.path.join(d, LINK_HOUR_FILE), keep)
    with open(os.path.join(d, SUMMARY_FILE), encoding='ascii') as f:
        s = json.load(f)
    if s.get('cv_version') != CV_VERSION:
        raise InputError('%s: cv_version %r, this script reads %s' % (d, s.get('cv_version'), CV_VERSION))
    return lh, s


def hour_stats(lh, links, ff):
    """hour -> dict(n, n_complete, sum_ratio, sum_tt, sum_ff, rmin, rmax) over `links` (complete +
    censored traversals; rmin/rmax = range of link-hour mean ratios)."""
    out = {}
    for (link, h), (n, st, no, so) in lh.items():
        if link not in links:
            continue
        k = n + no
        if k == 0:
            continue
        f0 = ff[link]
        s = out.get(h)
        if s is None:
            s = out[h] = dict(n=0, n_complete=0, sum_ratio=0.0, sum_tt=0.0, sum_ff=0.0, sum_tt_complete=0.0,
                              sum_ff_complete=0.0, rmin=float('inf'), rmax=float('-inf'))
        s['n'] += k
        s['n_complete'] += n
        s['sum_ratio'] += (st + so) / f0
        s['sum_tt'] += st + so
        s['sum_ff'] += k * f0
        s['sum_tt_complete'] += st
        s['sum_ff_complete'] += n * f0
        r = (st + so) / k / f0
        s['rmin'] = min(s['rmin'], r)
        s['rmax'] = max(s['rmax'], r)
    return out


def imputed(lh_v, lh_r, links):
    """(link, hour) -> imputed replay traversals. Per link the real deficit over the whole day,
    max(0, n_vsp - n_replay) (traversals that never happened), spread over the link's VSP hours in
    proportion to its VSP traversals there. A traversal that only moved to another hour is no deficit."""
    nv, nr = {}, {}
    for lh, tot in ((lh_v, nv), (lh_r, nr)):
        for (l, h), (n, st, no, so) in lh.items():
            if l in links:
                tot[l] = tot.get(l, 0) + n + no
    out = {}
    for (l, h), (n, st, no, so) in lh_v.items():
        if l not in links or n + no == 0:
            continue
        d = nv[l] - nr.get(l, 0)
        if d > 0:
            out[(l, h)] = d * (n + no) / float(nv[l])
    return out


def link_tt_bounds(lh_v, lh_r, links, ff):
    """link -> (free flow, largest link-hour mean travel time of the day on either side): the range
    an imputed traversal of that link is put at (both ends, the worse one checked)."""
    hi = {}
    for lh in (lh_v, lh_r):
        for (l, h), (n, st, no, so) in lh.items():
            if l in links and n + no > 0:
                hi[l] = max(hi.get(l, ff[l]), (st + so) / (n + no))
    return {l: (ff[l], hi.get(l, ff[l])) for l in links}


def worst_delta(mean_v, n_r, sum_r, m, add_lo, add_hi, relative):
    """Deviation of the replay mean from the VSP mean. With m > 0 imputed traversals (their sums
    add_lo at the lower and add_hi at the upper end of their range) the larger absolute deviation
    of the two (the sign kept). relative: (replay / VSP - 1) instead of (replay - VSP)."""
    cands = [(n_r, sum_r)] if m <= 0 else [(n_r + m, sum_r + add_lo), (n_r + m, sum_r + add_hi)]
    best = None
    for n, s in cands:
        if n <= 0:
            d = float('nan')
        else:
            mean = s / n
            d = (mean / mean_v - 1.0) if relative else (mean - mean_v)
        if best is None or not math.isfinite(d) or (math.isfinite(best) and abs(d) > abs(best)):
            best = d
            if not math.isfinite(d):
                break
    return best


def finite(*xs):
    return all(isinstance(x, (int, float)) and math.isfinite(x) for x in xs)


def compare(vsp, replay, area_links, ff):
    """Checks on two link-hour tables + summaries. Returns (result dict, hourly rows, bottleneck rows)."""
    lh_v, s_v = vsp
    lh_r, s_r = replay
    hv = hour_stats(lh_v, area_links, ff)
    hr = hour_stats(lh_r, area_links, ff)
    keep = set(area_links) | set(BOTTLENECKS)
    imp = imputed(lh_v, lh_r, keep)
    bounds = link_tt_bounds(lh_v, lh_r, {l for (l, h) in imp}, ff)
    hourly = []
    fails = []
    for h in sorted(set(hv) | set(hr)):
        v = hv.get(h)
        r = hr.get(h)
        nv = v['n'] if v else 0
        nr = r['n'] if r else 0
        ratio_v = v['sum_ratio'] / nv if nv else float('nan')
        ratio_r = r['sum_ratio'] / nr if nr else float('nan')
        mh = [(m, l) for (l, hh), m in imp.items() if hh == h and l in area_links]
        m = sum(x for x, _ in mh)
        add_lo = sum(x * bounds[l][0] / ff[l] for x, l in mh)
        add_hi = sum(x * bounds[l][1] / ff[l] for x, l in mh)
        d = worst_delta(ratio_v, nr, r['sum_ratio'] if r else 0.0, m, add_lo, add_hi, False) \
            if nv else float('nan')
        dn = (nr / nv - 1.0) if nv else float('nan')
        ros_v = v['sum_tt_complete'] / v['sum_ff_complete'] if v and v['sum_ff_complete'] else float('nan')
        ros_r = r['sum_tt_complete'] / r['sum_ff_complete'] if r and r['sum_ff_complete'] else float('nan')
        row = dict(hour=h, n_vsp=nv, n_replay=nr, n_dev=dn, ratio_vsp=ratio_v, ratio_replay=ratio_r,
                   delta_ratio=(ratio_r - ratio_v), delta_ratio_checked=d,
                   n_censored_vsp=(nv - v['n_complete']) if v else 0,
                   n_censored_replay=(nr - r['n_complete']) if r else 0,
                   ratio_of_sums_vsp_complete=ros_v, ratio_of_sums_replay_complete=ros_r,
                   n_complete_vsp=v['n_complete'] if v else 0, n_imputed=m)
        row['in_check'] = h in HOURS
        if h in HOURS:
            if not finite(d, dn, ratio_v, ratio_r):
                fails.append('hour %02d: value not finite (ratio vsp %r replay %r)' % (h, ratio_v, ratio_r))
            else:
                if abs(d) > TOL_RATIO:
                    fails.append('hour %02d: |delta ratio| %.4f > %.2f' % (h, abs(d), TOL_RATIO))
                if abs(dn) > TOL_COUNT:
                    fails.append('hour %02d: traversals %d vs %d (%.2f %%, limit %.0f %%)'
                                 % (h, nr, nv, 100 * dn, 100 * TOL_COUNT))
        hourly.append(row)
    for h in HOURS:
        if h not in hv:
            fails.append('hour %02d: no VSP traversals' % h)

    bott = []
    for b in BOTTLENECKS:
        f0 = ff[b]
        for h in sorted({h for (l, h) in lh_v if l == b} | {h for (l, h) in lh_r if l == b}):
            v = lh_v.get((b, h), [0, 0.0, 0, 0.0])
            r = lh_r.get((b, h), [0, 0.0, 0, 0.0])
            nv, nr = v[0] + v[2], r[0] + r[2]
            bott.append(dict(link=b, hour=str(h), free_flow_s=f0, n_vsp=nv, n_replay=nr,
                             mean_tt_vsp=(v[1] + v[3]) / nv if nv else float('nan'),
                             mean_tt_replay=(r[1] + r[3]) / nr if nr else float('nan'),
                             dev_checked=float('nan'), in_check=False, n_imputed=imp.get((b, h), 0.0)))
        nv = sum(lh_v.get((b, h), [0, 0, 0, 0])[0] + lh_v.get((b, h), [0, 0, 0, 0])[2] for h in PEAK)
        sv = sum(lh_v.get((b, h), [0, 0.0, 0, 0.0])[1] + lh_v.get((b, h), [0, 0.0, 0, 0.0])[3] for h in PEAK)
        nr = sum(lh_r.get((b, h), [0, 0, 0, 0])[0] + lh_r.get((b, h), [0, 0, 0, 0])[2] for h in PEAK)
        sr = sum(lh_r.get((b, h), [0, 0.0, 0, 0.0])[1] + lh_r.get((b, h), [0, 0.0, 0, 0.0])[3] for h in PEAK)
        mv = sv / nv if nv else float('nan')
        m = sum(imp.get((b, h), 0.0) for h in PEAK)
        lo, hi = bounds[b] if m > 0 else (f0, f0)
        dev = worst_delta(mv, nr, sr, m, m * lo, m * hi, True) if nv else float('nan')
        row = dict(link=b, hour='15-17', free_flow_s=f0, n_vsp=nv, n_replay=nr, mean_tt_vsp=mv,
                   mean_tt_replay=sr / nr if nr else float('nan'), dev_checked=dev, in_check=True,
                   n_imputed=m)
        bott.append(row)
        if not finite(dev, mv, row['mean_tt_replay']):
            fails.append('bottleneck %s: peak value not finite (VSP n %d, replay n %d)' % (b, nv, nr))
        elif abs(dev) > TOL_BOTTLENECK:
            fails.append('bottleneck %s: peak mean tt %.1f s vs VSP %.1f s (%+.1f %% checked, limit 25 %%)'
                         % (b, row['mean_tt_replay'], mv, 100 * dev))

    tv = s_v['counters']['trips']
    tr = s_r['counters']['trips']
    trip_share = tr / tv if tv else float('nan')
    if not finite(trip_share):
        fails.append('trips: not finite (VSP %r, replay %r)' % (tv, tr))
    elif trip_share < MIN_TRIP_SHARE:
        fails.append('trips: %d of %d VSP trips (%.3f %% < %.1f %%)' % (tr, tv, 100 * trip_share,
                                                                         100 * MIN_TRIP_SHARE))
    missing_lh = [(k, x) for k, x in lh_v.items() if k[0] in area_links and k[1] in HOURS
                  and (x[0] + x[2]) > 0 and (lh_r.get(k, [0, 0, 0, 0])[0] + lh_r.get(k, [0, 0, 0, 0])[2]) == 0]
    in_hours_v = sum(x['n'] for h, x in hv.items() if h in HOURS)
    result = {
        'cv_version': CV_VERSION, 'pass': not fails, 'failures': fails,
        'tolerances': {'delta_ratio_abs': TOL_RATIO, 'traversal_count_rel': TOL_COUNT,
                       'trips_min_share': MIN_TRIP_SHARE, 'bottleneck_peak_rel': TOL_BOTTLENECK,
                       'hours': [HOURS[0], HOURS[-1]], 'peak_hours': list(PEAK),
                       'bottlenecks': list(BOTTLENECKS)},
        'trips': {'vsp': tv, 'replay': tr, 'share': trip_share},
        'counters': {'vsp': s_v['counters'], 'replay': s_r['counters']},
        'area': {'n_links': len(area_links),
                 'link_hours_vsp_without_replay_06_20': len(missing_lh),
                 'traversals_there_vsp': sum(x[0] + x[2] for _, x in missing_lh),
                 'traversals_vsp_06_20': in_hours_v},
        'imputation': {'links_with_deficit': len({l for (l, h) in imp}),
                       'traversals_imputed': sum(imp.values())},
    }
    return result, hourly, bott


LINK_HOUR_CMP_COLS = ('link', 'hour', 'n_vsp', 'n_replay', 'mean_tt_vsp', 'mean_tt_replay', 'freeflow')


def link_hour_rows(lh_v, lh_r, links, ff):
    """Both tables joined per (link, hour) on `links` (complete + censored traversals)."""
    rows = []
    for (l, h) in sorted(k for k in set(lh_v) | set(lh_r) if k[0] in links):
        v = lh_v.get((l, h), [0, 0.0, 0, 0.0])
        r = lh_r.get((l, h), [0, 0.0, 0, 0.0])
        nv, nr = v[0] + v[2], r[0] + r[2]
        rows.append(dict(link=l, hour=h, n_vsp=nv, n_replay=nr,
                         mean_tt_vsp=(v[1] + v[3]) / nv if nv else float('nan'),
                         mean_tt_replay=(r[1] + r[3]) / nr if nr else float('nan'), freeflow=ff[l]))
    return rows


def crosscheck(java_lh, py_lh, keep):
    """Java link-hour table (filtered to keep) == the Python aggregate of the same replay events."""
    a = {k: v for k, v in java_lh.items() if k[0] in keep}
    diffs = []
    for k in sorted(set(a) | set(py_lh)):
        x = a.get(k, [0, 0.0, 0, 0.0])
        y = py_lh.get(k, [0, 0.0, 0, 0.0])
        if x[0] != y[0] or x[2] != y[2] or abs(x[1] - y[1]) > 1e-3 or abs(x[3] - y[3]) > 1e-3:
            diffs.append((k, x, y))
    return diffs


def fmt(x):
    if isinstance(x, float):
        return 'nan' if not math.isfinite(x) else '%.6g' % x
    return str(x)


def write_rows(path, rows, cols):
    with open(path, 'w', encoding='ascii', newline='') as f:
        f.write('# CV_VERSION=%s\n%s\n' % (CV_VERSION, ';'.join(cols)))
        for r in rows:
            f.write(';'.join(fmt(r[c]) for c in cols) + '\n')


HOURLY_COLS = ('hour', 'in_check', 'n_vsp', 'n_replay', 'n_dev', 'ratio_vsp', 'ratio_replay', 'delta_ratio',
               'delta_ratio_checked', 'n_censored_vsp', 'n_censored_replay', 'n_complete_vsp',
               'ratio_of_sums_vsp_complete', 'ratio_of_sums_replay_complete', 'n_imputed')
BOTT_COLS = ('link', 'hour', 'in_check', 'free_flow_s', 'n_vsp', 'n_replay', 'mean_tt_vsp', 'mean_tt_replay',
             'dev_checked', 'n_imputed')


def manifest_check(hourly, manifest):
    """VSP side, complete traversals only, against the C2 manifest's resident area statistics (same
    conventions: both must agree exactly on counts, and on the ratio of sums to 4 decimals)."""
    res = manifest.get('area_traversals', {}).get('res', {}).get('by_entry_hour', {})
    rows = {r['hour']: r for r in hourly}
    out = []
    for h in sorted(set(rows) | set(int(k) for k in res)):
        m = res.get('%02d' % h)
        n = rows[h]['n_complete_vsp'] if h in rows else 0
        r = rows[h]['ratio_of_sums_vsp_complete'] if h in rows else float('nan')
        if m is None and n == 0:
            continue
        mn = m['n'] if m else 0
        mr = m['ratio_tt_ff'] if m else None
        # the manifest rounds to 4 decimals; summation order differs, so allow half a unit plus float noise
        ok = mn == n and (mr is None or abs(r - mr) <= 5.1e-5)
        if not ok:
            out.append('hour %02d: aggregate n=%d ratio=%.4f, C2 manifest n=%d ratio=%r' % (h, n, r, mn, mr))
    return out


def cmd_compare(a):
    check_provenance(a.replay, a.bg_dir)   # before anything else
    c2 = c2_inputs(a.bg_dir)
    links = c2['net']['links']
    area = c2['area_links']
    keep = set(area) | set(BOTTLENECKS)
    ff = {l: free_flow(links[l]) for l in keep}
    vsp = read_side(a.vsp, keep)
    replay = read_side(a.replay, keep)
    result, hourly, bott = compare(vsp, replay, area, ff)
    mcheck = manifest_check(hourly, c2['manifest'])
    result['vsp_vs_c2_manifest'] = {'mismatches': mcheck}
    if mcheck:
        result['pass'] = False
        result['failures'].append('VSP aggregate disagrees with the C2 manifest (%d hours)' % len(mcheck))
    if a.crosscheck:
        py = read_side(a.crosscheck, keep)[0]
        diffs = crosscheck(replay[0], py, keep)
        result['crosscheck_java_vs_python'] = {'n_link_hours': len(py), 'n_diffs': len(diffs),
                                               'examples': [[k[0], k[1], x, y] for k, x, y in diffs[:10]]}
        if diffs:
            result['pass'] = False
            result['failures'].append('Java and Python disagree on %d replay link-hours' % len(diffs))
    result['inputs'] = {'vsp': os.path.abspath(a.vsp), 'replay': os.path.abspath(a.replay),
                        'bg_dir': os.path.abspath(a.bg_dir),
                        'crosscheck': os.path.abspath(a.crosscheck) if a.crosscheck else None,
                        'tool_sha256': eb.sha256_file(os.path.abspath(__file__)), 'git_head': eb.git_head()}
    os.makedirs(a.out, exist_ok=True)
    write_rows(os.path.join(a.out, 'hourly.csv'), hourly, HOURLY_COLS)
    write_rows(os.path.join(a.out, 'bottlenecks.csv'), bott, BOTT_COLS)
    write_rows(os.path.join(a.out, 'link_hour_cmp.csv'), link_hour_rows(vsp[0], replay[0], keep, ff),
               LINK_HOUR_CMP_COLS)
    with open(os.path.join(a.out, 'comparison.json'), 'w', encoding='ascii') as f:
        json.dump(result, f, indent=1, default=lambda x: None)
    for row in hourly:
        if row['in_check']:
            log('h%02d n %7d/%7d (%+.2f %%) ratio %.4f/%.4f checked delta %+.4f'
                % (row['hour'], row['n_replay'], row['n_vsp'], 100 * row['n_dev'], row['ratio_replay'],
                   row['ratio_vsp'], row['delta_ratio_checked']))
    for row in bott:
        if row['in_check']:
            log('%s peak: n %d/%d mean tt %.1f/%.1f s checked %+.1f %%'
                % (row['link'], row['n_replay'], row['n_vsp'], row['mean_tt_replay'], row['mean_tt_vsp'],
                   100 * row['dev_checked']))
    log('trips %d/%d (%.3f %%)' % (result['trips']['replay'], result['trips']['vsp'], 100 * result['trips']['share']))
    log('PASS' if result['pass'] else 'FAIL: ' + ' | '.join(result['failures']))
    return 0 if result['pass'] else 1


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    sub = ap.add_subparsers(dest='cmd', required=True)
    g = sub.add_parser('aggregate')
    g.add_argument('--events', required=True)
    g.add_argument('--bg-dir', required=True, help='C2 output of --mode validation')
    g.add_argument('--out', required=True)
    c = sub.add_parser('compare')
    c.add_argument('--vsp', required=True, help='aggregate dir of the VSP events')
    c.add_argument('--replay', required=True, help='output dir of ResidualCapacityValidation')
    c.add_argument('--bg-dir', required=True)
    c.add_argument('--out', required=True)
    c.add_argument('--crosscheck', help='aggregate dir of the replay events (Java vs Python)')
    a = ap.parse_args(sys.argv[1:] if argv is None else argv)
    try:
        return cmd_aggregate(a) if a.cmd == 'aggregate' else cmd_compare(a)
    except (InputError, eb.InputError) as e:
        log('INPUT ERROR: %s' % e)
        return 2


if __name__ == '__main__':
    sys.exit(main())
