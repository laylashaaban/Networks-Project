#!/bin/sh
# Scalability test against a RUNNING server. Example: ./loadtest.sh --host 192.168.1.5
cd "$(dirname "$0")" || exit 1
[ -d out ] || ./build.sh || exit 1
java -cp out chat.tools.LoadTest "$@"
