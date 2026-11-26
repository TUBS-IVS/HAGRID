# -*- coding: utf-8 -*-
"""Accepted parcel insertions of a Cargo-Hitching (1c) run.

`<prefix>.shareduse_accepted_insertions.csv` (Java `AcceptedInsertionLog`, since 2026-11-26)
has one row per parcel segment the dispatcher took onto a vehicle, written at the moment the
insertion entered the vehicle's schedule (final iteration):

    vehicle_extra_s             time the insertion search estimated the insertion to add
    vehicle_detour_s            the drive time the chi gate compared with chi
    vehicle_busy_until_shift_s  how much later the vehicle's last planned stop ends -- what
                                the scheduler wrote; the vehicle time used here
    pax_aboard(_delay_s)        passengers in the vehicle and the sum of their arrival delays
    pax_scheduled(_delay_s)     passengers planned on the vehicle but not yet picked up
    segments_other(_delay_s)    parcel segments already in the schedule
    stops_ahead                 0 = the vehicle had nothing planned, nobody could be delayed

A passenger delay is the delay PLANNED onto the passenger by this insertion; a later
insertion into the same vehicle delays the same passenger again and is its own row. The sums
below are therefore what parcel insertions planned onto passengers over the day, not a
comparison with a day without parcels.

Runs from before the record have no file: no rows, no table, nothing on the board.
"""
import csv
from pathlib import Path

import pandas as pd

from common import row
from parse_checks import require_columns

FILE_SUFFIX = ".shareduse_accepted_insertions.csv"
OUT_FILE = "kpi_insertions.csv"
COLUMNS = ("time_s", "segment", "vehicle", "parcels", "stops_ahead", "vehicle_extra_s",
           "vehicle_detour_s", "vehicle_busy_until_shift_s", "pax_aboard", "pax_aboard_delay_s",
           "pax_scheduled", "pax_scheduled_delay_s", "pax_scheduled_wait_delay_s",
           "segments_other", "segments_other_delay_s")
SRC = "shareduse_accepted_insertions.csv"


def read(run_dir, prefix):
    """The run's accepted insertions as a DataFrame (COLUMNS), None without the file."""
    path = Path(run_dir) / (prefix + FILE_SUFFIX)
    if not path.exists():
        return None
    df = pd.read_csv(path, sep=";")
    require_columns(df.columns, COLUMNS, path.name)
    return df[list(COLUMNS)]


def pax_delay_s(df):
    """Arrival delay planned onto passengers per insertion: aboard plus scheduled."""
    return df["pax_aboard_delay_s"] + df["pax_scheduled_delay_s"]


def kpi_rows(df):
    if df is None or df.empty:
        return []
    n = len(df)
    parcels = float(df["parcels"].sum())
    busy = float(df["vehicle_busy_until_shift_s"].sum())
    delay = float(pax_delay_s(df).sum())
    rows = [
        row("channel", "insertions_accepted", n, "insertions", SRC + ": rows"),
        row("channel", "insertions_idle_vehicle_share", float((df["stops_ahead"] == 0).mean()),
            "share", SRC + ": insertions onto a vehicle with no stop ahead"),
        row("channel", "insertion_vehicle_busy_s_sum", busy, "s",
            SRC + ": sum of vehicle_busy_until_shift_s (schedule end before/after)"),
        row("channel", "insertion_pax_delay_s_sum", delay, "s",
            SRC + ": sum of the arrival delays of passengers aboard and scheduled, as planned "
                  "at each insertion"),
        row("channel", "insertion_pax_affected",
            int(df["pax_aboard"].sum() + df["pax_scheduled"].sum()), "persons",
            SRC + ": passengers in the schedules at the insertions (a passenger counts once "
                  "per insertion that meets them)"),
        row("channel", "insertion_estimate_gap_s_sum",
            float((df["vehicle_extra_s"] - df["vehicle_busy_until_shift_s"]).sum()), "s",
            SRC + ": vehicle_extra_s (search estimate) minus vehicle_busy_until_shift_s "
                  "(schedule)"),
    ]
    if parcels > 0:
        rows += [
            row("channel", "insertion_vehicle_busy_s_per_parcel", busy / parcels, "s/parcel",
                SRC + ": insertion_vehicle_busy_s_sum / parcels of the accepted segments"),
            row("channel", "insertion_pax_delay_s_per_parcel", delay / parcels, "s/parcel",
                SRC + ": insertion_pax_delay_s_sum / parcels of the accepted segments"),
        ]
    return rows


def write(df, meta, out_file):
    with open(out_file, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter=";")
        w.writerow(["run_id"] + list(COLUMNS))
        for values in df.itertuples(index=False, name=None):
            w.writerow([meta.run_id] + list(values))
