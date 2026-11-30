#!/usr/bin/env python3
"""Run Gradle with a disk-space guard before and during dependency resolution."""
import os
import shutil
import signal
import subprocess
import sys
from pathlib import Path

root = Path(__file__).resolve().parent.parent
reserve = int(3.5 * 1024**3)
if shutil.disk_usage(root).free < reserve:
    raise SystemExit("Build stopped: keep 3 GiB free plus a 0.5 GiB interruption margin.")
command = [str(root / ".toolchain/gradle-8.13/bin/gradle"), "--no-daemon", "--max-workers=2", *sys.argv[1:]]
process = subprocess.Popen(command, cwd=root, start_new_session=True)
try:
    while True:
        try:
            result = process.wait(timeout=1)
            break
        except subprocess.TimeoutExpired:
            if shutil.disk_usage(root).free < reserve:
                print("Build interrupted to preserve 3 GiB free disk space.", file=sys.stderr, flush=True)
                os.killpg(process.pid, signal.SIGTERM)
                try:
                    process.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL)
                result = 75
                break
except KeyboardInterrupt:
    os.killpg(process.pid, signal.SIGTERM)
    process.wait()
    result = 130
raise SystemExit(result)
