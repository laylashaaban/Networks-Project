@echo off
cd /d "%~dp0"
call build.bat > nul
java -cp out chat.tools.SelfTest
