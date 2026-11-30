#!/usr/bin/env bash
set -euo pipefail
SIMO_CHECK_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# Only regenerated UI evidence is cleared; prior delivered versions are archived separately.
python3 - "$SIMO_CHECK_ROOT" <<'PYCODE'
from pathlib import Path
import sys
folder = Path(sys.argv[1]) / 'validation/ui-host'
folder.mkdir(parents=True, exist_ok=True)
for item in folder.iterdir():
    if item.is_file() and item.suffix in {'.png', '.json', '.txt'}:
        item.unlink()
PYCODE
python3 "$SIMO_CHECK_ROOT/scripts/validation-inputs.py" --output "$SIMO_CHECK_ROOT/.toolchain/validation-inputs.json"
"$SIMO_CHECK_ROOT/scripts/build.sh" :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
"$SIMO_CHECK_ROOT/scripts/build.sh" -PsimoTestGroup=backup :app:testDebugUnitTest
"$SIMO_CHECK_ROOT/scripts/build.sh" -PsimoTestGroup=ui :app:testDebugUnitTest
"$SIMO_CHECK_ROOT/scripts/build.sh" -PsimoTestGroup=ui36 :app:testDebugUnitTest
python3 "$SIMO_CHECK_ROOT/scripts/validation-inputs.py" --verify "$SIMO_CHECK_ROOT/.toolchain/validation-inputs.json"
python3 "$SIMO_CHECK_ROOT/scripts/verify-apk.py" --output "$SIMO_CHECK_ROOT/validation/apk-verification.json"
