#!/usr/bin/env python3
"""Download the approved pinned Depth Anything V2 Small ONNX conversion.

No user images leave this computer or the Android app. No training toolchain is needed.
"""
from pathlib import Path
import hashlib
import json
import os
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
REVISION = 'c3b67641fd837b2368757101311e5d21e511441e'
BASE = f'https://huggingface.co/onnx-community/depth-anything-v2-small-ONNX/resolve/{REVISION}/'
FILES = {
    'onnx/model.onnx': ('model.onnx', '345f249eda90f33e0548890f2fe1e89662c1dbb5a8b7c10a50492558f65e85a3'),
    'onnx/model.onnx_data': ('model.onnx_data', 'c4fba31e921953367d8c5348b92296b2bf41f9cef9745ffaca01e2b1653e6d08'),
}
DEST = ROOT / 'app/src/main/assets/spatial'
DEST.mkdir(parents=True, exist_ok=True)
def digest(file):
    result = hashlib.sha256()
    with file.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''): result.update(block)
    return result.hexdigest()
records = []
for remote, (name, expected) in FILES.items():
    target = DEST / name
    if not target.exists() or digest(target) != expected:
        partial = target.with_suffix(target.suffix + '.part')
        try:
            with urllib.request.urlopen(BASE + remote, timeout=60) as response, partial.open('wb') as output:
                while True:
                    block = response.read(1024 * 1024)
                    if not block: break
                    free = os.statvfs(DEST).f_bavail * os.statvfs(DEST).f_frsize
                    if free < 3 * 1024**3: raise RuntimeError('3 GiB disk reserve reached')
                    output.write(block)
            if digest(partial) != expected: raise RuntimeError(f'Model hash mismatch: {name}')
            partial.replace(target)
        finally:
            partial.unlink(missing_ok=True)
    records.append({'name': name, 'sha256': expected, 'bytes': target.stat().st_size, 'url': BASE + remote})
    print(f'Verified {name}: {target.stat().st_size} bytes', flush=True)
(DEST / 'manifest.json').write_text(json.dumps({'model': 'Depth Anything V2 Small', 'conversion': 'onnx-community/depth-anything-v2-small-ONNX',
    'revision': REVISION, 'input': {'name': 'pixel_values', 'shape': [1, 3, 392, 518], 'mean': [.485,.456,.406], 'std': [.229,.224,.225]},
    'output': 'predicted_depth', 'license': 'Apache-2.0', 'files': records}, indent=2) + '\n')
