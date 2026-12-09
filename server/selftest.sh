#!/bin/sh
cd "$(dirname "$0")" || exit 1
sh build.sh >/dev/null && java -cp out chat.tools.SelfTest
