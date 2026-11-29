#!/bin/bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
scratch="$root/.build-support/work-relink-session-tests"
mkdir -p "$scratch/ModuleCache"
xcrun swiftc -parse-as-library -swift-version 5 \
  -module-cache-path "$scratch/ModuleCache" \
  "$root/SituationVoicePlayer/Sources/Services/WorkRelinkLoadSession.swift" \
  "$root/tests/WorkRelinkLoadSessionChecks.swift" -o "$scratch/session-checks"
"$scratch/session-checks"
