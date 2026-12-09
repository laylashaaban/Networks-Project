#!/bin/sh
# Compiles the server and tools into server/out (needs JDK 17+, no other dependencies)
cd "$(dirname "$0")" || exit 1
rm -rf out
javac -d out $(find src -name '*.java') && echo "Build OK -> server/out"
