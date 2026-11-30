#!/usr/bin/env python3
"""Verify the built APK, embedded model hashes, signatures, SDKs and 16 KiB ELF/ZIP alignment."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import zipfile

root = Path(__file__).resolve().parent.parent
parser = argparse.ArgumentParser()
parser.add_argument('apk', nargs='?', type=Path, default=root/'app/build/outputs/apk/debug/app-debug.apk')
parser.add_argument('--output', type=Path, default=root/'.toolchain/apk-verification.json')
args = parser.parse_args()
apk = args.apk.resolve()
environment = dict(os.environ, JAVA_HOME=str(root/'.toolchain/jdk/Contents/Home'))
build_tools = root/'.toolchain/sdk/build-tools/36.0.0'
def run(tool, *arguments):
    return subprocess.check_output([str(build_tools/tool), *map(str,arguments)], text=True, env=environment, stderr=subprocess.STDOUT)
signature = run('apksigner', 'verify', '--verbose', '--print-certs', apk)
assert 'Verified using v2 scheme (APK Signature Scheme v2): true' in signature, signature
badging = run('aapt2', 'dump', 'badging', apk)
package = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", badging, re.M)
assert package is not None
minimum = int(re.search(r"^(?:minSdkVersion|sdkVersion):'(\d+)'",badging,re.M)[1]); target=int(re.search(r"^targetSdkVersion:'(\d+)'",badging,re.M)[1])
assert minimum == 29, minimum
run('zipalign', '-c', '-P', '16', '-v', '4', apk)
records=[]
with apk.open('rb') as raw, zipfile.ZipFile(apk) as archive:
    for entry in archive.infolist():
        if not entry.filename.startswith('lib/') or not entry.filename.endswith('.so'): continue
        data=archive.read(entry); assert data[:4] == b'\x7fELF'
        endian='<' if data[5] == 1 else '>'
        if data[4] == 2:
            phoff=struct.unpack_from(endian+'Q', data, 32)[0]; entsize,count=struct.unpack_from(endian+'HH',data,54)
            alignment_offset=48; alignment_format='Q'
        else:
            phoff=struct.unpack_from(endian+'I', data, 28)[0]; entsize,count=struct.unpack_from(endian+'HH',data,42)
            alignment_offset=28; alignment_format='I'
        aligns=[]
        for index in range(count):
            position=phoff+index*entsize
            if struct.unpack_from(endian+'I',data,position)[0] == 1:
                align=struct.unpack_from(endian+alignment_format,data,position+alignment_offset)[0]
                assert align >= 16384, (entry.filename,align)
                aligns.append(align)
        assert aligns, entry.filename
        raw.seek(entry.header_offset+26); name_length,extra_length=struct.unpack('<HH',raw.read(4))
        payload=entry.header_offset+30+name_length+extra_length
        assert entry.compress_type == zipfile.ZIP_STORED and payload % 16384 == 0, entry.filename
        records.append({'name':entry.filename,'bytes':len(data),'sha256':hashlib.sha256(data).hexdigest(),'elfLoadAlignments':aligns,'zipDataOffset':payload})
    assert set(x['name'].split('/')[1] for x in records) == {'arm64-v8a','armeabi-v7a'}
    native_sets={abi:{Path(x['name']).name for x in records if x['name'].split('/')[1]==abi} for abi in ['arm64-v8a','armeabi-v7a']}
    assert native_sets['arm64-v8a'] == native_sets['armeabi-v7a']
    model=json.loads(archive.read('assets/spatial/manifest.json'))
    for item in model['files']:
        data=archive.read('assets/spatial/'+item['name'])
        assert len(data)==item['bytes'] and hashlib.sha256(data).hexdigest()==item['sha256'], item['name']
    for license_name in ['THIRD_PARTY.txt','CommonMark-0.33.0-LICENSE.txt','NATIVE_AUDIO.txt','ONNXRuntime-1.32.0-LICENSE.txt','ONNXRuntime-1.32.0-ThirdPartyNotices.txt']:
        assert len(archive.read('assets/licenses/'+license_name))>100, license_name
    runtime_components=json.loads(archive.read('assets/licenses/runtime-components.json'))
    commonmark=[item for item in runtime_components if item['coordinate']=='org.commonmark:commonmark:0.33.0']
    assert len(commonmark)==1 and commonmark[0]['licenses'], 'Missing CommonMark official POM metadata'
    assert archive.read('assets/licenses/CommonMark-0.33.0-LICENSE.txt') == (root/'app/src/main/assets/licenses/CommonMark-0.33.0-LICENSE.txt').read_bytes()
    assert 'org.commonmark:commonmark:0.33.0' in archive.read('assets/licenses/THIRD_PARTY.txt').decode()
result={'apk':str(apk),'bytes':apk.stat().st_size,'sha256':hashlib.sha256(apk.read_bytes()).hexdigest(),
        'applicationId':package[1],'versionCode':int(package[2]),'versionName':package[3],'minSdk':minimum,'targetSdk':target,
        'signature':signature.strip().splitlines(),'zipAlignment16KiB':True,'nativeLibraries':records,
        'commonmark':commonmark[0],
        'spatialModel':{'revision':model['revision'],'files':model['files']},
        'deviceValidation':'Not performed; APK and host checks do not establish physical-device behavior.'}
args.output.parent.mkdir(parents=True,exist_ok=True);args.output.write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
print(json.dumps({key:result[key] for key in ['apk','bytes','sha256','versionName','minSdk','targetSdk','zipAlignment16KiB']},ensure_ascii=False,indent=2))
print(f'{len(records)} native libraries verified; model and license files verified.')
