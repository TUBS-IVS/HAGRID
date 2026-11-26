import importlib.util
from pathlib import Path

_spec = importlib.util.spec_from_file_location(
    "kpi_before_after", Path(__file__).with_name("kpi_before_after.py"))
kba = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(kba)

HEADER = "run_id;study_area;scenario;operation_mode;kpi_group;kpi_name;value;unit;source"


def _long(path, rows):
    lines = [HEADER] + ["R;lausitz;S;conventional;%s;%s;%s;%s;src" % r for r in rows]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return path


def _pair(tmp_path):
    old = _long(tmp_path / "old.csv", [
        ("passenger", "drt_rides", "9143", "trips"),
        ("passenger", "wait_mean", "709.39", "s"),
        ("fleet", "drive_h", "100", "h"),
        ("meta", "gone_kpi", "1", "flag"),
        ("fleet", "label", "abc", "-"),
    ])
    new = _long(tmp_path / "new.csv", [
        ("passenger", "drt_rides", "9143", "trips"),
        ("passenger", "wait_mean", "709.390", "s"),     # same number, other spelling
        ("fleet", "drive_h", "110", "h"),
        ("meta", "added_kpi", "2", "flag"),
        ("fleet", "label", "abd", "-"),
    ])
    return old, new


def test_compare_classifies_changed_only_old_only_new(tmp_path):
    old, new = _pair(tmp_path)
    res = kba.compare(kba.read_long(old), kba.read_long(new))
    by = {(r["kpi_group"], r["kpi_name"]): r for r in res}
    assert set(by) == {("fleet", "drive_h"), ("meta", "gone_kpi"),
                       ("meta", "added_kpi"), ("fleet", "label")}
    d = by[("fleet", "drive_h")]
    assert d["status"] == "changed"
    assert d["old"] == "100" and d["new"] == "110"
    assert d["diff"] == 10.0
    assert abs(d["rel"] - 0.10) < 1e-12
    assert by[("meta", "gone_kpi")]["status"] == "only_old"
    assert by[("meta", "gone_kpi")]["new"] == ""
    assert by[("meta", "added_kpi")]["status"] == "only_new"
    assert by[("fleet", "label")]["status"] == "changed"
    assert by[("fleet", "label")]["diff"] is None


def test_directory_argument_reads_kpis_long(tmp_path):
    d = tmp_path / "run"
    d.mkdir()
    _long(d / "kpis_long.csv", [("passenger", "drt_rides", "1", "trips")])
    assert kba.read_long(d)[("passenger", "drt_rides", 0)]["value"] == "1"


def test_duplicate_names_are_kept_apart(tmp_path):
    old = _long(tmp_path / "o.csv", [("g", "k", "1", "u"), ("g", "k", "2", "u")])
    new = _long(tmp_path / "n.csv", [("g", "k", "1", "u"), ("g", "k", "3", "u")])
    res = kba.compare(kba.read_long(old), kba.read_long(new))
    assert len(res) == 1 and res[0]["old"] == "2" and res[0]["new"] == "3"


def test_main_prints_ascii_table(tmp_path, capsys):
    old, new = _pair(tmp_path)
    assert kba.main([str(old), str(new)]) == 0
    out = capsys.readouterr().out
    out.encode("ascii")
    assert "changed;fleet;drive_h;100;110;10;0.1;h" in out
    assert "only_old;meta;gone_kpi;1;;;;flag" in out
    assert "4 rows differ" in out


def test_nan_equals_nan_and_empty_equals_empty(tmp_path):
    old = _long(tmp_path / "o.csv", [("e", "rev", "nan", "EUR"), ("e", "blank", "", "-")])
    new = _long(tmp_path / "n.csv", [("e", "rev", "nan", "EUR"), ("e", "blank", "", "-")])
    assert kba.compare(kba.read_long(old), kba.read_long(new)) == []


def test_duplicate_key_warns_on_stderr(tmp_path, capsys):
    old = _long(tmp_path / "o.csv", [("g", "k", "1", "u"), ("g", "k", "2", "u")])
    new = _long(tmp_path / "n.csv", [("g", "k", "1", "u")])
    kba.main([str(old), str(new)])
    err = capsys.readouterr().err
    assert "WARNING" in err and "g.k" in err and "2 times" in err


def test_header_says_source_is_not_compared(tmp_path, capsys):
    old, new = _pair(tmp_path)
    kba.main([str(old), str(new)])
    assert "source column is not compared" in capsys.readouterr().out
