# -*- coding: utf-8 -*-
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import config_diff  # noqa: E402

_CFG = ('<config><module name="freightCarriers">'
        '<param name="carriersVehicleTypeFile" value="{root}/parcel-demand-2-matsim-pipeline/'
        'hagrid-input/lausitz/vehicles/lmd-vehicle-types.xml" /></module>'
        '<module name="multiModeDrt"><parameterset type="drt">'
        '<param name="numberOfThreads" value="{threads}" /></parameterset></module></config>')


def _cfg(tmp_path, name, root, threads=12):
    f = tmp_path / name
    f.write_text(_CFG.format(root=root, threads=threads), encoding="utf-8")
    return f


def test_the_same_repo_file_on_two_machines_is_not_a_difference(tmp_path):
    """Found on b120rgs (dev, Windows) vs b140rgs (Lausitz VM, Linux): nine 'substantive'
    differences that were only the checkout location of the same repo files."""
    a = _cfg(tmp_path, "a.xml", "C:/Users/Hendrik Bimmermann/Documents/GitHub/HAGRID")
    b = _cfg(tmp_path, "b.xml", "/home/hendrik/HAGRID")
    assert config_diff.diff(a, b)["real"] == []


def test_a_real_parameter_difference_still_shows(tmp_path):
    a = _cfg(tmp_path, "a.xml", "C:/Users/x/HAGRID", threads=14)
    b = _cfg(tmp_path, "b.xml", "/home/y/HAGRID", threads=12)
    real = config_diff.diff(a, b)["real"]
    assert [k for k, _, _ in real] == ["multiModeDrt/drt/numberOfThreads"]


_RUN_CFG = ('<config><module name="controller">'
            '<param name="runId" value="{run}" /></module>'
            '<module name="freightCarriers">'
            '<param name="carriersFile" value="hagrid-output/{run}/carriers/'
            '{run}{suffix}.xml" /></module></config>')


@pytest.mark.parametrize("scenario,suffix", [
    ("DRT_BASELINE", "_drt_fleet"),
    ("DRT_SHAREDUSE", "_drt_fleet"),
    ("DRT_MODULAR", "_drt_fleet"),
    ("LMD_BASELINE", "_lmd_carriers_routed"),
    ("BASECASE", "_carrier_plans_combined"),
])
def test_the_run_tag_of_every_scenario_is_normalised_away(tmp_path, scenario, suffix):
    """Two runs of one scenario differ in their run id and in every path that
    carries it. That is bookkeeping for the van baseline (LMD_BASELINE_*) and the
    Hannover base case (BASECASE_*) exactly as for the three DRT arms."""
    a = tmp_path / "a.xml"
    b = tmp_path / "b.xml"
    a.write_text(_RUN_CFG.format(run=scenario + "_13052025_poc", suffix=suffix),
                 encoding="utf-8")
    b.write_text(_RUN_CFG.format(run=scenario + "_13052025_bandz_low", suffix=suffix),
                 encoding="utf-8")
    assert config_diff.diff(a, b)["real"] == []


def test_a_different_scenario_is_still_a_difference(tmp_path):
    """Only the run tag is normalised, not the file a parameter points at."""
    a = tmp_path / "a.xml"
    b = tmp_path / "b.xml"
    a.write_text(_RUN_CFG.format(run="LMD_BASELINE_13052025_poc", suffix="_x"),
                 encoding="utf-8")
    b.write_text(_RUN_CFG.format(run="LMD_BASELINE_13052025_poc", suffix="_x")
                 .replace("/carriers/", "/carriers_alt/"), encoding="utf-8")
    assert [k for k, _, _ in config_diff.diff(a, b)["real"]] == [
        "freightCarriers/carriersFile"]


@pytest.mark.parametrize("tag_a,tag_b,expect", [
    ("170v2", "300v2", [("run name/sweep_capacity", ["170"], ["300"])]),
    ("50v2_l", "300v2", [("run name/sweep_capacity", ["50"], ["300"])]),
    ("170v2", "170v3", []),            # replicate series, same capacity
])
def test_hannover_sweep_capacity_shows_although_the_run_tag_is_normalised(
        tmp_path, tag_a, tag_b, expect):
    """The Hannover sweep parameter (legacy vehicle capacity) is not in the MATSim
    config; it only lives in the run tag, which TAG_RE normalises away. Two runs 170
    parcels apart used to compare IDENTICAL."""
    a = tmp_path / "a.xml"
    b = tmp_path / "b.xml"
    a.write_text(_RUN_CFG.format(run="BASECASE_13052025_%s_iter150_jsprit1000" % tag_a,
                                 suffix="_x"), encoding="utf-8")
    b.write_text(_RUN_CFG.format(run="BASECASE_13052025_%s_iter150_jsprit1000" % tag_b,
                                 suffix="_x"), encoding="utf-8")
    assert config_diff.diff(a, b)["real"] == expect


def test_a_tag_without_a_capacity_adds_no_sweep_row(tmp_path):
    a = tmp_path / "a.xml"
    a.write_text(_RUN_CFG.format(run="BASECASE_13052025_poc", suffix="_x"),
                 encoding="utf-8")
    assert "run name/sweep_capacity" not in config_diff.params(a)
