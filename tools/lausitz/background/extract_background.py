"""Background traffic from the published VSP Lausitz run (Teilplan C, Task C2).

Streams the VSP events once and writes, into --out:
  background_nce.xml.gz      NetworkChangeEvents (flowCapacity, absolute, veh/s) =
                             max(floor * cap, cap - pcu_bg) / 3600 per link and hour,
                             consecutive equal hours merged
  background_flow_hourly.csv link;hour;pcu_nonresident;pcu_resident;cap_vph;residual_vph;clamped
  jsprit_link_tt.csv         link;mean_tt_s;n  (service-area links, entry in 07:30-21:00, n >= --min-obs)
  daily_max_tt.csv           link;max_slot_tt_s;slot_start_s;n_slot  (largest slot mean, whole day,
                             slots with n >= --min-obs-slot)
  pt_partition.csv           vehicle;line;route;departure;class;pcu_car_links
  manifest.json              parameters, input SHA-256, counters, report numbers

Partition: a vehicle's flow is NOT background when our run simulates it itself:
  - driven by one of our residents (driver from 'vehicle enters traffic', dropped at
    'vehicle leaves traffic' / 'vehicle aborts', like MATSim's Vehicle2DriverEventHandler;
    PersonEntersVehicle also counts passengers and is not used), or
  - a transit vehicle serving a departure that our run simulates (mode run: departures kept in
    our filtered schedule, matched by line/route/departure id from TransitDriverStarts;
    mode validation: every transit departure).
Bikes are ignored everywhere. Everything else is background.

Event conventions: capacity use = outflow ('left link', hour of leaving, PCU of the vehicle type);
travel time = complete 'entered link' -> 'left link' pairs on the same link, binned at entry time.

Every output file carries BG_VERSION (CSV: first line '# BG_VERSION=bg-1'; XML: a comment).
Exit codes: 0 ok, 2 bad input, 3 unknown-link share of the background flow above --max-unknown-share.
ASCII only. Usage: python -u extract_background.py --help
"""
import argparse
import gzip
import hashlib
import io
import json
import math
import os
import re
import struct
import subprocess
import sys
import time
from array import array

BG_VERSION = 'bg-1'
DELIVERY_START_S = 7.5 * 3600.0   # hagrid.lausitz.DeliveryDay.START_S
DELIVERY_END_S = 21.0 * 3600.0    # hagrid.lausitz.DeliveryDay.END_S
MAX_UNKNOWN_TYPE_SHARE = 0.001   # vehicles missing from --vehicles: share of the background PCU
AREA_RULE ='car links whose from- and to-node both lie inside the union of all shapefile features'
HOURS0 = 48

CLS_BIKE, CLS_RES, CLS_BG, CLS_PT_SIM, CLS_PT_BG = 'bike', 'res', 'bg', 'pt_sim', 'pt_bg'
BACKGROUND = (CLS_BG, CLS_PT_BG)


class InputError(Exception):
    pass


# ------------------------------------------------------------------ helpers

def log(msg):
    print('[extract_background] ' + msg, flush=True)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(1 << 22), b''):
            h.update(chunk)
    return h.hexdigest()


def git_head():
    """HEAD of the repository that contains this tool, or 'unknown' (e.g. a copied snapshot)."""
    try:
        r = subprocess.run(['git', '-C', os.path.dirname(os.path.abspath(__file__)), 'rev-parse', 'HEAD'],
                           capture_output=True, text=True, timeout=30)
        head = r.stdout.strip()
        return head if r.returncode == 0 and head else 'unknown'
    except (OSError, subprocess.SubprocessError):
        return 'unknown'


class HashingReader(object):
    """Raw file wrapper that hashes every byte gzip reads (no second pass over 5.5 GB)."""

    def __init__(self, path):
        self.f = open(path, 'rb')
        self.h = hashlib.sha256()
        self.n = 0

    def read(self, size=-1):
        b = self.f.read(size)
        self.h.update(b)
        self.n += len(b)
        return b

    def finish(self):
        """Hash the rest (normally nothing) and return the hex digest of the whole file."""
        for chunk in iter(lambda: self.f.read(1 << 22), b''):
            self.h.update(chunk)
            self.n += len(chunk)
        self.f.close()
        return self.h.hexdigest()


def open_text(path):
    if path.endswith('.gz'):
        return gzip.open(path, 'rt', encoding='utf-8')
    return open(path, 'r', encoding='utf-8')


_ATTR = re.compile(r'([A-Za-z_:][\w:.-]*)="([^"]*)"')


def attrs_of(line):
    return dict(_ATTR.findall(line))


def parse_time_hms(s):
    p = s.split(':')
    return int(p[0]) * 3600 + int(p[1]) * 60 + float(p[2])


def fmt_hms(sec):
    sec = int(round(sec))
    return '%02d:%02d:%02d' % (sec // 3600, (sec % 3600) // 60, sec % 60)


def fmt_num(x):
    return format(x, '.10g')


# ------------------------------------------------------------------ service area

class ServiceArea(object):
    """Minimal polygon shapefile reader (type 5). Inside = inside ANY feature (union); within one
    feature the even-odd rule over all its rings (so holes stay holes)."""

    def __init__(self, shp_path):
        with open(shp_path, 'rb') as f:
            data = f.read()
        self.features = []
        pos = 100
        while pos + 8 <= len(data):
            _, clen = struct.unpack('>2i', data[pos:pos + 8])
            rec = data[pos + 8: pos + 8 + clen * 2]
            pos += 8 + clen * 2
            st = struct.unpack('<i', rec[:4])[0]
            if st == 0:
                continue
            if st != 5:
                raise InputError('area shapefile: shape type %d, expected polygon (5)' % st)
            nparts, npts = struct.unpack('<2i', rec[36:44])
            parts = list(struct.unpack('<%di' % nparts, rec[44:44 + 4 * nparts])) + [npts]
            base = 44 + 4 * nparts
            pts = [struct.unpack('<2d', rec[base + 16 * i: base + 16 * i + 16]) for i in range(npts)]
            rings = [pts[a:b] for a, b in zip(parts[:-1], parts[1:])]
            xs = [p[0] for p in pts]; ys = [p[1] for p in pts]
            self.features.append(((min(xs), min(ys), max(xs), max(ys)), rings))
        if not self.features:
            raise InputError('area shapefile has no polygon features: %s' % shp_path)
        self.bbox = (min(f[0][0] for f in self.features), min(f[0][1] for f in self.features),
                     max(f[0][2] for f in self.features), max(f[0][3] for f in self.features))
        prj = os.path.splitext(shp_path)[0] + '.prj'
        self.prj = open(prj, encoding='ascii', errors='replace').read() if os.path.exists(prj) else ''

    def crs_is_epsg25832(self):
        p = self.prj.upper()
        return ('UTM_ZONE_32N' in p and 'ETRS' in p) or '25832' in p

    @staticmethod
    def _in_rings(rings, x, y):
        c = False
        for r in rings:
            n = len(r)
            for i in range(n):
                x1, y1 = r[i]
                x2, y2 = r[(i + 1) % n]
                if (y1 > y) != (y2 > y) and x < (x2 - x1) * (y - y1) / (y2 - y1) + x1:
                    c = not c
        return c

    def contains(self, x, y):
        for (x0, y0, x1, y1), rings in self.features:
            if x0 <= x <= x1 and y0 <= y <= y1 and self._in_rings(rings, x, y):
                return True
        return False


# ------------------------------------------------------------------ input loaders

def load_network(path):
    nodes, links = {}, {}
    capperiod = None
    crs = None
    with open_text(path) as f:
        for line in f:
            s = line.lstrip()
            if s.startswith('<node '):
                a = attrs_of(s)
                nodes[a['id']] = (float(a['x']), float(a['y']))
            elif s.startswith('<link '):
                a = attrs_of(s)
                links[a['id']] = (a['from'], a['to'], float(a['length']), float(a['freespeed']),
                                  float(a['capacity']), frozenset(a.get('modes', 'car').split(',')))
            elif s.startswith('<links'):
                a = attrs_of(s)
                capperiod = parse_time_hms(a.get('capperiod', '01:00:00'))
            elif 'coordinateReferenceSystem' in s and crs is None:
                m = re.search(r'>([^<]+)<', s)
                if m:
                    crs = m.group(1).strip()
    if not links:
        raise InputError('network has no links: %s' % path)
    if capperiod is None or capperiod <= 0:
        raise InputError('network capperiod missing or invalid')
    return {'nodes': nodes, 'links': links, 'capperiod_s': capperiod, 'crs': crs}


def load_vehicles(paths):
    types, veh = {}, {}
    rx_type = re.compile(r'<vehicleType id="([^"]+)"')
    rx_pce = re.compile(r'<passengerCarEquivalents pce="([^"]+)"')
    rx_mode = re.compile(r'<networkMode networkMode="([^"]+)"')
    rx_veh = re.compile(r'<vehicle id="([^"]+)" type="([^"]+)"')
    for p in paths:
        cur = None
        with open_text(p) as f:
            for line in f:
                m = rx_veh.search(line)
                if m:
                    veh[m.group(1)] = m.group(2)
                    continue
                m = rx_type.search(line)
                if m:
                    cur = m.group(1)
                    types.setdefault(cur, {'pce': 1.0, 'mode': 'car'})
                    continue
                if cur is not None:
                    m = rx_pce.search(line)
                    if m:
                        types[cur]['pce'] = float(m.group(1))
                    m = rx_mode.search(line)
                    if m:
                        types[cur]['mode'] = m.group(1)
                    if '</vehicleType>' in line:
                        cur = None
    return types, veh


def load_residents(path):
    rx = re.compile(r'<person id="([^"]+)"')
    out = set()
    with open_text(path) as f:
        for line in f:
            m = rx.search(line)
            if m:
                out.add(m.group(1))
    if not out:
        raise InputError('no persons in residents file: %s' % path)
    return out


def load_schedule_departures(path):
    """(line, route, departure) -> vehicleRefId."""
    rx_line = re.compile(r'<transitLine id="([^"]+)"')
    rx_route = re.compile(r'<transitRoute id="([^"]+)"')
    rx_dep = re.compile(r'<departure ')
    out = {}
    line_id = route_id = None
    with open_text(path) as f:
        for line in f:
            m = rx_line.search(line)
            if m:
                line_id = m.group(1)
                continue
            m = rx_route.search(line)
            if m:
                route_id = m.group(1)
                continue
            if rx_dep.search(line):
                a = attrs_of(line)
                out[(line_id, route_id, a['id'])] = a.get('vehicleRefId')
    return out


# ------------------------------------------------------------------ streaming

class Acc(object):
    def __init__(self, net, area_links, types, veh2type, residents, kept, mode, slice_s):
        self.links = net['links']
        self.area_links = area_links
        self.types = types
        self.veh2type = veh2type
        self.residents = residents
        self.kept = kept
        self.mode = mode
        self.slice_s = slice_s
        # per-link hourly outflow (car links of the network only)
        self.flow_bg = {}
        self.flow_res = {}
        self.unknown_pcu = {CLS_RES: 0.0, CLS_BG: 0.0, CLS_PT_SIM: 0.0, CLS_PT_BG: 0.0}
        self.unknown_ids = {}
        self.noncar_pcu = {CLS_RES: 0.0, CLS_BG: 0.0, CLS_PT_SIM: 0.0, CLS_PT_BG: 0.0}
        self.car_pcu = {CLS_RES: 0.0, CLS_BG: 0.0, CLS_PT_SIM: 0.0, CLS_PT_BG: 0.0}
        # travel times (service-area links, residents + background, no transit, no bikes)
        self.win = {}      # link -> [sum_tt, n]
        self.slot = {}     # (link, slot) -> [sum_tt, n]
        # area sanity stats by entry hour, group -> hour -> [n, tt, ff, km]
        self.area_h = {}
        # state
        self.vclass = {}   # vehicle -> class of its current trip
        self.vpcu = {}     # vehicle -> pcu (cache)
        self.open = {}     # vehicle -> (link, t_enter)
        self.ptclass = {}  # transit vehicle -> class of its current departure
        self.ptdep = {}    # transit vehicle -> departure key
        self.partition = {}  # departure key -> [vehicle, class, pcu_car_links]
        self.n_dup_departures = 0
        self.unknown_type_vehicles = set()
        self.unknown_type_bg_pcu = 0.0   # background outflow of vehicles missing from --vehicles
        self.c = dict(n_entered=0, n_left=0, n_paired=0, n_left_unopened=0, n_entered_unclosed=0,
                      n_left_link_mismatch=0, n_left_no_driver=0, n_bike_link_events=0,
                      n_vehicle_enters_traffic=0, n_vehicle_leaves_traffic=0, n_vehicle_aborts=0,
                      n_transit_driver_starts=0, n_lines=0)
        self.max_hour = 0

    # -- classification
    def _pcu_and_mode(self, veh, mode_hint):
        t = self.veh2type.get(veh)
        if t is None or t not in self.types:
            self.unknown_type_vehicles.add(veh)
            ty = self.types.get(mode_hint)
            return (ty['pce'] if ty else 1.0), mode_hint
        ty = self.types[t]
        return ty['pce'], ty['mode']

    def on_enters_traffic(self, person, veh, mode):
        self.c['n_vehicle_enters_traffic'] += 1
        pcu, tmode = self._pcu_and_mode(veh, mode)
        if mode == 'bike' or tmode == 'bike':
            cls = CLS_BIKE
        elif veh in self.ptclass:
            cls = self.ptclass[veh]
        elif person in self.residents:
            cls = CLS_RES
        else:
            cls = CLS_BG
        self.vclass[veh] = cls
        self.vpcu[veh] = pcu

    def on_leaves_traffic(self, veh, key='n_vehicle_leaves_traffic'):
        self.c[key] += 1
        cls = self.vclass.pop(veh, None)
        self.vpcu.pop(veh, None)
        o = self.open.pop(veh, None)
        if o is not None and cls != CLS_BIKE:
            self.c['n_entered_unclosed'] += 1

    def on_transit_driver_starts(self, veh, line, route, dep):
        self.c['n_transit_driver_starts'] += 1
        key = (line, route, dep)
        if self.mode == 'validation' or key in self.kept:
            cls = CLS_PT_SIM
        else:
            cls = CLS_PT_BG
        self.ptclass[veh] = cls
        self.ptdep[veh] = key
        if key in self.partition:
            self.n_dup_departures += 1
        else:
            self.partition[key] = [veh, cls, 0.0]

    def on_entered(self, t, link, veh):
        if self.vclass.get(veh) == CLS_BIKE:
            self.c['n_bike_link_events'] += 1
            return
        self.c['n_entered'] += 1
        if veh in self.open:
            self.c['n_entered_unclosed'] += 1
        self.open[veh] = (link, t)

    def on_left(self, t, link, veh):
        cls = self.vclass.get(veh)
        if cls == CLS_BIKE:
            self.c['n_bike_link_events'] += 1
            return
        if cls is None:
            self.c['n_left_no_driver'] += 1
            cls = CLS_BG
            pcu, tmode = self._pcu_and_mode(veh, 'car')
            if tmode == 'bike':
                self.c['n_bike_link_events'] += 1
                return
        else:
            pcu = self.vpcu[veh]
        self.c['n_left'] += 1
        o = self.open.pop(veh, None)
        if o is not None and o[0] == link:
            self.c['n_paired'] += 1
            self._travel_time(link, o[1], t - o[1], cls)
        else:
            self.c['n_left_unopened'] += 1
            if o is not None:
                self.c['n_left_link_mismatch'] += 1
                self.c['n_entered_unclosed'] += 1
        # outflow
        if (cls == CLS_BG or cls == CLS_PT_BG) and veh in self.unknown_type_vehicles:
            self.unknown_type_bg_pcu += pcu
        L = self.links.get(link)
        if L is None:
            self.unknown_pcu[cls] += pcu
            self.unknown_ids[link] = self.unknown_ids.get(link, 0.0) + pcu
            return
        if 'car' not in L[5]:
            self.noncar_pcu[cls] += pcu
            return
        self.car_pcu[cls] += pcu
        if cls == CLS_PT_SIM or cls == CLS_PT_BG:
            self.partition[self.ptdep[veh]][2] += pcu
        if cls == CLS_PT_SIM:
            return
        h = int(t // 3600.0)
        if h > self.max_hour:
            self.max_hour = h
        store = self.flow_res if cls == CLS_RES else self.flow_bg
        arr = store.get(link)
        if arr is None:
            arr = array('d', bytes(8 * max(HOURS0, h + 1)))
            store[link] = arr
        elif h >= len(arr):
            arr.extend(array('d', bytes(8 * (h + 1 - len(arr)))))
        arr[h] += pcu

    def _travel_time(self, link, t_in, tt, cls):
        if link not in self.area_links:
            return
        L = self.links[link]
        ff = math.floor(L[2] / L[3]) + 1.0 if L[3] > 0 else float('nan')
        h = int(t_in // 3600.0)
        groups = ('all', cls)
        for g in groups:
            hh = self.area_h.setdefault(g, {})
            a = hh.get(h)
            if a is None:
                a = hh[h] = [0, 0.0, 0.0, 0.0]
            a[0] += 1; a[1] += tt; a[2] += ff; a[3] += L[2] / 1000.0
        if cls == CLS_PT_SIM or cls == CLS_PT_BG:
            return
        if DELIVERY_START_S <= t_in < DELIVERY_END_S:
            w = self.win.get(link)
            if w is None:
                w = self.win[link] = [0.0, 0]
            w[0] += tt; w[1] += 1
        k = (link, int(t_in // self.slice_s))
        s = self.slot.get(k)
        if s is None:
            s = self.slot[k] = [0.0, 0]
        s[0] += tt; s[1] += 1


def stream_events(path, acc):
    reader = HashingReader(path)
    t0 = time.time()
    n = 0
    with gzip.GzipFile(fileobj=reader, mode='rb') as gz:
        f = io.TextIOWrapper(io.BufferedReader(gz, buffer_size=1 << 22), encoding='utf-8')
        for line in f:
            n += 1
            if n % 50000000 == 0:
                log('%d M lines, %.0f s, %.1f GB compressed read' % (n // 1000000, time.time() - t0, reader.n / 1e9))
            p = line.split('"')
            if len(p) < 4:
                continue
            if p[2] != ' type=':
                a = attrs_of(line)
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
                    a = attrs_of(line)
                    t, link, veh = float(a['time']), a['link'], a['vehicle']
                if typ == 'left link':
                    acc.on_left(t, link, veh)
                else:
                    acc.on_entered(t, link, veh)
            elif typ == 'vehicle enters traffic':
                if p is not None and len(p) >= 12 and p[4] == ' person=' and p[8] == ' vehicle=' \
                        and p[10] == ' networkMode=':
                    acc.on_enters_traffic(p[5], p[9], p[11])
                else:
                    a = attrs_of(line)
                    acc.on_enters_traffic(a.get('person'), a['vehicle'], a.get('networkMode', 'car'))
            elif typ == 'vehicle leaves traffic':
                if p is not None and len(p) >= 10 and p[8] == ' vehicle=':
                    acc.on_leaves_traffic(p[9])
                else:
                    a = attrs_of(line)
                    acc.on_leaves_traffic(a['vehicle'])
            elif typ == 'vehicle aborts':
                a = attrs_of(line)
                acc.on_leaves_traffic(a['vehicle'], 'n_vehicle_aborts')
            elif typ == 'TransitDriverStarts':
                a = attrs_of(line)
                acc.on_transit_driver_starts(a['vehicleId'], a.get('transitLineId'),
                                             a.get('transitRouteId'), a.get('departureId'))
        f.detach()
    acc.c['n_lines'] = n
    # entries still open at the end of the file
    acc.c['n_entered_unclosed'] += sum(1 for v in acc.open if acc.vclass.get(v) != CLS_BIKE)
    acc.c['n_open_at_end'] = len(acc.open)
    digest = reader.finish()
    log('events streamed: %d lines in %.0f s' % (n, time.time() - t0))
    return digest, reader.n


# ------------------------------------------------------------------ outputs

def residual_series(cap_vph, bg, floor, min_hours=0):
    """Full hourly series from hour 0 to one hour after the last background hour (at least
    min_hours long). The single place where the floor is applied.
    Returns list of (hour, pcu_bg, residual_vph, clamped)."""
    last = -1
    for h in range(len(bg)):
        if bg[h] > 0:
            last = h
    out = []
    for h in range(max(last + 2, min_hours)):
        p = bg[h] if h < len(bg) else 0.0
        r = cap_vph - p
        clamped = r < floor * cap_vph
        if clamped:
            r = floor * cap_vph
        out.append((h, p, r, clamped))
    return out


def xml_attr(s):
    # ids are taken verbatim from MATSim XML files, i.e. already escaped; only guard raw specials
    return s.replace('<', '&lt;').replace('"', '&quot;')


def write_outputs(out, acc, net, floor, min_obs, min_obs_slot):
    capp = net['capperiod_s']
    links = net['links']
    nce = []
    flow_rows = []
    floor_hours = []
    skipped = []
    for link in sorted(set(acc.flow_bg) | set(acc.flow_res)):
        cap_vph = links[link][4] * 3600.0 / capp
        bg = acc.flow_bg.get(link, array('d'))
        res = acc.flow_res.get(link, array('d'))
        if cap_vph <= 0:
            if any(x > 0 for x in bg):
                skipped.append(link)
            continue
        # hours after the last background hour have r == cap_vph == prev: no extra events
        series = residual_series(cap_vph, bg, floor, len(res))
        prev = cap_vph
        for h, pb, r, clamped in series:
            if r != prev:
                nce.append((h * 3600, link, r / 3600.0))
            prev = r
            if clamped:
                floor_hours.append((link, h, pb, cap_vph))
            pr = res[h] if h < len(res) else 0.0
            if pb > 0 or pr > 0:
                flow_rows.append('%s;%d;%s;%s;%s;%s;%d\n' % (link, h, fmt_num(pb), fmt_num(pr), fmt_num(cap_vph),
                                                             fmt_num(r), 1 if clamped else 0))
    for _, _, v in nce:
        if not (v > 0) or math.isinf(v):
            raise AssertionError('non-positive flowCapacity in change events: %r' % v)
    nce.sort(key=lambda e: (e[0], e[1]))
    hdr = '# BG_VERSION=%s\n' % BG_VERSION
    # mtime=0 and no file name in the gzip header: a rerun is byte-identical (C3 hashes this file)
    with open(os.path.join(out, 'background_nce.xml.gz'), 'wb') as raw, \
            gzip.GzipFile(filename='', mode='wb', fileobj=raw, mtime=0) as gz, \
            io.TextIOWrapper(gz, encoding='utf-8', newline='\n') as f:
        f.write('<?xml version="1.0" encoding="UTF-8"?>\n')
        f.write('<!-- BG_VERSION=%s : residual flow capacity from VSP background traffic -->\n' % BG_VERSION)
        f.write('<networkChangeEvents xmlns="http://www.matsim.org/files/dtd" '
                'xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" '
                'xsi:schemaLocation="http://www.matsim.org/files/dtd '
                'http://www.matsim.org/files/dtd/networkChangeEvents.xsd">\n\n')
        for t, link, v in nce:
            f.write('\t<networkChangeEvent startTime="%s">\n\t\t<link refId="%s"/>\n'
                    '\t\t<flowCapacity type="absolute" value="%r"/>\n\t</networkChangeEvent>\n\n'
                    % (fmt_hms(t), xml_attr(link), v))
        f.write('</networkChangeEvents>\n')
    with open(os.path.join(out, 'background_flow_hourly.csv'), 'w', encoding='utf-8', newline='') as f:
        f.write(hdr)
        f.write('link;hour;pcu_nonresident;pcu_resident;cap_vph;residual_vph;clamped\n')
        f.writelines(flow_rows)
    n_js = 0
    with open(os.path.join(out, 'jsprit_link_tt.csv'), 'w', encoding='utf-8', newline='') as f:
        f.write(hdr)
        f.write('link;mean_tt_s;n\n')
        for link in sorted(acc.win):
            s, n = acc.win[link]
            if n >= min_obs:
                f.write('%s;%.3f;%d\n' % (link, s / n, n))
                n_js += 1
    best = {}
    for (link, k), (s, n) in acc.slot.items():
        if n < min_obs_slot:
            continue
        m = s / n
        b = best.get(link)
        if b is None or m > b[0] or (m == b[0] and k < b[1]):
            best[link] = (m, k, n)
    with open(os.path.join(out, 'daily_max_tt.csv'), 'w', encoding='utf-8', newline='') as f:
        f.write(hdr)
        f.write('link;max_slot_tt_s;slot_start_s;n_slot\n')
        for link in sorted(best):
            m, k, n = best[link]
            f.write('%s;%.3f;%d;%d\n' % (link, m, k * acc.slice_s, n))
    with open(os.path.join(out, 'pt_partition.csv'), 'w', encoding='utf-8', newline='') as f:
        f.write(hdr)
        f.write('vehicle;line;route;departure;class;pcu_car_links\n')
        for key in sorted(acc.partition, key=lambda k: tuple(x or '' for x in k)):
            veh, cls, pcu = acc.partition[key]
            f.write('%s;%s;%s;%s;%s;%s\n' % (veh, key[0], key[1], key[2],
                                             'simulated' if cls == CLS_PT_SIM else 'background', fmt_num(pcu)))
    return dict(n_nce_events=len(nce), n_links_with_nce=len({e[1] for e in nce}),
                n_flow_rows=len(flow_rows), floor_hours=floor_hours, skipped=skipped,
                n_jsprit_links=n_js, n_daily_max_links=len(best))


def area_summary(acc):
    out = {}
    for g, hh in sorted(acc.area_h.items()):
        hours = {}
        for h in sorted(hh):
            n, tt, ff, km = hh[h]
            hours['%02d' % h] = {'n': n, 'veh_km': round(km, 1), 'ratio_tt_ff': round(tt / ff, 4) if ff else None}
        n = sum(a[0] for a in hh.values()); tt = sum(a[1] for a in hh.values())
        ff = sum(a[2] for a in hh.values()); km = sum(a[3] for a in hh.values())
        out[g] = {'n': n, 'veh_km': round(km, 1), 'ratio_tt_ff': round(tt / ff, 4) if ff else None,
                  'by_entry_hour': hours}
    return out


# ------------------------------------------------------------------ main

def parse_args(argv):
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('--events', required=True)
    ap.add_argument('--vehicles', required=True, nargs='+',
                    help='VSP vehicle files (types with pcuEquivalents and vehicle->type)')
    ap.add_argument('--network', required=True, help='network the change events are written for')
    ap.add_argument('--residents', required=True, help='population whose person ids are our residents')
    ap.add_argument('--simulated-transit', nargs=2, metavar=('SCHEDULE', 'VEHICLES'),
                    help='our filtered transitSchedule and transitVehicles (required in mode run)')
    ap.add_argument('--area', required=True, help='drt-service-area.shp (union of its features)')
    ap.add_argument('--out', required=True)
    ap.add_argument('--mode', choices=('run', 'validation'), default='run')
    ap.add_argument('--floor', type=float, default=0.10)
    ap.add_argument('--slice', type=int, default=1800, help='slot width [s] for daily_max_tt.csv')
    ap.add_argument('--min-obs', type=int, default=10)
    ap.add_argument('--min-obs-slot', type=int, default=3)
    ap.add_argument('--max-unknown-share', type=float, default=0.01)
    a = ap.parse_args(argv)
    if a.mode == 'run' and not a.simulated_transit:
        ap.error('--simulated-transit SCHEDULE VEHICLES is required in mode run')
    if not (0.0 < a.floor <= 1.0):
        ap.error('--floor must be in (0, 1]')
    if a.slice <= 0 or 3600 % a.slice != 0:
        ap.error('--slice must divide 3600')
    return a


def main(argv=None):
    a = parse_args(sys.argv[1:] if argv is None else argv)
    t_start = time.time()
    os.makedirs(a.out, exist_ok=True)
    try:
        return _run(a, t_start)
    except InputError as e:
        log('INPUT ERROR: %s' % e)
        return 2


def _run(a, t_start):
    for name in ('background_nce.xml.gz', 'background_flow_hourly.csv', 'jsprit_link_tt.csv',
                 'daily_max_tt.csv', 'pt_partition.csv', 'manifest.json'):
        p = os.path.join(a.out, name)
        if os.path.exists(p):
            os.remove(p)
    log('mode %s, loading inputs' % a.mode)
    net = load_network(a.network)
    area = ServiceArea(a.area)
    if not area.crs_is_epsg25832():
        raise InputError('area .prj is not EPSG:25832 (ETRS89 / UTM 32N): %r' % area.prj[:80])
    if net['crs'] is not None and net['crs'] != 'EPSG:25832':
        raise InputError('network CRS %s, expected EPSG:25832' % net['crs'])
    xs = [v[0] for v in net['nodes'].values()]; ys = [v[1] for v in net['nodes'].values()]
    b = area.bbox
    if not (min(xs) <= b[0] and max(xs) >= b[2] and min(ys) <= b[1] and max(ys) >= b[3]):
        raise InputError('service area bbox %r not inside network bbox: CRS mismatch?' % (b,))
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
    if not area_links:
        raise InputError('no car link inside the service area: CRS mismatch?')
    types, veh2type = load_vehicles(a.vehicles)
    residents = load_residents(a.residents)
    kept = {}
    if a.mode == 'run':
        kept = load_schedule_departures(a.simulated_transit[0])
        _, tveh = load_vehicles([a.simulated_transit[1]])
        missing = [k for k, v in kept.items() if v not in tveh]
        if missing:
            raise InputError('%d departures of the simulated schedule reference vehicles missing from %s'
                             % (len(missing), a.simulated_transit[1]))
    log('network %d links (%d in area), %d vehicle types, %d vehicles, %d residents, %d kept departures'
        % (len(net['links']), len(area_links), len(types), len(veh2type), len(residents), len(kept)))
    acc = Acc(net, area_links, types, veh2type, residents, set(kept), a.mode, a.slice)
    ev_sha, ev_bytes = stream_events(a.events, acc)

    bg_unknown = sum(acc.unknown_pcu[c] for c in BACKGROUND)
    bg_total = bg_unknown + sum(acc.car_pcu[c] + acc.noncar_pcu[c] for c in BACKGROUND)
    res_total = acc.unknown_pcu[CLS_RES] + acc.car_pcu[CLS_RES] + acc.noncar_pcu[CLS_RES]
    unk_share = bg_unknown / bg_total if bg_total > 0 else 0.0
    unk_type_share = acc.unknown_type_bg_pcu / bg_total if bg_total > 0 else 0.0
    top_unknown = sorted(acc.unknown_ids.items(), key=lambda kv: -kv[1])[:20]

    c = acc.c
    c['n_unpaired'] = c['n_left_unopened'] + c['n_entered_unclosed']
    c['reconciled'] = (c['n_entered'] == c['n_paired'] + c['n_entered_unclosed']
                       and c['n_left'] == c['n_paired'] + c['n_left_unopened'])

    inputs = {'events': {'path': os.path.abspath(a.events), 'sha256': ev_sha, 'bytes': ev_bytes},
              'network': {'path': os.path.abspath(a.network), 'sha256': sha256_file(a.network)},
              'residents': {'path': os.path.abspath(a.residents), 'sha256': sha256_file(a.residents),
                            'n_persons': len(residents)},
              'area': {'path': os.path.abspath(a.area), 'sha256': sha256_file(a.area)},
              'vehicles': [{'path': os.path.abspath(p), 'sha256': sha256_file(p)} for p in a.vehicles]}
    if a.mode == 'run':
        inputs['simulated_transit_schedule'] = {'path': os.path.abspath(a.simulated_transit[0]),
                                                'sha256': sha256_file(a.simulated_transit[0]),
                                                'n_departures': len(kept)}
        inputs['simulated_transit_vehicles'] = {'path': os.path.abspath(a.simulated_transit[1]),
                                                'sha256': sha256_file(a.simulated_transit[1])}
    n_sim = sum(1 for v in acc.partition.values() if v[1] == CLS_PT_SIM)
    seen_keys = set(acc.partition)
    transit = {'n_departures_seen': len(acc.partition), 'n_simulated': n_sim,
               'n_background': len(acc.partition) - n_sim,
               'n_duplicate_driver_starts': acc.n_dup_departures,
               'pcu_car_links_simulated': round(acc.car_pcu[CLS_PT_SIM], 3),
               'pcu_car_links_background': round(acc.car_pcu[CLS_PT_BG], 3)}
    if a.mode == 'run':
        transit['n_kept_departures'] = len(kept)
        transit['n_kept_not_seen_in_events'] = len(set(kept) - seen_keys)
        transit['n_kept_vehicle_id_differs'] = sum(1 for k, v in kept.items()
                                                   if k in acc.partition and acc.partition[k][0] != v)
    manifest = {
        'bg_version': BG_VERSION, 'tool': 'tools/lausitz/background/extract_background.py',
        'tool_sha256': sha256_file(os.path.abspath(__file__)), 'git_head': git_head(),
        'mode': a.mode, 'status': 'ok',
        'parameters': {'floor': a.floor, 'slice_s': a.slice, 'min_obs': a.min_obs,
                       'min_obs_slot': a.min_obs_slot, 'max_unknown_share': a.max_unknown_share,
                       'delivery_window_s': [DELIVERY_START_S, DELIVERY_END_S],
                       'capperiod_s': net['capperiod_s'], 'area_rule': AREA_RULE,
                       'travel_time_vehicles': 'residents + background, no transit vehicles, no bikes',
                       'flow': 'outflow at left link, hour of leaving, pce of the vehicle type'},
        'inputs': inputs,
        'area': {'n_links': len(area_links), 'n_features': len(area.features)},
        'counters': c,
        'unknown_links': {'n_link_ids': len(acc.unknown_ids), 'bg_pcu': round(bg_unknown, 3),
                          'share_of_bg_flow': unk_share, 'res_pcu': round(acc.unknown_pcu[CLS_RES], 3),
                          'share_of_res_flow': acc.unknown_pcu[CLS_RES] / res_total if res_total else 0.0,
                          'top': [[k, round(v, 3)] for k, v in top_unknown]},
        'flow_pcu': {'car_links': {k: round(v, 3) for k, v in acc.car_pcu.items()},
                     'noncar_links': {k: round(v, 3) for k, v in acc.noncar_pcu.items()},
                     'unknown_links': {k: round(v, 3) for k, v in acc.unknown_pcu.items()}},
        'vehicles_unknown_type': {'n': len(acc.unknown_type_vehicles),
                                  'examples': sorted(acc.unknown_type_vehicles)[:10],
                                  'bg_pcu': round(acc.unknown_type_bg_pcu, 3),
                                  'share_of_bg_flow': unk_type_share,
                                  'max_share': MAX_UNKNOWN_TYPE_SHARE},
        'transit': transit,
        'area_traversals': area_summary(acc),
    }
    mpath = os.path.join(a.out, 'manifest.json')
    if unk_type_share > MAX_UNKNOWN_TYPE_SHARE:
        manifest['status'] = 'aborted_unknown_vehicle_types'
        with open(mpath, 'w', encoding='ascii') as f:
            json.dump(manifest, f, indent=1, sort_keys=False)
        raise InputError('vehicles missing from --vehicles carry %.4f %% of the background flow (> %.4f %%), '
                         'see %s' % (100 * unk_type_share, 100 * MAX_UNKNOWN_TYPE_SHARE, mpath))
    if unk_share > a.max_unknown_share:
        manifest['status'] = 'aborted_unknown_link_share'
        with open(mpath, 'w', encoding='ascii') as f:
            json.dump(manifest, f, indent=1, sort_keys=False)
        log('ABORT: unknown links carry %.3f %% of the background flow (> %.3f %%), see %s'
            % (100 * unk_share, 100 * a.max_unknown_share, mpath))
        return 3
    res = write_outputs(a.out, acc, net, a.floor, a.min_obs, a.min_obs_slot)
    manifest['outputs'] = {
        'n_nce_events': res['n_nce_events'], 'n_links_with_nce': res['n_links_with_nce'],
        'n_flow_rows': res['n_flow_rows'], 'n_jsprit_links': res['n_jsprit_links'],
        'n_daily_max_links': res['n_daily_max_links'],
        'sha256': {n: sha256_file(os.path.join(a.out, n)) for n in
                   ('background_nce.xml.gz', 'background_flow_hourly.csv', 'jsprit_link_tt.csv',
                    'daily_max_tt.csv', 'pt_partition.csv')}}
    manifest['link_hours_at_floor'] = len(res['floor_hours'])
    manifest['links_at_floor'] = len({x[0] for x in res['floor_hours']})
    manifest['floor_link_hours_top'] = [[l, h, round(p, 2), round(cv, 1)] for l, h, p, cv in
                                        sorted(res['floor_hours'], key=lambda x: -(x[2] / x[3]))[:50]]
    manifest['links_skipped_capacity_le_0'] = res['skipped']
    manifest['runtime_s'] = round(time.time() - t_start, 1)
    with open(mpath, 'w', encoding='ascii') as f:
        json.dump(manifest, f, indent=1, sort_keys=False)
    log('done: %d change events on %d links, %d link-hours at the floor, unknown share %.4f %%, '
        '%d jsprit links, %d daily-max links' % (res['n_nce_events'], res['n_links_with_nce'],
                                                 len(res['floor_hours']), 100 * unk_share,
                                                 res['n_jsprit_links'], res['n_daily_max_links']))
    return 0


if __name__ == '__main__':
    sys.exit(main())
