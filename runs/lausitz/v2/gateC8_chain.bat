@echo off
setlocal
rem ====================================================================================
rem GATE C8 SMOKE CHAIN (Lausitz v2, Teilplan C task C8: 3-iteration smokes with
rem background traffic)
rem
rem v2 JAR only, maxIter=3, seed 1337, drtThreads=12, jspritIter=100, date 2025-05-13.
rem Operating points = the Gate B strings S_BASE / S_1C / S_1D (baseline f120 chi 600,
rem 1c f140 chi 900 openDepots=all, 1d f130 selfref budget). No other v2 switch
rem (controller ruling C8-a).
rem   cC_*_bg      backgroundTraffic on (C2 output directory bg-run, bg-1, --mode run)
rem   cC_base_off  all off -> compared with gB_base_off (allowed diffs only)
rem
rem The bg directory holds VSP-derived data and lives outside every git tree
rem (C:\Users\Simrechner\hagrid-tools\vspbg\bg-run on the Sim PC).
rem A failing arm is logged and the chain continues. Arm verdicts: OK = exit 0 and
rem analysis\kpis_long.csv present; MATSIM_OK_KPI_MISSING = output_trips present but no
rem kpis_long.csv; FAILED otherwise. Each arm logs a WALL line (prepare start,
rem simulation start, simulation end).
rem
rem Python for the KPI build: set HAGRID_PYTHON_DIR to the folder holding a python.exe with
rem the KPI dependencies; the chain puts it first on PATH (scheduled-task PATH would resolve
rem the Store alias otherwise).
rem
rem Usage: gateC8_chain.bat
rem Outputs: this clone's hagrid\simulation\hagrid-matsim-output (HAGRID_OUTPUT_ROOT is
rem cleared on purpose); chain and arm logs in hagrid-matsim-output\logs\gateC8\.
rem ====================================================================================
cd /d "%~dp0..\..\..\hagrid\simulation"
set "V2SIM=%CD%"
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
for %%P in (python.exe) do set "PY_EXE=%%~$PATH:P"
set "JAVA_TOOL_OPTIONS="
set "_JAVA_OPTIONS="
set "JDK_JAVA_OPTIONS="
set "HAGRID_OUTPUT_ROOT="
set "JAR=target\hagrid-1.0-SNAPSHOT.jar"
if not exist "%JAR%" ( echo JAR not found %V2SIM%\%JAR% & exit /b 1 )
if not exist "vmargs_lausitz.txt" ( echo vmargs not found %V2SIM%\vmargs_lausitz.txt & exit /b 1 )
set "LOGDIR=%V2SIM%\hagrid-matsim-output\logs\gateC8"
if not exist "%LOGDIR%" mkdir "%LOGDIR%"
set "LOG=%LOGDIR%\gateC8_chain.log"
set "S_BASE=concept=drt_baseline,date=2025-05-13,fleetSize=120,maxIter=3,jspritIter=100,writeDashboard=true,chiThreshold=600,seed=1337,drtThreads=12"
set "S_1C=concept=drt_shareduse,date=2025-05-13,fleetSize=140,maxIter=3,jspritIter=100,writeDashboard=true,chiThreshold=900,openDepots=all,seed=1337,drtThreads=12"
set "S_1D=concept=drt_modular,date=2025-05-13,idleThreshold=0.02,jspritIter=100,writeDashboard=true,openDepots=all,maxIter=3,fleetSize=130,maxTourDuration=10800,budgetMode=selfref,budgetSmoothing=5,budgetHeadroom=0.15,budgetUrgencyLeadS=3600,seed=1337,drtThreads=12"
set "BGDIR=C:\Users\Simrechner\hagrid-tools\vspbg\bg-run"
echo [%DATE% %TIME%] GATEC8 CHAIN START - 4 arms, v2=%V2SIM% java=%JAVA_EXE% python=%PY_EXE% bg=%BGDIR% >> "%LOG%"
call :RUNARM "cC_base_bg" "%S_BASE%,backgroundTraffic=%BGDIR%,tag=cC_base_bg"
call :RUNARM "cC_1c_bg" "%S_1C%,backgroundTraffic=%BGDIR%,tag=cC_1c_bg"
call :RUNARM "cC_1d_bg" "%S_1D%,backgroundTraffic=%BGDIR%,tag=cC_1d_bg"
call :RUNARM "cC_base_off" "%S_BASE%,tag=cC_base_off"
echo [%DATE% %TIME%] GATEC8 CHAIN COMPLETE >> "%LOG%"
endlocal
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
