@echo off
rem Starts the chat server (HTTP 8080, WebSocket 8081)
cd /d "%~dp0"
if not exist out call build.bat
java -cp out chat.Main --client ..\client %*
