# -*- coding: utf-8 -*-
"""Kapsel-Tausch tab (render_modular)."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))


def test_freight_km_tile_shows_the_share_of_the_fleet_km():
    """Part 2 (2026-11-25): the same Fracht-km tile as on the Cargo-Hitching tab."""
    import pandas as pd
    import render
    import render_modular
    kpis = pd.DataFrame([{"kpi_group": "system", "kpi_name": n, "value": v, "unit": "",
                          "source": ""} for n, v in
                         [("fleet_km_freight", 937.0), ("fleet_km_freight_share", 0.036)]])
    empty = pd.DataFrame()
    data = render.RunData(kpis=kpis, ts=pd.DataFrame(columns=["series", "hour", "value"]),
                          provider=empty, iterations=empty, distributions=empty,
                          vehicles=empty)
    html, _ = render_modular.build_tab(data, uid="m")
    assert '<div class="v">937 km</div><div class="l">Fracht-km</div>' in html
    assert "3,6 % der Flotten-km" in html
