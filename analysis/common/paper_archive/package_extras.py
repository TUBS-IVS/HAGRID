"""Copy the non-run material each Lausitz paper's numbers depend on into <paper>/Simulation_Output.

    python -u package_extras.py --paper CIRP27 --dest "<...>/0626_CIRP27/Simulation_Output"
    python -u package_extras.py --paper CL27   --dest "<...>/0726_CityLogistics27/Simulation_Output"

Both: scripts/ (this archiver, verify_paper_numbers.py, cost function C snapshot at c57e72f via
`git show`, the KPI builder snapshot at HEAD for reference).
CIRP27: analysis/ = analysis/lausitz/paper-figures/{emissions-services,emissions-sos,
lce-scenario-section} (gitignored in the repo, so this copy is their only versioned home).
CL27: counterfactual/ = warm replay tooling + evaluation CSVs from C:\\h1c_cf.
"""
import argparse
import os
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
COST_COMMIT = "c57e72f"
COST_FILES = ["cost_model.py", "cost_parameters.csv", "economics.py", "common.py"]
IGNORE = shutil.ignore_patterns("__pycache__", "*.pyc", ".pytest_cache")


def git_show(rev_path, out):
    data = subprocess.run(["git", "-C", REPO, "show", rev_path], capture_output=True, check=True).stdout
    with open(out, "wb") as fh:
        fh.write(data)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--paper", required=True, choices=["CIRP27", "CL27"])
    ap.add_argument("--dest", required=True)
    a = ap.parse_args()

    scr = os.path.join(a.dest, "scripts")
    os.makedirs(scr, exist_ok=True)
    for f in ("archive_lausitz_runs.py", "runsets.py", "package_extras.py"):
        shutil.copy2(os.path.join(HERE, f), scr)
    shutil.copy2(os.path.join(HERE, "verify_paper_numbers.py"), a.dest)
    cm = os.path.join(scr, "cost_model_" + COST_COMMIT)
    os.makedirs(cm, exist_ok=True)
    for f in COST_FILES:
        git_show(f"{COST_COMMIT}:analysis/lausitz/kpi/{f}", os.path.join(cm, f))
    head = subprocess.run(["git", "-C", REPO, "rev-parse", "--short", "HEAD"], capture_output=True,
                          text=True, check=True).stdout.strip()
    kb = os.path.join(scr, "kpi_builder_" + head)
    if os.path.isdir(kb):
        shutil.rmtree(kb)
    shutil.copytree(os.path.join(REPO, "analysis", "lausitz", "kpi"), kb,
                    ignore=shutil.ignore_patterns("__pycache__", "*.pyc", "tests", "vendor", "data"))

    if a.paper == "CIRP27":
        src = os.path.join(REPO, "analysis", "lausitz", "paper-figures")
        for sub in ("emissions-services", "emissions-sos", "lce-scenario-section"):
            out = os.path.join(a.dest, "analysis", sub)
            if os.path.isdir(out):
                shutil.rmtree(out)
            shutil.copytree(os.path.join(src, sub), out, ignore=IGNORE)
    else:
        out = os.path.join(a.dest, "counterfactual")
        os.makedirs(out, exist_ok=True)
        for f in ("cf_eval_warm_all.csv", "cf_eval_warm_chi.csv", "cf_eval_cold_all.csv",
                  "cf_warm.py", "cf_eval_warm.py", "warm_config.py", "make_pop.py", "cf_run.py",
                  "cf_eval.py"):
            shutil.copy2(os.path.join(r"C:\h1c_cf", f), out)
    print("extras ->", a.dest, "| cost model @", COST_COMMIT, "| kpi builder @", head)
    return 0


if __name__ == "__main__":
    sys.exit(main())
