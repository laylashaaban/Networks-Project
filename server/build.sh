#!/bin/sh
cd "$(dirname "$0")" || exit 1
rm -rf out
javac -d out $(find src -name '*.java') && echo "Build OK -> server/out"
