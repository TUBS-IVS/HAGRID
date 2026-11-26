# -*- coding: utf-8 -*-
# analysis/lausitz/kpi/extract_emissions.py
"""Emission KPI rows (kpi_group="environment") for the Lausitz runs.

Tier-3 method: per freight TOUR / per DRT VEHICLE, evaluate the EMEP/EEA
speed curves at the entity's mean travelling speed (distance / driving
time, service dwell excluded -- engine-off assumption at stops), multiply
by its km. Both powertrain arms (diesel primary + BEV variant) are always
computed from the same runs -- electrification is a factor swap, no re-run.

Fleet mapping (Rev. B, 2026-07-31): all vehicles are LCV (N1) Euro 7; only
the SEGMENT varies, because that is where EMEP/EEA carries the vehicle-mass
effect for light vehicles (no load dimension exists for LCV). See
segment_for_type() and data/README.md. An unmappable type raises rather
than being silently priced as N1-III.
"""
import csv
import gzip
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

import pandas as pd

import emissions_emep as em
from common import row
from parse_checks import MissingColumnError

# drt_service_time lives in analysis/lausitz/drt-headline (not a package): put that folder on
# sys.path at import time, as before, then import it.
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "drt-headline"))
import drt_service_time  # noqa: E402

# Explicit reference-mass assumption per named van type -> N1 segment.
# The named types are what the LMD carriers use; CarrierVehicleFactory
# additionally creates ct_cep_<cap>_<tpl> at runtime (see CAP_SEGMENT_LIMIT).
SEGMENT_BY_TYPE = {"ct_cep_size_s": "N1-II",     # ~1700 kg reference mass
                   "ct_cep_size_m": "N1-III",    # ~2000 kg
                   "ct_cep_size_l": "N1-III"}    # ~2400 kg
CAP_SEGMENT_LIMIT = 120.0      # parcels; <= -> N1-II, > -> N1-III
DRT_SEGMENT = "N1-III"         # M2 (cap 10) substituted by N1-III, see docs
POWERTRAINS = ("diesel", "bev")

# output keys of emissions_emep.vehicle_emissions
EMIS_KEYS = ("CO", "NOx", "VOC", "PM_EXHAUST", "CH4", "SPN23", "N2O", "CO2",
             "CO2E_TTW", "CO2E_WTW", "ENERGY_MJ", "PM10_TYRE", "PM10_BRAKE",
             "PM10_ROAD", "PM10_NONEXHAUST", "PM10_TOTAL")

#: Fahr-Tasknamen aus drt_service_time._classify -> KPI-Flottenname. Ein
#: Kaltstart wird dem Regime des FOLGENDEN Fahrblocks zugerechnet (Spec E6):
#: nur so bleibt drt_* + freight_modular_* == total_* exakt.
#: RELOCATE (Buckets REBALANCE/HOMING) ist Fahren (Spec KPI-01/EMI-01): es zaehlt
#: zur Fahrzeit, loest nie einen eigenen Kaltstart aus und trennt keinen Fahrblock.
_DRIVE_REGIME = {"DRIVE": "drt", "REBALANCE": "drt", "HOMING": "drt",
                 "FREIGHT_DRIVE": "freight_modular"}
_SOAK_TASK = "STAY"


def cold_starts_by_regime(task_seq, soak_s):
    """Kaltstarts je Regime aus der klassifizierten Task-Folge.

    Zaehlregel: ein Start zu Schichtbeginn (der erste Fahrblock ueberhaupt)
    plus jede STAY-Phase >= soak_s, auf die wieder ein Fahrblock folgt. Eine
    STAY-Phase am Tagesende zaehlt nicht -- sie startet nichts.

    soak_s = 3600 nach EPA (1994): ein Start >= 1 h nach Ende der Vorfahrt
    ist kalt, weil der Katalysator dann abgekuehlt ist. Zitiert ueber
    Reiter & Kockelman 2016 -- belegt, nicht gesetzt.

    Nur STAY bricht einen Fahrblock: ein STOP ist ein Bedienhalt, in dem der
    Motor nach unserer Systemgrenze zwar aus ist, der Katalysator aber nicht
    auskuehlt.
    """
    counts = {"drt": 0, "freight_modular": 0}
    armed = True                       # Schichtbeginn zaehlt als kalt
    for (t0, t1, bucket) in task_seq:
        if bucket == _SOAK_TASK:
            if (t1 - t0) >= soak_s:
                armed = True
            continue
        regime = _DRIVE_REGIME.get(bucket)
        if regime is None:
            continue                   # STOP / RETOOLING brechen nichts
        if armed:
            counts[regime] += 1
            armed = False
    return counts


def _soak_seconds(fac):
    """Kaltstart-Schwelle in Sekunden aus dem Supplement (dort in Minuten).

    Single-Source-Helper: drt_arm und extract() brauchten vorher beide
    unabhaengig `fac["sup"]["coldstart_soak_min"] * 60.0` -- eine spaetere
    Aenderung an nur einer der beiden Stellen haette die drt- und die
    freight_modular-Schwelle stillschweigend auseinanderlaufen lassen.
    """
    return fac["sup"]["coldstart_soak_min"] * 60.0


def segment_for_type(type_id, capacity=None):
    """N1 segment for a carrier vehicleTypeId.

    Named types resolve from SEGMENT_BY_TYPE. Runtime-generated sweep types
    (ct_cep_<cap>_<tpl>, CarrierVehicleFactory.java:204-210) resolve from
    `capacity` against CAP_SEGMENT_LIMIT -- the boundary sits between the
    two named capacities 100 (N1-II) and 165 (N1-III).

    Raises ValueError when neither applies: a new vehicle type must fail
    loudly, not inherit N1-III by accident.
    """
    tid = str(type_id)
    if tid in SEGMENT_BY_TYPE:
        return SEGMENT_BY_TYPE[tid]
    if capacity is not None and tid.startswith("ct_cep_"):
        return "N1-II" if float(capacity) <= CAP_SEGMENT_LIMIT else "N1-III"
    raise ValueError("no N1 segment mapping for vehicle type '" + tid
                     + "' (capacity=" + str(capacity) + "); extend "
                     "SEGMENT_BY_TYPE in extract_emissions.py")


def _zero_totals():
    return {pt: {k: 0.0 for k in EMIS_KEYS} for pt in POWERTRAINS}


def _add_entity(totals, detail, fleet, entity, vtype, segment, km, v_kmh, fac,
                n_cold=0):
    for pt in POWERTRAINS:
        out = em.vehicle_emissions(km, v_kmh, pt, segment, fac)
        cold = em.cold_start_extra(n_cold, km, v_kmh, pt, segment, fac)
        for k in EMIS_KEYS:
            out[k] += cold[k]          # Spec E1: eingerechnet, nicht daneben
            totals[pt][k] += out[k]
        d = {"fleet": fleet, "entity": entity, "vehicle_type": vtype,
             "segment": segment, "km": km, "v_kmh": v_kmh, "powertrain": pt,
             "n_cold": n_cold}
        d.update({k: out[k] for k in EMIS_KEYS})
        d.update({"cold_" + k: cold[k] for k in EMIS_KEYS})
        detail.append(d)


def _capacities(run_dir):
    """{typeId: capacity} from the run's carrier vehicle types, for the
    capacity rule on generated sweep types. Empty dict if unavailable --
    the named types resolve without it."""
    try:
        import carriers_parse
    except ImportError:
        return {}
    for name in ("*output_carriersVehicleTypes.xml.gz",
                 "*carriersVehicleTypes.xml*"):
        for p in Path(run_dir).glob(name):
            try:
                vt = carriers_parse.parse_vehicle_types(p)
                return {k: v.capacity for k, v in vt.items()}
            except MissingColumnError:  # a broken input aborts, it is not an absent source
                raise
            except Exception as e:
                print("[emissions] vehicle types unreadable: " + str(e))
    return {}


def freight_arm(run_dir, fac):
    """Per-tour emissions from the CarriersAnalysis TSV (conventional LMD
    arm). Returns (totals, detail) or None if the TSV is absent -- that is
    the normal case for pax-only runs AND for the modular/shared-use arms,
    which are handled by modular_freight_arm()."""
    tsv = Path(run_dir) / "analysis" / "freight" / "TimeDistance_perVehicle.tsv"
    if not tsv.exists():
        return None
    td = pd.read_csv(tsv, sep="\t")
    caps = _capacities(run_dir)
    totals, detail = _zero_totals(), []
    for _, r in td.iterrows():
        vtype = str(r["vehicleTypeId"])
        km = float(r["travelDistance[km]"])
        tt_h = float(r["travelTime[s]"]) / 3600.0
        if km <= 0 or tt_h <= 0:
            continue
        segment = segment_for_type(vtype, caps.get(vtype))   # raises if unknown
        # Spec E5: die TSV hat keine Task-Sequenz -- ein mitten in der Tour
        # liegender Kaltstart ist aus dieser Quelle unsichtbar. 1 je Tour ist
        # daher eine dokumentierte Untergrenze, kein gemessener Wert.
        _add_entity(totals, detail, "freight", str(r["vehicleId"]), vtype,
                    segment, km, km / tt_h, fac, n_cold=1)
    return totals, detail


# ---------------------------------------------------------------- 5b: 1d arm

RE_TASK_TYPE = re.compile(r'taskType="([^"]+)"')
RE_DVRP_VEH = re.compile(r'dvrpVehicle="([^"]+)"')
RE_EV_TYPE = re.compile(r'type="([^"]+)"')
RE_EV_TIME = re.compile(r'\btime="([^"]+)"')

MODULAR_FREIGHT_DRIVE = "MODULAR_FREIGHT_DRIVE"


def load_link_lengths(network_gz, used_links):
    """{link_id: length_m} from the MATSim network's own `length` attribute,
    restricted to `used_links`.

    Deliberately NOT geometry.load_link_geometry's length_m: that one is the
    Euclidean node-to-node distance and runs ~3 % short, because a link's
    modelled length follows the road, not the straight line. Emissions are
    km x factor, so the systematic shortfall would propagate directly."""
    used = set(used_links)
    out = {}
    with gzip.open(network_gz, "rt", encoding="utf-8") as f:
        for _, el in ET.iterparse(f, events=("end",)):
            if el.tag == "link":
                lid = el.get("id")
                if lid in used:
                    out[lid] = float(el.get("length"))
                el.clear()
    return out


def freight_windows(drt_cache):
    """{vehicle_id: [(t_start, t_end), ...]} for MODULAR_FREIGHT_DRIVE tasks.

    Parsed from the DRT events cache, NOT the freight cache: in the modular
    arm the freight rides in DRT vehicles, so `*.freight_events_filtered.txt`
    is empty (0 bytes in all 1d runs checked 2026-07-31) while the DVRP task
    events sit in the drt cache -- dvrpVehicle="drt_..." passes the "drt_"
    filter. Event types are dvrpTaskStarted / dvrpTaskEnded (verified against
    m1d050).

    Plain DRIVE/STOP tasks are pax operation and are ignored; only the
    MODULAR_FREIGHT_* task type marks freight (Modular.java:38).
    """
    open_at = {}
    windows = {}
    with open(drt_cache, "r", encoding="utf-8") as f:
        for line in f:
            mtt = RE_TASK_TYPE.search(line)
            if not mtt or mtt.group(1) != MODULAR_FREIGHT_DRIVE:
                continue
            met, mv, mtm = (RE_EV_TYPE.search(line), RE_DVRP_VEH.search(line),
                            RE_EV_TIME.search(line))
            if not (met and mv and mtm):
                continue
            v, t = mv.group(1), float(mtm.group(1))
            if met.group(1) == "dvrpTaskStarted":
                open_at[v] = t
            elif met.group(1) == "dvrpTaskEnded" and v in open_at:
                windows.setdefault(v, []).append((open_at.pop(v), t))
    return windows


def _in_windows(t, wins):
    for t0, t1 in wins:
        if t0 <= t <= t1:
            return True
    return False


def modular_freight_arm(veh_path_ts, windows, link_len, fac, cold_starts=None):
    """Freight emissions for the modular (1d) arm, where freight rides in the
    DRT vehicles and no analysis/freight/ TSV exists.

    The regime split: a link entered INSIDE a MODULAR_FREIGHT_DRIVE window is
    freight km, everything else stays pax km. Residue-free and measured
    within one run -- see METHODS-LOG 1.4. The incremental variant against a
    pax-only twin run is rejected (METHODS-LOG 3.9: the difference sits
    inside the noise band and carries the wrong sign, because freight
    DISPLACES pax service rather than adding km).

    `veh_path_ts` are the 4-tuples of geometry.reconstruct_drt_paths_detailed
    ((link_id, occ_pax, occ_parcels, t)). Mean speed is freight km divided by
    the summed freight window duration, i.e. the same
    distance-over-driving-time definition the conventional arm uses.

    `cold_starts` is {veh: n} from cold_starts_by_regime(...)["freight_modular"]
    per vehicle (extract() builds it from recon); default None -> 0, same as
    every existing caller before this parameter existed.
    """
    totals, detail = _zero_totals(), []
    for veh, path in (veh_path_ts or {}).items():
        wins = windows.get(veh)
        if not wins:
            continue
        km = 0.0
        for entry in path:
            lid, t = entry[0], entry[3]
            if not _in_windows(t, wins):
                continue
            length = link_len.get(lid)
            if length is None:          # no geometry -> skip, do not count 0
                continue
            km += length / 1000.0
        drive_h = sum(t1 - t0 for t0, t1 in wins) / 3600.0
        if km <= 0 or drive_h <= 0:
            continue
        n_cold = (cold_starts or {}).get(veh, 0)
        _add_entity(totals, detail, "freight_modular", veh, "drt_modular",
                    DRT_SEGMENT, km, km / drive_h, fac, n_cold=n_cold)
    return totals, detail


# ----------------------------------------------------------------- 6: DRT arm

def drt_arm(veh_path, recon, link_len, fac, exclude_windows=None):
    """Per-vehicle emissions for the DRT fleet: km = sum of true link
    lengths along the reconstructed path, mean speed = km / DRIVE task time
    from drt_service_time.reconstruct(). Vehicles without DRIVE time are
    skipped (never moved -> nothing to emit).

    `exclude_windows` (as returned by freight_windows) removes the link
    entries driven inside a MODULAR_FREIGHT_DRIVE window. Pass it for the
    modular (1d) arm: the regime split is residue-free (METHODS-LOG 1.4),
    so every vehicle-km must belong to exactly one side. Without it,
    drt_arm counts the freight km as pax km and modular_freight_arm counts
    them again -- total_* would be too high by the freight distance.

    The time side already separates cleanly: reconstruct() books taskType
    DRIVE, REBALANCE and HOMING into `drive_s` (RELOCATE counts as driving)
    and MODULAR_FREIGHT_DRIVE into `freight_drive_s`, so `drive_s` is the
    passenger-fleet driving time and freight is separate. Only the distance
    side needed this.

    Homing residual (lausitz-v2 B6b): each vehicle's `homing_residual_km`
    from the reconstruction (drt_homing_residual.csv: the way home still owed
    at the simulation end) is added to its km; its seconds are already in
    `drive_s`. Booked on the drt (passenger) side in every arm, also on 1d.
    A v1 run has no file: the residual is 0 here and the KPI row
    `homing_residual_km` says "nicht verfuegbar" (extract_drt).

    Segment is DRT_SEGMENT ("N1-III"): the vehicle has capacity 10, i.e.
    M2 by the guidebook's own definition, and is substituted by N1-III --
    a declared assumption, see data/README.md for the bracketing figures.
    """
    per_veh = recon.get("per_veh", {}) if recon else {}
    totals, detail = _zero_totals(), []
    paths = dict(veh_path or {})
    # Homing residual (B6b): a vehicle with a way home left but no driven link in the stream
    # still owes that drive.
    for veh, d in per_veh.items():
        if d.get("homing_residual_km", 0.0) > 0 and veh not in paths:
            paths[veh] = []
    for veh, path in paths.items():
        # drive_s already carries the residual seconds (drt_service_time.reconstruct), so the mean
        # speed stays distance over driving time with both parts on each side.
        drive_s = per_veh.get(veh, {}).get("drive_s", 0.0)
        wins = (exclude_windows or {}).get(veh)
        km = per_veh.get(veh, {}).get("homing_residual_km", 0.0)
        for entry in path:
            if wins and len(entry) > 3 and _in_windows(entry[3], wins):
                continue
            km += link_len.get(entry[0], 0.0) / 1000.0
        if drive_s <= 0 or km <= 0:
            continue
        seq = per_veh.get(veh, {}).get("task_seq", [])
        n_cold = cold_starts_by_regime(seq, _soak_seconds(fac))["drt"]
        _add_entity(totals, detail, "drt", veh, "drt_minibus", DRT_SEGMENT,
                    km, km / (drive_s / 3600.0), fac, n_cold=n_cold)
    return totals, detail


# ------------------------------------------- 5c: mass allocation (1c arm)

#: Lower edge of the plausible band on the MEAN parcel mass (METHODS-LOG 2.26).
#: Guards against the median trap: Amaral's median 0.6950 kg instead of the
#: mean would understate on-board parcel mass by 58 %.
KG_PER_PARCEL_MIN = 1.3

ALLOC_SRC = (
    "mass allocation on kg*km (EN 16258 / GLEC convention); "
    "kg_per_parcel=1.65 (ASSUMPTION; Amaral et al. 2026 TR Part E Tab.1 + "
    "Rajendran & Harper 2021 TRIP + Mohri et al. 2024 TBS 35:100716, none "
    "German - declared "
    "transfer); kg_per_passenger=80 is a SETTING, not a source. Report the "
    "share alongside the intensity (METHODS-LOG 2.26)")


def _check_mass_constants(sup):
    kg = sup["kg_per_parcel"]
    if kg < KG_PER_PARCEL_MIN:
        raise ValueError(
            "kg_per_parcel=" + str(kg) + " is below the plausible band on the "
            "MEAN parcel mass (>= " + str(KG_PER_PARCEL_MIN) + " kg). A value "
            "this low is typically the MEDIAN (Amaral 0.6950 kg), which "
            "understates total on-board mass by ~58 %: total mass = n x MEAN. "
            "See METHODS-LOG 2.26.")
    return kg, sup["kg_per_passenger"]


def mass_split(n_pax, n_parcels, sup):
    """(share_pax, share_parcels) of the mass aboard.

    The allocation basis is MASS, so the two sourced/declared constants
    kg_per_parcel and kg_per_passenger enter here and only here. Only their
    RATIO matters, which is why the unsourced 80 kg weighs as much as the
    sourced parcel mass -- both must be reported together.

    (0.0, 0.0) when nothing is aboard: there is no basis, and the caller
    must redistribute that leg rather than invent a split.
    """
    kg_parcel, kg_pax = _check_mass_constants(sup)
    m_pax = float(n_pax) * kg_pax
    m_par = float(n_parcels) * kg_parcel
    tot = m_pax + m_par
    if tot <= 0:
        return 0.0, 0.0
    return m_pax / tot, m_par / tot


def slot_split(n_pax, n_parcels, sup):
    """(share_pax, share_parcels) on CAPACITY slots instead of mass.

    The mandatory companion to mass_split: the equivalence is
    scenario-defined (the 1c vehicle has 8 seats and 20 parcel slots, hence
    slots_per_seat_equiv = 2.5) and depends on NO external mass assumption.
    Reporting both makes the assumption's leverage visible instead of
    hiding it in a single number (METHODS-LOG 2.26).
    """
    per_seat = sup["slots_per_seat_equiv"]
    s_pax = float(n_pax) * per_seat
    s_par = float(n_parcels)
    tot = s_pax + s_par
    if tot <= 0:
        return 0.0, 0.0
    return s_pax / tot, s_par / tot


def allocate_vehicle_by_weights(path, link_len, veh_co2e, w_pax, w_parcel):
    """Split one vehicle's emission into {"pax": ..., "parcels": ...} on a
    weight x km basis: (units aboard x weight per unit) x link length, so a
    long loaded link weighs more than a short one.

    The WEIGHTS define the allocation rule and are the only thing the three
    shipped rules differ in:
        mass   w_pax = kg_per_passenger, w_parcel = kg_per_parcel  (EN 16258 / GLEC)
        slots  w_pax = slots_per_seat_equiv, w_parcel = 1          (capacity)
        units  w_pax = 1, w_parcel = 1                             (user decision 2026-09-09)

    `path` are the 4-tuples of geometry.reconstruct_drt_paths_detailed
    ((link_id, occ_pax, occ_parcels, t)). Empty links carry no basis and are
    spread proportionally over the vehicle's loaded basis, which is the GLEC
    convention for empty running; the returned parts therefore sum to
    `veh_co2e` exactly. A vehicle that was never loaded returns zeros: there
    is no basis, and distributing anyway would be arbitrary.

    Unit-agnostic: the parts carry whatever unit `veh_co2e` came in.
    """
    b_pax = 0.0
    b_par = 0.0
    for entry in path:
        length = link_len.get(entry[0])
        if length is None:
            continue
        km = length / 1000.0
        b_pax += entry[1] * w_pax * km
        b_par += entry[2] * w_parcel * km
    tot = b_pax + b_par
    if tot <= 0:
        return {"pax": 0.0, "parcels": 0.0}
    return {"pax": veh_co2e * b_pax / tot,
            "parcels": veh_co2e * b_par / tot}


def allocate_vehicle_by_mass(path, link_len, veh_co2e, sup):
    """kg*km allocation (EN 16258 / GLEC) -- the mass instance of
    allocate_vehicle_by_weights(); kept as the named entry point the tests
    and the paper scripts call."""
    kg_parcel, kg_pax = _check_mass_constants(sup)
    return allocate_vehicle_by_weights(path, link_len, veh_co2e, kg_pax, kg_parcel)


#: The three allocation rules, as (name, weights-from-sup). All three are
#: emitted side by side (review 2026-09-16, I2): the published KPI used to be
#: mass-only while the analysis boards used units-aboard, i.e. the same run
#: reported two per-parcel figures a factor ~40 apart under one name.
def allocation_rules(sup):
    kg_parcel, kg_pax = _check_mass_constants(sup)
    return {"mass": (kg_pax, kg_parcel),
            "slots": (sup["slots_per_seat_equiv"], 1.0),
            "units": (1.0, 1.0)}


_RULE_SRC = {
    "mass": ALLOC_SRC,
    "slots": ("capacity-slot allocation on slots*km: 1 seat = slots_per_seat_equiv parcel "
              "slots (scenario-defined 20 slots / 8 seats = 2.5), no external mass assumption "
              "(METHODS-LOG 2.26 companion basis)"),
    "units": ("units-aboard allocation on units*km: 1 passenger = 1 parcel = 1 unit -- the "
              "vehicle-km rule carried down to the link (user decision 2026-09-09). The most "
              "parcel-heavy of the three rules; report the spread, not one number"),
}


def intensity_rows(alloc, n_pax, n_parcels, sup=None, by_rule=None, n_parcels_aboard=None):
    """Specific intensities plus the allocation shares they came from.

    `alloc` values are kg CO2e (the caller converts from the gram-based
    totals) under the MASS rule. Emits co2e_wtw_per_pax / co2e_wtw_per_parcel
    in kg -- these unsuffixed names ARE the mass rule and now say so in their
    source -- plus the mass share and, per METHODS-LOG 2.26, the mass-free
    slot share as companion. An intensity whose denominator is zero is
    OMITTED rather than reported as 0 or inf.

    `by_rule` = {rule: alloc_dict} adds one explicit row family per rule
    (co2e_wtw_per_{pax,parcel}_<rule>, alloc_share_parcels_<rule>_km), with
    the rule in the NAME. `mass` is repeated there as an explicit alias so a
    reader never has to know that the unsuffixed row is the mass one.

    `n_parcels` (per-parcel division) is the DELIVERED count (parcel_counts,
    EMI-05); the slot share counts the parcels that occupied a slot, i.e.
    `n_parcels_aboard` (1c: parcels_drt_borne, walked parcels excluded). It
    falls back to n_parcels when the caller has no separate count.
    """
    rows = []
    tot = alloc["pax"] + alloc["parcels"]
    src_mass = ALLOC_SRC + " [rule: mass -- same value as co2e_wtw_per_*_mass]"
    if n_pax:
        rows.append(row("environment", "co2e_wtw_per_pax",
                        alloc["pax"] / float(n_pax), "kg", src_mass))
    if n_parcels:
        rows.append(row("environment", "co2e_wtw_per_parcel",
                        alloc["parcels"] / float(n_parcels), "kg", src_mass))
    if tot > 0:
        rows.append(row("environment", "alloc_share_parcels_mass",
                        alloc["parcels"] / tot, "share", ALLOC_SRC))
    if sup is not None:
        aboard = n_parcels if n_parcels_aboard is None else n_parcels_aboard
        rows.append(row("environment", "alloc_share_parcels_slots",
                        slot_split(n_pax, aboard, sup)[1], "share",
                        ALLOC_SRC + " [count-based capacity share, not km-weighted]"))
    for rule, a in (by_rule or {}).items():
        src = _RULE_SRC[rule]
        t = a["pax"] + a["parcels"]
        if n_pax:
            rows.append(row("environment", "co2e_wtw_per_pax_" + rule,
                            a["pax"] / float(n_pax), "kg", src))
        if n_parcels:
            rows.append(row("environment", "co2e_wtw_per_parcel_" + rule,
                            a["parcels"] / float(n_parcels), "kg", src))
        if t > 0:
            rows.append(row("environment", "alloc_share_parcels_" + rule + "_km",
                            a["parcels"] / t, "share", src))
    return rows


# ------------------------------------------- 7: KPI rows + detail CSV

SRC = ("EMEP/EEA GB 2023 - Update 2025, App.4 Tier-3 (Okt 2025, "
       "COPERT 5.9.1), LCV Euro 7 DPF+SCR, segment per vehicle type. "
       "Diesel rows fold in a cold-start surcharge (see *_coldstart_share); "
       "BEV rows carry none -- EMEP has no BEV cold parameterisation, so "
       "diesel-vs-BEV is one-sided in the BEV arm's favour")
EV_THRESHOLDS = ("low", "mid", "high")     # -> sup["ev_range_km_<key>"]

# (kpi_metric, emis_key, unit, to_unit_factor)
_KPI_METRICS = [("co2e_wtw", "CO2E_WTW", "kg", 1e-3),
                ("co2e_ttw", "CO2E_TTW", "kg", 1e-3),
                ("co2", "CO2", "kg", 1e-3),
                ("nox", "NOx", "g", 1.0),
                ("pm_exhaust", "PM_EXHAUST", "g", 1.0),
                ("pm10_nonexhaust", "PM10_NONEXHAUST", "g", 1.0),
                ("pm10_total", "PM10_TOTAL", "g", 1.0),
                ("energy_final", "ENERGY_MJ", "MJ", 1.0)]
_BEV_SKIP = {"co2e_ttw", "co2"}          # im BEV-Arm konstruktionsbedingt 0

#: System boundary per metric, appended to every absolute row's source string.
#: The three indicators do NOT share a boundary (METHODS-LOG 2.71): CO2e is
#: well-to-wheel (TTW + JEC fuel chain; grid incl. upstream), NOx and PM are
#: vehicle operation only -- EMEP carries no refinery or power-plant NOx/PM. A
#: table headed "environmental impacts" invites the reader to assume one
#: boundary; the row itself now says which one it is on.
_BOUNDARY = {"co2e_wtw": " [boundary: well-to-wheel]",
             "co2e_ttw": " [boundary: tank-to-wheel, combustion only]",
             "co2": " [boundary: tank-to-wheel, combustion CO2 only]",
             "nox": " [boundary: vehicle operation, exhaust only -- no fuel-chain or power-plant NOx]",
             "pm_exhaust": " [boundary: vehicle operation, exhaust]",
             "pm10_nonexhaust": " [boundary: vehicle operation, tyre+brake+road wear]",
             "pm10_total": " [boundary: vehicle operation, exhaust + wear -- no upstream PM]",
             "energy_final": " [boundary: final energy at the vehicle (diesel LHV / battery-side kWh)]"}

#: Cradle-to-grave add-on (review 2026-09-16, I4): a per-km VEHICLE-CYCLE rate
#: (production + battery + maintenance incl. end-of-life, Temporelli et al.
#: 2022, Energies 15:7817, Fig. 6a, rescaled -- see emep_supplement.csv) on top
#: of the WTW value. Keyed by vehicle CLASS, because the DRT minibus and the
#: LMD van are different vehicles with different lifetime mileages. Emitted
#: only when the supplement carries the rate; never folded into *_co2e_wtw.
_CTG_CLASS = {"drt": "drt", "freight_modular": "drt", "freight": "lmd"}
_CTG_SRC = ("cradle-to-grave CO2e = co2e_wtw + ctg_g_per_km_<class>_<powertrain> x diesel-arm km "
            "of the fleet (emep_supplement.csv; vehicle cycle = production + battery + "
            "maintenance incl. EoL, Temporelli et al. 2022 Fig. 6a read off the chart and "
            "rescaled by curb mass, battery kWh and lifetime km). NOT an LCA of the "
            "service: the 1d transport capsule and all infrastructure stay unpriced. "
            "[boundary: cradle-to-grave, CO2e only]")

#: Netzintensitaets-Sweep -> sup["grid_co2e_g_per_mj_<key>"]. Ein EINZELWERT
#: waere hier derselbe Fehler wie das verworfene 250-km-Einzelgate: der
#: BEV-Wert ist LINEAR im Faktor, die drei Punkte spannen -50 bis -94 %
#: gegenueber Diesel (b120rgs, total_co2e_wtw: high -50,0 / mid -54,1 /
#: low -93,9 %). Die Spannweite IST das Ergebnis (METHODS-LOG 2.55).
GRID_POINTS = ("low", "mid", "high")

_GRID_SRC = (
    "BEV CO2e-WTW = grid-side electricity x grid_co2e_g_per_mj_<point> "
    "(emep_supplement.csv). Grid-side = ENERGY_MJ / (1 - charging_loss_share); "
    "transmission losses are already inside the UBA factor, charging losses "
    "are not. The <point> spread is the finding, not a tolerance -- the BEV "
    "result is linear in this factor. See METHODS-LOG 2.55")


def _grid_sweep_rows(label, totals_bev, sup):
    """Drei BEV-CO2e-Zeilen je Flotte plus die netzseitige Energie.

    Abgeleitet aus ENERGY_MJ statt im Emissionskern gerechnet: der BEV-Pfad
    ist `CO2E_WTW = grid_energy(EC) * faktor`, also exakt linear im Faktor --
    die drei Punkte sind damit keine Naeherung, sondern dieselbe Rechnung mit
    getauschter Konstante. Das haelt EMIS_KEYS, die Detail-CSV und
    cold_start_extra unberuehrt (ein CO2E_WTW_{LOW,MID,HIGH} im Kern haette
    alle drei angefasst, fuer null zusaetzliche Information).

    Der `_mid`-Punkt ist absichtlich redundant zu `<fleet>_co2e_wtw_bev`: die
    Gleichheit ist als Invariante getestet, sonst koennten Kern und Sweep
    auseinanderlaufen, ohne dass es auffaellt.
    """
    ec = totals_bev.get("ENERGY_MJ", 0.0)
    if ec <= 0:
        return []
    grid_mj = em.grid_energy(ec, sup)
    rows = [row("environment", label + "_energy_grid_bev", grid_mj, "MJ",
                _GRID_SRC)]
    for pt in GRID_POINTS:
        g = sup["grid_co2e_g_per_mj_" + pt]
        rows.append(row("environment",
                        label + "_co2e_wtw_bev_grid_" + pt,
                        grid_mj * g * 1e-3, "kg",
                        _GRID_SRC + " [grid=" + ("%.2f" % g) + " g/MJ]"))
    return rows


def _percentile(sorted_vals, q):
    if not sorted_vals:
        return 0.0
    i = min(len(sorted_vals) - 1, int(round(q * (len(sorted_vals) - 1))))
    return sorted_vals[i]


#: What ONE entity of each fleet is, and therefore what its exceedance share
#: may and may not be read as. The three fleets look comparable in the CSV
#: (`ev_range_exceed_<fleet>_150`) and are NOT: measured on base10c, freight
#: exceeds 150 km on 3.2 % of tours while DRT exceeds it on 96.7 % of
#: vehicle-days. Reading that as "DRT cannot be electrified" is wrong, and the
#: caveat has to travel with the row rather than live in a doc -- a reader of
#: kpis_long.csv never sees the doc.
_RANGE_SRC = {
    "drt": ("per VEHICLE-DAY km (on 1d: pax + capsule km of the same vehicle) vs "
            "ev_range_km_* (emep_supplement.csv). NOT "
            "an electrification verdict: a vehicle-day is not a continuous "
            "shift -- it contains STAY phases in which charging is possible. "
            "Use drive_block_max_km_* instead, which measures the longest "
            "CONTIGUOUS driving block"),
    "freight": ("per TOUR km vs ev_range_km_* (emep_supplement.csv). One "
                "tour IS one continuous shift (depot to depot), so an "
                "exceedance here is a genuine range constraint"),
    "freight_modular": ("per VEHICLE-DAY FREIGHT km vs ev_range_km_* "
                        "(emep_supplement.csv). A component, not a range "
                        "requirement: the same vehicle also drives pax km "
                        "outside the MODULAR_FREIGHT_DRIVE windows -- the "
                        "day's total is ev_range_*_drt"),
}


def _range_rows(detail, sup):
    """EV range SWEEP (Rev. B): per DRT vehicle-day / per freight tour km
    against three thresholds instead of one gate.

    The thresholds are ev_range_km_{low,mid,high} = 245.5 / 301.7 / 396.4 km
    (emep_supplement.csv: three real vehicles at the in-service consumption
    incl. auxiliaries, METHODS-LOG 2.56). Until that derivation the sweep ran
    over 150 / 200 / 250 km; rows named ev_range_exceed_*_150/_200/_250 in an
    older kpis_long.csv are from that vintage.

    Rationale: across the runs that have freight tours the longest tour
    anywhere is 183.3 km, so the freight exceedance is 0 % at all three
    thresholds in every run. A single gate would report that null result
    looking like a check; reporting max, p95 and the curve keeps the finding
    "freight electrification is not range-constrained here" falsifiable
    instead of vacuous. The band that discriminated under the old thresholds
    (~150 km, 0-13.4 % depending on the run) lies below the range of the
    smallest of the three vehicles and is no longer a threshold.

    Each fleet carries its OWN provenance string (_RANGE_SRC) because the
    denominator differs in kind, not just in value.
    """
    rows = []
    for fleet, label in (("drt", "drt"), ("freight", "freight_tour"),
                         ("freight_modular", "freight_modular")):
        diesel = [d for d in detail if d["powertrain"] == "diesel"]
        if fleet == "drt":
            # The battery has no regime: a 1d vehicle-day is its pax km PLUS its capsule km
            # (same entity = same vehicle). Comparing the pax half alone let a 200+200 km day
            # pass a 300 km battery (METHODS-LOG 2.69).
            day = {}
            for d in diesel:
                if d["fleet"] in ("drt", "freight_modular"):
                    day[d["entity"]] = day.get(d["entity"], 0.0) + d["km"]
            has_pax = any(d["fleet"] == "drt" for d in diesel)
            kms = sorted(day.values()) if has_pax else []
        else:
            kms = sorted(d["km"] for d in diesel if d["fleet"] == fleet)
        if not kms:
            continue
        src = _RANGE_SRC[fleet]
        rows += [row("environment", "ev_range_max_km_" + label,
                     max(kms), "km", src),
                 row("environment", "ev_range_p95_km_" + label,
                     _percentile(kms, 0.95), "km", src)]
        for key in EV_THRESHOLDS:
            thr = sup["ev_range_km_" + key]
            exceed = sum(1 for k in kms if k > thr) / len(kms)
            rows.append(row("environment",
                            "ev_range_exceed_" + fleet + "_" + str(int(thr)),
                            exceed, "share",
                            src + " [threshold=" + str(int(thr)) + " km]"))
    return rows


#: The only fleet whose segment mix is a RESULT: the conventional vans, where
#: jsprit picks freely from the offered types (FleetSize.INFINITE).
#:
#: "drt" and "freight_modular" are both excluded because both carry the SAME
#: fixed declared M2 -> N1-III substitution (DRT_SEGMENT) -- a share computed
#: over them is 1.0 by construction, i.e. a statement about a constant. The
#: dilution this avoids was measured on base10c, where the DRT arm outweighs the
#: vans ~4:1 in km (47953 vs 6252): including it reported n1_ii = 0.107 for the
#: very same LMD plan that reads 0.926 on the freight-only run bandz_central.
#: Two incomparable numbers for one identical vehicle mix is worse than none.
_MIX_FLEETS = ("freight",)


def _segment_share_rows(detail):
    """km share per N1 segment over the conventional van fleet -- makes the
    (endogenous, jsprit-chosen) mix auditable, so a CO2 delta can be attributed
    to routing vs. to a shifted fleet mix. See the plan's Task-7 interfaces.

    Absent on pax-only AND on modular (1d) runs: neither has a van mix, and
    n1_iii = 1.0 from a fixed substitution would read like a finding."""
    diesel = [d for d in detail if d["powertrain"] == "diesel"
              and d["fleet"] in _MIX_FLEETS]
    total = sum(d["km"] for d in diesel)
    if total <= 0:
        return []
    src = ("sum km per N1 segment / total km of fleet(s) "
           + "/".join(_MIX_FLEETS) + " (diesel arm) -- the CONVENTIONAL VAN "
           "fleet, where jsprit picks the type. DRT and modular are excluded: "
           "their segment is a fixed substitution, not a result")
    rows = []
    for seg, suffix in (("N1-II", "n1_ii"), ("N1-III", "n1_iii")):
        km = sum(d["km"] for d in diesel if d["segment"] == seg)
        rows.append(row("environment", "segment_km_share_" + suffix,
                        km / total, "share", src))
    return rows


_COLD_SRC = (
    "cold-start surcharge FOLDED INTO the matching absolute row (share = "
    "cold / (hot + cold)). EMEP/EEA GB 2023 - Update 2025 ch. 1.A.3.b.i-iv "
    "eq. (10), Euro 6+ form; one cold start per tour (conventional freight, "
    "no task sequence in the TSV) or one at shift start plus one per STAY "
    ">= 60 min followed by driving (DRT / modular), attributed to the "
    "regime of the FOLLOWING driving block. Threshold: EPA (1994) via "
    "Reiter & Kockelman 2016, Transportation Research Part D 43, 123-132, "
    "doi:10.1016/j.trd.2015.12.012. ta=10 C. CO2E_TTW's cold term omits "
    "N2O (source's cold N2O < hot) -- conservative, a slight understatement")

_COLD_GAP_SRC = (
    " -- THIS ZERO IS A GAP, NOT A MEASUREMENT: Appendix 4 carries no "
    "Euro 7 cold parameterisation for this pollutant")


def coldstart_share_rows(detail):
    """Anteil des Kaltstarts an der jeweiligen Gesamtemission.

    Nur der Diesel-Arm: im BEV-Arm ist der Zaehler konstruktionsbedingt 0
    (das Cold-Sheet hat keine BEV-Zeilen), eine Anteilszeile waere dort eine
    Aussage ueber eine Konstante.
    """
    diesel = [d for d in detail if d["powertrain"] == "diesel"]
    if not diesel:
        return []
    gap = set(em.COLD_UNPARAMETERISED)
    fleets = sorted({d["fleet"] for d in diesel})
    rows = []
    for scope in fleets + ["total"]:
        part = diesel if scope == "total" else [
            d for d in diesel if d["fleet"] == scope]
        for metric, key, _unit, _f in _KPI_METRICS:
            tot = sum(d.get(key, 0.0) for d in part)
            cold = sum(d.get("cold_" + key, 0.0) for d in part)
            if tot <= 0:
                continue
            src = _COLD_SRC + (_COLD_GAP_SRC if key in gap else "")
            rows.append(row("environment",
                            scope + "_" + metric + "_coldstart_share",
                            cold / tot, "fraction", src))
    return rows


def _intensity_rows_for_drt(veh_path, link_len, drt_detail, n_pax, n_parcels,
                            sup, n_parcels_aboard=None):
    """Mass/slot allocation rows for the shared-use (1c) arm.

    Only emitted when the caller supplies the served quantities: the
    extractor stays run-agnostic and does not know how many passengers or
    parcels a run served (build_kpis does). Without them there is no
    denominator, and a wrong denominator is worse than a missing row.

    CAUTION on the reported number: the allocation BASIS moves CO2e per
    parcel by a factor ~26 (mass 0.90 % vs slot 23.64 % freight share on the
    measured 1c run), which is why both shares are always emitted as a pair
    and why total_* stays the uncontested figure. METHODS-LOG 2.26.

    SCENARIO GUARD: mass allocation is a 1c construct, because only there do
    parcels ride as PERSONS (PARCEL_PERSON_PREFIX) and therefore show up in
    occ_parcels. In 1d they ride as a capsule, so occ_parcels is 0 on every
    link and the emitted alloc_share_parcels_mass would be 0 -- i.e. the
    claim "this run's freight is emission-free" on a run that clearly hauls
    freight. No parcel kg*km basis therefore means no allocation row at all;
    1d's honest decomposition is the regime split (freight_modular_* vs
    drt_*), which extract() already emits.
    """
    if not (n_pax or n_parcels):
        return []
    if not any(len(entry) > 2 and entry[2]
               for path in veh_path.values() for entry in path):
        return []
    rules = allocation_rules(sup)
    by_rule = {r: {"pax": 0.0, "parcels": 0.0} for r in rules}
    by_veh = {d["entity"]: d["CO2E_WTW"] for d in drt_detail
              if d["powertrain"] == "diesel"}
    for veh, g in by_veh.items():
        path = veh_path.get(veh, [])
        for r, (w_pax, w_par) in rules.items():
            part = allocate_vehicle_by_weights(path, link_len, g * 1e-3,   # g -> kg
                                               w_pax, w_par)
            by_rule[r]["pax"] += part["pax"]
            by_rule[r]["parcels"] += part["parcels"]
    alloc = by_rule["mass"]
    if alloc["pax"] + alloc["parcels"] <= 0:
        return []
    return intensity_rows(alloc, n_pax, n_parcels, sup, by_rule=by_rule,
                          n_parcels_aboard=n_parcels_aboard)


def extract(run_dir, prefix, recon=None, veh_path=None, network_gz=None,
            drt_task_events=None, n_pax=None, n_parcels=None, n_parcels_aboard=None):
    """Emission KPI rows + per-entity detail for one run.

    Three arms, each optional depending on what the run produced:
      - "freight"         conventional LMD tours (CarriersAnalysis TSV)
      - "freight_modular" 1d: freight km inside MODULAR_FREIGHT_DRIVE windows
      - "drt"             DRT vehicle km (pax side)

    DRT arm only when veh_path/recon/network are supplied by build_kpis
    (they are reused, never recomputed here). n_pax/n_parcels are the served
    quantities for the 1c allocation rows; omit them and those rows are
    skipped rather than divided by a guessed denominator.

    `drt_task_events` is the *.drt_events_filtered.txt cache -- the DVRP task
    events live there, NOT in the freight cache (freight_windows docstring).
    The parameter was called `freight_events` and that name cost the wiring
    step a silent zero: passing the (0-byte) freight cache yields no windows,
    so freight_modular_* vanishes and its km are booked as pax km instead --
    a plausible-looking result with no error anywhere. The name now says which
    file it wants.

    GAP GESCHLOSSEN (2026-07-31, war: "KNOWN GAP METHODS-LOG 2.14"). Der
    Plan notierte hier, der "drt"-Arm ueberlappe im 1d-Fall die modularen
    Freight-km und total_* sei deshalb die einzige belastbare Groesse.
    Das war der Stand VOR der Zurechnungsentscheidung. Die steht inzwischen
    (METHODS-LOG 1.4: 1d = restfreier Regimesplit), also wird die
    Doppelzaehlung behoben statt dokumentiert: die Freight-Fenster werden
    zuerst bestimmt und dann an drt_arm als exclude_windows gegeben.
    Die Zeitseite trennte ohnehin schon (drive_s vs freight_drive_s,
    drt_service_time.py:411/414); nur die Distanzseite fehlte.
    """
    fac = em.load_factors()
    arms = {}
    fr = freight_arm(run_dir, fac)
    if fr is not None:
        arms["freight"] = fr
    link_len = None
    windows = {}
    if veh_path and recon is not None and network_gz is not None:
        per_veh_in = (recon or {}).get("per_veh", {})
        if per_veh_in and not any("task_seq" in d for d in per_veh_in.values()):
            raise ValueError(
                "recon['per_veh'] has entries but none carry 'task_seq' -- "
                "reconstruct() always writes this key (even as [] for a "
                "vehicle with no finished tasks), so a missing key means a "
                "stale producer or a hand-built recon dict, not a real "
                "vehicle state. Cold-start counting would silently return "
                "0 without it.")
        used = {p[0] for path in veh_path.values() for p in path}
        link_len = load_link_lengths(network_gz, used)
        # Fenster VOR dem DRT-Arm bestimmen: sie sind dessen Ausschlussmenge.
        if drt_task_events is not None:
            windows = freight_windows(drt_task_events)
        arms["drt"] = drt_arm(veh_path, recon, link_len, fac,
                              exclude_windows=windows)
        if windows:
            soak_s = _soak_seconds(fac)
            per_veh = (recon or {}).get("per_veh", {})
            fm_cold = {v: cold_starts_by_regime(
                           per_veh.get(v, {}).get("task_seq", []),
                           soak_s)["freight_modular"]
                       for v in windows}
            arms["freight_modular"] = modular_freight_arm(
                veh_path, windows, link_len, fac, cold_starts=fm_cold)

    rows, detail = [], []
    grand = _zero_totals()
    for fleet, (totals, det) in arms.items():
        detail += det
        for pt in POWERTRAINS:
            for k in EMIS_KEYS:
                grand[pt][k] += totals[pt][k]
            sfx = "_bev" if pt == "bev" else ""
            for metric, key, unit, f in _KPI_METRICS:
                if pt == "bev" and metric in _BEV_SKIP:
                    continue
                rows.append(row("environment", fleet + "_" + metric + sfx,
                                totals[pt][key] * f, unit, SRC + _BOUNDARY[metric]))
    # total_* immer emittieren (= Summe der ABGEDECKTEN Flotten; bei
    # Freight-only-Runs also == freight_*) -- Vergleichbarkeit ueber Runs.
    if arms:
        for pt in POWERTRAINS:
            sfx = "_bev" if pt == "bev" else ""
            for metric, key, unit, f in _KPI_METRICS:
                if pt == "bev" and metric in _BEV_SKIP:
                    continue
                rows.append(row("environment", "total_" + metric + sfx,
                                grand[pt][key] * f, unit, SRC + _BOUNDARY[metric]))
        rows.append(factor_set_row())
        rows += ctg_rows(arms, detail, fac["sup"])
    for fleet, (totals, _d) in arms.items():
        rows += _grid_sweep_rows(fleet, totals["bev"], fac["sup"])
    if arms:
        rows += _grid_sweep_rows("total", grand["bev"], fac["sup"])
    cl = em.clamp_report()
    if cl["below_vmin"] or cl["above_vmax"]:
        print("[emissions] speed clamped in %d of %d EF evaluations (%d below vmin, "
              "%d above vmax) -- a clamped vehicle is priced at the curve edge, not at "
              "its own speed" % (cl["below_vmin"] + cl["above_vmax"], cl["evaluations"],
                                 cl["below_vmin"], cl["above_vmax"]))
    rows += _range_rows(detail, fac["sup"])
    if "drt" in arms and link_len is not None:
        rows += drive_block_rows(veh_path,
                                 (recon or {}).get("per_veh", {}),
                                 link_len, fac["sup"])
    rows += _segment_share_rows(detail)
    rows += coldstart_share_rows(detail)
    if "drt" in arms and link_len is not None:
        rows += _intensity_rows_for_drt(veh_path, link_len, arms["drt"][1],
                                        n_pax, n_parcels, fac["sup"],
                                        n_parcels_aboard=n_parcels_aboard)
    if "drt" in arms:
        _residual_caveat(rows, recon)
    return rows, detail


def _drt_dependent(name):
    """Rows whose value contains the DRT fleet's km: the drt arm, the totals, the DRT range and
    block rows and the 1c intensity/allocation rows. freight_* (vans, capsule regime), the van
    segment mix and the factor-set id do not."""
    return (name.startswith(("drt_", "total_", "drive_block_", "co2e_wtw_per_", "alloc_share_"))
            or (name.startswith("ev_range_") and "_drt" in name))


def _residual_caveat(rows, recon):
    """B6b review M2: on a run without drt_homing_residual.csv (v1) the DRT-dependent emission rows
    lack the drive home owed at the simulation end -- the same CAVEAT the cost rows carry, values
    unchanged. Only when the reconstruction SAYS the file is missing (fleet flag False); a recon
    without the flag (hand-built) is no v1 verdict."""
    fleet = (recon or {}).get("fleet") or {}
    if fleet.get("homing_residual_available") is not False:
        return
    note = (" | CAVEAT: " + drt_service_time.RESIDUAL_CAVEAT
            + " -- excludes the drive home owed at the simulation end")
    for r in rows:
        if _drt_dependent(r["kpi_name"]):
            r["source"] = r["source"] + note


CHARGE_WINDOWS = ("low", "mid", "high")    # -> sup["charge_window_min_<key>"]

_BLOCK_SRC = (
    "longest contiguous driving block between two STAY phases of at least "
    "<W> min, vs ev_range_km_* (emep_supplement.csv). This is an OPTIMISTIC "
    "bound, not an electrification verdict: it assumes every STAY of that "
    "length suffices to recharge, with no charging power, battery capacity "
    "or depot infrastructure modelled. Window lengths are a sweep because a "
    "DRT vehicle can be re-dispatched at any moment -- the SHORT windows are "
    "the ones that can be relied on. See METHODS-LOG")


def _blocks_from_seq(task_seq, split_s):
    """[(t0, t1)] der Fahrbloecke zwischen STAYs >= split_s.

    Ein Fahrblock laeuft ueber BEIDE Regime hinweg (DRIVE + FREIGHT_DRIVE):
    die Batterie kennt kein Regime, nur eine STAY >= split_s laedt. STOP/
    RETOOLING brechen den Block nicht -- sie verlaengern nur den Zeitraum,
    ohne selbst Fahr-km beizutragen (siehe Docstring drive_block_rows).
    """
    blocks, cur = [], None
    for (t0, t1, bucket) in task_seq:
        if bucket == _SOAK_TASK and (t1 - t0) >= split_s:
            if cur is not None:
                blocks.append(cur)
                cur = None
            continue
        if bucket not in _DRIVE_REGIME and bucket != _SOAK_TASK:
            continue                   # STOP/RETOOLING gehoeren in den Block
        if bucket in _DRIVE_REGIME:
            cur = (cur[0], t1) if cur else (t0, t1)
    if cur is not None:
        blocks.append(cur)
    return blocks


def drive_block_rows(veh_path, per_veh, link_len, sup):
    """Ladefenster-KPI: laengster Fahrblock je Fenster-Schwelle.

    Loest die alte ev_range_exceed_drt_*-Zeile inhaltlich ab, ohne sie zu
    entfernen: dort ist der Nenner ein VOLLER Fahrzeugtag inklusive aller
    Standzeiten, hier ist er ein tatsaechlich zusammenhaengender Fahrblock.

    Die charge_window_min_* Schwellen sind eine EIGENE Konstante, unabhaengig
    von coldstart_soak_min -- auch wenn charge_window_min_high zufaellig
    denselben Zahlenwert (60 min) traegt. Eine ist Motor-/Katalysatorphysik
    (EPA 1994), die andere eine betriebliche DRT-Dispositionsannahme; sie
    werden bewusst NICHT ueber _soak_seconds() geroutet.
    """
    rows = []
    missing_geometry = 0
    for key in CHARGE_WINDOWS:
        w_min = sup["charge_window_min_" + key]
        split_s = w_min * 60.0
        src = _BLOCK_SRC.replace("<W>", str(int(w_min)))
        maxima = []
        paths = dict(veh_path or {})
        for veh, d in per_veh.items():
            if d.get("homing_residual_km", 0.0) > 0 and veh not in paths:
                paths[veh] = []
        for veh, path in paths.items():
            seq = per_veh.get(veh, {}).get("task_seq", [])
            residual = per_veh.get(veh, {}).get("homing_residual_km", 0.0)
            if not seq and not residual > 0:
                continue
            block_km = []
            for (b0, b1) in _blocks_from_seq(seq, split_s):
                km = 0.0
                for e in path:
                    if not (len(e) > 3 and b0 <= e[3] <= b1):
                        continue
                    length = link_len.get(e[0])
                    if length is None:  # no geometry -> skip, do not count 0
                        missing_geometry += 1
                        continue
                    km += length / 1000.0
                block_km.append(km)
            if residual > 0:
                # B6b review M3: the drive home owed at the sim end continues the LAST block --
                # unless the vehicle stood idle at least one charging window before the end (a
                # trailing STAY >= split_s ends that block), then it is a block of its own.
                tail = seq[-1] if seq else None
                idle_tail = tail is not None and tail[2] == _SOAK_TASK and (tail[1] - tail[0]) >= split_s
                if block_km and not idle_tail:
                    block_km[-1] += residual
                else:
                    block_km.append(residual)
            best = max(block_km) if block_km else 0.0
            if best > 0:
                maxima.append(best)
        if not maxima:
            continue
        rows.append(row("environment", "drive_block_max_km_" + str(int(w_min)),
                        max(maxima), "km", src))
        for thr_key in EV_THRESHOLDS:
            thr = sup["ev_range_km_" + thr_key]
            share = sum(1 for m in maxima if m > thr) / len(maxima)
            rows.append(row("environment",
                            "drive_block_exceed_" + str(int(w_min)) + "_"
                            + str(int(thr)),
                            share, "share",
                            src + " [threshold=" + str(int(thr)) + " km] "
                            "[share of VEHICLES whose longest block "
                            "exceeds, not share of blocks]"))
    if missing_geometry:
        print("drive_block_rows: skipped %d link entries with no geometry "
              "(0 km would have been counted, biasing electrification "
              "optimistic)" % missing_geometry)
    return rows


def factor_set_hash():
    """sha256 over the three factor files -- the identity of the emission
    channel's parameterisation. Two runs whose rows carry different hashes
    were priced on different factor sets and must not be aggregated; on
    2026-09-16 that was found true for 9 of 29 local KPI files, detectable
    only by recomputing g/MJ by hand (review I1)."""
    import hashlib
    h = hashlib.sha256()
    for n in ("emep_supplement.csv", "emep_hot_factors.csv", "emep_cold_factors.csv"):
        with open(em.DATA_DIR / n, "rb") as f:
            h.update(f.read())
    return h.hexdigest()


def factor_set_row():
    """One numeric row per run identifying the factor set. The value is the
    first 24 bits of the hash as an integer -- numeric so every consumer that
    float()s the value column keeps working -- and the source carries the
    12-hex prefix for humans."""
    hx = factor_set_hash()
    return row("environment", "emission_factor_set", int(hx[:6], 16), "id",
               "sha256[:12]=" + hx[:12] + " over data/emep_supplement.csv + "
               "emep_hot_factors.csv + emep_cold_factors.csv. Rows from runs with "
               "different values were priced on different factor sets -- do not "
               "aggregate or compare them (METHODS-LOG 2.67 vintage rule)")


def ctg_rows(arms, detail, sup):
    """Cradle-to-grave CO2e rows: WTW plus a per-km vehicle-cycle rate, per
    fleet and powertrain, only where the supplement carries the rate.

    The rate is looked up by vehicle CLASS (_CTG_CLASS): DRT minibus for the
    drt and freight_modular fleets (same vehicle), LMD van for the
    conventional freight fleet. Missing a rate for a class that is present
    means the CtG total cannot be formed -- then NO ctg rows are emitted for
    that powertrain rather than a partial total that looks complete.
    """
    rows = []
    km = {}
    for d in detail:
        if d["powertrain"] == "diesel":
            km[d["fleet"]] = km.get(d["fleet"], 0.0) + d["km"]
    for pt in POWERTRAINS:
        sfx = "_bev" if pt == "bev" else ""
        rates = {}
        for fleet in arms:
            key = "ctg_g_per_km_" + _CTG_CLASS[fleet] + "_" + pt
            if key not in sup:
                rates = None
                break
            rates[fleet] = sup[key]
        if not rates:
            continue
        total = 0.0
        for fleet, (totals, _d) in arms.items():
            v = totals[pt]["CO2E_WTW"] + rates[fleet] * km.get(fleet, 0.0)
            total += v
            rows.append(row("environment", fleet + "_co2e_ctg" + sfx, v * 1e-3, "kg",
                            _CTG_SRC + " [rate=%.1f g/km, class=%s]"
                            % (rates[fleet], _CTG_CLASS[fleet])))
        rows.append(row("environment", "total_co2e_ctg" + sfx, total * 1e-3, "kg", _CTG_SRC))
    return rows


def write_detail(detail, meta, path):
    """kpi_emissions_vehicles.csv -- one row per entity x powertrain,
    ';'-separated like the other kpi_* CSVs.

    Carries n_cold and the cold_<K> block that _add_entity already computes
    per entry (Spec E1): without them, the CSV a human audits for the
    cold-start share doesn't have the columns to check it with. n_cold sits
    right after powertrain; the absolute EMIS_KEYS block and the cold_
    block stay adjacent and in the same order so the two are easy to
    compare column-by-column, not interleaved key-by-key."""
    header = (["run_id", "fleet", "entity", "vehicle_type", "segment", "km",
               "v_kmh", "powertrain", "n_cold"] + list(EMIS_KEYS)
              + ["cold_" + k for k in EMIS_KEYS])
    with open(path, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f, delimiter=";")
        w.writerow(header)
        for d in detail:
            w.writerow([meta.run_id] + [d[k] for k in header[1:]])
