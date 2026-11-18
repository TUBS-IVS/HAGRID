@echo off
rem Detached wrapper for the 1c chi=600 detour rerun queue. Catches any unhandled
rem PowerShell exception that the script's own log would not see.
rem Paths are relative to this file (%~dp0 = runs\lausitz\), so the wrapper works in any clone.
if not exist "%~dp0..\..\hagrid\simulation\hagrid-output\logs" mkdir "%~dp0..\..\hagrid\simulation\hagrid-output\logs"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0queue_chi_detour_rerun.ps1" > "%~dp0..\..\hagrid\simulation\hagrid-output\logs\chi_detour_queue_wrapper.log" 2>&1
echo QUEUE_WRAPPER_EXIT=%ERRORLEVEL%
