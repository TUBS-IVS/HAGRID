# -*- coding: utf-8 -*-
"""Zustellquoten-Konvention ueber die drei Arme (Entscheidung 2026-08-10, METHODS-LOG 2.21).

Vorher trug jeder Arm eine eigene Quote auf einer eigenen Basis: Baseline `delivery_rate`
NETTO (Not-at-home-Overlay abgezogen), 1c `delivery_rate_total` BRUTTO, 1d gar keine --
und der Provider-Block der Baseline denselben Netto-Fehler wie die Headline. Unter aehnlich
klingenden Namen las der Drei-Arm-Vergleich damit netto gegen brutto und kehrte das
Vorzeichen der Kernaussage um (Baseline 93,6 % gegen 1c 93,7 % statt ~100 % gegen 93,7 %).

Diese Datei pinnt die Konvention selbst, nicht die Einzelwerte: EIN Name `delivery_rate`,
kpi_group "freight", Overlay NICHT abgezogen. Der Netto-Wert der Baseline bleibt als
`delivery_rate_net_overlay` erhalten, damit nichts verloren geht.

Seit Task A13 (2026-11-18, audit EMI-05/KPI-05) ist die Basis in allen drei Armen
`parcel_counts`: fristgerecht zugestellt (Stoppbeginn <= 21:00, aus Events) / angeboten.
Ohne Events gibt es keine Quote -- nie eine auf dem jsprit-Plan oder einem Handlerzaehler.
"""
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import shutil

import events_cache
import extract_freight_provider as efp
import extract_modular
import extract_shareduse as es
from extract_freight import extract as extract_freight
from test_parcel_counts import (_carriers_xml, _mod_stop, _provenance,  # noqa: E402
                                _service_start, _streams, _su_events, _write)

FIX_BASELINE = Path(__file__).parent / "fixtures" / "drtrun"        # total 500 / missed 10 / unass. 5
FIX_LMD = Path(__file__).parent / "fixtures" / "mini_lmd"
FIX_SHAREDUSE = Path(__file__).parent / "fixtures" / "shareduse"


def _by_name(rows):
    return {r["kpi_name"]: r for r in rows}


# --------------------------------------------------------------------------- Baseline

def test_baseline_has_no_delivery_rate_without_service_events():
    """A13: die Fixture hat keine Events. Frueher stand hier (total - unassigned) / total,
    also jsprits PLAN als Zustellquote; jetzt fehlt die Quote und ein meta-Flag sagt warum."""
    k = _by_name(extract_freight(FIX_BASELINE, "DRT_TEST"))
    assert "delivery_rate" not in k
    assert k["parcels_offered"]["value"] == 500
    assert k["parcel_counts_incomplete"]["kpi_group"] == "meta"


def _baseline_run_with_starts(tmp_path, started):
    """The drtrun fixture with a carrier `c1` of 125 four-parcel services (500 offered,
    all planned) of which the first `started` start at 10:00."""
    d = tmp_path / "drtrun"
    shutil.copytree(FIX_BASELINE, d)
    services = {"s%d" % i: 4 for i in range(125)}
    _carriers_xml(d, "DRT_TEST", services, list(services), number_of_parcels=500)
    svc = _write(d / ("DRT_TEST" + events_cache.FREIGHT_SERVICE_SUFFIX),
                 [_service_start(36000, "s%d" % i, 4) for i in range(started)])
    return d, _streams(freight_service=svc)


def test_baseline_rate_is_started_services_over_demand_not_the_plan(tmp_path):
    """Alle 500 Pakete sind eingeplant (jsprit), 100 Services starten: die Quote ist
    400/500, nicht der Plan (500/500)."""
    d, streams = _baseline_run_with_starts(tmp_path, 100)
    k = _by_name(extract_freight(d, "DRT_TEST", streams=streams))
    assert k["delivery_rate"]["value"] == pytest.approx(400 / 500)
    assert k["delivery_rate"]["kpi_group"] == "freight"
    assert k["parcels_delivered"]["value"] == 400
    assert k["parcels_assigned"]["value"] == 500


def test_baseline_keeps_the_net_value_under_its_own_name():
    k = _by_name(extract_freight(FIX_BASELINE, "DRT_TEST"))
    assert k["delivery_rate_net_overlay"]["value"] == pytest.approx((500 - 10 - 5) / 500)
    assert "NOT comparable" in k["delivery_rate_net_overlay"]["source"], \
        "die Netto-Zeile muss im source-Feld sagen, dass sie nicht armuebergreifend lesbar ist"
    assert k["parcels_delivered_operational"]["value"] == 500 - 5


def test_load_per_vehicle_path_is_untouched_by_the_overlay_decision():
    """Diese Fixture hat ein befuelltes Load_perVehicle.tsv, also greift MATSims eigene
    handledDemand-Buchfuehrung -- die kannte das Overlay noch nie. Der Brutto-Wechsel von
    2026-09-10 betrifft ausschliesslich den carrier-attribute-Fallback, und genau den
    nimmt jeder reale Lauf (service-basierte Carrier => Load_perVehicle header-only)."""
    k = _by_name(extract_freight(FIX_BASELINE, "DRT_TEST"))
    assert k["parcels_handled"]["value"] == 410
    assert k["parcels_handled"]["source"] == "Load_perVehicle"


# --------------------------------------------------------------------------- Provider

def test_provider_rates_follow_the_same_convention_as_the_headline():
    """Geschwister-Defekt: eine Provider-Tabelle, deren Quoten auf einer anderen Basis
    stehen als die Headline, widerspricht ihr sichtbar."""
    rows = [r for r in efp.extract(FIX_LMD, "MINI")]
    per_provider = {}
    for r in rows:
        per_provider.setdefault(r["provider"], {})[r["kpi_name"]] = r["value"]

    checked = 0
    for prov, k in per_provider.items():
        if "assignment_rate_plan" not in k:
            continue
        total = k["parcels_total"]
        assert k["assignment_rate_plan"] == pytest.approx(
            ((total - k["parcels_unassigned"]) / total) if total else 1.0), prov
        assert k["delivery_rate_net_overlay"] == pytest.approx(
            ((total - k["parcels_missed"] - k["parcels_unassigned"]) / total)
            if total else 1.0), prov
        assert k["assignment_rate_plan"] >= k["delivery_rate_net_overlay"], prov
        checked += 1
    assert checked, "die Fixture muss mindestens einen Provider mit Quoten liefern"


def test_kpis_provider_csv_carries_no_delivery_rate(tmp_path):
    """A13 fix round 1 (EMI-05): `delivery_rate` means on time at stop start / offered
    (parcel_counts). The per-provider share of jsprit-PLANNED parcels is a different
    quantity and must not appear under that name in kpis_provider.csv."""
    import csv
    from run_meta import parse_legacy_dir_name
    rows = efp.extract(FIX_LMD, "MINI")
    out = tmp_path / "kpis_provider.csv"
    efp.write(rows, parse_legacy_dir_name("LMD_BASELINE_13052025_x_iter0_jsprit1"), out)
    with open(out, encoding="utf-8") as f:
        names = {r["kpi_name"] for r in csv.DictReader(f, delimiter=";")}
    assert "delivery_rate" not in names
    assert "assignment_rate_plan" in names
    src = next(r["source"] for r in rows if r["kpi_name"] == "assignment_rate_plan")
    assert "not a delivery rate" in src
    # fix round 2: same rule for the cost -- per PLANNED parcel here, so not under the
    # economics name cost_per_parcel (per delivered parcel)
    assert "cost_per_parcel" not in names
    assert "cost_per_parcel_planned" in names
    src = next(r["source"] for r in rows if r["kpi_name"] == "cost_per_parcel_planned")
    assert "jsprit plan basis, not per delivered parcel" in src


def test_provider_physical_and_cost_bases_are_gross():
    """Nachtrag 2026-09-10. Der Provider-Block trug die Quoten seit 2026-08-10 brutto,
    liess aber parcels_per_km und cost_per_parcel weiter auf der Netto-Basis stehen --
    dieselbe gemischte Basis wie in der Headline. Beide sind PHYSISCHE bzw. auf physische
    Leistung bezogene Groessen: die Fahrzeuge fahren jedes Paket, das Overlay entfernt
    keinen einzigen jsprit-Job. Der Nenner ist deshalb parcels_total - parcels_unassigned,
    genau wie bei delivery_rate."""
    rows = efp.extract(FIX_LMD, "MINI")
    per_provider = {}
    for r in rows:
        per_provider.setdefault(r["provider"], {})[r["kpi_name"]] = r["value"]

    checked = 0
    for prov, k in per_provider.items():
        if "parcels_per_km" not in k or not k.get("km"):
            continue
        gross = k["parcels_total"] - k["parcels_unassigned"]
        net = k["parcels_total"] - k["parcels_missed"]
        assert k["parcels_per_km"] == pytest.approx(gross / k["km"]), prov
        if net != gross:   # nur wo das Overlay ueberhaupt greift, diskriminiert der Test
            assert k["parcels_per_km"] != pytest.approx(net / k["km"]), prov
            assert k["cost_per_parcel_planned"] != pytest.approx(
                k["cost_total"] / max(1, net)), prov
            checked += 1
        assert k["cost_per_parcel_planned"] == pytest.approx(
            k["cost_total"] / max(1, gross)), prov
    assert checked, "die Fixture muss mindestens einen Provider mit missed > 0 liefern"


# --------------------------------------------------------------------------- 1d Modular

def _modular_stats(tmp_path, prefix, **overrides):
    values = {
        "tours_planned": 10, "tours_expired_pending": 2, "tours_dispatched": 7,
        "tours_completed": 6, "tours_dispatched_incomplete": 1, "tours_pending_eod": 1,
        "parcels_planned": 500, "parcels_expired_pending": 80, "parcels_dispatched": 400,
        "parcels_served": 350, "parcels_dispatched_unserved": 50, "parcels_pending_eod": 20,
        "delta_parcels": 150, "swaps_completed": 13, "retooling_hours": 1.5,
        "deadhead_km_planned": 42.5, "service_km_planned": 120.0,
        "freight_vehicle_hours": 33.0, "tours_completed_late": 0, "parcels_served_late": 0,
        "tours_rejected_at_splice": 0,
        # Task-1-Block: parcels_demand == parcels_planned + parcels_unassigned_jsprit
        "parcels_demand": 530, "parcels_unassigned_jsprit": 30,
        "parcels_missed_overlay": 90, "max_parcels_per_tour": 99, "peak_concurrent_swaps": 3,
    }
    values.update(overrides)
    for drop in [k for k, v in values.items() if v is None]:
        del values[drop]
    path = tmp_path / (prefix + ".modular_tour_stats.csv")
    path.write_text("metric;value\n"
                    + "".join("%s;%s\n" % (k, v) for k, v in values.items()), encoding="utf-8")
    return path


def _modular_events(tmp_path, prefix, served=350):
    """STOP_SERVED events for `served` parcels, every stop starting at 10:00."""
    lines, left, i = [], served, 0
    while left:
        n = min(50, left)
        lines += _mod_stop("drt_%d" % i, (36000.0, 36120.0), n, tour="t%d" % i)
        left -= n
        i += 1
    return _streams(drt=_write(tmp_path / (prefix + events_cache.DRT_SUFFIX), lines))


def test_modular_emits_a_delivery_rate_at_all(tmp_path):
    _modular_stats(tmp_path, "MOD")
    k = _by_name(extract_modular.extract(tmp_path, "MOD", streams=_modular_events(tmp_path, "MOD")))
    assert "delivery_rate" in k, "1d trug vorher gar keine Quote, nur delta_share_*"
    assert k["delivery_rate"]["kpi_group"] == "freight"


def test_modular_rate_denominator_is_demand_not_planned(tmp_path):
    """jsprit-unzugeordnete Pakete sind ein echter Zustellausfall und gehoeren in den
    Nenner. 350/530, nicht 350/500 -- diskriminierend, die beiden liegen 6 pp auseinander."""
    _modular_stats(tmp_path, "MOD")
    k = _by_name(extract_modular.extract(tmp_path, "MOD", streams=_modular_events(tmp_path, "MOD")))
    assert k["delivery_rate"]["value"] == pytest.approx(350 / 530)
    assert k["delivery_rate"]["value"] != pytest.approx(350 / 500)


def test_modular_rate_does_not_deduct_the_overlay(tmp_path):
    """parcels_served ist hier schon brutto -- parcels_missed_overlay wird ausgewiesen,
    aber nirgends subtrahiert. Ein Overlay-Abzug wuerde 260/530 ergeben."""
    _modular_stats(tmp_path, "MOD")
    k = _by_name(extract_modular.extract(tmp_path, "MOD", streams=_modular_events(tmp_path, "MOD")))
    assert k["delivery_rate"]["value"] != pytest.approx((350 - 90) / 530)


def test_modular_legacy_csv_without_demand_has_no_rate(tmp_path):
    """Alte CSVs ohne den Task-1-Block haben kein parcels_demand. Seit A13 kein stiller
    Rueckfall auf parcels_planned (dann stuende die Quote auf einer anderen Basis als in
    den anderen Armen): die Quote fehlt, meta sagt warum, kein KeyError."""
    _modular_stats(tmp_path, "OLD", parcels_demand=None, parcels_unassigned_jsprit=None,
                   parcels_missed_overlay=None, max_parcels_per_tour=None,
                   peak_concurrent_swaps=None)
    k = _by_name(extract_modular.extract(tmp_path, "OLD", streams=_modular_events(tmp_path, "OLD")))
    assert "delivery_rate" not in k
    assert k["parcels_delivered"]["value"] == 350
    assert "parcels_demand" in k["parcel_counts_incomplete"]["source"]


# --------------------------------------------------------------------------- 1c Shared-Use

def _shareduse_run(tmp_path, prefix="SHAREDUSE_TEST"):
    d = tmp_path / "su"
    shutil.copytree(FIX_SHAREDUSE, d)
    _provenance(d, prefix, 10)
    drt = _write(d / (prefix + events_cache.DRT_SUFFIX),
                 _su_events("parcel_a_1", 3, 30000)
                 + _su_events("parcel_a_2", 4, 30000, req="drt_2"))
    return d, _streams(drt=drt)


def test_shareduse_emits_the_shared_name_alongside_its_own(tmp_path):
    d, streams = _shareduse_run(tmp_path)
    k = _by_name(es.extract(d, "SHAREDUSE_TEST", streams=streams))
    assert k["delivery_rate"]["kpi_group"] == "freight"
    assert k["delivery_rate"]["value"] == pytest.approx(7 / 10)
    assert k["delivery_rate_total"]["kpi_group"] == "channel", \
        "die alte Handler-Zeile bleibt stehen, ist aber nicht dieselbe Kennzahl"


def test_shareduse_without_events_has_no_rate_from_the_handler(tmp_path):
    """Frueher: delivery_rate = parcels_delivered / parcels_injected aus der Handler-CSV.
    A13: ohne Events keine Quote -- nie eine Handlerzahl unter dem gemeinsamen Namen."""
    path = tmp_path / "LEG.shareduse_channel_stats.csv"
    path.write_text("metric;value\nparcels_injected;1000\nparcels_delivered;900\n",
                    encoding="utf-8")
    k = _by_name(es.extract(tmp_path, "LEG"))
    assert "delivery_rate" not in k
    assert k["parcels_drt_borne"]["value"] == 900


# --------------------------------------------------------------------------- Invariante

def test_all_three_arms_agree_on_name_group_and_unit(tmp_path):
    """Der eigentliche Punkt der Konvention: ein Vergleich darf EINEN Namen aufloesen."""
    _modular_stats(tmp_path, "MOD")
    b_dir, b_streams = _baseline_run_with_starts(tmp_path, 10)
    s_dir, s_streams = _shareduse_run(tmp_path)
    per_arm = {
        "baseline": _by_name(extract_freight(b_dir, "DRT_TEST", streams=b_streams)),
        "shareduse": _by_name(es.extract(s_dir, "SHAREDUSE_TEST", streams=s_streams)),
        "modular": _by_name(extract_modular.extract(tmp_path, "MOD",
                                                    streams=_modular_events(tmp_path, "MOD"))),
    }
    for arm, k in per_arm.items():
        assert "delivery_rate" in k, arm
        assert k["delivery_rate"]["kpi_group"] == "freight", arm
        assert k["delivery_rate"]["unit"] == "share", arm
        assert 0.0 <= k["delivery_rate"]["value"] <= 1.0, arm
