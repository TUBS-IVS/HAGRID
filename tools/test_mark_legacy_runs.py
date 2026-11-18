import importlib.util
from pathlib import Path

_spec = importlib.util.spec_from_file_location(
    "mark_legacy_runs", Path(__file__).with_name("mark_legacy_runs.py"))
mlr = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mlr)


def _run(root, name, files=(), dirs=()):
    d = root / name
    d.mkdir(parents=True)
    for f in files:
        (d / f).write_text("x")
    for sub in dirs:
        (d / sub).mkdir(parents=True)
    return d


def _root(tmp_path):
    root = tmp_path / "out"
    root.mkdir()
    _run(root, "A_iter250_jsprit100", dirs=["ITERS/it.250"])            # finished, legacy
    _run(root, "B_iter250_jsprit100", files=["x.output_plans.xml.gz"])  # finished via plans
    _run(root, "C_iter250_jsprit100", dirs=["ITERS/it.3"])              # aborted
    _run(root, "D_iter250_jsprit100", files=["run_metadata.json"], dirs=["ITERS/it.250"])
    _run(root, "E_iter250_jsprit100", files=[mlr.MARKER], dirs=["ITERS/it.250"])
    _run(root, "F_iter250_jsprit100")                                   # empty
    _run(root, "G_noiter", dirs=["ITERS/it.7"])                         # no iter in name
    return root


def test_detection(tmp_path):
    root = _root(tmp_path)
    to_mark, unfinished = mlr.scan(root)
    assert {(p.name, r) for p, r in to_mark} == {
        ("A_iter250_jsprit100", "ITERS/it.250"),
        ("B_iter250_jsprit100", "output_plans"),
    }
    assert [p.name for p in unfinished] == ["C_iter250_jsprit100", "G_noiter"]


def test_dry_run_writes_nothing(tmp_path):
    root = _root(tmp_path)
    assert mlr.main([str(root)]) == 0
    assert [p.parent.name for p in root.rglob(mlr.MARKER)] == ["E_iter250_jsprit100"]
    assert not (root / "A_iter250_jsprit100" / mlr.MARKER).exists()


def test_apply_writes_marker_only_on_finished(tmp_path):
    root = _root(tmp_path)
    assert mlr.main([str(root), "--apply"]) == 0
    assert (root / "A_iter250_jsprit100" / mlr.MARKER).exists()
    assert (root / "B_iter250_jsprit100" / mlr.MARKER).exists()
    assert not (root / "C_iter250_jsprit100" / mlr.MARKER).exists()
    assert not (root / "D_iter250_jsprit100" / mlr.MARKER).exists()
    assert not (root / "F_iter250_jsprit100" / mlr.MARKER).exists()
    # second pass finds nothing new
    assert mlr.scan(root)[0] == []
