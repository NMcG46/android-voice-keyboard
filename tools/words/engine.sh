#!/usr/bin/env bash
# Builds the typing engine for this computer, so SuggestQualityTest can use the real one. Run that test by itself:
#   tools/words/engine.sh /tmp/engine && KEYBOARD_ENGINE=/tmp/engine ./gradlew :keyboard:testDebugUnitTest --tests '*SuggestQualityTest'
set -euo pipefail
out=$(realpath -m "${1:?folder for the engine}")
java_home=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
mkdir -p "$out/o"
cd "$(dirname "$0")/../../keyboard/src/main/jni"
{ find src -name '*.cpp'; ls com_android*.cpp jni_common.cpp; } | OUT=$out JH=$java_home xargs -P"$(nproc)" -I{} \
  sh -c 'g++ -std=c++17 -O2 -fPIC -w -Isrc -I. -I"$JH/include" -I"$JH/include/linux" -c {} -o "$OUT/o/$(echo {} | tr / _).o"'
g++ -shared -o "$out/libjni_latinime.so" "$out"/o/*.o
