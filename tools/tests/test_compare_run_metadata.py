"""Probes for tools/compare_run_metadata.py (structural run_metadata.json comparison)."""
import importlib.util
import json
from pathlib import Path

_spec = importlib.util.spec_from_file_location(
    "crm", Path(__file__).resolve().parents[1] / "compare_run_metadata.py")
crm = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(crm)


def _run(tmp_path, capsys, a, b, *allow):
    fa, fb = tmp_path / "a.json", tmp_path / "b.json"
    fa.write_text(json.dumps(a))
    fb.write_text(json.dumps(b))
    argv = ["--a", str(fa), "--b", str(fb)]
    for k in allow:
        argv += ["--allow", k]
    rc = crm.main(argv)
    return rc, capsys.readouterr().out


def test_allowed_key_differs(tmp_path, capsys):
    rc, out = _run(tmp_path, capsys, {"code_commit": "a1", "n": 1}, {"code_commit": "b2", "n": 1},
                   "code_commit")
    assert rc == 0 and "ALLOWED  code_commit" in out and "EQUAL    n" in out


def test_unallowed_key_differs(tmp_path, capsys):
    rc, out = _run(tmp_path, capsys, {"code_commit": "a1"}, {"code_commit": "b2"})
    assert rc == 1 and "DIFF     code_commit" in out


def test_key_missing_on_one_side(tmp_path, capsys):
    rc, out = _run(tmp_path, capsys, {"x": 1, "y": 2}, {"x": 1}, "y")
    assert rc == 1 and "MISSING  y" in out


def test_nested_key_path(tmp_path, capsys):
    a = {"jspritCache": {"key": "k1", "hit": True}}
    b = {"jspritCache": {"key": "k2", "hit": True}}
    rc, out = _run(tmp_path, capsys, a, b, "jspritCache.key")
    assert rc == 0 and "ALLOWED  jspritCache.key" in out and "EQUAL    jspritCache.hit" in out
    b["jspritCache"]["hit"] = False
    rc, out = _run(tmp_path, capsys, a, b, "jspritCache.key")
    assert rc == 1 and "DIFF     jspritCache.hit" in out


def test_bool_vs_int_differs(tmp_path, capsys):
    rc, out = _run(tmp_path, capsys, {"n": 1}, {"n": True})
    assert rc == 1 and "DIFF     n" in out
    rc, out = _run(tmp_path, capsys, {"n": 1}, {"n": 1.0})
    assert rc == 1 and "DIFF     n" in out
    rc, out = _run(tmp_path, capsys, {"z": 0}, {"z": False})
    assert rc == 1 and "DIFF     z" in out


def test_literal_dot_key_vs_nested_differs(tmp_path, capsys):
    rc, out = _run(tmp_path, capsys, {"a.b": 3}, {"a": {"b": 3}})
    assert rc == 1
    rc, out = _run(tmp_path, capsys, {"a.b": 1, "a": {"b": 2}}, {"a.b": 1, "a": {"b": 3}})
    assert rc == 1 and "DIFF" in out
