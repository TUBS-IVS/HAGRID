# -*- coding: utf-8 -*-
"""1c tab: the parcel balance. Numbers are the real f140 chi900 s1337 run (2026-09-04)."""
import json
import sys
from pathlib import Path

import pandas as pd

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import render  # noqa: E402
import render_shareduse  # noqa: E402


def _data(pairs):
    kpis = pd.DataFrame([{"kpi_group": "freight", "kpi_name": n, "value": v, "unit": "",
                          "source": ""} for n, v in pairs])
    empty = pd.DataFrame()
    return render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=empty, vehicles=empty)


_REAL = [("parcels_in_demand", 6052), ("parcels_drt_borne", 5946), ("parcels_delivered", 6037),
         ("parcels_delivered_after_window", 0), ("parcels_walked", 91),
         ("parcels_dropped_at_depot_link", 15), ("parcels_undelivered", 0),
         ("delivery_rate", 0.997521)]


def test_delivered_tile_matches_the_delivery_rate_and_names_the_walk_channel():
    """Until 2026-09-29 the tile showed the DRT-borne 5,946 right next to a rate of 99.75 %
    (= 6,037 / 6,052), so the two tiles did not agree and the 91 walked parcels were nowhere."""
    html, _ = render_shareduse.build_tab(_data(_REAL), uid="s")
    assert "6.037" in html
    assert "91 zu Fuß" in html


def test_parcel_balance_chart_shows_every_channel():
    html, js = render_shareduse.build_tab(_data(_REAL), uid="s")
    assert "Paket-Bilanz" in html
    line = next(l for l in js.splitlines() if "c_s_parcels_s" in l)
    for label in ("Nachfrage", "per DRT", "zu Fuß", "Hoftor-Verwurf", "nicht zugestellt"):
        assert json.dumps(label) in line   # the chart config is JSON (ß -> ß)
    # a balance that adds up carries no warning (the broken twin is the next test)
    assert "Paketbilanz geht nicht auf" not in html


def test_parcel_balance_that_does_not_add_up_is_flagged():
    broken = [(n, 5900 if n == "parcels_drt_borne" else v) for n, v in _REAL]
    html, _ = render_shareduse.build_tab(_data(broken), uid="s")
    assert "Paketbilanz geht nicht auf" in html


def test_parcel_balance_with_after_window_drops_still_adds_up():
    """Final review: parcels_drt_borne now includes the parcels dropped off after their
    window, and the handler's parcels_undelivered (submitted - in-window) counts them too.
    The "nicht zugestellt" bar must take them out again, or a run with late drop-offs
    shows a balance that does not add up (and counts the late parcels twice)."""
    late = 46
    pairs = [(n, v + late if n == "parcels_undelivered" else v) for n, v in _REAL
             if n != "parcels_delivered_after_window"] + [("parcels_delivered_after_window", late)]
    html, _ = render_shareduse.build_tab(_data(pairs), uid="s")
    assert "Paketbilanz geht nicht auf" not in html


def test_run_without_walk_channel_keeps_the_old_tile():
    """Pre-2026-08-26 CSVs (or an unconfirmed walk channel) have no parcels_walked row."""
    old = [(n, 5946 if n == "parcels_delivered" else v) for n, v in _REAL
           if n != "parcels_walked"]
    html, _ = render_shareduse.build_tab(_data(old), uid="s")
    assert "5.946" in html
    assert "zu Fuß" not in html.split("Paket-Bilanz")[0]


def test_vintage_caveat_is_dropped_when_the_run_proves_it_is_post_fix():
    """The caveat about pre-2026-08-13 detour files appeared on every 1c board, also on a run
    of 2026-11-23. chi_detour now marks runs whose metadata proves a later code state."""
    rows = _REAL + [("chi_detour_segments_evaluated", 956), ("chi_detour_post_fix", 1)]
    assert "Versionsstempel" not in render_shareduse._caveats(_data(rows).kpis, None)


def test_vintage_caveat_stays_without_that_proof():
    rows = _REAL + [("chi_detour_segments_evaluated", 956)]
    assert "Versionsstempel" in render_shareduse._caveats(_data(rows).kpis, None)
