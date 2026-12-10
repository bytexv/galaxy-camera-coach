#!/bin/sh
set -eu
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
repo=$(git -C "$here" rev-parse --show-toplevel)
build=$(mktemp -d "${TMPDIR:-/tmp}/stillpoint-replay.XXXXXXXX")
trap 'rm -rf "$build"' EXIT HUP INT TERM
pinned=cc1abb4b10d5747f256d3877d30be1aa164a3afd
source_path=app/src/main/java/dev/stillpoint/camera/Coach.java
git -C "$repo" show "$pinned:$source_path" > "$build/Coach.java"
python3 -c 'import hashlib, pathlib, sys; digest=hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest(); expected="db2d5bb9ec0ef32cc9548f77f17ea8d98a4cb9ccc4a32551a7c00474cec8b720"; sys.exit(0 if digest==expected else "Unexpected release Coach digest: "+digest)' "$build/Coach.java"
javac="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
"$javac" -encoding UTF-8 -d "$build" "$build/Coach.java" "$here/Replay.java"
"$java" -Djava.awt.headless=true -cp "$build" dev.stillpoint.camera.Replay "$@"
