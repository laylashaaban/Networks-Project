@echo off
rem Scalability test against a RUNNING server. Example: loadtest.bat --host 192.168.1.5
cd /d "%~dp0"
if not exist out call build.bat
java -cp out chat.tools.LoadTest %*
