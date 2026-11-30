"""Mutation probes for tools/compare_run_outputs.py (task A21b): a tiny synthetic run is copied,
one thing is changed, and the verdict of exactly that file must flip."""
import gzip
import importlib.util
import shutil
from pathlib import Path

import pytest

_spec = importlib.util.spec_from_file_location(
    "cro", Path(__file__).resolve().parents[1] / "compare_run_outputs.py")
cro = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(cro)

MODULAR = ("metric;value\ntours_planned;10\ntours_completed_late;2\n"
           "budget_urgency_admits;5\nbudget_overrides_expiry;1\n")
ITERS = "iteration;segments_submitted;chi_blocked_segments\n0;10;3\n1;10;4\n"


def _events(rid, t2="2.0"):
    return ('<events>\n<event time="1.0" type="a" person="%s_p1"/>\n'
            '<event time="%s" type="b" person="p2"/>\n</events>\n' % (rid, t2))


def _write(path, text):
    data = text.encode()
    if path.name.endswith(".gz"):
        data = gzip.compress(data)
    path.write_bytes(data)


def make_run(d: Path, rid: str, arm="modular", plan_score="10.0", t2="2.0", drt="5", modular=MODULAR):
    d.mkdir(parents=True, exist_ok=True)
    files = {
        "output_events.xml.gz": _events(rid, t2),
        "drt_vehicle_stats_drt.csv": "runId;vehicles\n%s;%s\n" % (rid, drt),
        "drt_customer_stats_drt.csv": "runId;rides\n%s;3\n" % rid,
        "output_drt_legs_drt.csv": "runId;leg\n%s;1\n" % rid,
        "modestats.csv": "iteration;car\n0;0.5\n",
        "output_plans.xml.gz": '<plans run="%s"><plan score="%s"/></plans>\n' % (rid, plan_score),
        "output_trips.csv.gz": "person;trip\np1;1\n",
        "output_legs.csv.gz": "person;leg\np1;1\n",
    }
    if arm == "baseline":
        files["output_carriers.xml.gz"] = "<carriers/>\n"
    elif arm == "shareduse":
        files["shareduse_channel_stats.csv"] = "metric;value\nchi_blocked_segments;3\nsegments_submitted;10\n"
        files["shareduse_channel_stats_iterations.csv"] = ITERS
        files["shareduse_detour_min.csv"] = "segment;parcels\ns1;2\n"
        files["shareduse_accepted_insertions.csv"] = "time_s;segment\n1.0;s1\n"
    else:
        files["modular_tour_stats.csv"] = modular
    for n, text in files.items():
        _write(d / ("%s.%s" % (rid, n)), text)
    return d


def run(tmp_path, capsys, a_kw=None, b_kw=None, arm="modular", extra=()):
    a = make_run(tmp_path / "a", "RUNA", arm, **(a_kw or {}))
    b = make_run(tmp_path / "b", "RUNB", arm, **(b_kw or {}))
    rc = cro.main(["--arm", arm, "--a", str(a), "--run-a", "RUNA", "--b", str(b), "--run-b", "RUNB", *extra])
    out = capsys.readouterr().out
    return rc, {ln.split()[-1]: ln.split()[0] for ln in out.splitlines()
                if ln[:5] in ("EQUAL", "DIFF ", "MISSI", "ALLOW", "SKIPP")} | {"_out": out}


def test_identical_runs_are_equal(tmp_path, capsys):
    rc, v = run(tmp_path, capsys)
    assert rc == 0 and "ALL EQUAL" in v["_out"]


def test_a_plan_score_change_is_diff(tmp_path, capsys):
    rc, v = run(tmp_path, capsys, b_kw={"plan_score": "11.0"})
    assert rc == 1 and v["output_plans.xml.gz"] == "DIFF"


def test_b_shifted_event_is_diff(tmp_path, capsys):
    rc, v = run(tmp_path, capsys, b_kw={"t2": "3.0"})
    assert rc == 1 and v["output_events.xml.gz"] == "DIFF"


def test_c_drt_statistic_change_is_diff(tmp_path, capsys):
    rc, v = run(tmp_path, capsys, b_kw={"drt": "6"})
    assert rc == 1 and v["drt_vehicle_stats_drt.csv"] == "DIFF"


ALLOW_ADMITS = ["--allow-field", "modular_tour_stats.csv:budget_urgency_admits"]


def test_d_allowed_row_change_is_equal(tmp_path, capsys):
    rc, v = run(tmp_path, capsys, b_kw={"modular": MODULAR.replace("admits;5", "admits;9")},
                extra=ALLOW_ADMITS)
    assert rc == 0 and v["modular_tour_stats.csv"].startswith("EQUAL")


def test_without_allow_the_same_change_is_diff(tmp_path, capsys):
    rc, v = run(tmp_path, capsys, b_kw={"modular": MODULAR.replace("admits;5", "admits;9")})
    assert rc == 1 and v["modular_tour_stats.csv"] == "DIFF"


def test_e_additional_non_allowed_row_change_is_diff(tmp_path, capsys):
    changed = MODULAR.replace("admits;5", "admits;9").replace("planned;10", "planned;11")
    rc, v = run(tmp_path, capsys, b_kw={"modular": changed}, extra=ALLOW_ADMITS)
    assert rc == 1 and v["modular_tour_stats.csv"] == "DIFF"


def test_allowed_row_only_in_b_is_accepted(tmp_path, capsys):
    rc, v = run(tmp_path, capsys, b_kw={"modular": MODULAR + "run_aborted;0\n"},
                extra=["--allow-field", "modular_tour_stats.csv:run_aborted"])
    assert rc == 0 and v["modular_tour_stats.csv"].startswith("EQUAL")


def test_non_allowed_extra_row_in_b_is_diff(tmp_path, capsys):
    rc, v = run(tmp_path, capsys, b_kw={"modular": MODULAR + "run_aborted;0\n"}, extra=ALLOW_ADMITS)
    assert rc == 1 and v["modular_tour_stats.csv"] == "DIFF"


def test_prefix_pattern_covers_added_and_changed_rows(tmp_path, capsys):
    a = MODULAR
    b = MODULAR + "chain_ratio_samples;0\nchain_ratio_p90;1.1\n"
    rc, v = run(tmp_path, capsys, a_kw={"modular": a}, b_kw={"modular": b},
                extra=["--allow-field", "modular_tour_stats.csv:chain_ratio_*"])
    assert rc == 0
    # the prefix must not swallow a different row
    rc, v = run(tmp_path / "x", capsys, a_kw={"modular": a},
                b_kw={"modular": b.replace("tours_planned;10", "tours_planned;11")},
                extra=["--allow-field", "modular_tour_stats.csv:chain_ratio_*"])
    assert rc == 1


def test_allow_field_by_column_name_masks_only_that_column(tmp_path, capsys):
    b_iters = ITERS.replace("0;10;3", "0;10;7")
    a = make_run(tmp_path / "a", "RUNA", "shareduse")
    b = make_run(tmp_path / "b", "RUNB", "shareduse")
    (b / "RUNB.shareduse_channel_stats_iterations.csv").write_text(b_iters)
    args = ["--arm", "shareduse", "--a", str(a), "--run-a", "RUNA", "--b", str(b), "--run-b", "RUNB"]
    assert cro.main(args) == 1
    assert cro.main(args + ["--allow-field", "shareduse_channel_stats_iterations.csv:chi_blocked_segments"]) == 0
    # a change in another column of the same file stays visible
    (b / "RUNB.shareduse_channel_stats_iterations.csv").write_text(ITERS.replace("0;10;3", "0;99;3"))
    assert cro.main(args + ["--allow-field", "shareduse_channel_stats_iterations.csv:chi_blocked_segments"]) == 1
    capsys.readouterr()


def test_missing_mandatory_file_is_missing_and_arm_lists_differ(tmp_path, capsys):
    a = make_run(tmp_path / "a", "RUNA", "baseline")
    b = make_run(tmp_path / "b", "RUNB", "baseline")
    (b / "RUNB.output_legs.csv.gz").unlink()
    args = ["--arm", "baseline", "--a", str(a), "--run-a", "RUNA", "--b", str(b), "--run-b", "RUNB"]
    assert cro.main(args) == 1
    assert "MISSING  output_legs.csv.gz" in capsys.readouterr().out
    assert cro.main(args + ["--allow-missing", "output_legs.csv.gz"]) == 0
    # a baseline run has no Shared-Use statistics: asking for the 1c arm is MISSING
    assert cro.main(["--arm", "shareduse", *args[2:]]) == 1
    # and the carrier file is mandatory for baseline only
    (a / "RUNA.output_carriers.xml.gz").unlink()
    (b / "RUNB.output_legs.csv.gz").write_bytes((a / "RUNA.output_legs.csv.gz").read_bytes())
    assert cro.main(args) == 1


def test_run_metadata_whole_file_exception(tmp_path, capsys):
    a = make_run(tmp_path / "a", "RUNA")
    b = make_run(tmp_path / "b", "RUNB")
    (a / "run_metadata.json").write_text('{"code_commit": "1605839"}')
    (b / "run_metadata.json").write_text('{"code_commit": "abc", "sim_end_s": 1}')
    args = ["--arm", "modular", "--a", str(a), "--run-a", "RUNA", "--b", str(b), "--run-b", "RUNB"]
    assert cro.main(args) == 1
    assert cro.main(args + ["--allow-file", "run_metadata.json"]) == 0
    assert "ALLOWED" in capsys.readouterr().out


def test_legacy_invocation_unchanged(tmp_path, capsys):
    a = make_run(tmp_path / "a", "RUNA", "baseline")
    b = make_run(tmp_path / "b", "RUNB", "baseline")
    (b / "RUNB.output_legs.csv.gz").unlink()   # not in the legacy list
    assert cro.main(["--a", str(a), "--run-a", "RUNA", "--b", str(b), "--run-b", "RUNB"]) == 0
    capsys.readouterr()


def _pair(tmp_path, arm="modular", b_modular=None):
    a = make_run(tmp_path / "a", "RUNA", arm)
    b = make_run(tmp_path / "b", "RUNB", arm, **({"modular": b_modular} if b_modular else {}))
    return a, b, ["--arm", arm, "--a", str(a), "--run-a", "RUNA", "--b", str(b), "--run-b", "RUNB"]


def test_run_metadata_on_one_side_only_is_missing(tmp_path, capsys):
    a, b, args = _pair(tmp_path)
    (b / "run_metadata.json").write_text("{}")
    assert cro.main(args) == 1
    assert "MISSING  run_metadata.json" in capsys.readouterr().out


@pytest.mark.parametrize("spec", ["modular_tour_stats.csv:*", "modular_tour_stats.csv:", ":x"])
def test_bare_star_and_empty_key_are_rejected(tmp_path, spec):
    a, b, args = _pair(tmp_path)
    with pytest.raises(SystemExit):
        cro.main(args + ["--allow-field", spec])


def test_allow_field_on_non_csv_or_uncompared_file_is_an_error(tmp_path):
    a, b, args = _pair(tmp_path)
    for spec in ("output_plans.xml.gz:score", "shareduse_channel_stats.csv:x"):
        with pytest.raises(SystemExit):
            cro.main(args + ["--allow-field", spec])


def test_pattern_kind_is_reported_and_unused_pattern_is_flagged(tmp_path, capsys):
    a, b, args = _pair(tmp_path, b_modular=MODULAR.replace("admits;5", "admits;9"))
    assert cro.main(args + ["--allow-field", "modular_tour_stats.csv:budget_urgency_admits",
                            "--allow-field", "modular_tour_stats.csv:nothing_here"]) == 0
    out = capsys.readouterr().out
    assert "row:budget_urgency_admits" in out
    assert "unused allow-field: modular_tour_stats.csv:nothing_here" in out


def test_key_hitting_column_and_row_is_ambiguous(tmp_path, capsys):
    ambiguous = "metric;value\nvalue;1\nx;2\n"
    a, b, args = _pair(tmp_path, b_modular=ambiguous.replace("x;2", "x;3"))
    (a / "RUNA.modular_tour_stats.csv").write_text(ambiguous)
    assert cro.main(args + ["--allow-field", "modular_tour_stats.csv:value"]) == 1
    assert "AMBIGUOUS" in capsys.readouterr().out


def test_run_id_is_masked_only_at_token_boundaries(tmp_path, capsys):
    # id 'ra' occurs inside 'iteration'; boundary masking must leave that word alone
    a = make_run(tmp_path / "a", "ra")
    b = make_run(tmp_path / "b", "rb")
    (b / "rb.modestats.csv").write_text("iteration;car\n0;0.9\n")   # real change
    rc = cro.main(["--arm", "modular", "--a", str(a), "--run-a", "ra", "--b", str(b), "--run-b", "rb"])
    assert rc == 1 and "DIFF     modestats.csv" in capsys.readouterr().out
    assert cro.main(["--arm", "modular", "--a", str(a), "--run-a", "ra", "--b", str(a), "--run-b", "ra"]) == 0


FREIGHT = ["output_events.xml.gz", "modestats.csv", "output_plans.xml.gz", "output_trips.csv.gz",
           "output_legs.csv.gz", "output_carriers.xml.gz"]


def _freight_run(d, rid, skip=()):
    d.mkdir(parents=True, exist_ok=True)
    for n in FREIGHT:
        if n in skip:
            continue
        text = _events(rid) if n == "output_events.xml.gz" else "x;y\n1;2\n"
        _write(d / ("%s.%s" % (rid, n)), text)
    return d


def _cmp(a, b, *extra, arm=None):
    argv = ["--a", str(a), "--run-a", "RUNA", "--b", str(b), "--run-b", "RUNB", *extra]
    return cro.main((["--arm", arm] if arm else []) + argv)


def test_freight_arm_requires_carriers_not_drt_stats(tmp_path, capsys):
    a, b = _freight_run(tmp_path / "a", "RUNA"), _freight_run(tmp_path / "b", "RUNB")
    assert _cmp(a, b, arm="freight") == 0
    capsys.readouterr()
    b2 = _freight_run(tmp_path / "b2", "RUNB", skip=("output_carriers.xml.gz",))
    assert _cmp(a, b2, arm="freight") == 1
    assert "MISSING" in capsys.readouterr().out


def test_shareduse_insertions_unaggregated_column_differs(tmp_path, capsys):
    ins = ("time_s;segment;vehicle;parcels;segments_other_delay_s\n"
           "1.0;s1;v1;2;5.0\n2.0;s2;v1;1;7.0\n")
    a = make_run(tmp_path / "a", "RUNA", "shareduse")
    b = make_run(tmp_path / "b", "RUNB", "shareduse")
    _write(a / "RUNA.shareduse_accepted_insertions.csv", ins)
    _write(b / "RUNB.shareduse_accepted_insertions.csv", ins)
    assert _cmp(a, b, arm="shareduse") == 0
    capsys.readouterr()
    _write(b / "RUNB.shareduse_accepted_insertions.csv", ins.replace(";7.0", ";7.5"))
    assert _cmp(a, b, arm="shareduse") == 1
    assert "DIFF     shareduse_accepted_insertions.csv" in capsys.readouterr().out


def test_same_file_set_one_sided_file(tmp_path, capsys):
    a, b = _freight_run(tmp_path / "a", "RUNA"), _freight_run(tmp_path / "b", "RUNB")
    (a / "sub").mkdir()
    assert _cmp(a, b, "--same-file-set", arm="freight") == 0
    capsys.readouterr()
    (b / "RUNB.extra.csv").write_text("x\n")
    assert _cmp(a, b, "--same-file-set", arm="freight") == 1
    assert "MISSING" in capsys.readouterr().out
    assert _cmp(a, b, "--same-file-set", "--allow-file", "extra.csv", arm="freight") == 0
