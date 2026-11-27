# Stops a WAITING kt_chain.ps1 (refuses when an arm has started) and clears its lock. ASCII only.
$ErrorActionPreference = 'Stop'
$chainLog = 'C:\hkt\kt\kt_chain.log'
$lines = @(Get-Content -LiteralPath $chainLog -ErrorAction SilentlyContinue)
if (@($lines | Where-Object { $_ -match ' ARM ' }).Count -gt 0) { 'REFUSED: an arm has already started'; exit 1 }
$chains = @(Get-CimInstance Win32_Process -Filter "Name='powershell.exe'" | Where-Object { $_.ProcessId -ne $PID -and $_.CommandLine -like '*kt_chain.ps1*' })
'waiting chain processes: ' + $chains.Count
foreach ($chainProc in $chains) {
    Stop-Process -Id $chainProc.ProcessId -Force
    'stopped ' + $chainProc.ProcessId
}
Start-Sleep -Seconds 2
if (Test-Path 'C:\hkt\kt\lock') { Remove-Item 'C:\hkt\kt\lock' -Force; 'lock removed' }
Add-Content -LiteralPath $chainLog -Value ((Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + ' STOPPED while waiting (restart with a changed arm list)') -Encoding Ascii
'left: ' + @(Get-CimInstance Win32_Process -Filter "Name='powershell.exe'" | Where-Object { $_.ProcessId -ne $PID -and $_.CommandLine -like '*kt_chain.ps1*' }).Count
