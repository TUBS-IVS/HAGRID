@echo off
setlocal
rem ====================================================================================
rem TEILPLAN C, L1 FULL RUN (Lausitz v2): drt_baseline, fleet 120, all v2 switches, maxIter=250
rem
rem The exact L1 string of task-L-strings-report.md section 1 (tag v2_L1_base_f120), with
rem backgroundTraffic pointing at the Sim bg dir. Prepare and run use the same spec.
rem Run dir must be new (no overwrite). After the prepare, drt_inputs.properties and
rem freeze_links_patched.csv are copied into the log dir.
rem
rem Expected: jsprit plan cache HIT on baseline-04eb3ea5c3772ed7 (written by the L1 smoke;
rem needs the unchanged JAR, code fingerprint 50384d051e9ba4fa).
rem
rem Python for the in-run KPI build: HAGRID_PYTHON_DIR (put first on PATH).
rem HAGRID_JAVA_EXE overrides java (dry run: Git true.exe).
rem
rem Usage: gateL1_chain.bat
rem Outputs: this clone's hagrid\simulation\hagrid-matsim-output (HAGRID_OUTPUT_ROOT is
rem cleared on purpose); chain and step logs in hagrid-matsim-output\logs\L1\.
rem Verdicts: OK / MATSIM_OK_KPI_MISSING / FAILED / PREPARE FAILED. End marker: L1 CHAIN COMPLETE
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
set "LOGDIR=%V2SIM%\hagrid-matsim-output\logs\L1"
if not exist "%LOGDIR%" mkdir "%LOGDIR%"
set "LOG=%LOGDIR%\L1_chain.log"
set "BGDIR=C:\Users\Simrechner\hagrid-tools\vspbg\bg-run"
set "S_L1=concept=drt_baseline,date=2025-05-13,fleetSize=120,maxIter=250,jspritIter=100,writeDashboard=true,chiThreshold=600,seed=1337,drtThreads=12,ptBus=true,drtFare=A,paxStopTimes=harmann,drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900,drtRequestOpen=18000,drtLastPickup=82800,drtStops=virtual,drtPaxMaxWalkM=2216,incomeDependentMoney=true,rideCongested=true,accessEgressNative=true,backgroundTraffic=%BGDIR%,fixFreezeLinks=true,tag=v2_L1_base_f120"
echo [%DATE% %TIME%] L1 CHAIN START - 1 run arm (full 250-iteration L1), v2=%V2SIM% java=%JAVA_EXE% python=%PY_EXE% bg=%BGDIR% >> "%LOG%"
call :RUNARM "v2_L1_base_f120" "%S_L1%"
echo [%DATE% %TIME%] L1 CHAIN COMPLETE >> "%LOG%"
endlocal
exit /b 0

:RUNARM
set "TAG=%~1"
set "SC=%~2"
set "T_PREP=%DATE% %TIME%"
echo [%T_PREP%] ARM %TAG% START :: %SC% >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -cp "%JAR%" hagrid.lausitz.drt.PrepareLausitzDrtInputs "%SC%" >> "%LOGDIR%\%TAG%_prepare.log" 2>&1
set "RCP=%ERRORLEVEL%"
for /d %%D in ("hagrid-output\*_%TAG%") do (
  if exist "%%D\*drt_inputs.properties" copy /y "%%D\*drt_inputs.properties" "%LOGDIR%\" >nul
  if exist "%%D\freeze_links_patched.csv" copy /y "%%D\freeze_links_patched.csv" "%LOGDIR%\%TAG%_freeze_links_patched.csv" >nul
)
if not "%RCP%"=="0" ( echo [%DATE% %TIME%] ARM %TAG% PREPARE FAILED - exit %RCP%, see %TAG%_prepare.log >> "%LOG%" & exit /b 0 )
set "T_SIM=%DATE% %TIME%"
echo [%T_SIM%] ARM %TAG% prepare ok, simulation start >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -jar "%JAR%" "%SC%" >> "%LOGDIR%\%TAG%_console.log" 2>&1
set "RC=%ERRORLEVEL%"
set "T_END=%DATE% %TIME%"
echo [%T_END%] ARM %TAG% WALL prepare_start=%T_PREP% sim_start=%T_SIM% sim_end=%T_END% exit=%RC% >> "%LOG%"
set "KPI="
set "TRIPS="
for /d %%D in ("hagrid-matsim-output\*_%TAG%_iter250_jsprit100") do (
  if exist "%%D\analysis\kpis_long.csv" set "KPI=1"
  if exist "%%D\*output_trips.csv*" set "TRIPS=1"
)
if not "%RC%"=="0" ( echo [%DATE% %TIME%] ARM %TAG% FAILED - exit %RC% >> "%LOG%" & exit /b 0 )
if defined KPI ( echo [%DATE% %TIME%] ARM %TAG% OK - exit 0, kpis_long.csv present >> "%LOG%" & exit /b 0 )
if defined TRIPS ( echo [%DATE% %TIME%] ARM %TAG% MATSIM_OK_KPI_MISSING - exit 0, output_trips present, no kpis_long.csv >> "%LOG%" & exit /b 0 )
echo [%DATE% %TIME%] ARM %TAG% FAILED - exit 0 but no output_trips and no kpis_long.csv >> "%LOG%"
exit /b 0
