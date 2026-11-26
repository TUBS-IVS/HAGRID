# Transferability demand band: LMD_BASELINE on every demand level, sequentially.
#
# Background: PANDA/docs/transferability.md. The band used to be ONE-SIDED, because the
# transferred model sat ~22 % above the only external anchor (BIEK 2020) for reasons
# unknown: central = model, low = model pulled onto the anchor (x0.819).
#
# B7/B8 found the cause -- the OSM residential floor-area proxy billed untyped
# buildings (barns, outbuildings) as single-family homes, which hits a sparsely-tagged
# region far harder than Hannover. Since PANDA derives residential floor area from the
# Zensus 2022 building stock, the transferred level lands ON the anchor (+0.9 %). The
# band is therefore no longer a bias correction but a SYMMETRIC sensitivity around a
# central level that is now anchored:
#
#   low     = x0.90   5,461 parcels  (hagrid/simulation/input/lausitz/demand/level_low)
#   central = x1.00   6,058 parcels  (.../demand/level_central)
#   high    = x1.10   6,642 parcels  (.../demand/level_high)
#
# +/-10 % covers the anchor's own imprecision (itself a modelled, not measured,
# quantity) plus the blind model error (bootstrap CI 7.5-13 % wMAPE). The two-sided
# band also makes the demand elasticity two-sided; the previous pair could only
# measure the response downwards.
#
# Superseded inputs are archived, never overwritten, because committed results point at
# them: level_osm_* are the OSM-proxy levels behind the band result in 14e1c9c, and
# level_ctrsnap_* are the Zensus levels behind the bandz_* results -- they still placed
# residual demand by centroid snap (fixed 2026-07-28, PANDA distribution.py). The counts
# above are the post-fix exports; the bandz_* numbers on record came from level_ctrsnap_*.
# Re-running the band on the fixed inputs is a separate decision: the fix moves 12.6 % of
# the parcels spatially at an unchanged level, and the km-based KPIs sit at or below the
# measured solver noise floor anyway (seed test, 2026-07-28).
#
# The run TAG carries the level so output directories preserve which input produced them.
#
# LausitzPaths.lmdDemandShapefile() is hard-wired to one path, so the active level
# is copied into place before each run. The level is carried in the run TAG, so
# the output directory name preserves which input produced it.
#
# Runs detached; laptop sleep WILL kill it (see feedback-drt-runs-operational).

# Failure handling (Audit RUN-03): the loop runs inside try/finally. Whatever happens -- a level
# whose run exits non-zero, a missing level file, a staging error, Ctrl+C -- the finally block
# stages level_central back and verifies the active shapefile family by SHA-256 against the
# CANONICAL level_central family (not against the state before the loop: a previous aborted run
# may have left a non-central level active). The script then exits 1 if anything went wrong.
#
# -Root        repo root (default: derived from the script location, runs\lausitz\ -> two
#              levels up, so a worktree stages its own inputs -- Audit RUN-04). Probes point
#              it at a temp tree.
# -RunCommand  per-level run command, called as & $RunCommand $lvl; its $LASTEXITCODE is the
#              level's exit code. Default = the real mvn call. Probes replace it.
param(
    [string] $Root = '',
    [scriptblock] $RunCommand = $null
)

$ErrorActionPreference = 'Continue'
if (-not $Root) { $Root = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent }
$root = $Root
Write-Output "repo root: $root"
Set-Location $root

$env:MAVEN_OPTS = '-Xmx16g -Xms4g -Dhagrid.log.dir=hagrid-output/logs --add-opens java.base/java.lang=ALL-UNNAMED'
$demand = Join-Path $root 'hagrid\simulation\input\lausitz\demand'
$dbf = 'hagrid_parcel_demand_2025-05-13_(Tuesday).dbf'

if (-not $RunCommand) {
    $RunCommand = {
        param($lvl)
        & mvn -pl :hagrid exec:java `
            "-Dexec.mainClass=hagrid.core.simulation.HAGRIDSimulationRunner" `
            "-Dexec.args=concept=LMD_BASELINE,date=2025-05-13,maxIter=0,jspritIter=100,tag=bandz_$lvl,writeDashboard=true"
    }
}

# Copies the level family into place and verifies EVERY file by hash, not by size: .dbf
# records are fixed-width, so both levels have the same byte length (same row count, same
# schema) and size proves nothing about content. Throws on any problem.
function Set-ActiveLevel([string] $lvl) {
    $src = Join-Path $demand "level_$lvl"
    if (-not (Test-Path $src)) { throw "MISSING $src" }
    $files = @(Get-ChildItem $src -File)
    if (-not ($files | Where-Object { $_.Name -eq $dbf })) { throw "MISSING $dbf in $src" }
    foreach ($f in $files) { Copy-Item $f.FullName -Destination $demand -Force -ErrorAction Stop }
    foreach ($f in $files) {
        $hStaged = (Get-FileHash (Join-Path $demand $f.Name) -Algorithm SHA256).Hash
        $hWanted = (Get-FileHash $f.FullName -Algorithm SHA256).Hash
        if ($hStaged -ne $hWanted) {
            throw "STAGING MISMATCH for level_$lvl $($f.Name) -- staged $($hStaged.Substring(0,16)) != $($hWanted.Substring(0,16))"
        }
    }
    $h = (Get-FileHash (Join-Path $demand $dbf) -Algorithm SHA256).Hash
    Write-Output "active demand verified: level_$lvl sha256=$($h.Substring(0,16))"
}

$failed = $false
try {
    foreach ($lvl in @('central', 'low', 'high')) {
        Write-Output "=== BAND LEVEL $lvl  START $(Get-Date -Format s) ==="
        Set-ActiveLevel $lvl
        $global:LASTEXITCODE = 0
        & $RunCommand $lvl
        $rc = $LASTEXITCODE
        Write-Output "=== BAND LEVEL $lvl  EXIT=$rc  END $(Get-Date -Format s) ==="
        if ($rc -ne 0) { $failed = $true; Write-Output "LEVEL $lvl FAILED (exit $rc)" }
    }
}
catch {
    $failed = $true
    Write-Output "ERROR: $($_.Exception.Message) -- aborting the band"
}
finally {
    # Always leave level_central active, verified against the canonical level_central family.
    try { Set-ActiveLevel 'central'; Write-Output "RESTORED level_central" }
    catch { $failed = $true; Write-Output "RESTORE FAILED: $($_.Exception.Message)" }
}

if ($failed) { Write-Output "BAND_FAILED $(Get-Date -Format s)"; exit 1 }
Write-Output "ALL_DONE $(Get-Date -Format s)"
