# -*- coding: utf-8 -*-
import gzip
import json
import shutil
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from events_cache import (ensure_caches, ensure_streams, _freight_wanted,
                          read_freight_service_starts, FREIGHT_SUFFIX,
                          FREIGHT_SERVICE_SUFFIX, MONEY_SUFFIX, STAMP_SUFFIX)

EVENTS = """<?xml version="1.0" encoding="utf-8"?>
<events version="1.0">
<event time="100.0" type="dvrpTaskStarted" dvrpVehicle="drt_1" taskType="STAY"/>
<event time="200.0" type="PersonEntersVehicle" person="p1" vehicle="drt_1"/>
<event time="300.0" type="actstart" person="freight_dhl_veh_1" actType="service" link="l1"/>
<event time="400.0" type="actend" person="freight_dhl_veh_1" actType="service" link="l1"/>
<event time="500.0" type="actstart" person="p2" actType="home" link="l2"/>
<event time="600.0" type="personMoney" person="p1" amount="-2.6" purpose="pt fare" transactionPartner="VVO Tarifzone 20" reference="p1"  />
<event time="28826.0" type="Freight service starts" link="-159577522" vehicle="freight_dhl_veh_dhl_ct_cep_size_m_13" carrierId="dhl" serviceId="dhl_333" serviceDuration="120.0" capacityDemand="1"  />
<event time="28947.0" type="Freight service ends" link="-159577522" vehicle="freight_dhl_veh_dhl_ct_cep_size_m_13" carrierId="dhl" serviceId="dhl_333" serviceDuration="120.0"  />
</events>
"""

MINI_FIXTURE = Path(__file__).parent / "fixtures" / "mini_events" / "MINI.output_events.xml.gz"


def _make_run(tmp_path):
    prefix = "DRT_BASELINE_13052025_test"
    run = tmp_path / (prefix + "_iter1_jsprit1")
    run.mkdir()
    with gzip.open(run / (prefix + ".output_events.xml.gz"), "wt", encoding="utf-8") as f:
        f.write(EVENTS)
    return run, prefix


def _make_mini_run(tmp_path):
    prefix = "MINI"
    run = tmp_path / (prefix + "_run")
    run.mkdir()
    shutil.copyfile(MINI_FIXTURE, run / (prefix + ".output_events.xml.gz"))
    return run, prefix


def test_builds_both_caches(tmp_path):
    run, prefix = _make_run(tmp_path)
    drt, frt = ensure_caches(run, prefix)
    drt_lines = drt.read_text(encoding="utf-8").splitlines()
    frt_lines = frt.read_text(encoding="utf-8").splitlines()
    assert len(drt_lines) == 2                       # the two drt_ lines
    assert all("drt_" in l for l in drt_lines)
    assert len(frt_lines) == 2                       # freight service actstart + actend
    assert any('type="actstart"' in l for l in frt_lines)
    assert any('type="actend"' in l for l in frt_lines)
    assert all("freight" in l for l in frt_lines)


def test_reuses_existing_caches(tmp_path):
    run, prefix = _make_run(tmp_path)
    drt, frt = ensure_caches(run, prefix)
    stamp = "SENTINEL\n"
    drt.write_text(stamp, encoding="utf-8")          # simulate pre-existing cache
    drt2, frt2 = ensure_caches(run, prefix)
    assert drt2.read_text(encoding="utf-8") == stamp  # untouched when both exist


def test_freight_wanted_predicate():
    assert _freight_wanted('<event time="1.0" type="entered link" vehicle="freight_x"/>')
    assert _freight_wanted('<event time="1.0" type="actstart" actType="service" person="freight_x"/>')
    assert _freight_wanted('<event time="1.0" type="actend" actType="start" person="freight_x"/>')
    assert not _freight_wanted('<event time="1.0" type="left link" vehicle="freight_x"/>')
    assert not _freight_wanted('<event time="1.0" type="actstart" actType="home" person="p2"/>')


def test_richer_freight_cache_from_mini_fixture(tmp_path):
    run, prefix = _make_mini_run(tmp_path)
    drt, frt = ensure_caches(run, prefix)

    frt_lines = frt.read_text(encoding="utf-8").splitlines()
    assert len(frt_lines) >= 5
    assert any('type="entered link"' in l for l in frt_lines)
    assert any('type="actstart"' in l and 'actType="service"' in l for l in frt_lines)
    assert any('type="actend"' in l for l in frt_lines)
    assert any("drt_freight_shared_1" in l for l in frt_lines)   # shared line lands here too

    drt_lines = drt.read_text(encoding="utf-8").splitlines()
    assert any("drt_veh_1" in l for l in drt_lines)
    assert any("drt_freight_shared_1" in l for l in drt_lines)   # shared line lands here too

    old_name_cache = run / (prefix + ".freight_service_starts.txt")
    assert not old_name_cache.exists()
    assert frt.name.endswith(FREIGHT_SUFFIX)


# --- review 2026-10-02 #10: a cache is reused only when it provably came from THIS
# events file. It used to be reused whenever both files existed, which also covers a
# pair left half-written by an aborted build (Ctrl-C, laptop sleep).

def test_unstamped_caches_are_rebuilt_not_trusted(tmp_path):
    """An aborted pass, or a cache from before the stamp existed: both files are
    there, no stamp. The truncated content must not survive."""
    run, prefix = _make_run(tmp_path)
    drt, frt = ensure_caches(run, prefix)
    full = drt.read_text(encoding="utf-8")
    drt.write_text(full.splitlines(keepends=True)[0], encoding="utf-8")   # truncated
    (run / (prefix + STAMP_SUFFIX)).unlink()
    drt2, _ = ensure_caches(run, prefix)
    assert drt2.read_text(encoding="utf-8") == full


def test_replaced_events_file_invalidates_the_cache(tmp_path):
    run, prefix = _make_run(tmp_path)
    drt, _ = ensure_caches(run, prefix)
    with gzip.open(run / (prefix + ".output_events.xml.gz"), "wt", encoding="utf-8") as f:
        f.write(EVENTS.replace("drt_1", "drt_9") + "<!-- re-run -->\n")
    drt2, _ = ensure_caches(run, prefix)
    assert "drt_9" in drt2.read_text(encoding="utf-8")


def test_a_pass_that_dies_leaves_no_cache_behind(tmp_path, monkeypatch):
    """The caches are written to temporary names and only renamed into place, with
    the stamp last, once the pass is complete."""
    import events_cache
    run, prefix = _make_run(tmp_path)

    def boom(line):
        raise KeyboardInterrupt("simulated abort mid-pass")
    monkeypatch.setattr(events_cache, "_freight_wanted", boom)
    try:
        ensure_caches(run, prefix)
    except KeyboardInterrupt:
        pass
    else:
        raise AssertionError("the simulated abort did not fire")
    names = sorted(p.name for p in run.iterdir())
    assert names == [prefix + ".output_events.xml.gz"]

    monkeypatch.undo()
    drt, frt = ensure_caches(run, prefix)
    assert len(drt.read_text(encoding="utf-8").splitlines()) == 2


def test_caches_of_a_pruned_run_are_still_used(tmp_path):
    """Several local runs had their events file deleted to save disk. Their caches
    cannot be checked any more, but they are all that is left -- reuse them."""
    run, prefix = _make_run(tmp_path)
    drt, _ = ensure_caches(run, prefix)
    (run / (prefix + ".output_events.xml.gz")).unlink()
    (run / (prefix + STAMP_SUFFIX)).unlink()
    drt2, _ = ensure_caches(run, prefix)
    assert drt2 == drt and len(drt2.read_text(encoding="utf-8").splitlines()) == 2


def test_caches_of_a_pruned_run_from_another_filter_version_are_refused(tmp_path, monkeypatch):
    """Once the events file is gone the stamp is the only evidence left of which
    filter wrote the caches. A stream from another filter version holds different
    lines and cannot be rebuilt -- it must not be handed out as if current.
    Since the per-stream stamp (Task A14) the refusal is per STREAM: the other
    streams stay usable."""
    import events_cache
    import pytest
    run, prefix = _make_run(tmp_path)
    ensure_caches(run, prefix)                                  # stamp carries the old version
    (run / (prefix + ".output_events.xml.gz")).unlink()
    monkeypatch.setitem(events_cache.STREAMS, "drt", events_cache.STREAMS["drt"] + 1)
    with pytest.raises(RuntimeError, match="stream version"):
        ensure_caches(run, prefix)
    cs = ensure_streams(run, prefix)
    assert cs.paths["drt"] is None and "stream version" in cs.missing["drt"]
    assert cs.paths["freight"] is not None and cs.paths["money"] is not None


def test_caches_of_a_pruned_run_with_a_current_stamp_are_used(tmp_path):
    run, prefix = _make_run(tmp_path)
    drt, frt = ensure_caches(run, prefix)
    (run / (prefix + ".output_events.xml.gz")).unlink()
    assert ensure_caches(run, prefix) == (drt, frt)


# --- Task A14: per-stream versioning; money + freight_service streams --------------

def test_money_and_freight_service_streams_are_built(tmp_path):
    run, prefix = _make_run(tmp_path)
    cs = ensure_streams(run, prefix)
    assert cs.missing == {}
    money = cs.paths["money"].read_text(encoding="utf-8").splitlines()
    assert len(money) == 1 and 'purpose="pt fare"' in money[0]
    assert cs.paths["money"].name == prefix + MONEY_SUFFIX
    svc = cs.paths["freight_service"].read_text(encoding="utf-8").splitlines()
    assert len(svc) == 1 and 'type="Freight service starts"' in svc[0]   # not "ends"
    assert cs.paths["freight_service"].name == prefix + FREIGHT_SERVICE_SUFFIX
    stamp = json.loads((run / (prefix + STAMP_SUFFIX)).read_text(encoding="utf-8"))
    assert stamp["streams"] == {"drt": 1, "freight": 1, "money": 1, "freight_service": 1}


def test_freight_service_reader_keeps_the_carrier_service_attributes(tmp_path):
    """Task A13 consumes this stream: carrier id, service id, capacityDemand and
    the time must survive the cache verbatim."""
    run, prefix = _make_run(tmp_path)
    cs = ensure_streams(run, prefix)
    [ev] = read_freight_service_starts(cs.paths["freight_service"])
    assert ev["time"] == 28826.0
    assert ev["carrierId"] == "dhl" and ev["serviceId"] == "dhl_333"
    assert ev["capacityDemand"] == "1"
    assert ev["vehicle"] == "freight_dhl_veh_dhl_ct_cep_size_m_13"


def _make_v1_cache(run, prefix, with_events):
    """A run as the two-cache code left it: drt + freight caches and a stamp
    {"cache_version": 1, ...}, no streams key, no money/freight_service file."""
    events = run / (prefix + ".output_events.xml.gz")
    ensure_caches(run, prefix)
    for suffix in (MONEY_SUFFIX, FREIGHT_SERVICE_SUFFIX):
        (run / (prefix + suffix)).unlink()
    st = events.stat()
    (run / (prefix + STAMP_SUFFIX)).write_text(json.dumps(
        {"cache_version": 1, "events_size": st.st_size,
         "events_mtime_ns": st.st_mtime_ns}), encoding="utf-8")
    if not with_events:
        events.unlink()


def test_v1_stamp_with_events_only_adds_the_new_streams(tmp_path):
    """A v1 stamp vouches for drt + freight: those are kept as they are (the
    sentinel survives), only money and freight_service are built."""
    run, prefix = _make_run(tmp_path)
    _make_v1_cache(run, prefix, with_events=True)
    drt = run / (prefix + ".drt_events_filtered.txt")
    drt.write_text("SENTINEL\n", encoding="utf-8")
    cs = ensure_streams(run, prefix)
    assert cs.missing == {}
    assert drt.read_text(encoding="utf-8") == "SENTINEL\n"
    assert 'type="personMoney"' in cs.paths["money"].read_text(encoding="utf-8")
    stamp = json.loads((run / (prefix + STAMP_SUFFIX)).read_text(encoding="utf-8"))
    assert stamp["streams"] == {"drt": 1, "freight": 1, "money": 1, "freight_service": 1}
    assert ensure_streams(run, prefix).missing == {}     # and is stable afterwards


def test_v1_cache_of_a_pruned_run_reports_the_new_streams_missing(tmp_path):
    """Plan Review Focus 4: old cache, events gone -> drt/freight usable, money
    and freight_service MISSING (with a reason), and no file is invented."""
    run, prefix = _make_run(tmp_path)
    _make_v1_cache(run, prefix, with_events=False)
    cs = ensure_streams(run, prefix)
    assert cs.paths["drt"] is not None and cs.paths["freight"] is not None
    assert cs.paths["money"] is None and cs.paths["freight_service"] is None
    assert "events file is gone" in cs.missing["money"]
    assert set(cs.missing) == {"money", "freight_service"}
    assert not (run / (prefix + MONEY_SUFFIX)).exists()
    assert ensure_caches(run, prefix)[0] == cs.paths["drt"]   # two-stream API still works


def test_pruned_run_with_a_full_stamp_keeps_every_stream(tmp_path):
    run, prefix = _make_run(tmp_path)
    ensure_streams(run, prefix)
    (run / (prefix + ".output_events.xml.gz")).unlink()
    cs = ensure_streams(run, prefix)
    assert cs.missing == {} and all(p is not None for p in cs.paths.values())


def test_no_events_and_no_cache_raises(tmp_path):
    import pytest
    run = tmp_path / "empty"
    run.mkdir()
    with pytest.raises(FileNotFoundError):
        ensure_streams(run, "X")


def test_attribute_parser_unescapes_xml_entities(tmp_path):
    """A13 reads carrier/service ids through this parser: MATSim's writer
    escapes them, the KPIs must see the real id."""
    from events_cache import parse_attrs
    p = tmp_path / "svc.txt"
    p.write_text('<event time="5.0" type="Freight service starts" carrierId="a&amp;b" '
                 'serviceId="s&lt;1&gt;" purpose="x &quot;y&quot; &apos;z&apos;" '
                 'capacityDemand="2"  />\n', encoding="utf-8")
    [ev] = read_freight_service_starts(p)
    assert ev["carrierId"] == "a&b" and ev["serviceId"] == "s<1>"
    assert ev["purpose"] == 'x "y" \'z\''
    assert parse_attrs('<event person="p&amp;1"/>') == {"person": "p&1"}
