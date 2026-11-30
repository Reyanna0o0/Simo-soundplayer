#!/usr/bin/env python3
"""Capture the exact iOS reference and copy only project-owned visual/text assets.

This does not convert Swift code or establish Android feature parity.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess


def sha(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2, sort_keys=True) + '\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--expected-head', required=True)
    parser.add_argument('--version', required=True)
    parser.add_argument('--build', type=int, required=True)
    parser.add_argument('--release', required=True)
    args = parser.parse_args()
    source = args.source.resolve(strict=True)
    destination = Path(__file__).resolve().parents[1]
    head = subprocess.check_output(['git', '-C', str(source), 'rev-parse', 'HEAD'], text=True).strip()
    if head != args.expected_head:
        raise SystemExit(f'Reference changed: expected {args.expected_head}, got {head}')
    if subprocess.check_output(['git', '-C', str(source), 'status', '--porcelain'], text=True).strip():
        raise SystemExit('Reference checkout has uncommitted changes; review before preparing assets.')
    app = source / 'SituationVoicePlayer/Sources'
    project = (source / 'SituationVoicePlayer/SituationVoicePlayer.xcodeproj/project.pbxproj').read_text()
    if f'CURRENT_PROJECT_VERSION = {args.build};' not in project or f'MARKETING_VERSION = {args.version};' not in project:
        raise SystemExit('Requested version/build does not match Xcode project.')
    manifest = {'head': head, 'version': args.version, 'build': args.build,
                'release': args.release, 'files': [],
                'note': 'Source/asset inventory only; not Android implementation or validation.'}
    roots = ['SituationVoicePlayer/Sources', 'hibiki/Sources/HibikiCore',
             'Prototypes/ResourceAccess', 'Prototypes/ResourceAccessAMSMB2']
    tracked = subprocess.check_output(['git', '-C', str(source), 'ls-files', '-z', '--', *roots])
    for item in sorted(tracked.decode().split('\0')):
        if not item:
            continue
        path = source / item
        if path.is_file():
            manifest['files'].append({'path': item, 'bytes': path.stat().st_size, 'sha256': sha(path)})
    asset_root = destination / 'app/src/main/assets'
    visuals = {
        'app-icon-1024.png': 'AppIcon.appiconset/app-icon-1024.png',
        'splash-original.png': 'LaunchArtwork.imageset/splash-original.png',
        'splash-motion.json': 'LaunchMotion.dataset/splash-motion.json',
    }
    for name, relative in visuals.items():
        original = app / 'Assets.xcassets' / relative
        target = asset_root / 'original' / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(original, target)
        assert sha(original) == sha(target)
    languages = ['zh-Hans', 'zh-Hant', 'en', 'ja', 'ko']
    catalogs = {}
    for language in languages:
        original = app / 'Resources' / f'{language}.lproj' / 'Localizable.strings'
        raw = subprocess.check_output(['plutil', '-convert', 'json', '-o', '-', str(original)])
        catalogs[language] = json.loads(raw)
        if not all(isinstance(k, str) and isinstance(v, str) for k, v in catalogs[language].items()):
            raise SystemExit(f'Invalid catalog: {language}')
        save(asset_root / 'localization' / f'{language}.json', catalogs[language])
    reference_keys = set(catalogs['zh-Hans'])
    for language, catalog in catalogs.items():
        if set(catalog) != reference_keys:
            raise SystemExit(f'Catalog key set differs: {language}')
    for name, relative in [('LICENSE.txt', 'LICENSE'), ('ASSETS.md', 'docs/ASSETS.md')]:
        target = asset_root / 'licenses' / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source / relative, target)
    palette = source / 'design/palettes/palettes.json'
    if palette.exists():
        shutil.copyfile(palette, asset_root / 'original' / 'palettes.json')
    manifest['locale_keys_per_language'] = len(reference_keys)
    manifest['asset_copies'] = [
        {'path': str(p.relative_to(destination)), 'bytes': p.stat().st_size, 'sha256': sha(p)}
        for p in sorted(asset_root.rglob('*')) if p.is_file()
    ]
    save(destination / f'reference/ios-build{args.build}-manifest.json', manifest)
    print(json.dumps({'head': head, 'reference_files': len(manifest['files']),
                      'languages': languages, 'keys_per_language': len(reference_keys),
                      'asset_files': len(manifest['asset_copies'])}, ensure_ascii=False))


if __name__ == '__main__':
    main()
