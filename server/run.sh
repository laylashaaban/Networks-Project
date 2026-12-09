#!/bin/sh
# Starts the chat server: HTTP on 8080 (web client + JSON/SSE), WebSocket on 8081 (CMP)
cd "$(dirname "$0")" || exit 1
[ -d out ] || ./build.sh || exit 1
java -cp out chat.Main --client ../client "$@"
