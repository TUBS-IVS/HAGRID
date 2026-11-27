"""Collision scan for PowerShell scripts: variables that differ only by case, and assignments to
automatic variables. Usage: python -I scan_ps_vars.py <file.ps1> [...]"""
import re
import sys

AUTO = {"pid", "host", "input", "args", "error", "home", "matches", "profile", "pwd", "this",
        "event", "sender", "psitem", "foreach", "switch", "myinvocation", "true", "false", "null",
        "lastexitcode", "_", "env", "executioncontext", "pshome", "psversiontable", "stacktrace"}
READ_ONLY_OK = {"pid", "true", "false", "null", "lastexitcode", "_", "env"}

for path in sys.argv[1:]:
    with open(path, encoding="ascii") as f:
        lines = f.readlines()
    code = []
    for line in lines:
        if line.lstrip().startswith("#"):
            continue
        code.append(line)
    text = "".join(code)
    names = re.findall(r"\$([A-Za-z_][A-Za-z0-9_]*)", text)
    groups = {}
    for n in names:
        groups.setdefault(n.lower(), set()).add(n)
    clashes = {k: v for k, v in groups.items() if len(v) > 1}
    assigned = set(m.lower() for m in re.findall(r"\$([A-Za-z_][A-Za-z0-9_]*)\s*(?:=|\+=|\+\+)(?!=)", text))
    params = set(m.lower() for m in re.findall(r"\[[a-z\[\]]+\]\$([A-Za-z_][A-Za-z0-9_]*)", text))
    auto_hits = sorted((assigned | params) & (AUTO - READ_ONLY_OK))
    used_auto = sorted(set(groups) & AUTO)
    print(path.split("/")[-1].split("\\")[-1])
    print("  variables: %d ; case clashes: %s" % (len(groups), clashes if clashes else "none"))
    print("  automatic variables assigned or used as parameter: %s" % (auto_hits if auto_hits else "none"))
    print("  automatic variables referenced: %s" % used_auto)
