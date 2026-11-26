@echo off
setlocal
rem ====================================================================================
rem GATE C CHAIN 2 (Lausitz v2, Teilplan C): drtOff smoke, window-on bg prepare, KPI rebuilds
rem
rem v2 JAR only, maxIter=3, seed 1337, jspritIter=100, date 2025-05-13. Steps in order:
rem   1 cC_nodrt       C9 smoke: drt_baseline without DRT (drtOff=true) + backgroundTraffic,
rem                    prepare + run + in-run KPI build (pairs with cC_base_bg)
rem   2 cC_bgwin_prep  PREPARE ONLY: Gate B baseline string + backgroundTraffic + operating
rem                    window 05:00 / 23:00 -> return reserve and service end from the
rem                    background profile; drt_inputs.properties copied into the log dir
rem   3 KPI rebuilds   build_kpis.py (same command as the in-run trigger) on six existing
rem                    outputs, written to <run dir>\analysis_c10a (existing analysis\ is
rem                    left alone; a step whose analysis_c10a exists is skipped)
rem
rem The bg directory holds VSP-derived data and lives outside every git tree
rem (C:\Users\Simrechner\hagrid-tools\vspbg\bg-run on the Sim PC).
rem A failing step is logged and the chain continues. Verdicts:
rem   run arm:   OK / MATSIM_OK_KPI_MISSING / FAILED / PREPARE FAILED
rem   prepare:   PREP_OK / PREPARE FAILED
rem   KPI:       KPI_OK / KPI_MISSING / KPI_FAILED / KPI_NO_RUN_DIR / KPI_SKIPPED
rem
rem Python for the KPI build: set HAGRID_PYTHON_DIR to the folder holding a python.exe with
rem the KPI dependencies; the chain puts it first on PATH (scheduled-task PATH would resolve
rem the Store alias otherwise). HAGRID_JAVA_EXE / HAGRID_PYTHON_EXE override the executables
rem (dry run: Git true.exe for both).
rem
rem Usage: gateC2_chain.bat
rem Outputs: this clone's hagrid\simulation\hagrid-matsim-output (HAGRID_OUTPUT_ROOT is
rem cleared on purpose); chain and step logs in hagrid-matsim-output\logs\gateC2\.
rem ====================================================================================
cd /d "%~dp0..\..\..\hagrid\simulation"
set "V2SIM=%CD%"
for %%R in ("%V2SIM%\..\..") do set "REPO=%%~fR"
set "KPI_PY=%REPO%\analysis\lausitz\kpi\build_kpis.py"
set "JAVA_EXE="
if defined HAGRID_JAVA_EXE if exist "%HAGRID_JAVA_EXE%" set "JAVA_EXE=%HAGRID_JAVA_EXE%"
if not defined JAVA_EXE if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not defined JAVA_EXE for %%J in (java.exe) do set "JAVA_EXE=%%~$PATH:J"
if not defined JAVA_EXE ( echo No java.exe found & exit /b 1 )
if defined HAGRID_PYTHON_DIR (
  if not exist "%HAGRID_PYTHON_DIR%\python.exe" ( echo No python.exe in HAGRID_PYTHON_DIR=%HAGRID_PYTHON_DIR% & exit /b 1 )
  set "PATH=%HAGRID_PYTHON_DIR%;%PATH%"
)
set "PY_EXE="
if defined HAGRID_PYTHON_EXE if exist "%HAGRID_PYTHON_EXE%" set "PY_EXE=%HAGRID_PYTHON_EXE%"
if not defined PY_EXE for %%P in (python.exe) do set "PY_EXE=%%~$PATH:P"
set "GIT_EXE="
for %%G in (git.exe) do set "GIT_EXE=%%~$PATH:G"
set "JAVA_TOOL_OPTIONS="
set "_JAVA_OPTIONS="
set "JDK_JAVA_OPTIONS="
set "HAGRID_OUTPUT_ROOT="
set "JAR=target\hagrid-1.0-SNAPSHOT.jar"
if not exist "%JAR%" ( echo JAR not found %V2SIM%\%JAR% & exit /b 1 )
if not exist "vmargs_lausitz.txt" ( echo vmargs not found %V2SIM%\vmargs_lausitz.txt & exit /b 1 )
if not exist "%KPI_PY%" ( echo KPI builder not found %KPI_PY% & exit /b 1 )
set "LOGDIR=%V2SIM%\hagrid-matsim-output\logs\gateC2"
if not exist "%LOGDIR%" mkdir "%LOGDIR%"
set "LOG=%LOGDIR%\gateC2_chain.log"
set "S_BASE=concept=drt_baseline,date=2025-05-13,fleetSize=120,maxIter=3,jspritIter=100,writeDashboard=true,chiThreshold=600,seed=1337,drtThreads=12"
set "S_NODRT=concept=drt_baseline,date=2025-05-13,maxIter=3,jspritIter=100,writeDashboard=true,chiThreshold=600,seed=1337,drtOff=true"
set "BGDIR=C:\Users\Simrechner\hagrid-tools\vspbg\bg-run"
echo [%DATE% %TIME%] GATEC2 CHAIN START - 1 run arm, 1 prepare, 6 KPI rebuilds, v2=%V2SIM% java=%JAVA_EXE% python=%PY_EXE% bg=%BGDIR% >> "%LOG%"
if defined GIT_EXE ( echo [%DATE% %TIME%] GIT on PATH: %GIT_EXE% >> "%LOG%" ) else ( echo [%DATE% %TIME%] GIT NOT on PATH >> "%LOG%" )
if defined GIT_EXE call :GITPROBE
call :RUNARM "cC_nodrt" "%S_NODRT%,backgroundTraffic=%BGDIR%,tag=cC_nodrt"
call :PREPONLY "cC_bgwin_prep" "%S_BASE%,backgroundTraffic=%BGDIR%,drtRequestOpen=18000,drtLastPickup=82800,tag=cC_bgwin_prep"
call :KPIREBUILD "cC_base_bg"
call :KPIREBUILD "cC_1c_bg"
call :KPIREBUILD "cC_1d_bg"
call :KPIREBUILD "cC_base_off"
call :KPIREBUILD "gB_base_virtual"
call :KPIREBUILD "gB_base_window"
echo [%DATE% %TIME%] GATEC2 CHAIN COMPLETE >> "%LOG%"
endlocal
exit /b 0

:GITPROBE
"%GIT_EXE%" -C "%REPO%\analysis\lausitz\kpi" merge-base --is-ancestor 5b1171a 2912a21 >> "%LOGDIR%\git_probe.log" 2>&1
echo [%DATE% %TIME%] GIT probe: merge-base --is-ancestor 5b1171a 2912a21 rc=%ERRORLEVEL% (0 = ancestor) >> "%LOG%"
exit /b 0

:RUNARM
set "TAG=%~1"
set "SC=%~2"
set "T_PREP=%DATE% %TIME%"
echo [%T_PREP%] ARM %TAG% START :: %SC% >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -cp "%JAR%" hagrid.lausitz.drt.PrepareLausitzDrtInputs "%SC%" >> "%LOGDIR%\%TAG%_prepare.log" 2>&1
if errorlevel 1 ( echo [%DATE% %TIME%] ARM %TAG% PREPARE FAILED - see %TAG%_prepare.log >> "%LOG%" & exit /b 0 )
set "T_SIM=%DATE% %TIME%"
echo [%T_SIM%] ARM %TAG% prepare ok, simulation start >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -jar "%JAR%" "%SC%" >> "%LOGDIR%\%TAG%_console.log" 2>&1
set "RC=%ERRORLEVEL%"
set "T_END=%DATE% %TIME%"
echo [%T_END%] ARM %TAG% WALL prepare_start=%T_PREP% sim_start=%T_SIM% sim_end=%T_END% exit=%RC% >> "%LOG%"
set "KPI="
set "TRIPS="
for /d %%D in ("hagrid-matsim-output\*_%TAG%_iter3_jsprit100") do (
  if exist "%%D\analysis\kpis_long.csv" set "KPI=1"
  if exist "%%D\*output_trips.csv*" set "TRIPS=1"
)
if not "%RC%"=="0" ( echo [%DATE% %TIME%] ARM %TAG% FAILED - exit %RC% >> "%LOG%" & exit /b 0 )
if defined KPI ( echo [%DATE% %TIME%] ARM %TAG% OK - exit 0, kpis_long.csv present >> "%LOG%" & exit /b 0 )
if defined TRIPS ( echo [%DATE% %TIME%] ARM %TAG% MATSIM_OK_KPI_MISSING - exit 0, output_trips present, no kpis_long.csv >> "%LOG%" & exit /b 0 )
echo [%DATE% %TIME%] ARM %TAG% FAILED - exit 0 but no output_trips and no kpis_long.csv >> "%LOG%"
exit /b 0

:PREPONLY
set "TAG=%~1"
set "SC=%~2"
set "T_PREP=%DATE% %TIME%"
echo [%T_PREP%] ARM %TAG% PREPARE-ONLY START :: %SC% >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -cp "%JAR%" hagrid.lausitz.drt.PrepareLausitzDrtInputs "%SC%" >> "%LOGDIR%\%TAG%_prepare.log" 2>&1
set "RC=%ERRORLEVEL%"
set "T_END=%DATE% %TIME%"
echo [%T_END%] ARM %TAG% WALL prepare_start=%T_PREP% prepare_end=%T_END% exit=%RC% >> "%LOG%"
for /d %%D in ("hagrid-output\*_%TAG%") do if exist "%%D\*drt_inputs.properties" copy /y "%%D\*drt_inputs.properties" "%LOGDIR%\" >nul
if not "%RC%"=="0" ( echo [%DATE% %TIME%] ARM %TAG% PREPARE FAILED - exit %RC%, see %TAG%_prepare.log >> "%LOG%" & exit /b 0 )
echo [%DATE% %TIME%] ARM %TAG% PREP_OK - exit 0, no simulation by design >> "%LOG%"
exit /b 0

:KPIREBUILD
set "TAG=%~1"
set "RD="
for /d %%D in ("hagrid-matsim-output\*_%TAG%_iter3_jsprit100") do set "RD=%%~fD"
if not defined RD ( echo [%DATE% %TIME%] KPI %TAG% KPI_NO_RUN_DIR - no hagrid-matsim-output\*_%TAG%_iter3_jsprit100 >> "%LOG%" & exit /b 0 )
set "OUTK=%RD%\analysis_c10a"
if exist "%OUTK%" ( echo [%DATE% %TIME%] KPI %TAG% KPI_SKIPPED - %OUTK% exists already >> "%LOG%" & exit /b 0 )
if not defined PY_EXE ( echo [%DATE% %TIME%] KPI %TAG% KPI_FAILED - no python.exe >> "%LOG%" & exit /b 0 )
set "T_K=%DATE% %TIME%"
echo [%T_K%] KPI %TAG% START :: run_dir=%RD% out_dir=%OUTK% >> "%LOG%"
"%PY_EXE%" -X faulthandler -u "%KPI_PY%" --run-dir "%RD%" --out-dir "%OUTK%" >> "%LOGDIR%\%TAG%_kpi.log" 2>&1
set "RC=%ERRORLEVEL%"
if not "%RC%"=="0" (
  echo [%DATE% %TIME%] KPI %TAG% attempt 1 exit %RC% - retrying once >> "%LOG%"
  "%PY_EXE%" -X faulthandler -u "%KPI_PY%" --run-dir "%RD%" --out-dir "%OUTK%" >> "%LOGDIR%\%TAG%_kpi.log" 2>&1
)
if not "%RC%"=="0" set "RC=%ERRORLEVEL%"
set "T_END=%DATE% %TIME%"
echo [%T_END%] KPI %TAG% WALL start=%T_K% end=%T_END% exit=%RC% >> "%LOG%"
if not "%RC%"=="0" ( echo [%DATE% %TIME%] KPI %TAG% KPI_FAILED - exit %RC%, see %TAG%_kpi.log >> "%LOG%" & exit /b 0 )
if exist "%OUTK%\kpis_long.csv" ( echo [%DATE% %TIME%] KPI %TAG% KPI_OK - exit 0, analysis_c10a\kpis_long.csv present >> "%LOG%" & exit /b 0 )
echo [%DATE% %TIME%] KPI %TAG% KPI_MISSING - exit 0 but no analysis_c10a\kpis_long.csv >> "%LOG%"
exit /b 0
