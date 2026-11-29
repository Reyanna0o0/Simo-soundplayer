#!/bin/bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
scratch="$root/.build-support/work-media-selection-tests"
mkdir -p "$scratch/ModuleCache"
xcrun swiftc -parse-as-library -swift-version 5 \
  -module-cache-path "$scratch/ModuleCache" \
  "$root/SituationVoicePlayer/Sources/Services/WorkMediaSelection.swift" \
  "$root/hibiki/Sources/HibikiCore/Database/LibraryPathResolver.swift" \
  "$root/tests/WorkMediaSelectionChecks.swift" -o "$scratch/checks"
"$scratch/checks"
