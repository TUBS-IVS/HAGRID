@echo off
setlocal
rem ====================================================================================
rem GATE B SMOKE CHAIN (Lausitz v2, end of Teilplan B; plan section "Gate am Ende von
rem Teilplan B (nur Smokes)", Spec section 5 gate rule)
rem
rem v2 JAR only, maxIter=3, seed 1337, drtThreads=12, jspritIter=100, date 2025-05-13.
rem Operating points = Gate A strings (baseline f120 chi 600, 1c f140 chi 900 openDepots=all,
rem 1d f130 selfref budget) plus drtThreads=12, as the Gate A v2 arms gA_v2_base/1c/1d.
rem   *_off      all switches off -> compared with the Gate A22 v2 arms (tools/compare_run_outputs.py;
rem              allowed: drt_rebalancing_ticks.csv, drt_homing_residual.csv, run_metadata keys,
rem              fingerprint version)
rem   single     one new B switch on, the others off (effect smoke)
rem   *_combo    all applicable B switches + the three fidelity switches on
rem ptBus / drtFare=A single-switch evidence is reused from gate B3 (not repeated).
rem drtFare=B and drtAscOffset share one arm (controller ruling). drtMaxPickupDelayS stays unset.
rem 1c with drtStops=virtual needs parcelFareExempt=true (parser rule, final review I1).
rem
rem Order: per concept the _off arm first (it pays that concept's jsprit cache miss of the
rem new JAR, ~90-100 min on the Sim), baseline block, then 1c, then 1d. A failing arm is logged
rem and the chain continues. Arm verdicts: OK = exit 0 and analysis\kpis_long.csv present;
rem MATSIM_OK_KPI_MISSING = output_trips present but no kpis_long.csv; FAILED otherwise.
rem Each arm logs a WALL line (prepare start, simulation start, simulation end) for the
rem 1d v2-vs-legacy wall-time check.
rem
rem Python for the KPI build: set HAGRID_PYTHON_DIR to the folder holding a python.exe with
rem the KPI dependencies; the chain puts it first on PATH (scheduled-task PATH would resolve
rem the Store alias otherwise).
rem
rem Usage: gateB_chain.bat
rem Outputs: this clone's hagrid\simulation\hagrid-matsim-output (HAGRID_OUTPUT_ROOT is
rem cleared on purpose); chain and arm logs in hagrid-matsim-output\logs\gateB\.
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
set "LOGDIR=%V2SIM%\hagrid-matsim-output\logs\gateB"
if not exist "%LOGDIR%" mkdir "%LOGDIR%"
set "LOG=%LOGDIR%\gateB_chain.log"
set "S_BASE=concept=drt_baseline,date=2025-05-13,fleetSize=120,maxIter=3,jspritIter=100,writeDashboard=true,chiThreshold=600,seed=1337,drtThreads=12"
set "S_1C=concept=drt_shareduse,date=2025-05-13,fleetSize=140,maxIter=3,jspritIter=100,writeDashboard=true,chiThreshold=900,openDepots=all,seed=1337,drtThreads=12"
set "S_1D=concept=drt_modular,date=2025-05-13,idleThreshold=0.02,jspritIter=100,writeDashboard=true,openDepots=all,maxIter=3,fleetSize=130,maxTourDuration=10800,budgetMode=selfref,budgetSmoothing=5,budgetHeadroom=0.15,budgetUrgencyLeadS=3600,seed=1337,drtThreads=12"
set "K_FID=incomeDependentMoney=true,rideCongested=true,accessEgressNative=true"
set "K_DET=drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900"
set "K_WIN=drtRequestOpen=18000,drtLastPickup=82800"
set "K_VIRT=drtStops=virtual,drtPaxMaxWalkM=2216"
echo [%DATE% %TIME%] GATEB CHAIN START - 15 arms, v2=%V2SIM% java=%JAVA_EXE% python=%PY_EXE% >> "%LOG%"
call :RUNARM "gB_base_off" "%S_BASE%,tag=gB_base_off"
call :RUNARM "gB_base_harmann" "%S_BASE%,paxStopTimes=harmann,tag=gB_base_harmann"
call :RUNARM "gB_base_detour" "%S_BASE%,%K_DET%,tag=gB_base_detour"
call :RUNARM "gB_base_window" "%S_BASE%,%K_WIN%,tag=gB_base_window"
call :RUNARM "gB_base_virtual" "%S_BASE%,%K_VIRT%,tag=gB_base_virtual"
call :RUNARM "gB_base_fareB" "%S_BASE%,drtFare=B,drtAscOffset=-1.0,tag=gB_base_fareB"
call :RUNARM "gB_base_combo" "%S_BASE%,ptBus=true,drtFare=A,paxStopTimes=harmann,%K_DET%,%K_WIN%,%K_VIRT%,%K_FID%,tag=gB_base_combo"
call :RUNARM "gB_1c_off" "%S_1C%,tag=gB_1c_off"
call :RUNARM "gB_1c_marginal" "%S_1C%,chiGateForm=marginal,tag=gB_1c_marginal"
call :RUNARM "gB_1c_additive" "%S_1C%,depotLoading=additive,tag=gB_1c_additive"
call :RUNARM "gB_1c_virtual" "%S_1C%,%K_VIRT%,parcelFareExempt=true,tag=gB_1c_virtual"
call :RUNARM "gB_1c_combo" "%S_1C%,ptBus=true,drtFare=B,parcelFareExempt=true,paxStopTimes=harmann,%K_DET%,%K_WIN%,%K_VIRT%,chiGateForm=marginal,depotLoading=additive,%K_FID%,tag=gB_1c_combo"
call :RUNARM "gB_1d_off" "%S_1D%,tag=gB_1d_off"
call :RUNARM "gB_1d_v2" "%S_1D%,modularDispatch=v2,tag=gB_1d_v2"
call :RUNARM "gB_1d_combo" "%S_1D%,ptBus=true,drtFare=A,paxStopTimes=harmann,%K_DET%,%K_WIN%,%K_VIRT%,modularDispatch=v2,%K_FID%,tag=gB_1d_combo"
echo [%DATE% %TIME%] GATEB CHAIN COMPLETE >> "%LOG%"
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
