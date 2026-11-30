#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$SIMO_ANDROID_ROOT"
if [[ ! -x "$JAVA_HOME/bin/javac" || ! -x "$SIMO_ANDROID_ROOT/.toolchain/gradle-8.13/bin/gradle" ]]; then
  echo 'The pinned toolchain is missing. Run scripts/install-toolchain.py --accept-sdk-license after reviewing its license.' >&2
  exit 1
fi
python3 - <<'PY'
import shutil
if shutil.disk_usage('.').free < 3 * 1024**3:
    raise SystemExit('Build stopped: preserve at least 3 GiB free disk space.')
PY
if [[ $# -eq 0 ]]; then
  set -- :app:assembleDebug
fi
exec python3 "$SIMO_ANDROID_ROOT/scripts/run-gradle.py" "$@"
