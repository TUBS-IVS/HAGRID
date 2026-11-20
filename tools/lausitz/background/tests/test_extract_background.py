"""Tests for tools/lausitz/background/extract_background.py (Teilplan C, Task C2).

Every test builds a mini network, mini vehicles, mini population, mini schedule,
a two-feature service-area shapefile and a mini events file in tmp_path.
ASCII only.
"""
import csv
import gzip
import hashlib
import importlib.util
import json
import os
import struct
import subprocess
import sys
import time

import pytest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.join(os.path.dirname(HERE), 'extract_background.py')


def _load():
    spec = importlib.util.spec_from_file_location('extract_background', TOOL)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


eb = _load()

# ---------------------------------------------------------------- fixtures

NODES = {
    'n1': (100, 100), 'n2': (500, 100), 'n3': (900, 100), 'n4': (1500, 100),
    'n5': (5000, 5000), 'n6': (6000, 5000), 'n0': (-500, -500),
}
# id: (from, to, length, freespeed, capacity, modes)
LINKS = {
    'L1': ('n1', 'n2', 100.0, 10.0, 1000.0, 'car,ride'),
    'L2': ('n2', 'n3', 100.0, 10.0, 1000.0, 'car,ride'),
    'L3': ('n3', 'n4', 100.0, 10.0, 1000.0, 'car,ride'),   # spans both features
    'LB': ('n2', 'n1', 100.0, 10.0, 1000.0, 'car'),
    'LC': ('n3', 'n2', 100.0, 10.0, 1000.0, 'car'),
    'LS': ('n1', 'n3', 100.0, 10.0, 10.0, 'car'),          # small capacity
    'LE': ('n4', 'n3', 100.0, 10.0, 100.0, 'car'),
    'LF': ('n4', 'n2', 100.0, 10.0, 100.0, 'car'),
    'LZERO': ('n2', 'n4', 100.0, 10.0, 0.0, 'car'),
    'LOUT': ('n5', 'n6', 100.0, 10.0, 1000.0, 'car,ride'),
    'LRAIL': ('n6', 'n5', 100.0, 10.0, 99999.0, 'pt'),
}

TYPES = {  # id: (pce, networkMode)
    'car': (1.0, 'car'),
    'truck40t': (3.5, 'truck40t'),   # fixture value (real VSP truck40t = 4.0)
    'bike': (0.2, 'bike'),
    'Bus_veh_type': (1.0, 'car'),
}


def write_network(path, links=LINKS, nodes=NODES):
    with gzip.open(path, 'wt', encoding='utf-8') as f:
        f.write('<?xml version="1.0" encoding="UTF-8"?>\n<network>\n\t<nodes>\n')
        for nid, (x, y) in nodes.items():
            f.write('\t\t<node id="%s" x="%s" y="%s" >\n\t\t</node>\n' % (nid, x, y))
        f.write('\t</nodes>\n\t<links capperiod="01:00:00" effectivecellsize="7.5" effectivelanewidth="3.75">\n')
        for lid, (a, b, ln, v, c, m) in links.items():
            f.write('\t\t<link id="%s" from="%s" to="%s" length="%s" freespeed="%s" capacity="%s" '
                    'permlanes="1.0" oneway="1" modes="%s" >\n\t\t</link>\n' % (lid, a, b, ln, v, c, m))
        f.write('\t</links>\n</network>\n')


def write_vehicles(path, vehicles):
    with gzip.open(path, 'wt', encoding='utf-8') as f:
        f.write('<?xml version="1.0" encoding="UTF-8"?>\n<vehicleDefinitions>\n')
        for tid, (pce, mode) in TYPES.items():
            f.write('\t<vehicleType id="%s">\n\t\t<length meter="7.5"/>\n'
                    '\t\t<passengerCarEquivalents pce="%s"/>\n\t\t<networkMode networkMode="%s"/>\n'
                    '\t</vehicleType>\n' % (tid, pce, mode))
        for vid, tid in vehicles.items():
            f.write('\t<vehicle id="%s" type="%s"/>\n' % (vid, tid))
        f.write('</vehicleDefinitions>\n')


def write_population(path, persons):
    with gzip.open(path, 'wt', encoding='utf-8') as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n<population>\n')
        for p in persons:
            f.write('\t<person id="%s">\n\t\t<plan selected="yes">\n\t\t</plan>\n\t</person>\n' % p)
        f.write('</population>\n')


def write_schedule(path, deps):
    """deps: list of (line, route, dep, vehicle)."""
    with gzip.open(path, 'wt', encoding='utf-8') as f:
        f.write('<?xml version="1.0" encoding="UTF-8"?>\n<transitSchedule>\n')
        lines = {}
        for line, route, dep, veh in deps:
            lines.setdefault(line, {}).setdefault(route, []).append((dep, veh))
        for line, routes in lines.items():
            f.write('\t<transitLine id="%s">\n' % line)
            for route, ds in routes.items():
                f.write('\t\t<transitRoute id="%s">\n\t\t\t<transportMode>bus</transportMode>\n'
                        '\t\t\t<departures>\n' % route)
                for dep, veh in ds:
                    f.write('\t\t\t\t<departure id="%s" departureTime="08:00:00" vehicleRefId="%s"/>\n' % (dep, veh))
                f.write('\t\t\t</departures>\n\t\t</transitRoute>\n')
            f.write('\t</transitLine>\n')
        f.write('</transitSchedule>\n')


def write_shapefile(base):
    """Two single-ring polygon features: [0,1000]x[0,1000] and [1000,2000]x[0,1000]."""
    feats = [[(0, 0), (0, 1000), (1000, 1000), (1000, 0), (0, 0)],
             [(1000, 0), (1000, 1000), (2000, 1000), (2000, 0), (1000, 0)]]
    recs = b''
    for i, ring in enumerate(feats):
        xs = [p[0] for p in ring]; ys = [p[1] for p in ring]
        content = struct.pack('<i4d2i', 5, min(xs), min(ys), max(xs), max(ys), 1, len(ring))
        content += struct.pack('<i', 0)
        for x, y in ring:
            content += struct.pack('<2d', x, y)
        recs += struct.pack('>2i', i + 1, len(content) // 2) + content
    header = struct.pack('>7i', 9994, 0, 0, 0, 0, 0, (100 + len(recs)) // 2)
    header += struct.pack('<2i', 1000, 5) + struct.pack('<8d', 0, 0, 2000, 1000, 0, 0, 0, 0)
    with open(base + '.shp', 'wb') as f:
        f.write(header + recs)
    with open(base + '.prj', 'w', encoding='ascii') as f:
        f.write('PROJCS["ETRS_1989_UTM_Zone_32N",GEOGCS["GCS_ETRS_1989"]]')
    return base + '.shp'


class Ev:
    """Mini events writer, MATSim attribute order."""

    def __init__(self):
        self.lines = []

    def _add(self, s):
        self.lines.append('\t<event %s  />\n' % s)

    def ent(self, t, link, veh):
        self._add('time="%.1f" type="entered link" link="%s" vehicle="%s"' % (t, link, veh))

    def left(self, t, link, veh):
        self._add('time="%.1f" type="left link" link="%s" vehicle="%s"' % (t, link, veh))

    def vet(self, t, person, link, veh, mode='car'):
        self._add('time="%.1f" type="vehicle enters traffic" person="%s" link="%s" vehicle="%s" '
                  'networkMode="%s" relativePosition="1.0"' % (t, person, link, veh, mode))

    def vlt(self, t, person, link, veh, mode='car'):
        self._add('time="%.1f" type="vehicle leaves traffic" person="%s" link="%s" vehicle="%s" '
                  'networkMode="%s" relativePosition="1.0"' % (t, person, link, veh, mode))

    def pev(self, t, person, veh):
        self._add('time="%.1f" type="PersonEntersVehicle" person="%s" vehicle="%s"' % (t, person, veh))

    def tds(self, t, driver, veh, line, route, dep):
        self._add('time="%.1f" type="TransitDriverStarts" driverId="%s" vehicleId="%s" transitLineId="%s" '
                  'transitRouteId="%s" departureId="%s"' % (t, driver, veh, line, route, dep))

    def pass_link(self, t_in, t_out, person, veh, link, before='LOUT', mode='car'):
        """Vehicle passes `link` completely (entered at t_in, left at t_out)."""
        self.vet(t_in - 1.0, person, before, veh, mode)
        self.left(t_in, before, veh)
        self.ent(t_in, link, veh)
        self.left(t_out, link, veh)
        self.ent(t_out, before, veh)
        self.vlt(t_out + 1.0, person, before, veh, mode)

    def write(self, path):
        lines = sorted(self.lines, key=lambda s: float(s.split('"')[1]))
        with gzip.open(path, 'wt', encoding='utf-8') as f:
            f.write('<?xml version="1.0" encoding="utf-8"?>\n<events version="1.0">\n')
            f.writelines(lines)
            f.write('</events>\n')


class Scenario:
    def __init__(self, tmp_path, vehicles=None, residents=('r1', 'r2'), kept=None, links=LINKS):
        self.d = str(tmp_path)
        self.ev = Ev()
        self.vehicles = dict(vehicles or {})
        self.residents = residents
        self.kept = kept if kept is not None else [('L_bus', 'R1', 'd_kept', 'pt_bus_kept')]
        self.links = links

    def veh(self, vid, tid='car'):
        self.vehicles[vid] = tid
        return vid

    def run(self, out='out', mode='run', extra=(), expect_rc=0):
        p = lambda n: os.path.join(self.d, n)
        write_network(p('net.xml.gz'), self.links)
        write_vehicles(p('veh.xml.gz'), self.vehicles)
        write_population(p('pop.xml.gz'), self.residents)
        write_schedule(p('sched.xml.gz'), self.kept)
        write_vehicles(p('tveh.xml.gz'), {v: 'Bus_veh_type' for _, _, _, v in self.kept})
        shp = write_shapefile(p('area'))
        self.ev.write(p('events.xml.gz'))
        argv = ['--events', p('events.xml.gz'), '--vehicles', p('veh.xml.gz'),
                '--network', p('net.xml.gz'), '--residents', p('pop.xml.gz'),
                '--area', shp, '--out', p(out), '--floor', '0.10', '--slice', '1800', '--mode', mode]
        if mode == 'run':
            argv += ['--simulated-transit', p('sched.xml.gz'), p('tveh.xml.gz')]
        argv += list(extra)
        rc = eb.main(argv)
        assert rc == expect_rc
        self.out = p(out)
        return self

    # --- readers
    def manifest(self):
        with open(os.path.join(self.out, 'manifest.json'), encoding='utf-8') as f:
            return json.load(f)

    def csv(self, name):
        with open(os.path.join(self.out, name), encoding='utf-8') as f:
            first = f.readline()
            assert first.strip() == '# BG_VERSION=bg-1'
            return list(csv.DictReader(f, delimiter=';'))

    def flow(self):
        return {(r['link'], int(r['hour'])): r for r in self.csv('background_flow_hourly.csv')}

    def nce(self):
        with gzip.open(os.path.join(self.out, 'background_nce.xml.gz'), 'rt', encoding='utf-8') as f:
            txt = f.read()
        assert 'BG_VERSION=bg-1' in txt
        out = []
        for block in txt.split('<networkChangeEvent ')[1:]:
            st = block.split('startTime="')[1].split('"')[0]
            link = block.split('refId="')[1].split('"')[0]
            typ = block.split('<flowCapacity type="')[1].split('"')[0]
            val = float(block.split('value="')[1].split('"')[0])
            assert typ == 'absolute'
            out.append((link, st, val))
        return out


def H(h, m=0, s=0):
    return h * 3600 + m * 60 + s


# ---------------------------------------------------------------- (a) partition by driver

def test_a_resident_truck_passenger_and_shared_vehicle(tmp_path):
    sc = Scenario(tmp_path)
    ev = sc.ev
    ev.pass_link(H(8, 0, 10), H(8, 0, 30), 'r1', sc.veh('r1_car'), 'L1')
    ev.pass_link(H(8, 1, 10), H(8, 1, 30), 'x1', sc.veh('x1_truck40t', 'truck40t'), 'L1')
    # background car with a resident as PASSENGER stays background
    v = sc.veh('x3_car')
    ev.pev(H(8, 2), 'x3', v)
    ev.pev(H(8, 2), 'r2', v)
    ev.pass_link(H(8, 2, 10), H(8, 2, 30), 'x3', v, 'L1')
    # one vehicle, first driven by a resident, then by an outsider
    s = sc.veh('shared_car')
    ev.pass_link(H(9, 0, 10), H(9, 0, 30), 'r1', s, 'L2')
    ev.pass_link(H(10, 0, 10), H(10, 0, 30), 'x2', s, 'L2')
    sc.run()
    f = sc.flow()
    assert float(f[('L1', 8)]['pcu_resident']) == 1.0
    assert float(f[('L1', 8)]['pcu_nonresident']) == 4.5     # truck 3.5 + passenger car 1.0
    assert float(f[('L2', 9)]['pcu_resident']) == 1.0
    assert float(f[('L2', 9)]['pcu_nonresident']) == 0.0
    assert float(f[('L2', 10)]['pcu_nonresident']) == 1.0
    assert float(f[('L2', 10)]['pcu_resident']) == 0.0


def test_a_pcu_comes_from_vehicle_type_file(tmp_path):
    sc = Scenario(tmp_path)
    sc.ev.pass_link(H(8, 0, 10), H(8, 0, 30), 'x1', sc.veh('x1_truck40t', 'truck40t'), 'L1')
    sc.run()
    assert float(sc.flow()[('L1', 8)]['pcu_nonresident']) == 3.5


# ---------------------------------------------------------------- (b) transit partition

def _pt_scenario(tmp_path):
    sc = Scenario(tmp_path)
    ev = sc.ev
    sc.veh('pt_bus_kept', 'Bus_veh_type'); sc.veh('pt_bus_drop', 'Bus_veh_type')
    ev.tds(H(8), 'pt_drv1', 'pt_bus_kept', 'L_bus', 'R1', 'd_kept')
    ev.pass_link(H(8, 0, 10), H(8, 0, 40), 'pt_drv1', 'pt_bus_kept', 'L1')
    ev.tds(H(8), 'pt_drv2', 'pt_bus_drop', 'L_bus', 'R1', 'd_drop')
    ev.pass_link(H(8, 1, 10), H(8, 1, 40), 'pt_drv2', 'pt_bus_drop', 'L1')
    return sc


def test_b_kept_departure_not_background_dropped_departure_is(tmp_path):
    sc = _pt_scenario(tmp_path).run()
    f = sc.flow()
    assert float(f[('L1', 8)]['pcu_nonresident']) == 1.0
    assert float(f[('L1', 8)]['pcu_resident']) == 0.0
    part = {r['departure']: r for r in sc.csv('pt_partition.csv')}
    assert part['d_kept']['class'] == 'simulated'
    assert part['d_drop']['class'] == 'background'


def test_b_validation_mode_excludes_all_transit(tmp_path):
    sc = _pt_scenario(tmp_path).run(mode='validation')
    f = sc.flow()
    assert ('L1', 8) not in f or float(f[('L1', 8)]['pcu_nonresident']) == 0.0
    part = {r['departure']: r for r in sc.csv('pt_partition.csv')}
    assert {r['class'] for r in part.values()} == {'simulated'}
    assert sc.manifest()['mode'] == 'validation'


@pytest.mark.parametrize('mode', ['run', 'validation'])
def test_b_each_pt_departure_simulated_xor_subtracted(tmp_path, mode):
    sc = _pt_scenario(tmp_path).run(mode=mode)
    part = sc.csv('pt_partition.csv')
    m = sc.manifest()['transit']
    assert len(part) == 2 == m['n_departures_seen']
    for r in part:                       # exactly one class per departure
        assert r['class'] in ('simulated', 'background')
    sim = sum(float(r['pcu_car_links']) for r in part if r['class'] == 'simulated')
    bgp = sum(float(r['pcu_car_links']) for r in part if r['class'] == 'background')
    # each bus leaves LOUT and L1 -> 2 pcu per departure, 4 in total
    assert sim + bgp == 4.0              # never neither: every bus pcu is in one bucket
    assert bgp == (2.0 if mode == 'run' else 0.0)
    bg_in_csv = sum(float(r['pcu_nonresident']) for r in sc.flow().values())
    assert bg_in_csv == bgp              # never both: simulated buses add nothing to background
    assert sum(float(r['pcu_resident']) for r in sc.flow().values()) == 0.0
    assert m['n_simulated'] + m['n_background'] == m['n_departures_seen']


def test_b_transit_excluded_from_travel_times(tmp_path):
    sc = _pt_scenario(tmp_path).run(extra=['--min-obs', '1', '--min-obs-slot', '1'])
    assert sc.csv('jsprit_link_tt.csv') == []
    assert sc.csv('daily_max_tt.csv') == []


# ---------------------------------------------------------------- (c) bikes

def test_c_bike_not_counted(tmp_path):
    sc = Scenario(tmp_path)
    sc.ev.pass_link(H(8, 0, 10), H(8, 1, 30), 'x9', sc.veh('x9_bike', 'bike'), 'L1', mode='bike')
    sc.run(extra=['--min-obs', '1', '--min-obs-slot', '1'])
    assert sc.flow() == {}
    assert sc.csv('jsprit_link_tt.csv') == []
    assert sc.manifest()['counters']['n_entered'] == 0


# ---------------------------------------------------------------- (d) floor

def test_d_flow_above_capacity_clamps_to_floor(tmp_path):
    sc = Scenario(tmp_path)
    for i in range(12):                  # LS capacity 10 veh/h
        sc.ev.pass_link(H(10, i), H(10, i, 20), 'x%d' % i, sc.veh('x%d_car' % i), 'LS')
    sc.run()
    r = sc.flow()[('LS', 10)]
    assert float(r['cap_vph']) == 10.0
    assert float(r['residual_vph']) == pytest.approx(1.0)
    assert r['clamped'] == '1'
    m = sc.manifest()
    assert m['link_hours_at_floor'] == 1
    nce = sc.nce()
    assert ('LS', '10:00:00', pytest.approx(1.0 / 3600)) in nce
    assert all(v > 0 for _, _, v in nce)


def test_d_flow_below_capacity_not_clamped(tmp_path):
    sc = Scenario(tmp_path)
    for i in range(4):
        sc.ev.pass_link(H(10, i), H(10, i, 20), 'x%d' % i, sc.veh('x%d_car' % i), 'LS')
    sc.run()
    r = sc.flow()[('LS', 10)]
    assert float(r['residual_vph']) == 6.0 and r['clamped'] == '0'
    assert sc.manifest()['link_hours_at_floor'] == 0


# ---------------------------------------------------------------- (e) NCE merging

def test_e_equal_consecutive_hours_merge_and_gap_returns(tmp_path):
    sc = Scenario(tmp_path)
    k = 0
    for h in (8, 9):                     # LE: 20 pcu in 8 and 9
        for i in range(20):
            sc.ev.pass_link(H(h, i), H(h, i, 20), 'x%d' % k, sc.veh('x%d_car' % k), 'LE'); k += 1
    for h in (8, 10):                    # LF: 20 pcu in 8 and 10, nothing in 9
        for i in range(20):
            sc.ev.pass_link(H(h, i), H(h, i, 20), 'x%d' % k, sc.veh('x%d_car' % k), 'LF'); k += 1
    # zero-capacity link with background
    sc.ev.pass_link(H(8, 30), H(8, 30, 20), 'xz', sc.veh('xz_car'), 'LZERO')
    sc.run()
    nce = sc.nce()
    le = [(st, v) for l, st, v in nce if l == 'LE']
    assert le == [('08:00:00', pytest.approx(80 / 3600)), ('10:00:00', pytest.approx(100 / 3600))]
    lf = [(st, v) for l, st, v in nce if l == 'LF']
    assert lf == [('08:00:00', pytest.approx(80 / 3600)), ('09:00:00', pytest.approx(100 / 3600)),
                  ('10:00:00', pytest.approx(80 / 3600)), ('11:00:00', pytest.approx(100 / 3600))]
    assert not [x for x in nce if x[0] == 'LZERO']
    assert sc.manifest()['links_skipped_capacity_le_0'] == ['LZERO']


def test_e_return_value_equals_base_capacity_exactly(tmp_path):
    sc = Scenario(tmp_path)
    sc.ev.pass_link(H(8, 1), H(8, 1, 20), 'x1', sc.veh('x1_car'), 'LE')
    sc.run()
    le = [(st, v) for l, st, v in sc.nce() if l == 'LE']
    assert le[-1] == ('09:00:00', 100.0 / 3600.0)


# ---------------------------------------------------------------- (e2) daily max vs jsprit

def test_e2_daily_max_independent_of_window_and_threshold(tmp_path):
    sc = Scenario(tmp_path)
    k = 0
    for i in range(3):                   # LB only after 21:00
        sc.ev.pass_link(H(22, i), H(22, i, 30), 'x%d' % k, sc.veh('x%d_car' % k), 'LB'); k += 1
    for i in range(4):                   # LC: 4 fast at 10:00 ...
        sc.ev.pass_link(H(10, i), H(10, i, 10), 'x%d' % k, sc.veh('x%d_car' % k), 'LC'); k += 1
    for i in range(3):                   # ... and 3 congested at 17:00 -> 7 < min-obs 10
        sc.ev.pass_link(H(17, i), H(17, i, 60), 'x%d' % k, sc.veh('x%d_car' % k), 'LC'); k += 1
    sc.run()                             # default --min-obs 10: LC (7 obs) below the jsprit threshold
    js = {r['link'] for r in sc.csv('jsprit_link_tt.csv')}
    dm = {r['link']: r for r in sc.csv('daily_max_tt.csv')}
    assert 'LC' not in js
    assert float(dm['LB']['max_slot_tt_s']) == 30.0
    assert int(dm['LB']['slot_start_s']) == H(22) and int(dm['LB']['n_slot']) == 3
    assert float(dm['LC']['max_slot_tt_s']) == 60.0
    assert int(dm['LC']['slot_start_s']) == H(17) and int(dm['LC']['n_slot']) == 3
    # --min-obs 1: only the delivery window can keep LB (3 obs after 21:00) out of the jsprit file
    sc.run(out='o_min1', extra=['--min-obs', '1'])
    js1 = {r['link']: r for r in sc.csv('jsprit_link_tt.csv')}
    assert 'LB' not in js1
    assert int(js1['LC']['n']) == 7
    assert 'LB' in {r['link'] for r in sc.csv('daily_max_tt.csv')}


def test_day_boundary_series_runs_past_24h(tmp_path):
    """Controller ruling I1: qsim endTime is 36:00, background after 24:00 belongs to the same day."""
    sc = Scenario(tmp_path)
    for i in range(20):                  # LE (cap 100): 20 pcu at 25:00
        sc.ev.pass_link(H(25, i), H(25, i, 20), 'x%d' % i, sc.veh('x%d_car' % i), 'LE')
    for i in range(3):                   # slow slot at 25:00 on LC
        sc.ev.pass_link(H(25, i), H(25, i) + 90, 'y%d' % i, sc.veh('y%d_car' % i), 'LC')
    sc.run()
    le = [(st, v) for l, st, v in sc.nce() if l == 'LE']
    assert le == [('25:00:00', pytest.approx(80 / 3600)), ('26:00:00', 100.0 / 3600.0)]
    assert float(sc.flow()[('LE', 25)]['pcu_nonresident']) == 20.0
    dm = {r['link']: r for r in sc.csv('daily_max_tt.csv')}
    assert int(dm['LC']['slot_start_s']) == H(25) and float(dm['LC']['max_slot_tt_s']) == 90.0
    assert 'LC' not in {r['link'] for r in sc.csv('jsprit_link_tt.csv')}


def test_e2_slot_below_min_obs_slot_ignored(tmp_path):
    sc = Scenario(tmp_path)
    k = 0
    for i in range(3):
        sc.ev.pass_link(H(10, i), H(10, i, 10), 'x%d' % k, sc.veh('x%d_car' % k), 'LC'); k += 1
    for i in range(2):                   # only 2 in the congested slot -> ignored at default 3
        sc.ev.pass_link(H(17, i), H(17, i, 90), 'x%d' % k, sc.veh('x%d_car' % k), 'LC'); k += 1
    sc.run()
    dm = {r['link']: r for r in sc.csv('daily_max_tt.csv')}
    assert float(dm['LC']['max_slot_tt_s']) == 10.0


# ---------------------------------------------------------------- (f) unknown links

def _unknown_scenario(tmp_path, n_unknown):
    sc = Scenario(tmp_path)
    for i in range(200):
        sc.ev.pass_link(H(8, 0, i), H(8, 0, i) + 5, 'x%d' % i, sc.veh('x%d_car' % i), 'L1')
    for i in range(n_unknown):
        sc.ev.pass_link(H(9, 0, i), H(9, 0, i) + 5, 'u%d' % i, sc.veh('u%d_car' % i), 'LUNKNOWN')
    return sc


def test_f_unknown_link_counted_below_threshold(tmp_path):
    sc = _unknown_scenario(tmp_path, 1).run()
    m = sc.manifest()
    assert m['unknown_links']['n_link_ids'] == 1
    assert m['unknown_links']['bg_pcu'] == 1.0
    # each pass_link also leaves its access link LOUT: 200 + 200 known, 1 + 1 (LUNKNOWN, LOUT)
    assert m['unknown_links']['share_of_bg_flow'] == pytest.approx(1.0 / 402.0)
    assert m['status'] == 'ok'


def test_f_unknown_link_share_above_one_percent_exits_nonzero(tmp_path):
    sc = _unknown_scenario(tmp_path, 10)
    sc.run(expect_rc=3)
    m = sc.manifest()
    assert m['status'] == 'aborted_unknown_link_share'
    assert m['unknown_links']['share_of_bg_flow'] == pytest.approx(10.0 / 420.0)
    assert not os.path.exists(os.path.join(sc.out, 'background_nce.xml.gz'))


def test_f_cli_exit_code(tmp_path):
    sc = _unknown_scenario(tmp_path, 10)
    sc.run(expect_rc=3)                  # writes the inputs
    d = sc.d
    cmd = [sys.executable, '-u', TOOL, '--events', os.path.join(d, 'events.xml.gz'),
           '--vehicles', os.path.join(d, 'veh.xml.gz'), '--network', os.path.join(d, 'net.xml.gz'),
           '--residents', os.path.join(d, 'pop.xml.gz'), '--area', os.path.join(d, 'area.shp'),
           '--out', os.path.join(d, 'cli'), '--mode', 'validation']
    r = subprocess.run(cmd, capture_output=True, text=True)
    assert r.returncode != 0
    assert 'unknown' in (r.stdout + r.stderr).lower()


# ---------------------------------------------------------------- (g) event conventions

def test_g_departure_arrival_reentry_and_hour_boundary(tmp_path):
    sc = Scenario(tmp_path)
    ev = sc.ev
    g = sc.veh('g1_car')
    ev.vet(H(8), 'xg', 'L1', g)              # departs on L1
    ev.left(H(8, 0, 5), 'L1', g)             # outflow L1 hour 8, no travel time
    ev.ent(H(8, 59, 50), 'L2', g)            # crosses 09:00 on L2
    ev.left(H(9, 0, 20), 'L2', g)            # outflow L2 hour 9; tt 30 binned at entry (08:30 slot)
    ev.ent(H(9, 0, 20), 'L3', g)
    ev.vlt(H(9, 0, 40), 'xg', 'L3', g)       # arrives on L3: no outflow there
    ev.vet(H(12), 'xg', 'L3', g)             # re-enters traffic on L3
    ev.left(H(12, 0, 10), 'L3', g)           # outflow L3 hour 12, no travel time
    ev.ent(H(12, 0, 10), 'LOUT', g)
    ev.vlt(H(12, 0, 30), 'xg', 'LOUT', g)
    sc.run(extra=['--min-obs-slot', '1'])
    f = sc.flow()
    assert float(f[('L1', 8)]['pcu_nonresident']) == 1.0
    assert float(f[('L2', 9)]['pcu_nonresident']) == 1.0
    assert ('L2', 8) not in f
    assert float(f[('L3', 12)]['pcu_nonresident']) == 1.0
    assert ('L3', 9) not in f
    dm = {r['link']: r for r in sc.csv('daily_max_tt.csv')}
    assert int(dm['L2']['slot_start_s']) == H(8, 30) and float(dm['L2']['max_slot_tt_s']) == 30.0
    assert 'L1' not in dm and 'L3' not in dm
    c = sc.manifest()['counters']
    assert (c['n_entered'], c['n_left'], c['n_paired']) == (3, 3, 1)
    assert c['n_left_unopened'] == 2 and c['n_entered_unclosed'] == 2
    assert c['n_unpaired'] == 4
    assert c['reconciled'] is True


def test_g_vehicle_aborts_closes_the_open_entry(tmp_path):
    sc = Scenario(tmp_path)
    ev = sc.ev
    a = sc.veh('a1_car')
    ev.vet(H(8), 'xa', 'L1', a)
    ev.left(H(8, 0, 5), 'L1', a)
    ev.ent(H(8, 0, 5), 'L2', a)              # stuck on L2 ...
    ev._add('time="%.1f" type="vehicle aborts" person="xa" link="L2" vehicle="%s" networkMode="car" '
            'relativePosition="1.0"' % (H(8, 30), a))
    ev.vet(H(10), 'r1', 'L2', a)             # ... later the same vehicle with a resident driver
    ev.left(H(10, 0, 5), 'L2', a)
    ev.ent(H(10, 0, 5), 'L3', a)
    ev.vlt(H(10, 0, 20), 'r1', 'L3', a)
    sc.run(extra=['--min-obs-slot', '1'])
    c = sc.manifest()['counters']
    assert c['n_vehicle_aborts'] == 1
    assert c['n_open_at_end'] == 0           # the abort closed the entry, not the end of the file
    assert (c['n_entered'], c['n_left'], c['n_paired']) == (2, 2, 0)
    assert c['n_entered_unclosed'] == 2 and c['n_left_unopened'] == 2 and c['n_unpaired'] == 4
    assert c['reconciled'] is True
    f = sc.flow()
    assert float(f[('L2', 10)]['pcu_resident']) == 1.0   # no traversal pair L2 08:00 -> 10:00
    assert 'L2' not in {r['link'] for r in sc.csv('daily_max_tt.csv')}


# ---------------------------------------------------------------- (h) jsprit travel time

def test_h_jsprit_window_mean_area_and_daily_max(tmp_path):
    sc = Scenario(tmp_path)
    k = 0
    for i in range(2):                   # 06:00, outside 07:30-21:00
        sc.ev.pass_link(H(6, i), H(6, i) + 100, 'x%d' % k, sc.veh('x%d_car' % k), 'L1'); k += 1
    for i, tt in enumerate((20, 40)):    # inside window
        sc.ev.pass_link(H(10, i), H(10, i) + tt, 'x%d' % k, sc.veh('x%d_car' % k), 'L1'); k += 1
    for i in range(5):                   # outside the area
        sc.ev.pass_link(H(11, i), H(11, i) + 20, 'x%d' % k, sc.veh('x%d_car' % k), 'LOUT', before='LRAIL'); k += 1
    sc.run(extra=['--min-obs', '2', '--min-obs-slot', '2'])
    js = {r['link']: r for r in sc.csv('jsprit_link_tt.csv')}
    assert float(js['L1']['mean_tt_s']) == 30.0 and int(js['L1']['n']) == 2
    assert 'LOUT' not in js
    dm = {r['link']: r for r in sc.csv('daily_max_tt.csv')}
    assert float(dm['L1']['max_slot_tt_s']) == 100.0 and int(dm['L1']['slot_start_s']) == H(6)
    assert 'LOUT' not in dm


def test_h_min_obs_threshold(tmp_path):
    sc = Scenario(tmp_path)
    k = 0
    for i in range(9):
        sc.ev.pass_link(H(10, i), H(10, i) + 20, 'x%d' % k, sc.veh('x%d_car' % k), 'L2'); k += 1
    for i in range(10):
        sc.ev.pass_link(H(12, i), H(12, i) + 20, 'x%d' % k, sc.veh('x%d_car' % k), 'L3'); k += 1
    sc.run()                             # default --min-obs 10
    js = {r['link']: r for r in sc.csv('jsprit_link_tt.csv')}
    assert 'L2' not in js
    assert int(js['L3']['n']) == 10


def test_h_window_boundaries(tmp_path):
    sc = Scenario(tmp_path)
    k = 0
    for t in (H(7, 29, 59), H(7, 30), H(20, 59, 59), H(21)):
        sc.ev.pass_link(t, t + 20, 'x%d' % k, sc.veh('x%d_car' % k), 'L1'); k += 1
    sc.run(extra=['--min-obs', '1'])
    js = {r['link']: r for r in sc.csv('jsprit_link_tt.csv')}
    assert int(js['L1']['n']) == 2       # [07:30, 21:00)


def test_other_attribute_order_uses_generic_parser(tmp_path):
    sc = Scenario(tmp_path)
    v = sc.veh('r1_car')
    w = sc.veh('x1_car')
    add = sc.ev._add
    for veh, person, t0 in ((v, 'r1', H(8)), (w, 'x1', H(8, 5))):
        add('time="%.1f" type="vehicle enters traffic" vehicle="%s" networkMode="car" person="%s" link="LOUT"'
            % (t0, veh, person))
        add('time="%.1f" type="left link" vehicle="%s" link="LOUT"' % (t0 + 1, veh))
        add('time="%.1f" type="entered link" vehicle="%s" link="L1"' % (t0 + 1, veh))
        add('time="%.1f" type="left link" vehicle="%s" link="L1"' % (t0 + 21, veh))
        add('time="%.1f" type="vehicle leaves traffic" vehicle="%s" person="%s" link="L2" networkMode="car"'
            % (t0 + 30, veh, person))
    sc.run(extra=['--min-obs-slot', '1'])
    f = sc.flow()
    assert float(f[('L1', 8)]['pcu_resident']) == 1.0
    assert float(f[('L1', 8)]['pcu_nonresident']) == 1.0
    dm = {r['link']: r for r in sc.csv('daily_max_tt.csv')}
    assert float(dm['L1']['max_slot_tt_s']) == 20.0 and int(dm['L1']['n_slot']) == 2


# ---------------------------------------------------------------- manifest, area, hashing

def test_manifest_hashes_version_and_area(tmp_path):
    sc = Scenario(tmp_path)
    sc.ev.pass_link(H(8, 0, 10), H(8, 0, 30), 'x1', sc.veh('x1_car'), 'L3')
    sc.run()
    m = sc.manifest()
    assert m['bg_version'] == 'bg-1'
    ev_path = os.path.join(sc.d, 'events.xml.gz')
    with open(ev_path, 'rb') as f:
        assert m['inputs']['events']['sha256'] == hashlib.sha256(f.read()).hexdigest()
    assert m['inputs']['simulated_transit_schedule']['sha256']
    assert m['parameters']['floor'] == 0.10 and m['parameters']['slice_s'] == 1800
    # L1, L2, L3 (spans both features), LB, LC, LS, LE, LF, LZERO are inside; LOUT, LRAIL not
    assert m['area']['n_links'] == 9
    with open(TOOL, 'rb') as f:
        assert m['tool_sha256'] == hashlib.sha256(f.read()).hexdigest()
    head = subprocess.run(['git', '-C', os.path.dirname(TOOL), 'rev-parse', 'HEAD'],
                          capture_output=True, text=True).stdout.strip()
    assert m['git_head'] == (head or 'unknown')
    assert 'post_processing' not in m


def test_nce_gzip_header_is_deterministic(tmp_path):
    sc = Scenario(tmp_path)
    sc.ev.pass_link(H(8, 1), H(8, 1, 20), 'x1', sc.veh('x1_car'), 'LE')
    sc.run()
    with open(os.path.join(sc.out, 'background_nce.xml.gz'), 'rb') as f:
        head = f.read(10)
    assert head[:2] == b'\x1f\x8b'
    assert head[3] & 0x08 == 0                           # no FNAME field
    assert struct.unpack('<I', head[4:8])[0] == 0        # MTIME = 0


def _unknown_type_scenario(tmp_path, n_known):
    sc = Scenario(tmp_path)
    for i in range(n_known):
        sc.ev.pass_link(H(8) + i, H(8) + i + 5, 'x%d' % i, sc.veh('x%d_car' % i), 'L1')
    # 'ghost_car' is not in the vehicles file: pcu falls back to the type named like its networkMode
    sc.ev.pass_link(H(9), H(9) + 5, 'xg', 'ghost_car', 'L1')
    return sc


def test_unknown_vehicle_type_small_share_is_counted(tmp_path):
    sc = _unknown_type_scenario(tmp_path, 2000).run()
    u = sc.manifest()['vehicles_unknown_type']
    assert u['n'] == 1 and u['examples'] == ['ghost_car']
    assert u['bg_pcu'] == 2.0                            # LOUT + L1
    assert u['share_of_bg_flow'] == pytest.approx(2.0 / 4002.0)
    assert sc.manifest()['status'] == 'ok'


def test_unknown_vehicle_type_share_above_limit_aborts(tmp_path):
    sc = _unknown_type_scenario(tmp_path, 100)
    sc.run(expect_rc=2)
    m = sc.manifest()
    assert m['status'] == 'aborted_unknown_vehicle_types'
    assert m['vehicles_unknown_type']['share_of_bg_flow'] == pytest.approx(2.0 / 202.0)
    assert not os.path.exists(os.path.join(sc.out, 'background_nce.xml.gz'))


def test_rerun_is_byte_identical(tmp_path):
    sc = Scenario(tmp_path)
    sc.ev.pass_link(H(8, 1), H(8, 1, 20), 'x1', sc.veh('x1_car'), 'LE')
    sc.run(out='o1')
    time.sleep(1.1)                      # gzip header mtime has 1 s resolution
    sc.run(out='o2')
    for name in ('background_nce.xml.gz', 'background_flow_hourly.csv', 'jsprit_link_tt.csv',
                 'daily_max_tt.csv', 'pt_partition.csv'):
        with open(os.path.join(sc.d, 'o1', name), 'rb') as a, open(os.path.join(sc.d, 'o2', name), 'rb') as b:
            assert a.read() == b.read(), name


def test_area_union_of_two_features(tmp_path):
    shp = write_shapefile(os.path.join(str(tmp_path), 'a'))
    area = eb.ServiceArea(shp)
    assert area.contains(500, 500) and area.contains(1500, 500)
    assert not area.contains(2500, 500) and not area.contains(500, 1500)


def test_run_mode_requires_simulated_transit(tmp_path):
    sc = Scenario(tmp_path)
    with pytest.raises(SystemExit):
        eb.parse_args(['--events', 'e', '--vehicles', 'v', '--network', 'n', '--residents', 'r',
                       '--area', 'a', '--out', 'o'])
