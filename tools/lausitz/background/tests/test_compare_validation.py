"""Tests for tools/lausitz/background/compare_validation.py (Teilplan C, Task C4).

The aggregate tests reuse the C2 test fixtures (mini network, two-feature service area, mini events)
and run the C2 extractor in mode validation, so the bg-dir is a real C2 output. ASCII only.
"""
import importlib.util
import json
import math
import os

import pytest

HERE = os.path.dirname(os.path.abspath(__file__))


def _load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


cv = _load('compare_validation', os.path.join(os.path.dirname(HERE), 'compare_validation.py'))
tb = _load('test_extract_background_fixtures', os.path.join(HERE, 'test_extract_background.py'))
H = tb.H


def actstart(ev, t, person, act):
    ev._add('time="%.1f" type="actstart" person="%s" link="L1" x="1.0" y="1.0" actType="%s"' % (t, person, act))


def dep_arr(ev, t, person, typ):
    ev._add('time="%.1f" type="%s" person="%s" link="L1" legMode="car"' % (t, typ, person))


def aborts(ev, t, veh, link):
    ev._add('time="%.1f" type="vehicle aborts" vehicle="%s" link="%s"' % (t, veh, link))


@pytest.fixture
def bottleneck_l3(monkeypatch):
    # the mini network has none of the real bottleneck ids; L3 is an area link
    monkeypatch.setattr(cv, 'BOTTLENECKS', ('L3',))


def _aggregate(sc, events_name='events.xml.gz', out='agg'):
    rc = cv.main(['aggregate', '--events', os.path.join(sc.d, events_name), '--bg-dir', sc.out,
                  '--out', os.path.join(sc.d, out)])
    assert rc == 0
    lh = cv.read_link_hour(os.path.join(sc.d, out, cv.LINK_HOUR_FILE))
    with open(os.path.join(sc.d, out, cv.SUMMARY_FILE), encoding='ascii') as f:
        return lh, json.load(f)


# ---------------------------------------------------------------- aggregate: conventions

def test_aggregate_residents_only_complete_pairs_binned_at_entry(tmp_path, bottleneck_l3):
    sc = tb.Scenario(tmp_path)
    ev = sc.ev
    ev.pass_link(H(8, 59, 50), H(9, 0, 30), 'r1', sc.veh('r1_car'), 'L1')       # crosses 09:00 -> hour 8
    ev.pass_link(H(8, 10), H(8, 11), 'x1', sc.veh('x1_car'), 'L1')               # non-resident
    ev.pass_link(H(8, 20), H(8, 22), 'r2', sc.veh('r2_bike', 'bike'), 'L1', mode='bike')   # bike
    ev.pass_link(H(10, 0, 10), H(10, 0, 40), 'r2', sc.veh('r2_car'), 'LOUT', before='L1')  # outside area
    sc.run(mode='validation')
    lh, s = _aggregate(sc)
    assert lh == {('L1', 8): [1, 40.0, 0, 0.0]}
    # the trip-start link (left without entry) and trip-end link (entered, no left) are no traversals
    assert s['counters']['traversals_complete'] == 2              # L1 (r1) + LOUT (r2)
    assert s['traversals_by_entry_hour_all_links'] == {'08': 1, '10': 1}
    assert s['vehicle_enters_traffic_by_mode'] == {'car': 2}


def test_aggregate_bike_by_vehicle_type_even_with_another_network_mode(tmp_path, bottleneck_l3):
    sc = tb.Scenario(tmp_path)
    sc.ev.pass_link(H(8, 10), H(8, 10, 30), 'r1', sc.veh('r1_bk', 'bike'), 'L1', mode='car')   # type bike
    sc.ev.pass_link(H(8, 20), H(8, 20, 30), 'r2', sc.veh('r2_car'), 'L1')
    sc.run(mode='validation')
    lh, s = _aggregate(sc)
    assert lh == {('L1', 8): [1, 30.0, 0, 0.0]}                  # r2 only


def test_aggregate_abort_and_end_of_file_are_censored(tmp_path, bottleneck_l3):
    sc = tb.Scenario(tmp_path)
    ev = sc.ev
    v1 = sc.veh('r1_car')
    ev.vet(H(8), 'r1', 'LOUT', v1)
    ev.left(H(8, 0, 1), 'LOUT', v1)
    ev.ent(H(8, 0, 1), 'L2', v1)
    aborts(ev, H(9, 0, 1), v1, 'L2')                              # stuck on L2 for an hour
    v2 = sc.veh('r2_car')
    ev.vet(H(20), 'r2', 'LOUT', v2)
    ev.left(H(20, 0, 1), 'LOUT', v2)
    ev.ent(H(20, 0, 1), 'L1', v2)
    actstart(ev, H(20, 30), 'x9', 'home')                        # last event of the file
    sc.run(mode='validation')
    lh, s = _aggregate(sc)
    assert lh[('L2', 8)] == [0, 0.0, 1, 3600.0]
    assert lh[('L1', 20)] == [0, 0.0, 1, 1799.0]
    assert s['counters']['censored_at_abort'] == 1
    assert s['counters']['censored_at_end'] == 1
    assert s['counters']['last_event_time'] == H(20, 30)


def test_aggregate_counts_trips_departures_arrivals_of_residents(tmp_path, bottleneck_l3):
    sc = tb.Scenario(tmp_path)
    ev = sc.ev
    for t, act in ((H(8), 'car interaction'), (H(8, 1), 'work_3600'), (H(9), 'pt interaction'),
                   (H(9, 5), 'home')):
        actstart(ev, t, 'r1', act)
    actstart(ev, H(9, 6), 'x1', 'home')
    dep_arr(ev, H(7, 59), 'r1', 'departure')
    dep_arr(ev, H(8), 'r1', 'arrival')
    dep_arr(ev, H(8), 'x1', 'arrival')
    ev._add('time="%.1f" type="stuckAndAbort" person="r2" link="L1" legMode="car"' % H(30))
    sc.run(mode='validation')
    _, s = _aggregate(sc)
    c = s['counters']
    assert (c['trips'], c['departures'], c['arrivals'], c['stuck']) == (2, 1, 1, 1)


def test_aggregate_vsp_side_agrees_with_the_c2_manifest(tmp_path, bottleneck_l3):
    sc = tb.Scenario(tmp_path)
    ev = sc.ev
    ev.pass_link(H(8, 0, 10), H(8, 0, 40), 'r1', sc.veh('r1_car'), 'L1')
    ev.pass_link(H(8, 5), H(8, 5, 12), 'r2', sc.veh('r2_car'), 'L2')
    ev.pass_link(H(9, 5), H(9, 5, 50), 'r2', 'r2_car', 'L3')
    ev.pass_link(H(9, 6), H(9, 6, 50), 'x1', sc.veh('x1_car'), 'L3')
    sc.run(mode='validation')
    lh, s = _aggregate(sc)
    c2 = cv.c2_inputs(sc.out)
    ff = {l: cv.free_flow(c2['net']['links'][l]) for l in c2['area_links']}
    hourly = cv.compare((lh, s), (lh, s), c2['area_links'], ff)[1]
    assert cv.manifest_check(hourly, c2['manifest']) == []
    # a convention change on our side (e.g. counting the non-resident) shows up
    hourly[0]['n_complete_vsp'] += 1
    assert cv.manifest_check(hourly, c2['manifest'])


def test_c2_inputs_rejects_a_run_mode_output(tmp_path, bottleneck_l3):
    sc = tb.Scenario(tmp_path)
    sc.ev.pass_link(H(8, 0, 10), H(8, 0, 40), 'r1', sc.veh('r1_car'), 'L1')
    sc.run(mode='run')
    with pytest.raises(cv.InputError, match='validation'):
        cv.c2_inputs(sc.out)


# ---------------------------------------------------------------- compare: checks

AREA = {'A', 'B'}   # BN outside, so the bottleneck tests do not move the area-wide ratio
FF = {'A': 10.0, 'B': 10.0, 'BN': 100.0}


def summary(trips=1000):
    return {'cv_version': cv.CV_VERSION, 'counters': {'trips': trips}}


def base_table(ratio=1.05, n=100):
    """n traversals per hour 06-20 on A at `ratio`, plus 10 per peak hour on BN at 200 s."""
    lh = {('A', h): [n, n * ratio * FF['A'], 0, 0.0] for h in cv.HOURS}
    for h in cv.PEAK:
        lh[('BN', h)] = [10, 2000.0, 0, 0.0]
    return lh


def run_compare(vsp, replay, trips_v=1000, trips_r=1000, monkeypatch=None):
    return cv.compare((vsp, summary(trips_v)), (replay, summary(trips_r)), AREA, FF)


@pytest.fixture
def bottleneck_bn(monkeypatch):
    monkeypatch.setattr(cv, 'BOTTLENECKS', ('BN',))


def test_compare_identical_passes(bottleneck_bn):
    res, hourly, bott = run_compare(base_table(), base_table())
    assert res['pass'], res['failures']
    assert all(r['delta_ratio_checked'] == 0.0 for r in hourly)
    peak = [b for b in bott if b['in_check']][0]
    assert peak['dev_checked'] == 0.0 and peak['mean_tt_vsp'] == 200.0


def test_compare_ratio_tolerance_both_sides_of_the_limit(bottleneck_bn):
    replay = base_table()
    replay[('A', 12)] = [100, 100 * 1.059 * 10.0, 0, 0.0]
    assert run_compare(base_table(), replay)[0]['pass']
    replay[('A', 12)] = [100, 100 * 1.061 * 10.0, 0, 0.0]
    res = run_compare(base_table(), replay)[0]
    assert not res['pass']
    assert any('hour 12' in f and 'delta ratio' in f for f in res['failures'])


def test_compare_weights_by_traversals_not_by_link_hours(bottleneck_bn):
    vsp = base_table()
    vsp[('B', 8)] = [1, 50.0, 0, 0.0]          # one traversal at ratio 5 next to 100 at 1.05
    replay = base_table()
    replay[('B', 8)] = [1, 10.0, 0, 0.0]       # the same traversal at free flow
    row = [r for r in run_compare(vsp, replay)[1] if r['hour'] == 8][0]
    assert row['ratio_vsp'] == pytest.approx((100 * 1.05 + 5.0) / 101)
    assert row['delta_ratio'] == pytest.approx(-4.0 / 101)


def test_missing_traversals_cannot_improve_the_fit(bottleneck_bn):
    vsp = base_table(ratio=1.0)
    vsp[('B', 9)] = [1, 30.0, 0, 0.0]                      # VSP: 100 at 1.0 + 1 at 3.0 -> 1.0198
    r_mean = (100 * 1.0 + 3.0) / 101
    replay = base_table(ratio=1.0)
    replay[('A', 9)] = [100, 100 * r_mean * 10.0, 0, 0.0]  # replay: 100 at 1.0198, the slow one missing
    res, hourly, _ = run_compare(vsp, replay)
    row = [r for r in hourly if r['hour'] == 9][0]
    assert abs(row['delta_ratio']) < 1e-9                  # own mean: a perfect, but false, fit
    assert row['n_dev'] == pytest.approx(-1 / 101)         # within the 2 % count tolerance
    assert row['n_imputed'] == 1.0                         # B lost its only traversal over the whole day
    assert row['delta_ratio_checked'] == pytest.approx(200.0 / 10201)   # imputed at B's upper bound, ratio 3
    assert not res['pass']


def test_an_hour_shift_is_no_deficit(bottleneck_bn):
    vsp = base_table()
    vsp[('B', 9)] = [1, 30.0, 0, 0.0]
    replay = base_table()
    replay[('B', 10)] = [1, 30.0, 0, 0.0]                  # the same traversal, one hour later
    res, hourly, _ = run_compare(vsp, replay)
    for h in (9, 10):
        row = [r for r in hourly if r['hour'] == h][0]
        assert row['n_imputed'] == 0
        assert row['delta_ratio_checked'] == row['delta_ratio']
    assert res['imputation'] == {'links_with_deficit': 0, 'traversals_imputed': 0}


def test_censored_traversals_count(bottleneck_bn):
    vsp = base_table()
    replay = base_table()
    replay[('A', 10)] = [99, 99 * 1.05 * 10.0, 1, 3600.0]  # one vehicle stuck an hour, censored
    row = [r for r in run_compare(vsp, replay)[1] if r['hour'] == 10][0]
    assert row['n_replay'] == 100 and row['n_censored_replay'] == 1
    assert row['ratio_replay'] == pytest.approx((99 * 1.05 + 360.0) / 100)


def test_traversal_count_tolerance(bottleneck_bn):
    replay = base_table()
    replay[('A', 12)] = [97, 97 * 1.05 * 10.0, 0, 0.0]
    res = run_compare(base_table(), replay)[0]
    assert any('hour 12: traversals 97 vs 100' in f for f in res['failures'])
    replay[('A', 12)] = [101, 101 * 1.05 * 10.0, 0, 0.0]
    assert run_compare(base_table(), replay)[0]['pass']


def test_bottleneck_peak_tolerance_and_missing(bottleneck_bn):
    replay = base_table()
    for h in cv.PEAK:
        replay[('BN', h)] = [10, 10 * 249.0, 0, 0.0]
    assert run_compare(base_table(), replay)[0]['pass']
    for h in cv.PEAK:
        replay[('BN', h)] = [10, 10 * 251.0, 0, 0.0]
    res = run_compare(base_table(), replay)[0]
    assert any(f.startswith('bottleneck BN') for f in res['failures'])
    for h in cv.PEAK:
        replay.pop(('BN', h))
    res, _, bott = run_compare(base_table(), replay)
    assert any(f.startswith('bottleneck BN') for f in res['failures'])
    assert [b for b in bott if b['in_check']][0]['n_replay'] == 0


def test_trip_share(bottleneck_bn):
    assert run_compare(base_table(), base_table(), 1000, 995)[0]['pass']
    res = run_compare(base_table(), base_table(), 1000, 994)[0]
    assert any(f.startswith('trips') for f in res['failures'])


def test_no_vsp_traversals_in_a_checked_hour_fails(bottleneck_bn):
    vsp = base_table()
    vsp.pop(('A', 7))
    res = run_compare(vsp, base_table())[0]
    assert not res['pass']


def test_read_link_hour_rejects_non_finite_values(tmp_path):
    p = os.path.join(str(tmp_path), cv.LINK_HOUR_FILE)
    with open(p, 'w', encoding='ascii') as f:
        f.write('# CV_VERSION=%s\n%s\nA;8;1;nan;0;0.000\n' % (cv.CV_VERSION, cv.LINK_HOUR_HEADER))
    with pytest.raises(cv.InputError, match='not finite'):
        cv.read_link_hour(p)
    with open(p, 'w', encoding='ascii') as f:
        f.write('# CV_VERSION=cv-0\n%s\n' % cv.LINK_HOUR_HEADER)
    with pytest.raises(cv.InputError, match='cv-0'):
        cv.read_link_hour(p)


def test_crosscheck_finds_a_difference():
    a = {('A', 8): [3, 30.0, 0, 0.0], ('Z', 8): [1, 1.0, 0, 0.0]}
    b = {('A', 8): [3, 30.0, 0, 0.0]}
    assert cv.crosscheck(a, b, {'A'}) == []
    b[('A', 8)] = [3, 31.0, 0, 0.0]
    assert len(cv.crosscheck(a, b, {'A'})) == 1


# ---------------------------------------------------------------- CLI end to end

def test_cli_aggregate_and_compare(tmp_path, bottleneck_l3):
    sc = tb.Scenario(tmp_path)
    ev = sc.ev
    v = sc.veh('r1_car')
    for h in range(5, 22):
        ev.pass_link(H(h, 10), H(h, 10, 20), 'r1', v, 'L1')
        ev.pass_link(H(h, 20), H(h, 20, 30), 'r1', v, 'L3')
        actstart(ev, H(h, 30), 'r1', 'work_%d' % h)
    sc.run(mode='validation')
    _aggregate(sc, out='vsp')
    _aggregate(sc, out='replay_py')
    replay = os.path.join(sc.d, 'replay_py')
    add_provenance(replay, sc.out)    # as the Java tool writes it
    out = os.path.join(sc.d, 'cmp')
    rc = cv.main(['compare', '--vsp', os.path.join(sc.d, 'vsp'), '--replay', replay,
                  '--bg-dir', sc.out, '--out', out, '--crosscheck', replay])
    assert rc == 0
    with open(os.path.join(out, 'comparison.json'), encoding='ascii') as f:
        res = json.load(f)
    assert res['pass'] and res['vsp_vs_c2_manifest']['mismatches'] == []
    assert res['crosscheck_java_vs_python']['n_diffs'] == 0
    assert os.path.isfile(os.path.join(out, 'hourly.csv')) and os.path.isfile(os.path.join(out, 'bottlenecks.csv'))
    with open(os.path.join(out, 'link_hour_cmp.csv'), encoding='ascii') as f:
        lines = f.read().splitlines()
    assert lines[1] == 'link;hour;n_vsp;n_replay;mean_tt_vsp;mean_tt_replay;freeflow'
    assert 'L1;8;1;1;20;20;11' in lines           # L1: 100 m at 10 m/s -> free flow 11 s; passes take 20 s


def add_provenance(replay_dir, bg_dir):
    p = os.path.join(replay_dir, cv.SUMMARY_FILE)
    with open(p, encoding='ascii') as f:
        s = json.load(f)
    with open(os.path.join(bg_dir, 'manifest.json'), encoding='ascii') as f:
        m = json.load(f)
    s['background'] = {'manifest_sha256': cv.eb.sha256_file(os.path.join(bg_dir, 'manifest.json')),
                       'nce_sha256': cv.eb.sha256_file(os.path.join(bg_dir, 'background_nce.xml.gz'))}
    s['inputs'] = {'residents': {'sha256': m['inputs']['residents']['sha256']},
                   'network': {'sha256': m['inputs']['network']['sha256']}}
    with open(p, 'w', encoding='ascii') as f:
        json.dump(s, f)
    return s


@pytest.mark.parametrize('field', ['manifest', 'nce', 'residents', 'network', 'absent'])
def test_compare_rejects_a_replay_made_with_another_background(tmp_path, bottleneck_l3, field):
    sc = tb.Scenario(tmp_path)
    sc.ev.pass_link(H(8, 10), H(8, 10, 20), 'r1', sc.veh('r1_car'), 'L1')
    sc.run(mode='validation')
    _aggregate(sc, out='vsp')
    _aggregate(sc, out='replay')
    replay = os.path.join(sc.d, 'replay')
    s = add_provenance(replay, sc.out)
    if field == 'manifest':
        s['background']['manifest_sha256'] = '0' * 64
    elif field == 'nce':
        s['background']['nce_sha256'] = '0' * 64
    elif field == 'absent':
        del s['background']
    else:
        s['inputs'][field]['sha256'] = '0' * 64
    with open(os.path.join(replay, cv.SUMMARY_FILE), 'w', encoding='ascii') as f:
        json.dump(s, f)
    out = os.path.join(sc.d, 'cmp')
    rc = cv.main(['compare', '--vsp', os.path.join(sc.d, 'vsp'), '--replay', replay, '--bg-dir', sc.out,
                  '--out', out])
    assert rc == 2
    assert not os.path.exists(out)                 # rejected before anything else
    with pytest.raises(cv.InputError, match='was not made with'):
        cv.check_provenance(replay, sc.out)
