# Starts kt_chain.ps1 detached via WMI (survives the ssh session) and checks after 20 s that it
# lives. -DryRun passes the switch on. ASCII only.
param([switch]$DryRun, [switch]$JavaProbe)
$ErrorActionPreference = 'Stop'
$psExe = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe"
$cmdLine = $psExe + ' -NoProfile -ExecutionPolicy Bypass -File C:\hkt\kt_chain.ps1'
$logFile = 'C:\hkt\kt\kt_chain.log'
if ($DryRun) { $cmdLine = $cmdLine + ' -DryRun'; $logFile = 'C:\hkt\kt_dry\kt_chain.log' }
if ($JavaProbe) { $cmdLine = $cmdLine + ' -JavaProbe'; $logFile = 'C:\hkt\kt_probe\kt_chain.log' }
$res = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = $cmdLine; CurrentDirectory = 'C:\hkt' }
'WMI ReturnValue ' + $res.ReturnValue + ' ; process id ' + $res.ProcessId
Start-Sleep -Seconds 20
$alive = @(Get-CimInstance Win32_Process -Filter ('ProcessId = ' + $res.ProcessId)).Count
'chain process alive after 20 s: ' + $alive
'--- log'
Get-Content -LiteralPath $logFile -ErrorAction SilentlyContinue
