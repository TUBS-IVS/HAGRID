# -*- coding: utf-8 -*-
"""Unpacks kt_results.zip from the sim PC (sim/kt_pack.ps1).

Compress-Archive of PowerShell 5.1 stores backslashes as path separators, which unzip refuses
with a non-zero exit; this rewrites them. Stdlib only.

Fetch and evaluate, from the repo root (the target folder must be short: the dev PC has
LongPathsEnabled=0 and the leg tables sit three levels deep):
    scp analysis/lausitz/kurztests/sim/kt_pack.ps1 sim:C:/hkt/kt_pack.ps1
    ssh sim "powershell -NoProfile -ExecutionPolicy Bypass -File C:/hkt/kt_pack.ps1"
    scp sim:C:/hkt/kt/kt_results.zip <dir>/kt_results.zip
    python -I -u analysis/lausitz/kurztests/kt_unpack.py <dir>/kt_results.zip <dir>/data
    python -I -u analysis/lausitz/kurztests/kt_order_eval.py <dir>/data
"""
import sys
import zipfile


def main():
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    with zipfile.ZipFile(sys.argv[1]) as z:
        infos = z.infolist()
        for info in infos:
            info.filename = info.filename.replace("\\", "/")
            if info.filename.startswith("/") or ".." in info.filename.split("/"):
                print("refused entry: " + info.filename)
                return 1
            z.extract(info, sys.argv[2])
    print("extracted %d entries to %s" % (len(infos), sys.argv[2]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
