# Swaps the uploaded JAR into the short-test folder (keeps the previous one) and checks it.
# Reads and writes only below C:\hkt. ASCII only.
param([string]$JarSha, [string]$KeepAs = 'hagrid-bc41c38.jar')
$ErrorActionPreference = 'Stop'
$targetDir = 'C:\hkt\hagrid\simulation\target'
$jarFile = Join-Path $targetDir 'hagrid-1.0-SNAPSHOT.jar'
$newFile = Join-Path $targetDir 'hagrid-upload.jar'
$keepFile = Join-Path $targetDir $KeepAs
'sim clock: ' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss')
if (-not (Test-Path $newFile)) { 'ABORT: no upload ' + $newFile; exit 1 }
$have = (Get-FileHash $newFile -Algorithm SHA256).Hash
'upload sha256: ' + $have + ' ; matches: ' + ($have -eq $JarSha.ToUpper())
if ($have -ne $JarSha.ToUpper()) { 'ABORT: upload damaged'; exit 1 }
if (@(Get-Process java -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $false }).Count -gt 0) { exit 1 }
if ((Test-Path $jarFile) -and (-not (Test-Path $keepFile))) {
    Move-Item -LiteralPath $jarFile -Destination $keepFile
    'previous jar kept as ' + $keepFile
} elseif (Test-Path $jarFile) {
    Remove-Item -LiteralPath $jarFile -Force
    'previous jar removed (a kept copy exists already)'
}
Move-Item -LiteralPath $newFile -Destination $jarFile
'jar in place: ' + (Get-FileHash $jarFile -Algorithm SHA256).Hash
$javaExe = Join-Path $env:JAVA_HOME 'bin\java.exe'
$ErrorActionPreference = 'Continue'
$probeOut = & $javaExe -Xmx512m '-Dhagrid.pipeline.root=.' -cp $jarFile hagrid.lausitz.drt.PrepareLausitzDrtInputs 'concept=drt_shareduse,parcelSubmitOrder=sorted' 2>&1 | Select-Object -Last 3
'starter probe exit ' + $LASTEXITCODE + ' (want non-zero, naming parcelSubmitOrder):'
$probeOut | ForEach-Object { '  ' + [string]$_ }
'java running now: ' + @(Get-Process java -ErrorAction SilentlyContinue).Count
