@echo off
setlocal
rem ====================================================================================
rem GATE A SMOKE CHAIN (Lausitz v2, Teilplan A, Task A22; Spec section 5 gate rule, step 1)
rem
rem Identity smokes: the reference JAR (master @ 1605839, separate clone) and the v2 JAR
rem (this clone, branch lausitz-v2, all switches off) run the same three arms with the same
rem scenario strings; tools/compare_run_outputs.py then compares each pair afterwards.
rem Effect smokes: v2 JAR, baseline only, one fidelity switch on at a time, then all three.
rem
rem All arms: seed 1337, maxIter=3, @vmargs_lausitz.txt, Prepare + Run, unique tags gA_*.
rem Scenario strings = the v1 operating points (maxIter and tag changed, seed explicit):
rem   baseline f120 = b120rgs   (run_convbase_chain.bat / run_base_f140_dev.bat, chi 600)
rem   1c f140       = d1c_f140_c900_i250_s1337 (Sim run_1c_seed.bat, chi 900, openDepots=all)
rem   1d f130       = d1d_f130_d30_th02 / s1337 (campaigns\run_seedfan1d.bat SCBASE)
rem The reference JAR does not know drtThreads (added in A1), so only the v2 arms carry
rem drtThreads=12 (= the thread count the reference gets from ActiveProcessorCount=12).
rem
rem Order: cheap identity pairs first (1c, 1d), then the baseline pair (one jsprit cache
rem miss per JAR, ~90 min each on the Sim), then the four baseline switch smokes (cache hit).
rem A failing arm is logged and the chain continues. Each arm counts as OK only if the
rem simulation exit code is 0 AND analysis\kpis_long.csv exists in its output folder.
rem
rem Usage: gateA_chain.bat <reference repo root>   e.g. gateA_chain.bat C:\lvref
rem Outputs stay in each clone's hagrid\simulation\hagrid-matsim-output (HAGRID_OUTPUT_ROOT
rem is cleared on purpose); all chain and arm logs go to this clone's
rem hagrid\simulation\hagrid-matsim-output\logs\gateA\.
rem ====================================================================================
cd /d "%~dp0..\..\..\hagrid\simulation"
set "V2SIM=%CD%"
if "%~1"=="" ( echo Usage: gateA_chain.bat ^<reference repo root^> & exit /b 1 )
set "REFSIM=%~f1\hagrid\simulation"
set "JAVA_EXE="
if defined HAGRID_JAVA_EXE if exist "%HAGRID_JAVA_EXE%" set "JAVA_EXE=%HAGRID_JAVA_EXE%"
if not defined JAVA_EXE if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not defined JAVA_EXE for %%J in (java.exe) do set "JAVA_EXE=%%~$PATH:J"
if not defined JAVA_EXE ( echo No java.exe found & exit /b 1 )
set "JAVA_TOOL_OPTIONS="
set "_JAVA_OPTIONS="
set "JDK_JAVA_OPTIONS="
set "HAGRID_OUTPUT_ROOT="
set "JAR=target\hagrid-1.0-SNAPSHOT.jar"
if not exist "%JAR%" ( echo JAR not found %V2SIM%\%JAR% & exit /b 1 )
if not exist "%REFSIM%\%JAR%" ( echo JAR not found %REFSIM%\%JAR% & exit /b 1 )
if not exist "%REFSIM%\vmargs_lausitz.txt" ( echo vmargs not found %REFSIM%\vmargs_lausitz.txt & exit /b 1 )
set "LOGDIR=%V2SIM%\hagrid-matsim-output\logs\gateA"
if not exist "%LOGDIR%" mkdir "%LOGDIR%"
set "LOG=%LOGDIR%\gateA_chain.log"
set "S_BASE=concept=drt_baseline,date=2025-05-13,fleetSize=120,maxIter=3,jspritIter=100,writeDashboard=true,chiThreshold=600,seed=1337"
set "S_1C=concept=drt_shareduse,date=2025-05-13,fleetSize=140,maxIter=3,jspritIter=100,writeDashboard=true,chiThreshold=900,openDepots=all,seed=1337"
set "S_1D=concept=drt_modular,date=2025-05-13,idleThreshold=0.02,jspritIter=100,writeDashboard=true,openDepots=all,maxIter=3,fleetSize=130,maxTourDuration=10800,budgetMode=selfref,budgetSmoothing=5,budgetHeadroom=0.15,budgetUrgencyLeadS=3600,seed=1337"
echo [%DATE% %TIME%] GATEA CHAIN START - 10 arms, ref=%REFSIM% v2=%V2SIM% java=%JAVA_EXE% >> "%LOG%"
call :RUNARM "%REFSIM%" "gA_ref_1c" "%S_1C%,tag=gA_ref_1c"
call :RUNARM "%V2SIM%" "gA_v2_1c" "%S_1C%,drtThreads=12,tag=gA_v2_1c"
call :RUNARM "%REFSIM%" "gA_ref_1d" "%S_1D%,tag=gA_ref_1d"
call :RUNARM "%V2SIM%" "gA_v2_1d" "%S_1D%,drtThreads=12,tag=gA_v2_1d"
call :RUNARM "%REFSIM%" "gA_ref_base" "%S_BASE%,tag=gA_ref_base"
call :RUNARM "%V2SIM%" "gA_v2_base" "%S_BASE%,drtThreads=12,tag=gA_v2_base"
call :RUNARM "%V2SIM%" "gA_v2_base_inc" "%S_BASE%,drtThreads=12,incomeDependentMoney=true,tag=gA_v2_base_inc"
call :RUNARM "%V2SIM%" "gA_v2_base_ride" "%S_BASE%,drtThreads=12,rideCongested=true,tag=gA_v2_base_ride"
call :RUNARM "%V2SIM%" "gA_v2_base_ae" "%S_BASE%,drtThreads=12,accessEgressNative=true,tag=gA_v2_base_ae"
call :RUNARM "%V2SIM%" "gA_v2_base_all" "%S_BASE%,drtThreads=12,incomeDependentMoney=true,rideCongested=true,accessEgressNative=true,tag=gA_v2_base_all"
echo [%DATE% %TIME%] GATEA CHAIN COMPLETE >> "%LOG%"
endlocal
exit /b 0

:RUNARM
set "SIMDIR=%~1"
set "TAG=%~2"
set "SC=%~3"
echo [%DATE% %TIME%] ARM %TAG% START in %SIMDIR% :: %SC% >> "%LOG%"
pushd "%SIMDIR%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -cp "%JAR%" hagrid.lausitz.drt.PrepareLausitzDrtInputs "%SC%" >> "%LOGDIR%\%TAG%_prepare.log" 2>&1
if errorlevel 1 ( echo [%DATE% %TIME%] ARM %TAG% PREPARE FAILED - see %TAG%_prepare.log >> "%LOG%" & popd & exit /b 0 )
echo [%DATE% %TIME%] ARM %TAG% prepare ok, simulation start >> "%LOG%"
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -jar "%JAR%" "%SC%" >> "%LOGDIR%\%TAG%_console.log" 2>&1
set "RC=%ERRORLEVEL%"
set "OK="
for /d %%D in ("hagrid-matsim-output\*_%TAG%_iter3_jsprit100") do if exist "%%D\analysis\kpis_long.csv" set "OK=1"
if not "%RC%"=="0" set "OK="
if defined OK ( echo [%DATE% %TIME%] ARM %TAG% OK - exit %RC%, kpis_long.csv present >> "%LOG%" ) else ( echo [%DATE% %TIME%] ARM %TAG% FAILED - exit %RC%, kpis_long.csv missing or exit code non-zero >> "%LOG%" )
popd
exit /b 0
