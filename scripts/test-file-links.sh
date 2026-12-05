#!/bin/bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
scratch="$root/.build-support/file-link-tests"
mkdir -p "$scratch/ModuleCache"
if [[ -f "$root/hibiki/.build/debug/HibikiCore.o" ]]; then
  modules="$root/hibiki/.build/debug"
  objects=("$root/hibiki/.build/debug/HibikiCore.o")
else
  modules="$root/hibiki/.build/debug/Modules"
  objects=("$root/hibiki/.build/debug/HibikiCore.build/"*.o)
fi
# Uses the actual Foundation probe and already-built core, with only the OS
# bookmark resolver injected to exercise denied grants and provider errors.
xcrun swiftc -parse-as-library -swift-version 5 -D FILE_LINK_CHECKS \
  -module-cache-path "$scratch/ModuleCache" -I "$modules" \
  "$root/SituationVoicePlayer/Sources/Services/WorkFileLinkProbe.swift" \
  "$root/SituationVoicePlayer/Sources/Services/WorkAttachmentSource.swift" \
  "$root/tests/FileLinkProbeChecks.swift" \
  "${objects[@]}" -lsqlite3 -o "$scratch/checks"
"$scratch/checks"
