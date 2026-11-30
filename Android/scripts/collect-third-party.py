#!/usr/bin/env python3
"""Collect actual Gradle runtime coordinates and bundled notices without network access."""
import hashlib
import io
import json
import re
from pathlib import Path
import xml.etree.ElementTree as ET
import zipfile

root = Path(__file__).resolve().parent.parent
cache = root / '.toolchain/gradle-home/caches/modules-2/files-2.1'
assets = root / 'app/src/main/assets/licenses'
artifacts = json.loads((root / '.toolchain/runtime-artifacts.json').read_text())

def pom_licenses(coordinate, seen=None):
    seen = set() if seen is None else seen
    if coordinate in seen: return []
    seen.add(coordinate)
    group, name, version = coordinate.split(':')
    files = list((cache/group/name/version).glob('*/*.pom'))
    if not files: return []
    xml = ET.parse(files[0]).getroot()
    namespace = {'m':'http://maven.apache.org/POM/4.0.0'} if xml.tag.startswith('{') else {}
    prefix = 'm:' if namespace else ''
    def text(node, name): return node.findtext(prefix + name, default='', namespaces=namespace)
    licenses = [{'name':text(item,'name'), 'url':text(item,'url')} for item in xml.findall(prefix+'licenses/'+prefix+'license',namespace)]
    if licenses: return licenses
    parent = xml.find(prefix+'parent',namespace)
    return pom_licenses(':'.join(text(parent,key) for key in ['groupId','artifactId','version']),seen) if parent is not None else []

notices = {}
def notice(source, data):
    value = data.decode('utf-8',errors='strict').strip()
    if not value: return
    digest = hashlib.sha256(value.encode()).hexdigest()
    if digest not in notices: notices[digest] = {'text':value, 'sources':[]}
    notices[digest]['sources'].append(source)

def archive_notices(coordinate, archive):
    for item in archive.infolist():
        filename = item.filename.split('/')[-1]
        if re.match(r'(?i)^(licen[cs]e|notice|copying)(\.|$|[-_])', filename) and not filename.endswith('.class') and item.file_size < 1024*1024:
            try: notice(coordinate + ' / ' + item.filename, archive.read(item))
            except UnicodeDecodeError: pass
        if item.filename == 'classes.jar':
            with zipfile.ZipFile(io.BytesIO(archive.read(item))) as nested: archive_notices(coordinate,nested)

records=[]
for artifact in artifacts:
    path=Path(artifact['file']); coordinate=artifact['coordinate']
    licenses=pom_licenses(coordinate)
    if not licenses: raise SystemExit('Missing official POM license metadata: '+coordinate)
    records.append({'coordinate':coordinate,'sha256':hashlib.sha256(path.read_bytes()).hexdigest(),'licenses':licenses})
    with zipfile.ZipFile(path) as archive: archive_notices(coordinate,archive)
for filename in ['Apache-2.0.txt','CommonMark-0.33.0-LICENSE.txt','PdfBox-Android-NOTICE.txt','MBassador-1.3.0-LICENSE.txt','BouncyCastle-1.79-LICENSE.txt','ONNXRuntime-1.32.0-LICENSE.txt','ONNXRuntime-1.32.0-ThirdPartyNotices.txt']:
    notice(filename,(assets/filename).read_bytes())
index=['Simo Android — third-party runtime components',
       'Generated from debugRuntimeClasspath; test/build-only tools are not packaged.',
       'Original upstream license and notice text follows the coordinate list.',
       'Native audio components are listed separately in NATIVE_AUDIO.txt.', '']
for record in records:
    index.append(record['coordinate'])
    index.extend('  '+value['name']+' — '+value['url'] for value in record['licenses'])
index.append('\nFULL LICENSE AND NOTICE TEXTS\n')
for value in notices.values():
    index.append('\n'+'='*72+'\n'+'\n'.join(value['sources'])+'\n'+'='*72+'\n'+value['text']+'\n')
(assets/'THIRD_PARTY.txt').write_text('\n'.join(index)+'\n')
(assets/'runtime-components.json').write_text(json.dumps(records,ensure_ascii=False,indent=2)+'\n')
print(f'{len(records)} runtime artifacts; {len(notices)} distinct bundled license/notice texts')
