# -*- coding: utf-8 -*-
"""Freight KPI rows from MATSim CarriersAnalysis TSVs + carrier attributes.
Carrier attribute names are verbatim from LmdCarrierBuilder (numberOfParcels,
missedParcels) and the unassigned-jobs tracking (unassignedParcels/-Jobs)."""
import gzip
import xml.etree.ElementTree as ET
from pathlib import Path

import pandas as pd

import parcel_counts
from common import row
from parse_checks import MissingColumnError


def _carrier_attrs(carriers_xml_gz):
    out = {}
    with gzip.open(carriers_xml_gz, "rb") as f:
        for _, el in ET.iterparse(f):
            if el.tag.endswith("carrier"):
                attrs = {a.get("name"): (a.text or "").strip()
                         for a in el.iter() if a.tag.endswith("attribute")}
                out[el.get("id")] = attrs
                el.clear()
    return out


def _int_attr(attrs, name):
    v = attrs.get(name)
    try:
        return int(float(v))
    except (TypeError, ValueError):
        return 0


def _provider_cost_totals(run_dir, prefix, pf):
    """Sum the real (non-'all', non-'type:'/'vtype:') per-provider
    cost_dist/cost_total rows from extract_freight_provider, which computes
    them off the carrier-attribute cost basis (costDistance/costTime/
    costOvertime + vehicle-type fixed cost, with the low-util ratio
    re-allocation) -- the SAME basis the legacy DashboardGenerator.java uses.
    Returns (var_costs_dist, total_costs) or None if the carrier XML /
    provider parse is unavailable (graceful degradation -- the caller falls
    back to the TSV-sourced columns rather than aborting the build)."""
    try:
        import extract_freight_provider as efp
        if pf is None:
            pf = efp.parse_run(run_dir, prefix)
        # quiet: build_kpis' provider block calls extract once more and prints the sums there
        prov_rows = efp.extract(run_dir, prefix, pf=pf, quiet=True)
    except MissingColumnError:  # a broken input aborts, it is not an absent source
        raise
    except Exception as e:
        print("[freight] provider cost basis unavailable, "
              "falling back to TSV-sourced costs: " + str(e))  # ASCII only
        return None

    real = [r for r in prov_rows if r["provider"] != "all"
            and not r["provider"].startswith(("type:", "vtype:"))]
    var_costs_dist = sum(r["value"] for r in real if r["kpi_name"] == "cost_dist")
    total_costs = sum(r["value"] for r in real if r["kpi_name"] == "cost_total")
    return var_costs_dist, total_costs


def extract(run_dir, prefix, pf=None, streams=None):
    """`streams`: the events_cache.CacheStreams build_kpis holds (None resolves
    them in parcel_counts)."""
    run_dir = Path(run_dir)
    rows = []

    fr = run_dir / "analysis" / "freight"
    td = pd.read_csv(fr / "TimeDistance_perCarrier.tsv", sep="\t")
    km = float(td["travelDistances[km]"].sum())

    # freight_var_costs_dist/freight_total_costs: re-sourced (v2 Plan D
    # Task 10 #3) from the carrier-attribute cost basis so the aggregate
    # equals the sum of the per-provider parts AND matches the legacy
    # dashboard. MATSim's own TSV varCostsDist[EUR]/totalCosts[EUR] columns
    # are NOT used for these two rows any more: varCostsDist[EUR] is
    # accumulated on LinkEnterEvent only (structurally missing each tour's
    # first link) and totalCosts[EUR] drops the costOvertime component
    # entirely. Falls back to the TSV columns if the carrier XML / provider
    # parse is unavailable for any reason (graceful degradation).
    var_costs_dist = float(td["varCostsDist[EUR]"].sum())
    total_costs = float(td["totalCosts[EUR]"].sum())
    cost_source = "TimeDistance_perCarrier"
    provider_totals = _provider_cost_totals(run_dir, prefix, pf)
    if provider_totals is not None:
        var_costs_dist, total_costs = provider_totals
        cost_source = "carrier attributes (sum of per-provider cost_dist/cost_total, re-allocated)"

    rows += [
        row("freight", "carriers", len(td), "carriers", "TimeDistance_perCarrier"),
        row("freight", "freight_tours", int(td["nuOfTours"].sum()), "tours", "TimeDistance_perCarrier"),
        row("freight", "freight_vehicle_km", km, "km", "TimeDistance_perCarrier"),
        row("freight", "freight_tour_hours",
            float(td["tourDurations[h]"].sum()), "h", "TimeDistance_perCarrier"),
        row("economic", "freight_fixed_costs",
            float(td["fixedCosts[EUR]"].sum()), "EUR", "TimeDistance_perCarrier"),
        row("economic", "freight_var_costs_dist", var_costs_dist, "EUR", cost_source),
        row("economic", "freight_var_costs_time",
            float(td["varCostsTime[EUR]"].sum()), "EUR", "TimeDistance_perCarrier"),
        row("economic", "freight_total_costs", total_costs, "EUR", cost_source),
    ]

    # Load_perVehicle.tsv is only populated by MATSim's CarrierLoadAnalysis for
    # SHIPMENT pickup/delivery events (CarrierShipmentPickupStartEvent /
    # CarrierShipmentDeliveryStartEvent). HAGRID's LMD/DRT-freight carriers are
    # modelled as SERVICES (Carriers_stats.tsv shows nuOfShipments_input == 0,
    # nuOfServices_input > 0 for every real run), so on real runs this file is
    # always header-only (0 data rows) -- fall back to the per-vehicle tour
    # table, which is populated regardless of service/shipment modelling.
    lv = pd.read_csv(fr / "Load_perVehicle.tsv", sep="\t")
    parcels_handled_lv = None
    if len(lv):
        rows += [
            row("freight", "freight_vehicles", len(lv), "vehicles", "Load_perVehicle"),
            row("freight", "avg_max_load",
                float(lv["maxLoadPercentage"].mean()) / 100.0, "share", "Load_perVehicle"),
        ]
        parcels_handled_lv = int(lv["handledDemand"].sum())
    else:
        tv_f = fr / "TimeDistance_perVehicle.tsv"
        if tv_f.exists():
            tv = pd.read_csv(tv_f, sep="\t")
            rows.append(row("freight", "freight_vehicles", int(tv["vehicleId"].nunique()),
                            "vehicles", "TimeDistance_perVehicle"))

    attrs = _carrier_attrs(run_dir / (prefix + ".output_carriers.xml.gz"))
    total = sum(_int_attr(a, "numberOfParcels") for a in attrs.values())
    missed = sum(_int_attr(a, "missedParcels") for a in attrs.values())
    unassigned = sum(_int_attr(a, "unassignedParcels") for a in attrs.values())
    # Zustellquoten-Konvention (Entscheidung 2026-08-10, METHODS-LOG 2.21):
    # `delivery_rate` ist die ARMÜBERGREIFEND vergleichbare, OPERATIVE Quote
    # -- zugestellt / Nachfrage, das Not-at-home-Overlay wird NICHT abgezogen.
    # Grund: das Overlay existiert nur in diesem Arm (LmdCarrierBuilder setzt es,
    # 1c und 1d melden roh) und es ist im POC kosmetisch, weil weder Rücktransport
    # noch Packstation-Zustellung simuliert werden. Unter demselben KPI-Namen las
    # der Vergleich damit netto (Baseline 93,6 %) gegen brutto (1c 93,7 %, 1d 97,9 %)
    # und kehrte das Vorzeichen der Kernaussage um: operativ liegt dieser Arm bei
    # ~100 %, weil jsprit bei FleetSize.INFINITE immer ein Fahrzeug nachlegen kann.
    # Der Netto-Wert geht nicht verloren, er wandert in delivery_rate_net_overlay.
    #
    # NACHTRAG 2026-09-10: der Netto-Rest ist gestrichen. parcels_handled und
    # parcels_per_vehicle_km stehen jetzt ebenfalls BRUTTO, auf derselben Basis wie
    # delivery_rate. Begründung am Code, nicht an der Konvention: LmdCarrierBuilder
    # legt jeden Stopp mit voller capacityDemand als jsprit-Service an und würfelt
    # "missed" ERST DANACH, ohne den Service zu kürzen oder zu entfernen. Die Flotte
    # plant und fährt also jedes Paket; das Overlay ist ein Etikett, kein
    # Transportvorgang. Eine physische Kennzahl (Pakete je Fahrzeug-km) und ein
    # Kostennenner dürfen nicht auf einer Menge stehen, die nie gefahren wurde.
    # Praktische Folge: die Baseline verglich sich mit 5.665 Paketen gegen 1c mit
    # 6.037 -- zwei Drittel des scheinbaren Servicevorsprungs von 1c waren Artefakt.
    # Bewusst NICHT gestrichen: parcels_missed und delivery_rate_net_overlay bleiben
    # als Modellausgabe stehen, sie sind nur keine Basis mehr.
    # ÄNDERT die €-Kennzahl: freight_cost_per_parcel sinkt um den Overlay-Anteil
    # (Baseline 1,719 -> 1,609 EUR/Paket, -6,4 %). Das ist gewollt -- der alte Wert
    # verteilte die Kosten aller gefahrenen Pakete auf einen Teil davon.
    delivered_net = total - missed - unassigned
    delivered_operational = total - unassigned
    rows += [
        row("freight", "parcels_handled",
            parcels_handled_lv if parcels_handled_lv is not None else delivered_operational,
            "parcels", "Load_perVehicle" if parcels_handled_lv is not None
            else "carrier attributes (fallback: Load_perVehicle empty for service-based carriers)"),
        row("freight", "parcels_total", total, "parcels", "carrier attributes"),
        row("freight", "parcels_missed", missed, "parcels", "carrier attributes"),
        row("freight", "parcels_unassigned", unassigned, "parcels", "carrier attributes"),
        row("freight", "parcels_delivered_operational", delivered_operational, "parcels",
            "carrier attributes (overlay NOT deducted)"),
        row("freight", "delivery_rate_net_overlay",
            (delivered_net / total) if total else 1.0, "share",
            "computed (not-at-home overlay deducted -- NOT comparable across arms)"),
        row("freight", "parcels_per_vehicle_km",
            (delivered_operational / km) if km else 0.0, "parcels/km",
            "computed (gross: overlay NOT deducted)"),
    ]
    # Task A13 (audit EMI-05/KPI-05): delivery_rate, parcels_delivered and parcels_late come
    # from parcel_counts, ONE definition in all three arms -- delivered = services that
    # actually STARTED (CarrierServiceStartEvent), on time = started by 21:00, rate = on time
    # / offered. The carrier-attribute counts above stay jsprit's PLAN:
    # parcels_delivered_operational means "planned onto a tour", not an observed delivery.
    rows += parcel_counts.kpi_rows(
        parcel_counts.parcel_counts(run_dir, prefix, "baseline", streams=streams),
        "baseline (carriers XML + Freight service starts events)")
    rows += _retimer_rows(run_dir, prefix)
    return rows


#: Carrier attribute LmdTourRetimer.REPAIRS_ATTRIBUTE (lausitz-v2 C6, 5b1171a): tours the
#: retimer moved to a new departure after the re-route check; written only when > 0.
RETIMER_REPAIRS_ATTRIBUTE = "retimerRepairs"


def _retimer_rows(run_dir, prefix):
    """`retimer_repairs` = sum of the carrier attribute over the routed carriers XML
    (absent attribute = 0; C6 ruling c3). The preprocessing file
    hagrid-output/<run>/carriers/<run>_lmd_carriers_routed.xml first (what the retimer wrote,
    also on a jsprit-cache hit), MATSim's output_carriers.xml.gz as the fallback (same
    carriers, same attributes). Neither readable -> meta/retimer_repairs_unavailable, never
    a 0. Runs routed before 5b1171a had no repair check: their 0 means "not checked"."""
    import carriers_parse
    import run_paths
    candidates = [
        (run_paths.hagrid_output_dir(run_dir, prefix) / "carriers"
         / (prefix + "_lmd_carriers_routed.xml")),
        Path(run_dir) / (prefix + ".output_carriers.xml.gz"),
    ]
    misses = []
    for cand in candidates:
        if not cand.exists():
            misses.append(cand.name + " missing")
            continue
        try:
            carriers = carriers_parse.parse_carriers(cand)
        except MissingColumnError:  # a broken input aborts, it is not an absent source
            raise
        except Exception as e:  # noqa: BLE001 - degrade, never abort the build
            misses.append(cand.name + " (" + type(e).__name__ + ")")
            continue
        total = sum(carriers_parse.attr_int(c.attrs, RETIMER_REPAIRS_ATTRIBUTE) for c in carriers)
        src = ("carrier attribute " + RETIMER_REPAIRS_ATTRIBUTE + " summed over " + cand.name
               + " (absent = 0): shifted LMD tours the retimer moved to a new departure after "
               "the re-route check")
        checked, why = _retimer_check_present(run_dir)
        if checked is False:
            # review M4: no repair check existed -> n/a, never a measured-looking 0
            return [row("freight", "retimer_repairs", float("nan"), "tours",
                        "n/a: routed before the repair check (lausitz-v2 C6, "
                        + RETIMER_CHECK_COMMIT + "): " + why)]
        if checked is None:
            src += ("; 0 = keine Reparatur oder vor C6 geroutet (" + why
                    + ": cannot tell whether the run had the C6 repair check)")
        return [row("freight", "retimer_repairs", total, "tours", src)]
    return [row("meta", "retimer_repairs_unavailable", 1, "flag",
                "no readable routed carriers XML: " + "; ".join(misses))]


#: The commit that introduced the retimer's re-route check and the attribute (Task C6).
RETIMER_CHECK_COMMIT = "5b1171a"


def _retimer_check_present(run_dir):
    """(True | False | None, reason): does the run's code contain the C6 repair check?
    Decided from run_metadata `code_commit` with `git merge-base --is-ancestor` in the
    repository this module lives in. None when the metadata has no commit ("unknown", older
    writers) or git cannot answer (no git, commit not in the local history)."""
    import re
    import subprocess
    from run_meta import read_metadata_json
    try:
        commit = str((read_metadata_json(run_dir) or {}).get("code_commit") or "")
    except Exception:  # noqa: BLE001 - a label must not abort the build
        commit = ""
    if not re.fullmatch(r"[0-9a-f]{7,40}", commit):
        return None, "run_metadata code_commit " + (repr(commit) if commit else "missing")
    try:
        rc = subprocess.run(["git", "merge-base", "--is-ancestor", RETIMER_CHECK_COMMIT, commit],
                            cwd=str(Path(__file__).resolve().parent), capture_output=True,
                            timeout=20).returncode
    except Exception as e:  # noqa: BLE001
        return None, "git not usable (" + type(e).__name__ + ")"
    if rc == 0:
        return True, "code_commit " + commit[:10] + " contains " + RETIMER_CHECK_COMMIT
    if rc == 1:
        return False, "code_commit " + commit[:10] + " predates " + RETIMER_CHECK_COMMIT
    return None, "code_commit " + commit[:10] + " unknown to the local git history"
