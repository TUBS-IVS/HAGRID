# Collects the small result tables of the short-test arms into one zip for download.
# Reads the run folders, writes only below <KtRoot>\kt\results and <KtRoot>\kt\kt_results.zip.
# ASCII only. Usage: powershell -NoProfile -ExecutionPolicy Bypass -File kt_pack.ps1
param(
    [string]$KtRoot = 'C:\hkt',
    [string]$Prefix = 'kt',
    [int]$FirstIter = 8,
    [int]$LastIter = 12
)
$ErrorActionPreference = 'Stop'

$outRoot = Join-Path $KtRoot 'hagrid\simulation\hagrid-matsim-output'
$workDir = Join-Path $KtRoot $Prefix
$stageDir = Join-Path $workDir 'results'
$zipPath = Join-Path $workDir ($Prefix + '_results.zip')
if (-not (Test-Path $outRoot)) { throw ('no output root: ' + $outRoot) }

# Run-level tables, matched by the end of the file name (<runId>.<suffix>).
$suffixList = @(
    'drt_customer_stats_drt.csv',
    'drt_vehicle_stats_drt.csv',
    'shareduse_channel_stats.csv',
    'shareduse_channel_stats_iterations.csv',
    'shareduse_detour_min.csv',
    'stopwatch.csv',
    'drt_events_filtered.txt',
    'output_drt_legs_drt.csv',
    'output_drt_rejections_drt.csv'
)

if (Test-Path $stageDir) { Remove-Item -LiteralPath $stageDir -Recurse -Force }
New-Item -ItemType Directory -Force $stageDir | Out-Null

$runDirs = @(Get-ChildItem $outRoot -Directory | Where-Object { $_.Name -match ('_' + $Prefix + '_[a-z0-9]+_s\d+_iter\d+_jsprit\d+$') })
'run folders found: ' + $runDirs.Count
foreach ($runDir in $runDirs) {
    if ($runDir.Name -notmatch ('_(' + $Prefix + '_[a-z0-9]+_s\d+)_iter')) { continue }
    $armTag = $Matches[1]
    $armDest = Join-Path $stageDir $armTag
    $itersDest = Join-Path $armDest 'iters'
    New-Item -ItemType Directory -Force $itersDest | Out-Null
    $copied = 0
    $absent = @()
    foreach ($suffix in $suffixList) {
        $hits = @(Get-ChildItem $runDir.FullName -File | Where-Object { $_.Name.EndsWith('.' + $suffix) })
        if ($hits.Count -eq 0) { $absent += $suffix; continue }
        Copy-Item -LiteralPath $hits[0].FullName -Destination (Join-Path $armDest $hits[0].Name)
        $copied++
    }
    $metaFile = Join-Path $runDir.FullName 'run_metadata.json'
    if (Test-Path $metaFile) { Copy-Item -LiteralPath $metaFile -Destination $armDest; $copied++ }
    $legCount = 0
    for ($iterNo = $FirstIter; $iterNo -le $LastIter; $iterNo++) {
        $itDir = Join-Path $runDir.FullName ('ITERS\it.' + $iterNo)
        if (-not (Test-Path $itDir)) { continue }
        $legFiles = @(Get-ChildItem $itDir -File | Where-Object { $_.Name.EndsWith('.drt_legs_drt.csv') })
        if ($legFiles.Count -eq 0) { continue }
        Copy-Item -LiteralPath $legFiles[0].FullName -Destination (Join-Path $itersDest ('it' + $iterNo + '.drt_legs_drt.csv'))
        $legCount++
    }
    '  ' + $armTag + ' : ' + $copied + ' run tables, ' + $legCount + ' iteration leg tables' + $(if ($absent.Count -gt 0) { ' ; MISSING: ' + ($absent -join ', ') } else { '' })
}

# Chain log and flight-recorder extracts.
$chainDest = Join-Path $stageDir '_chain'
New-Item -ItemType Directory -Force $chainDest | Out-Null
$extraFiles = @(Get-ChildItem $workDir -File | Where-Object { $_.Name -eq ($Prefix + '_chain.log') -or $_.Name -like '*_jfr_*.txt' })
foreach ($extraFile in $extraFiles) { Copy-Item -LiteralPath $extraFile.FullName -Destination $chainDest }
'  _chain : ' + $extraFiles.Count + ' files'

if (Test-Path $zipPath) { Remove-Item -LiteralPath $zipPath -Force }
Compress-Archive -Path (Join-Path $stageDir '*') -DestinationPath $zipPath
'zip: ' + $zipPath + ' , MB ' + [math]::Round((Get-Item $zipPath).Length / 1MB, 1)
'KT PACK END'
