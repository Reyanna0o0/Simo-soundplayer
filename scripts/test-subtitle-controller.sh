#!/bin/bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
scratch="$root/.build-support/subtitle-controller-tests"
mkdir -p "$scratch/ModuleCache"
if [[ -f "$root/hibiki/.build/debug/HibikiCore.o" ]]; then
  modules="$root/hibiki/.build/debug"
  objects=("$root/hibiki/.build/debug/HibikiCore.o")
else
  modules="$root/hibiki/.build/debug/Modules"
  objects=("$root/hibiki/.build/debug/HibikiCore.build/"*.o)
fi
xcrun swiftc -parse-as-library -swift-version 5 -D SUBTITLE_CONTROLLER_CHECKS \
  -module-cache-path "$scratch/ModuleCache" -I "$modules" \
  "$root/SituationVoicePlayer/Sources/Services/SubtitleController.swift" \
  "$root/tests/SubtitleControllerChecks.swift" \
  "${objects[@]}" -lsqlite3 -o "$scratch/checks"
"$scratch/checks"
