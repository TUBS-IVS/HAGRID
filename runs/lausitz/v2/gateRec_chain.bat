@echo off
setlocal
rem ====================================================================================
rem 1c RUN WITH THE ACCEPTED-INSERTION RECORD (Lausitz v2; pattern of gateL3rr_chain.bat)
rem
rem Spec: the L2r string of gateLr_chain.bat, unchanged but for the tag. The record
rem (shareduse_accepted_insertions.csv, AcceptedInsertionLog) is always on and only reads the
rem schedule, so the run is L2r on a JAR that also writes that file.
rem
rem 1. Smoke v2_Srec_1c_f140: the same spec with maxIter=3.
rem 2. GATE: the smoke must have written shareduse_accepted_insertions.csv, kpis_long.csv with
rem    insertions_accepted and analysis\kpi_insertions.csv (the KPI build of this clone reads the
rem    new file under the Sim's Python). Otherwise the chain stops before the long run.
rem 3. Run v2_L2rec_1c_f140: 250 iterations.
rem
rem CRASH TOLERANCE (as L3): if an attempt ends with exit != 0 (prepare or simulation) and there
rem is no kpis_long.csv, the run dir and the prepare dir are renamed to *_CRASH1, the step logs
rem to TAG_CRASH1_*, "ARM TAG RETRY after crash" is logged and prepare + run are repeated once
rem with the same spec. Never retry on exit 0, never retry twice. If a rename fails, no retry.
rem
rem Python for the in-run KPI build: HAGRID_PYTHON_DIR (put first on PATH).
rem HAGRID_JAVA_EXE overrides java (dry run: Git true.exe or a counting fake java).
rem
rem Usage: gateRec_chain.bat
rem Outputs: this clone's hagrid\simulation\hagrid-matsim-output (HAGRID_OUTPUT_ROOT is
rem cleared on purpose); chain and step logs in hagrid-matsim-output\logs\Rec\.
rem Verdicts: OK / MATSIM_OK_KPI_MISSING / FAILED / PREPARE FAILED / GATE FAILED.
rem End marker: REC CHAIN COMPLETE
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
set "LOGDIR=%V2SIM%\hagrid-matsim-output\logs\Rec"
if not exist "%LOGDIR%" mkdir "%LOGDIR%"
set "LOG=%LOGDIR%\Rec_chain.log"
set "BGDIR=C:\Users\Simrechner\hagrid-tools\vspbg\bg-run"
set "S_SMOKE=concept=drt_shareduse,date=2025-05-13,fleetSize=140,maxIter=3,jspritIter=100,writeDashboard=true,chiThreshold=900,openDepots=all,seed=1337,drtThreads=12,ptBus=true,drtFare=A,parcelFareExempt=true,paxStopTimes=harmann,drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900,drtRequestOpen=18000,drtLastPickup=82800,drtStops=virtual,drtPaxMaxWalkM=2216,chiGateForm=marginal,depotLoading=additive,incomeDependentMoney=true,rideCongested=true,accessEgressNative=true,backgroundTraffic=%BGDIR%,fixFreezeLinks=true,rebalancingDepotZones=true,drtEnforceRideCap=true,tag=v2_Srec_1c_f140"
set "S_FULL=concept=drt_shareduse,date=2025-05-13,fleetSize=140,maxIter=250,jspritIter=100,writeDashboard=true,chiThreshold=900,openDepots=all,seed=1337,drtThreads=12,ptBus=true,drtFare=A,parcelFareExempt=true,paxStopTimes=harmann,drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900,drtRequestOpen=18000,drtLastPickup=82800,drtStops=virtual,drtPaxMaxWalkM=2216,chiGateForm=marginal,depotLoading=additive,incomeDependentMoney=true,rideCongested=true,accessEgressNative=true,backgroundTraffic=%BGDIR%,fixFreezeLinks=true,rebalancingDepotZones=true,drtEnforceRideCap=true,tag=v2_L2rec_1c_f140"
echo [%DATE% %TIME%] REC CHAIN START - smoke, gate, 1 run arm (L2r spec, JAR with the accepted-insertion record), v2=%V2SIM% java=%JAVA_EXE% python=%PY_EXE% bg=%BGDIR% >> "%LOG%"
set "ITERSUF=iter3_jsprit100"
call :RUNARM "v2_Srec_1c_f140" "%S_SMOKE%"
set "GATE=ok"
set "SMOKEDIR="
for /d %%D in ("hagrid-matsim-output\*_v2_Srec_1c_f140_iter3_jsprit100") do set "SMOKEDIR=%%D"
if not defined SMOKEDIR set "GATE=no smoke output dir"
if defined SMOKEDIR if not exist "%SMOKEDIR%\*shareduse_accepted_insertions.csv" set "GATE=no shareduse_accepted_insertions.csv"
if defined SMOKEDIR if not exist "%SMOKEDIR%\analysis\kpi_insertions.csv" set "GATE=no analysis\kpi_insertions.csv"
if defined SMOKEDIR if exist "%SMOKEDIR%\analysis\kpis_long.csv" (
  findstr /c:";insertions_accepted;" "%SMOKEDIR%\analysis\kpis_long.csv" >nul || set "GATE=kpis_long.csv without insertions_accepted"
) else (
  set "GATE=no analysis\kpis_long.csv"
)
if not "%GATE%"=="ok" (
  echo [%DATE% %TIME%] GATE FAILED - %GATE% - the 250-iteration run is NOT started >> "%LOG%"
  echo [%DATE% %TIME%] REC CHAIN COMPLETE >> "%LOG%"
  endlocal
  exit /b 2
)
echo [%DATE% %TIME%] GATE OK - record, KPI rows and insertion table present in %SMOKEDIR% >> "%LOG%"
set "ITERSUF=iter250_jsprit100"
call :RUNARM "v2_L2rec_1c_f140" "%S_FULL%"
echo [%DATE% %TIME%] REC CHAIN COMPLETE >> "%LOG%"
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
