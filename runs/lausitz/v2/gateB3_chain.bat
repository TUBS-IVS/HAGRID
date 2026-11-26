@echo off
setlocal
rem ====================================================================================
rem GATE B3 SMOKE CHAIN (Lausitz v2, Teilplan B, Task B3; Spec section 5 step 2)
rem
rem Spike reconciliation: the v2 keys ptBus / drtFare=A must reproduce the bus and fare-A
rem spike smokes (uncommitted spike clone C:\hbus on the Sim, base c9075bb, switched by
rem -Dhagrid.spike.bus / -Dhagrid.spike.drtFareA):
rem   b3_bus    ptBus=true                 vs spike bus_smoke_i3
rem   b3_busA   ptBus=true,drtFare=A       vs spike fareA_smoke_i3
rem Effect smoke (no spike counterpart): fare A plus all three fidelity switches.
rem   b3_eff    ptBus=true,drtFare=A,incomeDependentMoney=true,rideCongested=true,
rem             accessEgressNative=true
rem
rem Operating point = the spike's scenario string (bus_chain.bat / fare_chain.bat BASE):
rem   concept=drt_baseline,date=2025-05-13,fleetSize=120,jspritIter=100,seed=1337,maxIter=3
rem chiThreshold (600), openDepots (all) and drt ASC = pt ASC are the defaults in both.
rem Only differences: drtThreads=12 explicit (= the spike's 12 from ActiveProcessorCount=12),
rem and kpiDashboard left at its default true (the spike set false); the KPI build runs after
rem the simulation and does not touch the MATSim outputs.
rem
rem All arms: @vmargs_lausitz.txt, Prepare + Run (prepared inputs are re-made: fingerprint
rem v2-2), unique tags b3_*. b3_bus pays the jsprit cache miss of the new JAR (~90 min on the
rem Sim), the other two hit the cache. A failing arm is logged and the chain continues.
rem Arm verdicts: OK = exit 0 and analysis\kpis_long.csv present; MATSIM_OK_KPI_MISSING =
rem output_trips present but no kpis_long.csv (KPI build failed); FAILED otherwise.
rem
rem Python for the KPI build: the scheduled task's PATH resolves "python" to the Store alias
rem (gate A22: exit 9009, no kpis_long.csv). Set HAGRID_PYTHON_DIR to the folder holding a
rem python.exe with the KPI dependencies; the chain puts it first on PATH.
rem
rem Usage: gateB3_chain.bat
rem Outputs: this clone's hagrid\simulation\hagrid-matsim-output (HAGRID_OUTPUT_ROOT is
rem cleared on purpose); chain and arm logs in hagrid-matsim-output\logs\gateB3\.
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
set "LOGDIR=%V2SIM%\hagrid-matsim-output\logs\gateB3"
if not exist "%LOGDIR%" mkdir "%LOGDIR%"
set "LOG=%LOGDIR%\gateB3_chain.log"
set "S_BASE=concept=drt_baseline,date=2025-05-13,fleetSize=120,jspritIter=100,seed=1337,maxIter=3,drtThreads=12"
echo [%DATE% %TIME%] GATEB3 CHAIN START - 3 arms, v2=%V2SIM% java=%JAVA_EXE% python=%PY_EXE% >> "%LOG%"
call :RUNARM "b3_bus" "%S_BASE%,ptBus=true,tag=b3_bus"
call :RUNARM "b3_busA" "%S_BASE%,ptBus=true,drtFare=A,tag=b3_busA"
call :RUNARM "b3_eff" "%S_BASE%,ptBus=true,drtFare=A,incomeDependentMoney=true,rideCongested=true,accessEgressNative=true,tag=b3_eff"
echo [%DATE% %TIME%] GATEB3 CHAIN COMPLETE >> "%LOG%"
endlocal
exit /b 0

:RUNARM
set "TAG=%~1"
set "SC=%~2"
echo [%DATE% %TIME%] ARM %TAG% START :: %SC% >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -cp "%JAR%" hagrid.lausitz.drt.PrepareLausitzDrtInputs "%SC%" >> "%LOGDIR%\%TAG%_prepare.log" 2>&1
if errorlevel 1 ( echo [%DATE% %TIME%] ARM %TAG% PREPARE FAILED - see %TAG%_prepare.log >> "%LOG%" & exit /b 0 )
echo [%DATE% %TIME%] ARM %TAG% prepare ok, simulation start >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -jar "%JAR%" "%SC%" >> "%LOGDIR%\%TAG%_console.log" 2>&1
set "RC=%ERRORLEVEL%"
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
