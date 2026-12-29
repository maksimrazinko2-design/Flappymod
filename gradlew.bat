@echo off
rem Safe local launcher: this archive omits gradle-wrapper.jar.
rem Require separately installed Gradle 8.9; do not download an unpinned binary.
where gradle >nul 2>nul
if errorlevel 1 (
  echo Gradle 8.9 is required on PATH; no unverified distribution will be downloaded. 1>&2
  exit /b 127
)
for /f "tokens=2" %%V in ('gradle --version ^| findstr /r /c:"^Gradle [0-9]"') do set GRADLE_VERSION=%%V
if not "%GRADLE_VERSION%"=="8.9" (
  echo Expected Gradle 8.9, found %GRADLE_VERSION%. 1>&2
  exit /b 2
)
gradle %*
