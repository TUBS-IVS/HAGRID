# Short test deploy on the sim PC: build C:\hkt\hagrid\simulation as a copy of the v2 clone's
# simulation folder WITHOUT outputs, sources and build, then check the uploaded JAR. Reads C:\lv2,
# writes only below C:\hkt. ASCII only.
param([string]$JarSha)
$ErrorActionPreference = 'Stop'
$src = 'C:\lv2\hagrid\simulation'
$dst = 'C:\hkt\hagrid\simulation'
'sim clock: ' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss')
New-Item -ItemType Directory -Force -Path $dst | Out-Null
$roboLog = 'C:\hkt\kt_robocopy.log'
robocopy $src $dst /E /R:1 /W:1 /NP /NFL /NDL /XD "$src\hagrid-matsim-output" "$src\hagrid-output" "$src\target" "$src\src" /XF 'hs_err_pid*.log' /LOG:$roboLog | Out-Null
'robocopy rc (below 8 = ok): ' + $LASTEXITCODE
if ($LASTEXITCODE -ge 8) { 'ABORT: robocopy failed'; exit 1 }
'top level of ' + $dst + ':'
Get-ChildItem $dst | ForEach-Object { '  ' + $_.Name }
$inSrc = @(Get-ChildItem "$src\input" -Recurse -File)
$inDst = @(Get-ChildItem "$dst\input" -Recurse -File)
'input files: source ' + $inSrc.Count + ' / copy ' + $inDst.Count + ' ; bytes ' + ($inSrc | Measure-Object Length -Sum).Sum + ' / ' + ($inDst | Measure-Object Length -Sum).Sum
foreach ($must in 'input\README.md', 'vmargs_lausitz.txt', 'logging\log4j2_runlocal.xml') {
    $mustPath = Join-Path $dst $must
    $must + ': ' + (Test-Path $mustPath)
}
'vmargs identical: ' + ((Get-FileHash "$src\vmargs_lausitz.txt").Hash -eq (Get-FileHash "$dst\vmargs_lausitz.txt").Hash)
$jarFile = Join-Path $dst 'target\hagrid-1.0-SNAPSHOT.jar'
if (Test-Path $jarFile) {
    $have = (Get-FileHash $jarFile -Algorithm SHA256).Hash
    'jar sha256: ' + $have + ' ; matches upload: ' + ($have -eq $JarSha.ToUpper())
    $javaExe = Join-Path $env:JAVA_HOME 'bin\java.exe'
    'java: ' + $javaExe
    # starter probe without the big heap: the class must load and refuse an incomplete spec
    $ErrorActionPreference = 'Continue'
    $probeOut = & $javaExe -Xmx512m '-Dhagrid.pipeline.root=.' -cp $jarFile hagrid.lausitz.drt.PrepareLausitzDrtInputs 'concept=drt_shareduse' 2>&1 | Select-Object -Last 4
    'starter probe exit ' + $LASTEXITCODE + ' (want non-zero, with a message about the spec):'
    $probeOut | ForEach-Object { '  ' + [string]$_ }
} else { 'jar: NOT uploaded yet' }
'java running now: ' + @(Get-Process java -ErrorAction SilentlyContinue).Count
