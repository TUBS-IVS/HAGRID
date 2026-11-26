# -*- coding: utf-8 -*-
"""Die Task-Sequenz-Durchreichung in drt_service_time (Task 4)."""
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "drt-headline"))


def _write_events(tmp_path):
    """Ein Fahrzeug: DRIVE, kurze STAY, DRIVE, lange STAY, MODULAR_FREIGHT_DRIVE."""
    lines = ['<?xml version="1.0" encoding="utf-8"?>', "<events>"]
    seq = [(0.0, 600.0, "DRIVE"),
           (600.0, 1200.0, "STAY"),
           (1200.0, 1800.0, "DRIVE"),
           (1800.0, 7200.0, "STAY"),
           (7200.0, 9000.0, "MODULAR_FREIGHT_DRIVE")]
    for t0, t1, tt in seq:
        lines.append('<event time="%.1f" type="dvrpTaskStarted" '
                     'dvrpVehicle="drt_v1" taskType="%s" />' % (t0, tt))
        lines.append('<event time="%.1f" type="dvrpTaskEnded" '
                     'dvrpVehicle="drt_v1" taskType="%s" />' % (t1, tt))
    lines.append("</events>")
    p = tmp_path / "drt_events.xml"
    p.write_text("\n".join(lines), encoding="utf-8")
    return str(p)


def test_reconstruct_exposes_sorted_task_seq(tmp_path):
    import drt_service_time as dst
    recon = dst.reconstruct(_write_events(tmp_path))
    seq = recon["per_veh"]["drt_v1"]["task_seq"]
    assert [b for (_, _, b) in seq] == [
        "DRIVE", "STAY", "DRIVE", "STAY", "FREIGHT_DRIVE"]
    assert [t0 for (t0, _, _) in seq] == sorted(t0 for (t0, _, _) in seq)
    assert seq[3][1] - seq[3][0] == pytest.approx(5400.0)


def test_task_seq_is_additive(tmp_path):
    """Die bestehenden Aggregate duerfen sich nicht veraendern."""
    import drt_service_time as dst
    recon = dst.reconstruct(_write_events(tmp_path))
    pv = recon["per_veh"]["drt_v1"]
    assert pv["stay_s"] == pytest.approx(600.0 + 5400.0)
    assert pv["drive_s"] == pytest.approx(600.0 + 600.0)
    assert pv["freight_drive_s"] == pytest.approx(1800.0)


def _write_events_out_of_t0_order(tmp_path):
    """Zwei abgeschlossene Tasks auf einem Fahrzeug, aber im EVENTSTROM in
    der FALSCHEN Reihenfolge geschrieben: die STAY-Phase (t0=600) steht vor
    der DRIVE-Phase (t0=0). reconstruct() puffert done_tasks in der
    Reihenfolge, in der die dvrpTaskEnded-Zeilen im Stream erscheinen --
    das ist hier NICHT die t0-Reihenfolge. Ohne den `.sort()`-Aufruf in
    reconstruct() kaeme task_seq daher als [STAY, DRIVE] zurueck statt
    [DRIVE, STAY]; Task 4s eigene Fixture schreibt chronologisch und haette
    das nicht entdeckt."""
    lines = ['<?xml version="1.0" encoding="utf-8"?>', "<events>",
             # im Stream ZUERST: die spaeter beginnende STAY-Phase (t0=600)
             '<event time="600.0" type="dvrpTaskStarted" '
             'dvrpVehicle="drt_v1" taskType="STAY" />',
             '<event time="1200.0" type="dvrpTaskEnded" '
             'dvrpVehicle="drt_v1" taskType="STAY" />',
             # im Stream DANACH: die frueher beginnende DRIVE-Phase (t0=0)
             '<event time="0.0" type="dvrpTaskStarted" '
             'dvrpVehicle="drt_v1" taskType="DRIVE" />',
             '<event time="600.0" type="dvrpTaskEnded" '
             'dvrpVehicle="drt_v1" taskType="DRIVE" />',
             "</events>"]
    p = tmp_path / "drt_events_unordered.xml"
    p.write_text("\n".join(lines), encoding="utf-8")
    return str(p)


def test_task_seq_is_sorted_even_when_finished_tasks_arrive_out_of_order(tmp_path):
    import drt_service_time as dst
    recon = dst.reconstruct(_write_events_out_of_t0_order(tmp_path))
    seq = recon["per_veh"]["drt_v1"]["task_seq"]
    assert [t0 for (t0, _, _) in seq] == [0.0, 600.0]
    assert [b for (_, _, b) in seq] == ["DRIVE", "STAY"]


def test_task_seq_is_empty_list_for_a_vehicle_with_no_finished_tasks(tmp_path):
    """Ein Fahrzeug, das im Flottenfile steht, aber im Eventstrom nie einen
    Task abschliesst, muss eine leere Liste tragen -- keinen fehlenden Key
    und kein None, sonst bricht cold_starts_by_regime()."""
    import drt_service_time as dst
    fleet = tmp_path / "fleet.xml"
    fleet.write_text(
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<vehicles>\n'
        '  <vehicle id="drt_v1" start_link="1" t_0="0.0" t_1="86400.0" '
        'capacity="8"/>\n'
        '  <vehicle id="drt_v2" start_link="1" t_0="0.0" t_1="86400.0" '
        'capacity="8"/>\n'
        '</vehicles>\n', encoding="utf-8")
    recon = dst.reconstruct(_write_events(tmp_path), fleet_file=str(fleet))
    assert recon["per_veh"]["drt_v2"]["task_seq"] == []


# ---- Task A11: RELOCATE = Fahren, Heimfahrt getrennt, offene Tasks geschlossen ----
import json


def _task(v, t0, t1, ttype):
    """Zwei Event-Zeilen eines abgeschlossenen Tasks; t1=None laesst ihn offen."""
    out = ['<event time="%.1f" type="dvrpTaskStarted" dvrpVehicle="%s" taskType="%s" />'
           % (t0, v, ttype)]
    if t1 is not None:
        out.append('<event time="%.1f" type="dvrpTaskEnded" dvrpVehicle="%s" taskType="%s" />'
                   % (t1, v, ttype))
    return out


def _events_file(tmp_path, lines, meta=None):
    p = tmp_path / "drt_events.xml"
    p.write_text("\n".join(['<events>'] + lines + ['</events>']), encoding="utf-8")
    if meta is not None:
        (tmp_path / "run_metadata.json").write_text(json.dumps(meta), encoding="utf-8")
    return str(p)


H = 3600.0


def test_relocate_counts_as_driving_not_waiting(tmp_path):
    import drt_service_time as dst
    lines = (_task("drt_1", 9 * H, 10 * H, "DRIVE")
             + _task("drt_1", 10 * H, 10 * H + 1200, "RELOCATE")
             + _task("drt_1", 10 * H + 1200, 11 * H, "STOP"))
    fl = dst.reconstruct(_events_file(tmp_path, lines))["fleet"]
    assert fl["drive_s"] / H == pytest.approx(1.0 + 1 / 3)
    assert fl["waiting_s"] == pytest.approx(0.0)
    assert fl["tour_s"] == pytest.approx(2 * H)


def test_relocate_after_homing_start_is_homing_bucket(tmp_path):
    import drt_service_time as dst
    # 22:40 = 81600 s, 22:55 = 82500 s
    lines = (_task("drt_1", 9 * H, 10 * H, "DRIVE")
             + _task("drt_1", 81600.0, 82500.0, "RELOCATE"))
    r = dst.reconstruct(_events_file(tmp_path, lines), homing_start_s=81000.0)
    assert [b for (_, _, b) in r["per_veh"]["drt_1"]["task_seq"]] == ["DRIVE", "HOMING"]
    assert r["per_veh"]["drt_1"]["homing_s"] == pytest.approx(900.0)
    assert r["fleet"]["drive_s"] == pytest.approx(H + 900.0)


def test_homing_start_read_from_run_metadata(tmp_path):
    import drt_service_time as dst
    lines = _task("drt_1", 81600.0, 82500.0, "RELOCATE")
    r = dst.reconstruct(_events_file(tmp_path, lines, {"homing_start_s": 81000.0,
                                                       "sim_end_s": 90000.0}))
    assert r["per_veh"]["drt_1"]["task_seq"][0][2] == "HOMING"


def test_relocate_without_homing_start_is_rebalance_with_warning(tmp_path, capsys):
    import drt_service_time as dst
    lines = _task("drt_1", 81600.0, 82500.0, "RELOCATE")
    r = dst.reconstruct(_events_file(tmp_path, lines))
    assert r["per_veh"]["drt_1"]["task_seq"][0][2] == "REBALANCE"
    assert "WARNING" in capsys.readouterr().out


def test_relocate_at_day_edge_extends_tour(tmp_path):
    import drt_service_time as dst
    lines = (_task("drt_1", 8 * H, 9 * H, "STOP")
             + _task("drt_1", 9 * H, 9 * H + 900, "RELOCATE"))
    fl = dst.reconstruct(_events_file(tmp_path, lines))["fleet"]
    assert fl["tour_s"] == pytest.approx(H + 900.0)
    assert fl["sum_active_s"] == pytest.approx(H + 900.0)


def test_open_task_closed_at_sim_end_from_run_metadata(tmp_path):
    import drt_service_time as dst
    lines = (_task("drt_1", 8 * H, 9 * H, "STOP")
             + _task("drt_1", 24 * H + 600, None, "DRIVE"))   # last DRT event 24:10:00
    r = dst.reconstruct(_events_file(tmp_path, lines, {"sim_end_s": 30 * H}))
    fl = r["fleet"]
    assert fl["open_tasks_closed"] == 1
    assert fl["sim_end_source"] == "run_metadata"
    seq = r["per_veh"]["drt_1"]["task_seq"]
    assert seq[-1] == (24 * H + 600, 30 * H, "DRIVE")
    assert fl["drive_s"] == pytest.approx(30 * H - (24 * H + 600))


def test_open_task_sim_end_fallback_to_last_event_with_warning(tmp_path, capsys):
    import drt_service_time as dst
    lines = _task("drt_1", 8 * H, None, "DRIVE")
    fl = dst.reconstruct(_events_file(tmp_path, lines))["fleet"]
    assert fl["open_tasks_closed"] == 1
    assert fl["sim_end_source"] == "last_drt_event"
    assert "WARNING" in capsys.readouterr().out


def test_shift_windows_read_both_attribute_spellings(tmp_path):
    import drt_service_time as dst
    f = tmp_path / "fleet.xml"
    f.write_text('<vehicles>\n'
                 '  <vehicle id="drt_1" start_link="1" t_0="0.0" t_1="86400.0" capacity="8"/>\n'
                 '  <vehicle id="drt_2" start_link="1" serviceBeginTime="3600.0" '
                 'serviceEndTime="7200.0" capacity="8"/>\n'
                 '</vehicles>\n', encoding="utf-8")
    w = dst.read_shift_windows(str(f))
    assert w == {"drt_1": (0.0, 86400.0), "drt_2": (3600.0, 7200.0)}
    r = dst.reconstruct(_events_file(tmp_path, _task("drt_1", 0.0, 10.0, "STOP")),
                        fleet_file=str(f))
    assert r["fleet"]["windows"] == w


# ---- Task A12 (A11 review carry-over) ----

def test_sim_horizon_covers_tasks_closed_at_sim_end(tmp_path):
    """sim_horizon darf nicht vor dem Schliesszeitpunkt offener Tasks enden."""
    import drt_service_time as dst
    lines = _task("drt_1", 8 * H, None, "DRIVE")
    r = dst.reconstruct(_events_file(tmp_path, lines, {"sim_end_s": 30 * H}))
    assert r["sim_horizon"] == pytest.approx(30 * H)
    assert r["fleet"]["sim_horizon_s"] == pytest.approx(30 * H)
    # ohne Flottendatei: Schicht-Ersatz = (0, horizon) -> konsistent mit dem geschlossenen Task
    assert r["per_veh"]["drt_1"]["shift_s"] == pytest.approx(30 * H)


def test_sim_horizon_is_last_drt_event_when_no_task_is_open(tmp_path):
    import drt_service_time as dst
    lines = _task("drt_1", 8 * H, 9 * H, "DRIVE")
    r = dst.reconstruct(_events_file(tmp_path, lines, {"sim_end_s": 30 * H}))
    assert r["sim_horizon"] == pytest.approx(30 * H)      # bekanntes sim_end gilt immer
    (tmp_path / "b").mkdir()
    r = dst.reconstruct(_events_file(tmp_path / "b", lines))
    assert r["sim_horizon"] == pytest.approx(9 * H)


def test_no_sibling_events_scan_when_no_task_is_open(tmp_path, monkeypatch):
    import drt_service_time as dst
    calls = []
    monkeypatch.setattr(dst, "_sibling_events_last_time",
                        lambda p: calls.append(p) or 99.0)
    dst.reconstruct(_events_file(tmp_path, _task("drt_1", 8 * H, 9 * H, "DRIVE")))
    assert calls == []
    dst.reconstruct(_events_file(tmp_path, _task("drt_1", 8 * H, None, "DRIVE")))
    assert len(calls) == 1


def test_drive_keys_are_productive():
    import drt_service_time as dst
    assert set(dst.DRIVE_KEYS) <= set(dst.PRODUCTIVE_KEYS)
