@echo off
rem Builds the project and runs a scenario. The first argument is the scenario; the rest are passed through.
rem   scripts\run-scenario.cmd greenfield
rem   scripts\run-scenario.cmd brownfield --auto-approve-for-demo
rem   scripts\run-scenario.cmd ambiguous --request "Make login more secure"
rem Requires JDK 21 on PATH (or JAVA_HOME set to it).
setlocal
if "%~1"=="" (
  echo Usage: scripts\run-scenario.cmd ^<greenfield^|brownfield^|ambiguous^> [options]
  exit /b 2
)
cd /d "%~dp0.."
rem The wrapper is called by its full path: with NoDefaultCurrentDirectoryInExePath set (a common Windows hardening setting) a bare
rem "mvnw.cmd" is not looked for in the current folder and the script fails with "not recognized".
call "%~dp0..\mvnw.cmd" -B -ntp -q -DskipTests package
if errorlevel 1 exit /b 1
java -jar cli\target\cli-0.1.0-SNAPSHOT-exec.jar run %*
exit /b %errorlevel%
