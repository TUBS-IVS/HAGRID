# -*- coding: utf-8 -*-
"""Accepted parcel insertions of a Cargo-Hitching run (accepted_insertions): what taking a
segment along cost the vehicle and the passengers planned on it."""
import json
import shutil
import sys
from pathlib import Path

import pandas as pd
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import accepted_insertions  # noqa: E402

HEADER = ("time_s;segment;vehicle;parcels;stops_ahead;vehicle_extra_s;vehicle_detour_s;"
          "vehicle_busy_until_shift_s;pax_aboard;pax_aboard_delay_s;pax_scheduled;"
          "pax_scheduled_delay_s;pax_scheduled_wait_delay_s;segments_other;segments_other_delay_s")

#: Three accepted insertions, as AcceptedInsertionLog writes them:
#:   parcel_a  3 parcels onto a vehicle with one passenger planned: vehicle +361 s (the search
#:             had estimated 391 s), that passenger +361 s
#:   parcel_b  5 parcels onto a vehicle with nothing planned: +900 s, nobody delayed
#:   parcel_c  2 parcels onto a full schedule: +240 s, two aboard +480 s, one planned +240 s
ROWS = [
    "28821.0;parcel_a;drt_0;3;2;391.0;73.0;361.0;0;0.0;1;361.0;0.0;0;0.0",
    "29000.0;parcel_b;drt_1;5;0;900.0;0.0;900.0;0;0.0;0;0.0;0.0;0;0.0",
    "29500.0;parcel_c;drt_0;2;4;300.0;60.0;240.0;2;480.0;1;240.0;30.0;1;240.0",
]


def _run(tmp_path, rows=ROWS, header=HEADER, prefix="RUN"):
    (tmp_path / (prefix + accepted_insertions.FILE_SUFFIX)).write_text(
        "\n".join([header] + rows) + "\n", encoding="utf-8")
    return tmp_path


def _by_name(rows):
    return {r["kpi_name"]: r for r in rows}


def test_a_run_without_the_file_has_no_insertions(tmp_path):
    assert accepted_insertions.read(tmp_path, "RUN") is None


def test_rows_are_read_as_the_run_wrote_them(tmp_path):
    df = accepted_insertions.read(_run(tmp_path), "RUN")
    assert list(df["segment"]) == ["parcel_a", "parcel_b", "parcel_c"]
    assert list(df["vehicle_busy_until_shift_s"]) == [361.0, 900.0, 240.0]


def test_a_file_without_a_column_names_column_and_file(tmp_path):
    from parse_checks import MissingColumnError
    header = HEADER.replace("vehicle_busy_until_shift_s;", "")
    rows = [";".join(r.split(";")[:7] + r.split(";")[8:]) for r in ROWS]
    with pytest.raises(MissingColumnError) as exc:
        accepted_insertions.read(_run(tmp_path, rows, header), "RUN")
    assert "'vehicle_busy_until_shift_s'" in str(exc.value)
    assert "RUN.shareduse_accepted_insertions.csv" in str(exc.value)


def test_kpis_sum_vehicle_time_and_passenger_delay_and_relate_them_to_the_parcels(tmp_path):
    k = _by_name(accepted_insertions.kpi_rows(accepted_insertions.read(_run(tmp_path), "RUN")))
    assert k["insertions_accepted"]["value"] == 3
    assert k["insertions_idle_vehicle_share"]["value"] == pytest.approx(1 / 3)
    assert k["insertion_vehicle_busy_s_sum"]["value"] == pytest.approx(1501.0)
    assert k["insertion_vehicle_busy_s_per_parcel"]["value"] == pytest.approx(150.1)
    # passengers aboard AND passengers planned but not yet picked up (user 2026-11-25)
    assert k["insertion_pax_delay_s_sum"]["value"] == pytest.approx(361.0 + 480.0 + 240.0)
    assert k["insertion_pax_delay_s_per_parcel"]["value"] == pytest.approx(108.1)
    assert k["insertion_pax_affected"]["value"] == 4
    # what the insertion search estimated beyond what the scheduler wrote: 30 + 0 + 60
    assert k["insertion_estimate_gap_s_sum"]["value"] == pytest.approx(90.0)
    assert {r["kpi_group"] for r in k.values()} == {"channel"}
    assert {r["unit"] for r in k.values()} == {"insertions", "share", "s", "s/parcel", "persons"}


def test_no_rows_no_kpis(tmp_path):
    df = accepted_insertions.read(_run(tmp_path, rows=[]), "RUN")
    assert accepted_insertions.kpi_rows(df) == []


def test_every_insertion_kpi_has_a_coverage(tmp_path):
    import coverage
    for r in accepted_insertions.kpi_rows(accepted_insertions.read(_run(tmp_path), "RUN")):
        assert coverage.coverage_of(r["kpi_name"], "channel") == coverage.FINAL_ITERATION


# ----------------------------------------------------------------- wiring in build_kpis

FIX = Path(__file__).parent / "fixtures" / "shareduse"
PREFIX = "SHAREDUSE_TEST"


def _build(tmp_path, with_file):
    from build_kpis import build
    d = tmp_path / "DRT_SHAREDUSE_13052025_x_iter1_jsprit1"
    shutil.copytree(FIX, d)
    import run_meta
    prefix = run_meta.load_run_meta(d).prefix
    for f in list(d.iterdir()):                   # the fixture's files under this run's prefix
        if f.name.startswith(PREFIX + "."):
            f.rename(d / (prefix + f.name[len(PREFIX):]))
    if with_file:
        (d / (prefix + accepted_insertions.FILE_SUFFIX)).write_text(
            "\n".join([HEADER] + ROWS) + "\n", encoding="utf-8")
    return build(d, no_events=True, out_dir=tmp_path / "out")


def test_build_carries_the_insertions_into_kpis_table_and_board(tmp_path):
    out = _build(tmp_path, with_file=True)
    long_txt = (out / "kpis_long.csv").read_text(encoding="utf-8")
    assert ";channel;insertions_accepted;3;insertions;" in long_txt
    table = pd.read_csv(out / accepted_insertions.OUT_FILE, sep=";")
    assert list(table["segment"]) == ["parcel_a", "parcel_b", "parcel_c"]
    import render
    assert len(render.load_run_data(out).insertions) == 3
    assert "Fahrzeugzeit je Paket" in (out / "kpi_dashboard.html").read_text(encoding="utf-8")


def test_build_of_a_run_without_the_file_writes_nothing_and_removes_a_stale_table(tmp_path):
    out = _build(tmp_path, with_file=True)
    assert (out / accepted_insertions.OUT_FILE).exists()
    shutil.rmtree(tmp_path / "DRT_SHAREDUSE_13052025_x_iter1_jsprit1")
    out = _build(tmp_path, with_file=False)
    assert not (out / accepted_insertions.OUT_FILE).exists()
    assert "insertions_accepted" not in (out / "kpis_long.csv").read_text(encoding="utf-8")


# ------------------------------------------------------------------------------ the tab

def _tab(insertions, pairs):
    import render
    import render_shareduse
    kpis = pd.DataFrame([{"kpi_group": "channel", "kpi_name": n, "value": v, "unit": "",
                          "source": ""} for n, v in pairs],
                        columns=["kpi_group", "kpi_name", "value", "unit", "source"])
    empty = pd.DataFrame()
    data = render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty,
                          distributions=pd.DataFrame(columns=["series", "bin_lo", "bin_hi",
                                                              "value", "unit"]),
                          vehicles=empty)
    if insertions is not None:
        data.insertions = insertions
    return render_shareduse.build_tab(data, uid="s")


def _chart(js, cid):
    start = 'mk("' + cid + '", resolveColors('
    assert start in js, cid + " not drawn"
    cfg, _ = json.JSONDecoder().raw_decode(js[js.index(start) + len(start):])
    return cfg


KPIS = [("delivery_rate", 1.0), ("insertions_accepted", 3),
        ("insertions_idle_vehicle_share", 1 / 3),
        ("insertion_vehicle_busy_s_sum", 1501.0), ("insertion_vehicle_busy_s_per_parcel", 150.1),
        ("insertion_pax_delay_s_sum", 1081.0), ("insertion_pax_delay_s_per_parcel", 108.1),
        ("insertion_pax_affected", 4)]


def test_two_tiles_say_what_a_parcel_costs_vehicle_and_passengers(tmp_path):
    html, _ = _tab(accepted_insertions.read(_run(tmp_path), "RUN"), KPIS)
    assert '<div class="v">2,5 min</div><div class="l">Fahrzeugzeit je Paket</div>' in html
    assert "0,4 h über 3 Einfügungen" in html
    assert ('<div class="v">108,1 s</div><div class="l">Fahrgast-Verzögerung je Paket</div>'
            in html)
    assert "33,3 % der Einfügungen auf ein Fahrzeug ohne Plan" in html


def test_the_passenger_delay_tile_stays_readable_at_a_few_seconds(tmp_path):
    # first real run (v2_L2rec_1c_f140): 5,05 s per parcel, which a tile in minutes showed as "0,1 min"
    kpis = [(n, 5.04507 if n == "insertion_pax_delay_s_per_parcel" else v) for n, v in KPIS]
    html, _ = _tab(accepted_insertions.read(_run(tmp_path), "RUN"), kpis)
    assert ('<div class="v">5,0 s</div><div class="l">Fahrgast-Verzögerung je Paket</div>'
            in html)


def test_scatter_has_one_point_per_accepted_segment_in_minutes(tmp_path):
    html, js = _tab(accepted_insertions.read(_run(tmp_path), "RUN"), KPIS)
    assert "Preis der Mitnahme" in html
    cfg = _chart(js, "c_s_ins_s")
    assert cfg["type"] == "scatter"
    assert cfg["data"]["datasets"][0]["data"] == [{"x": 6.02, "y": 6.02}, {"x": 15.0, "y": 0.0},
                                                  {"x": 4.0, "y": 12.0}]
    scales = cfg["options"]["scales"]
    assert "Fahrzeug" in scales["x"]["title"]["text"] and "min" in scales["x"]["title"]["text"]
    assert "Fahrgäste" in scales["y"]["title"]["text"] and "min" in scales["y"]["title"]["text"]


def test_a_board_without_the_record_shows_neither_tiles_nor_scatter():
    html, js = _tab(None, [("delivery_rate", 1.0)])
    assert "Fahrzeugzeit je Paket" not in html and "Preis der Mitnahme" not in html
    assert "c_s_ins_s" not in js
