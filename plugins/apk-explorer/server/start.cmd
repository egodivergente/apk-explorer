@echo off
rem Starts the plugin's server with whichever Python 3 this PC has. The python.exe of the Microsoft Store may be a stub: it is tried, not trusted.
setlocal
for %%P in ("py -3" "python" "python3") do (
  %%~P -c "import sys; sys.exit(sys.version_info < (3, 8))" >nul 2>nul <nul && (
    %%~P "%~dp0plugin_server.py" %*
    exit /b
  )
)
echo apk-explorer: Python 3.8 or later is needed. Get it from https://www.python.org/downloads/ 1>&2
exit /b 127
