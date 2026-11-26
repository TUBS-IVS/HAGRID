@echo off
setlocal
rem ====================================================================================
rem TEILPLAN C, RE-RUN CHAIN L1r-L3r (Lausitz v2): full 250-iteration runs with B8b + ride cap
rem
rem Strings: the exact L1 / L2 / L3 strings (task-L-strings-report.md section 1,
rem task-L3-launch-report.md) plus the two user decisions of 2026-11-24:
rem rebalancingDepotZones=true (B8b, Spreetal) and drtEnforceRideCap=true (detour cap, option B).
rem Tags v2_L1r_base_f120 (drt_baseline f120), v2_L2r_1c_f140 (drt_sharedUse f140),
rem v2_L3r_1d_f130 (drt_modular f130). Gated by smoke S4 (task-S4-report.md). The arms run in
rem sequence; prepare and run use the same spec. Run dirs must be new (no overwrite). After each
rem prepare, drt_inputs.properties and freeze_links_patched.csv are copied into the log dir.
rem
rem CRASH TOLERANCE (as L3): if an attempt ends with exit != 0 (prepare or simulation) and there
rem is no kpis_long.csv, the run dir and the prepare dir are renamed to *_CRASH1, the step logs
rem to TAG_CRASH1_*, "ARM TAG RETRY after crash" is logged and prepare + run are repeated once
rem with the same spec. Never retry on exit 0, never retry twice. If a rename fails, no retry.
rem A failed arm does not stop the chain; the next arm starts.
rem
rem Python for the in-run KPI build: HAGRID_PYTHON_DIR (put first on PATH).
rem HAGRID_JAVA_EXE overrides java (dry run: Git true.exe or a counting fake java).
rem
rem Usage: gateLr_chain.bat
rem Outputs: this clone's hagrid\simulation\hagrid-matsim-output (HAGRID_OUTPUT_ROOT is
rem cleared on purpose); chain and step logs in hagrid-matsim-output\logs\Lr\.
rem Verdicts: OK / MATSIM_OK_KPI_MISSING / FAILED / PREPARE FAILED. End marker: LR CHAIN COMPLETE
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
set "LOGDIR=%V2SIM%\hagrid-matsim-output\logs\Lr"
if not exist "%LOGDIR%" mkdir "%LOGDIR%"
set "LOG=%LOGDIR%\Lr_chain.log"
set "ITERSUF=iter250_jsprit100"
set "BGDIR=C:\Users\Simrechner\hagrid-tools\vspbg\bg-run"
set "S_L1R=concept=drt_baseline,date=2025-05-13,fleetSize=120,maxIter=250,jspritIter=100,writeDashboard=true,chiThreshold=600,seed=1337,drtThreads=12,ptBus=true,drtFare=A,paxStopTimes=harmann,drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900,drtRequestOpen=18000,drtLastPickup=82800,drtStops=virtual,drtPaxMaxWalkM=2216,incomeDependentMoney=true,rideCongested=true,accessEgressNative=true,backgroundTraffic=%BGDIR%,fixFreezeLinks=true,rebalancingDepotZones=true,drtEnforceRideCap=true,tag=v2_L1r_base_f120"
set "S_L2R=concept=drt_shareduse,date=2025-05-13,fleetSize=140,maxIter=250,jspritIter=100,writeDashboard=true,chiThreshold=900,openDepots=all,seed=1337,drtThreads=12,ptBus=true,drtFare=A,parcelFareExempt=true,paxStopTimes=harmann,drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900,drtRequestOpen=18000,drtLastPickup=82800,drtStops=virtual,drtPaxMaxWalkM=2216,chiGateForm=marginal,depotLoading=additive,incomeDependentMoney=true,rideCongested=true,accessEgressNative=true,backgroundTraffic=%BGDIR%,fixFreezeLinks=true,rebalancingDepotZones=true,drtEnforceRideCap=true,tag=v2_L2r_1c_f140"
set "S_L3R=concept=drt_modular,date=2025-05-13,fleetSize=130,maxIter=250,jspritIter=100,writeDashboard=true,idleThreshold=0.02,openDepots=all,maxTourDuration=10800,budgetMode=selfref,budgetSmoothing=5,budgetHeadroom=0.15,budgetUrgencyLeadS=3600,seed=1337,drtThreads=12,ptBus=true,drtFare=A,paxStopTimes=harmann,drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900,drtRequestOpen=18000,drtLastPickup=82800,drtStops=virtual,drtPaxMaxWalkM=2216,modularDispatch=v2,incomeDependentMoney=true,rideCongested=true,accessEgressNative=true,backgroundTraffic=%BGDIR%,fixFreezeLinks=true,rebalancingDepotZones=true,drtEnforceRideCap=true,tag=v2_L3r_1d_f130"
echo [%DATE% %TIME%] LR CHAIN START - 3 run arms (full 250-iteration L1r/L2r/L3r with B8b + ride cap, one retry after a crash each), v2=%V2SIM% java=%JAVA_EXE% python=%PY_EXE% bg=%BGDIR% >> "%LOG%"
call :RUNARM "v2_L1r_base_f120" "%S_L1R%"
call :RUNARM "v2_L2r_1c_f140" "%S_L2R%"
call :RUNARM "v2_L3r_1d_f130" "%S_L3R%"
echo [%DATE% %TIME%] LR CHAIN COMPLETE >> "%LOG%"
endlocal
exit /b 0

:RUNARM
set "TAG=%~1"
set "SC=%~2"
set "ATTEMPT=1"
:ARMTRY
set "T_PREP=%DATE% %TIME%"
echo [%T_PREP%] ARM %TAG% START attempt %ATTEMPT% :: %SC% >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -cp "%JAR%" hagrid.lausitz.drt.PrepareLausitzDrtInputs "%SC%" >> "%LOGDIR%\%TAG%_prepare.log" 2>&1
set "RCP=%ERRORLEVEL%"
for /d %%D in ("hagrid-output\*_%TAG%") do (
  if exist "%%D\*drt_inputs.properties" copy /y "%%D\*drt_inputs.properties" "%LOGDIR%\" >nul
  if exist "%%D\freeze_links_patched.csv" copy /y "%%D\freeze_links_patched.csv" "%LOGDIR%\%TAG%_freeze_links_patched.csv" >nul
)
if not "%RCP%"=="0" (
  echo [%DATE% %TIME%] ARM %TAG% PREPARE FAILED - exit %RCP%, attempt %ATTEMPT%, see %TAG%_prepare.log >> "%LOG%"
  goto :ARMRETRY
)
set "T_SIM=%DATE% %TIME%"
echo [%T_SIM%] ARM %TAG% prepare ok, simulation start (attempt %ATTEMPT%) >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -jar "%JAR%" "%SC%" >> "%LOGDIR%\%TAG%_console.log" 2>&1
set "RC=%ERRORLEVEL%"
set "T_END=%DATE% %TIME%"
echo [%T_END%] ARM %TAG% WALL attempt=%ATTEMPT% prepare_start=%T_PREP% sim_start=%T_SIM% sim_end=%T_END% exit=%RC% >> "%LOG%"
set "KPI="
set "TRIPS="
for /d %%D in ("hagrid-matsim-output\*_%TAG%_%ITERSUF%") do (
  if exist "%%D\analysis\kpis_long.csv" set "KPI=1"
  if exist "%%D\*output_trips.csv*" set "TRIPS=1"
)
if not "%RC%"=="0" (
  echo [%DATE% %TIME%] ARM %TAG% FAILED - exit %RC%, attempt %ATTEMPT% >> "%LOG%"
  if not defined KPI goto :ARMRETRY
  exit /b 0
)
if defined KPI ( echo [%DATE% %TIME%] ARM %TAG% OK - exit 0, kpis_long.csv present, attempt %ATTEMPT% >> "%LOG%" & exit /b 0 )
if defined TRIPS ( echo [%DATE% %TIME%] ARM %TAG% MATSIM_OK_KPI_MISSING - exit 0, output_trips present, no kpis_long.csv, attempt %ATTEMPT% >> "%LOG%" & exit /b 0 )
echo [%DATE% %TIME%] ARM %TAG% FAILED - exit 0 but no output_trips and no kpis_long.csv, attempt %ATTEMPT% >> "%LOG%"
exit /b 0

:ARMRETRY
if not "%ATTEMPT%"=="1" (
  echo [%DATE% %TIME%] ARM %TAG% NO FURTHER RETRY - attempt %ATTEMPT% failed too >> "%LOG%"
  exit /b 0
)
set "RENFAIL="
for /d %%D in ("hagrid-matsim-output\*_%TAG%_%ITERSUF%") do (
  if exist "%%D_CRASH1" ( set "RENFAIL=1" ) else ( ren "%%D" "%%~nxD_CRASH1" || set "RENFAIL=1" )
)
for /d %%D in ("hagrid-output\*_%TAG%") do (
  if exist "%%D_CRASH1" ( set "RENFAIL=1" ) else ( ren "%%D" "%%~nxD_CRASH1" || set "RENFAIL=1" )
)
if exist "%LOGDIR%\%TAG%_prepare.log" ren "%LOGDIR%\%TAG%_prepare.log" "%TAG%_CRASH1_prepare.log"
if exist "%LOGDIR%\%TAG%_console.log" ren "%LOGDIR%\%TAG%_console.log" "%TAG%_CRASH1_console.log"
if defined RENFAIL (
  echo [%DATE% %TIME%] ARM %TAG% NO RETRY - renaming a run or prepare dir to _CRASH1 failed >> "%LOG%"
  exit /b 0
)
echo [%DATE% %TIME%] ARM %TAG% RETRY after crash - dirs renamed to *_CRASH1, attempt 2 with the same spec >> "%LOG%"
set "ATTEMPT=2"
goto :ARMTRY
