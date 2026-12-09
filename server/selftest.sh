#!/bin/sh
# Runs the automated tests (starts its own server on free ports)
cd "$(dirname "$0")" || exit 1
./build.sh >/dev/null && java -cp out chat.tools.SelfTest
