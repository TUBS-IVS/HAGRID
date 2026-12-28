@echo off
setlocal EnableDelayedExpansion
rem Run 2025-2035 demand scenarios and build one dashboard from completed runs.
rem Usage: runs\hannover\run_demand_decade.bat [scenario ...]
rem Choose trend, saturation or boom. Append -infill or -suburban for land use variants.
rem The script reads configs/decade-<scenario>.json and writes runs/decade-<scenario>.
rem Use export-day to transfer selected days to the simulation.

cd /d "%~dp0..\.."
set "PYTHONPATH=hagrid\demand\model\src"
set "SCENARIOS=%*"
if "%SCENARIOS%"=="" set "SCENARIOS=trend saturation boom"
set "RC=0"
set "RUNS="

for %%S in (%SCENARIOS%) do (
  echo === Scenario %%S
  rem Keep previous command lines and completed run directories usable.
  set "CONFIG=%%S"
  set "CONFIG=!CONFIG:saettigung=saturation!"
  set "CONFIG=!CONFIG:-innen=-infill!"
  if exist "hagrid\demand\runs\decade-%%S\annual_dashboard.html" (
    echo Reusing completed run decade-%%S
    call set "RUNS=%%RUNS%% --run %%S=hagrid\demand\runs\decade-%%S"
  ) else (
    python -m hagrid_demand baseline run --config "hagrid\demand\model\configs\decade-!CONFIG!.json" --run-id "decade-%%S"
    if errorlevel 1 (
      set "RC=1"
      echo Scenario %%S failed
    ) else (
      call set "RUNS=%%RUNS%% --run %%S=hagrid\demand\runs\decade-%%S"
    )
  )
)

rem Report partial failures even if the remaining scenarios produced a dashboard.
if "%RUNS%"=="" goto :end
python -m hagrid_demand baseline decade-dashboard %RUNS% --out "hagrid\demand\runs\decade_dashboard.html"
if errorlevel 1 (
  set "RC=1"
) else (
  echo Decade dashboard: hagrid\demand\runs\decade_dashboard.html
)

:end
echo EXIT_CODE=%RC%
endlocal & exit /b %RC%
