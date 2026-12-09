@echo off
rem Compiles the server and tools into server\out (needs JDK 17+)
cd /d "%~dp0"
if exist out rmdir /s /q out
dir /s /b src\*.java > sources.txt
javac -d out @sources.txt
if errorlevel 1 exit /b 1
del sources.txt
echo Build OK
