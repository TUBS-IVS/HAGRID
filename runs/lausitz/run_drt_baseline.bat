@echo off
setlocal
cd /d "%~dp0..\..\hagrid\simulation"
set "JAVA_EXE="
if defined HAGRID_JAVA_EXE if exist "%HAGRID_JAVA_EXE%" set "JAVA_EXE=%HAGRID_JAVA_EXE%"
if not defined JAVA_EXE if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not defined JAVA_EXE for %%J in (java.exe) do set "JAVA_EXE=%%~$PATH:J"
if not defined JAVA_EXE ( echo No java.exe found & exit /b 1 )
set "JAVA_TOOL_OPTIONS="
set "_JAVA_OPTIONS="
set "JDK_JAVA_OPTIONS="
set "JAR=target\hagrid-1.0-SNAPSHOT.jar"
if not exist "%JAR%" ( echo JAR not found %JAR% & exit /b 1 )
if not exist "hagrid-output\logs" mkdir "hagrid-output\logs"

rem Lausitz DRT_BASELINE (married: passenger DRT + LMD carriers, freight defaults to true):
rem preprocessing, then the MATSim sim. Operating point of the v2 model update: fleet 120,
rem 250 MATSim iterations, 12 DRT router threads (drtThreads=12 is the default; it is passed
rem explicitly so the thread count is visible in the scenario string and run_metadata.json).
rem JVM flags come from vmargs_lausitz.txt like in the chain scripts (Audit RUN-06).
rem Both invocations use IDENTICAL scenario args so the runId (and therefore the
rem clipped-input + output paths) matches between the two steps.
set "ARGS=concept=drt_baseline,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,fleetSize=120,maxIter=250,jspritIter=100,drtThreads=12,tag=fleet120_base_it250_v2"

rem 1) Preprocess: clipped DRT network, person-only plans, DVRP fleet + rail schedule.
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -cp "%JAR%" hagrid.lausitz.drt.PrepareLausitzDrtInputs "%ARGS%"

set "RC=%ERRORLEVEL%"
if not "%RC%"=="0" (
  echo EXIT_CODE=%RC%
  endlocal
  exit /b %RC%
)

rem 2) Run integrated passenger-DRT + freight simulation.
"%JAVA_EXE%" @vmargs_lausitz.txt -Dhagrid.pipeline.root=. -jar "%JAR%" %ARGS%

set "RC=%ERRORLEVEL%"
echo EXIT_CODE=%RC%
endlocal
exit /b %RC%
