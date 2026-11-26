# tests/test_real_married250.py
"""Task 9: real-married250 integration smoke + schema-drift guard.

Two layers:
  (a) schema-drift guard -- runs offline/in CI against small verbatim heads
      of the real married250 files (tests/fixtures/real_heads/).
  (b) opt-in full-run smoke -- exercises the real on-disk married250 run,
      skipped when that run is absent from disk.
"""
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import carriers_parse as cp  # noqa: E402
import extract_freight  # noqa: E402
import extract_freight_provider as efp  # noqa: E402

HEADS = Path(__file__).parent / "fixtures" / "real_heads"
REAL = Path(__file__).parent.parent / ".." / ".." / ".." / "hagrid" / "simulation" / "hagrid-matsim-output" / \
    "DRT_BASELINE_13052025_married250_iter300_jsprit1000"
REAL = REAL.resolve()


def test_real_carrier_header_schema():
    # verbatim head keeps our TSV column names honest against schema drift
    tsv = (HEADS / "analysis" / "freight" / "TimeDistance_perCarrier.tsv").read_text(
        encoding="utf-8")
    header = tsv.splitlines()[0].split("\t")
    assert header[:2] == ["carrierId", "nuOfTours"]


def test_real_heads_provider_classification():
    carriers = cp.parse_carriers(
        HEADS / "DRT_BASELINE_13052025_married250.output_carriers.xml.gz")
    provs = {c.attrs.get("provider") for c in carriers}
    assert "dhl" in provs


@pytest.mark.skipif(not REAL.exists(), reason="married250 run not on disk")
def test_full_married250_provider_runs():
    rows = efp.extract(REAL, "DRT_BASELINE_13052025_married250")
    provs = {r["provider"] for r in rows if not r["provider"].startswith("type:")}
    assert {"dhl", "amazon", "hermes", "dpd", "gls", "ups", "fedex"} <= provs

    def _by(provider, name):
        for r in rows:
            if r["provider"] == provider and r["kpi_name"] == name:
                return r["value"]
        return None

    # real carrier ids match the TSV carrierIds exactly here (unlike the
    # drtrun fixture) -- the provider join must produce real km, not 0.
    assert _by("dhl", "km") > 0


@pytest.mark.skipif(not REAL.exists(), reason="married250 run not on disk")
def test_full_married250_freight_cost_aggregate_matches_legacy():
    """v2 Plan D Task 10 #3: the aggregate freight_var_costs_dist/
    freight_total_costs (extract_freight.extract) must equal the sum of the
    real per-provider cost_dist/cost_total (extract_freight_provider.extract)
    -- i.e. both read off the same carrier-attribute cost basis that the
    legacy DashboardGenerator.java uses (costDistance/costTime/costOvertime +
    fixed, with the low-util ratio re-allocation) -- and must match the
    legacy-analogous totals measured on this run: var_costs_dist ~= 2423.49,
    total_costs ~= 12975.29 (includes the +50 UPS costOvertime the old
    TSV-sourced totalCosts[EUR] column silently dropped)."""
    rows = extract_freight.extract(REAL, "DRT_BASELINE_13052025_married250")
    k = {r["kpi_name"]: r for r in rows}

    prov_rows = efp.extract(REAL, "DRT_BASELINE_13052025_married250")
    real = [r for r in prov_rows if r["provider"] != "all"
            and not r["provider"].startswith(("type:", "vtype:"))]
    expected_dist = sum(r["value"] for r in real if r["kpi_name"] == "cost_dist")
    expected_total = sum(r["value"] for r in real if r["kpi_name"] == "cost_total")

    assert k["freight_var_costs_dist"]["value"] == pytest.approx(expected_dist)
    assert k["freight_total_costs"]["value"] == pytest.approx(expected_total)
    assert k["freight_var_costs_dist"]["value"] == pytest.approx(2423.49, abs=0.01)
    assert k["freight_total_costs"]["value"] == pytest.approx(12975.29, abs=0.01)


@pytest.mark.skipif(not REAL.exists(), reason="married250 run not on disk")
def test_full_married250_page_budget(tmp_path):
    """Task 9 usability gate (spec 3.5): the real map-heavy married250 page
    renders with Leaflet + populated map layers and stays within the measured
    budget.

    Measured 2026-07-17: page 6.1 MB, map_data.json 5.5 MB (227 DRT vehicles,
    23146 PU/DO points, 67 LMD tours across 7 providers, 2789 heat points).
    User confirmed fast & responsive in-browser -> per the confirmed
    "usability, not bytes" decision the MEASURED size wins; 6.1 MB rounds up to
    a 7 MB asserted ceiling. (The map-FREE page keeps its own tight 2 MB guard
    in test_render.py -- that assert is unchanged.)

    Re-measured 2026-11-26 after audit RND-02 (map polylines: Douglas-Peucker
    5 m instead of drop_collinear, commit 64cae30): page 8.48 MB, map_data.json
    7.83 MB (drt.vehicles 5.58 -> 7.27 MB). User confirmed the page still runs
    smoothly -> ceiling raised to 9 MB.
    """
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
    import build_kpis  # noqa: E402
    out = build_kpis.build(REAL, out_dir=tmp_path)
    html = (out / "kpi_dashboard.html").read_text(encoding="utf-8")
    # maps actually rendered (not the --no-events / map-free path)
    assert "Leaflet 1.9.4" in html
    assert 'id="map_drt_m0"' in html and 'id="map_lmd_m0"' in html
    assert (out / "map_data.json").exists()
    # the locked budget: smooth at 8.48 MB measured (2026-11-26) -> 9 MB ceiling
    assert len(html.encode("utf-8")) < 9_000_000
