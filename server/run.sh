#!/bin/sh
cd "$(dirname "$0")" || exit 1
[ -d out ] || sh build.sh || exit 1
java -cp out chat.Main --client ../client "$@"
