#!/bin/sh
set -eu
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
build=$(mktemp -d)
trap 'rm -rf "$build"' EXIT
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" -d "$build" "$here/ObservedFeatures.java" "$here/ScoreCrops.java"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -Djava.awt.headless=true -cp "$build" dev.stillpoint.camera.ScoreCrops "$@"
