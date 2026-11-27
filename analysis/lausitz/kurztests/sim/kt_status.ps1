# Read-only status of the short-test chain. ASCII only.
'sim clock: ' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss')
'chain processes: ' + @(Get-CimInstance Win32_Process -Filter "Name='powershell.exe'" | Where-Object { $_.ProcessId -ne $PID -and $_.CommandLine -like '*kt_chain.ps1*' }).Count + ' ; java: ' + @(Get-Process java -ErrorAction SilentlyContinue).Count + ' ; lock: ' + (Test-Path 'C:\hkt\kt\lock')
$running = @(Get-ScheduledTask -ErrorAction SilentlyContinue | Where-Object { $_.TaskName -like 'HAGRID*' })
foreach ($taskItem in $running) { 'task ' + $taskItem.TaskName + ' : ' + $taskItem.State }
'--- chain log (last 40)'
Get-Content -LiteralPath 'C:\hkt\kt\kt_chain.log' -ErrorAction SilentlyContinue | Select-Object -Last 40
'--- iterations per arm'
Get-ChildItem 'C:\hkt\hagrid\simulation\hagrid-matsim-output' -Directory -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '_kt_' } | ForEach-Object {
    $itDir = Join-Path $_.FullName 'ITERS'
    $maxIt = -1
    if (Test-Path $itDir) { Get-ChildItem $itDir -Directory | ForEach-Object { $num = [int]($_.Name -replace '^it\.', ''); if ($num -gt $maxIt) { $maxIt = $num } } }
    '  ' + $_.Name + ' : last it.' + $maxIt
}
