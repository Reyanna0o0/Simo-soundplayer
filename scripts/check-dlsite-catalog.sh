#!/bin/bash
# Run offline, using only synthetic records. Swift 5 mode matches the iOS target.
set -euo pipefail
cd "$(dirname "$0")/.."
scratch="${1:-$(mktemp -d)}"
mkdir -p "$scratch"
export CLANG_MODULE_CACHE_PATH="$scratch/Modules" SWIFTPM_MODULECACHE_OVERRIDE="$scratch/Modules"
swift build --package-path hibiki --scratch-path "$scratch/Hibiki" --cache-path "$scratch/SPMCache" --manifest-cache local -j 2 --target HibikiCore
services=SituationVoicePlayer/Sources/Services
{ echo 'import HibikiCore'; cat "$services/CatalogSnapshot.swift" "$services/CatalogOrder.swift" "$services/WorkOrderPreferences.swift"; } > "$scratch/CatalogLink.swift"
swiftc -swift-version 5 -I "$scratch/Hibiki/debug" "$scratch/Hibiki/debug/HibikiCore.o" "$services/DLsiteAccount.swift" "$scratch/CatalogLink.swift" tests/DLsiteCatalogChecks.swift -lsqlite3 -o "$scratch/CheckCatalog"
"$scratch/CheckCatalog"
