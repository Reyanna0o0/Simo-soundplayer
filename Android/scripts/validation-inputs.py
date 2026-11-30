#!/usr/bin/env python3
"""Fail a validation run if source, assets, tests or build inputs change mid-run."""
import argparse
import hashlib
import json
from pathlib import Path
root=Path(__file__).resolve().parent.parent
p=argparse.ArgumentParser();p.add_argument('--output',type=Path);p.add_argument('--verify',type=Path);args=p.parse_args()
paths=set((root/'app/src').rglob('*')) | set((root/'scripts').glob('*'))
paths.update(root/name for name in ['build.gradle.kts','settings.gradle.kts','gradle.properties','app/build.gradle.kts'])
files=[]
for path in sorted(paths):
    if not path.is_file() or path.name=='.DS_Store':continue
    digest=hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda:stream.read(1024*1024),b''):digest.update(block)
    files.append({'path':path.relative_to(root).as_posix(),'bytes':path.stat().st_size,'sha256':digest.hexdigest()})
encoded=json.dumps(files,ensure_ascii=False,sort_keys=True).encode()
result={'aggregateSha256':hashlib.sha256(encoded).hexdigest(),'files':files}
if args.verify:
    before=json.loads(args.verify.read_text())
    if before != result:
        old={x['path']:x['sha256'] for x in before['files']};new={x['path']:x['sha256'] for x in files}
        changed=[key for key in sorted(set(old)|set(new)) if old.get(key)!=new.get(key)]
        raise SystemExit('Validation inputs changed during run; repeat all checks: '+', '.join(changed))
    print(f'Validation inputs unchanged: {len(files)} files, {result["aggregateSha256"]}')
if args.output:
    args.output.parent.mkdir(parents=True,exist_ok=True);args.output.write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
