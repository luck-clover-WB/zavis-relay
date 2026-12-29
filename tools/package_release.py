"""Assemble the local source release only from a reviewed subset of the project."""
from __future__ import annotations

import hashlib
import json
import os
import plistlib
import re
import shutil
import stat
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT.parent / 'dist'
EXECUTABLE = {'gradlew', 'watchos/verify.command', 'watchos/Update-Watch.command', 'tools/test-linux.sh'}

def source_version():
    gradle = (ROOT / 'app/build.gradle.kts').read_text(encoding='utf-8')
    major, minor, patch = [int(re.search(rf'^val appVersion{field} = (\d+)$', gradle, re.M)[1])
                           for field in ("Major", "Minor", "Patch")]
    if not (1 <= major <= 9999 and minor < 100 and patch < 100):
        raise ValueError("Invalid Android version")
    return f"{major}.{minor}.{patch}"

VERSION = source_version()
NAME = 'ZAVIS-Relay-' + VERSION

def digest(blob):
    return hashlib.sha256(blob).hexdigest()

def sources():
    names = """README.md NOTICE.md LICENSE INSTALL-KO.html .gitignore
        build.gradle.kts settings.gradle.kts gradle.properties gradlew gradlew.bat
        gradle/wrapper/gradle-wrapper.jar gradle/wrapper/gradle-wrapper.properties
        app/proguard-rules.pro app/build.gradle.kts
        watchos/verify.command watchos/Update-Watch.command watchos/project.yml watchos/Tests/main.swift
        watchos/Tests/Fixtures/android.txt watchos/Tests/Fixtures/watch.txt
        watchos/WatchRelay.xcodeproj/project.pbxproj
        watchos/WatchRelay.xcodeproj/project.xcworkspace/contents.xcworkspacedata
        watchos/WatchRelay.xcodeproj/xcshareddata/xcschemes/WatchRelay.xcscheme
        docs/licenses/Gradle-LICENSE.txt docs/licenses/Gradle-NOTICE.txt
        docs/licenses/SchibstedGrotesk-OFL.txt
        tools/test-linux.sh tools/test_media.py tools/sign-local.ps1 tools/wifi_transfer.py tools/package_release.py""".split()
    for folder, extensions in [('app/src', {'.kt','.xml','.ttf'}),
                               ('watchos/WatchRelay Watch App',{'.swift','.json','.png','.plist'})]:
        for p in (ROOT/folder).rglob('*'):
            if p.is_file() and not any(x.startswith('.') for x in p.relative_to(ROOT).parts) and p.suffix in extensions:
                names.append(p.relative_to(ROOT).as_posix())
    result = {}
    for name in sorted(names):
        p = ROOT / name
        assert p.is_file() and p.resolve().is_relative_to(ROOT) and not p.is_symlink(), name
        data = p.read_bytes()
        if not name.endswith(('.ttf','.jar','.png')):
            text = data.decode('utf-8-sig')
            blocked = (r'-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----',
                       r'(?i)(?:[a-z]:[\\/](?:Users|work)[\\/]|/(?:Users|home)/[^/\s]+/)',
                       r'(?:github_pat_[a-zA-Z0-9_]{20,}|gh[opusr]_[a-zA-Z0-9]{30,})')
            if any(re.search(pattern, text) for pattern in blocked):
                raise ValueError("Local data in "+name)
        if name.endswith(('.xml','.xcscheme','.xcworkspacedata')):
            ET.fromstring(data)
        if name.endswith('.plist'):
            info = plistlib.loads(data)
            assert info['WKWatchOnly'] and info['WKApplication'] and info['UIBackgroundModes']==['bluetooth-central']
        if name.endswith('.json'):
            json.loads(data)
        result[name] = data
    assert digest(result['gradle/wrapper/gradle-wrapper.jar']) == '81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f'
    pbx = result['watchos/WatchRelay.xcodeproj/project.pbxproj'].decode()
    assert pbx.count('PRODUCT_BUNDLE_IDENTIFIER = kr.zavis.relaypersonal.watchkitapp;') == 2
    assert 'CODE_SIGN_ENTITLEMENTS' not in pbx
    assert 'BackgroundKeeper' not in pbx
    ids = set(re.findall(r'(?m)^\s*([0-9A-F]{24}) (?:/\*.*?\*/ )?= \{',pbx))
    assert set(re.findall(r'\b[0-9A-F]{24}\b', pbx)) == ids
    assert 'app/src/main/AndroidManifest.xml' in result
    scheme = ET.fromstring(result['watchos/WatchRelay.xcodeproj/xcshareddata/xcschemes/WatchRelay.xcscheme'])
    for target in scheme.iter('BuildableReference'):
        assert target.attrib['BlueprintIdentifier'] in ids
    for name in result:
        if name.startswith('watchos/WatchRelay Watch App/') and name.endswith('.swift'):
            assert pbx.count('/* '+Path(name).name+' in Sources */') == 2, name
    return result

def package():
    OUT.mkdir(exist_ok=True)
    apk = OUT / (NAME+'.apk')
    meta = json.loads((ROOT/'app/build/outputs/apk/release/output-metadata.json').read_text(encoding='utf-8'))
    assert meta['elements'][0]['versionName'] == VERSION and meta['applicationId'] == 'kr.zavis.watchrelay'
    assert meta['variantName'] == 'release'
    assert NAME + '.apk' in (ROOT/'INSTALL-KO.html').read_text(encoding='utf-8')
    with ZipFile(apk) as android:
        assert android.testzip() is None
        assert 'AndroidManifest.xml' in android.namelist() and 'classes.dex' in android.namelist()
    files = sources()
    filename = OUT / (NAME+'.zip')
    tmp = filename.with_suffix('.zip.tmp')
    with ZipFile(tmp, 'w') as z:
        for name,blob in files.items():
            info=ZipInfo(NAME+'/'+name, (2026,12,29,0,0,0))
            info.create_system=3
            mode = 0o755 if name in EXECUTABLE else 0o644
            info.external_attr = (stat.S_IFREG|mode)<<16
            z.writestr(info, blob, compress_type=ZIP_DEFLATED, compresslevel=9)
    with ZipFile(tmp) as z:
        assert z.testzip() is None and len(z.namelist()) == len(files)
        for name,blob in files.items():
            assert z.read(NAME+'/'+name)==blob, name
    os.replace(tmp,filename)
    helpfile = OUT/'INSTALL-KO.html'
    shutil.copyfile(ROOT/helpfile.name, helpfile)
    updater = OUT/'Update-Watch.command'
    shutil.copyfile(ROOT/'watchos'/updater.name, updater)
    sums = ''.join(digest(p.read_bytes())+'  '+p.name+'\n' for p in (apk,filename,helpfile,updater))
    (OUT/'SHA256SUMS.txt').write_text(sums,encoding='ascii',newline='\n')
    launcher = r"""@echo off
setlocal
title ZAVIS Relay - private Wi-Fi
cd /d "%~dp0"
python -B -X utf8 "..\{project}\tools\wifi_transfer.py"
if errorlevel 1 pause
endlocal
"""
    if re.fullmatch('[A-Za-z0-9_. -]+', ROOT.name):
        (OUT/'WiFi-Transfer.cmd').write_text(launcher.format(project=ROOT.name),encoding='ascii',newline='\r\n')
    print('PASS:',len(files),'sources, Xcode project and scheme, XML / plist, archive readback')
    print(sums)

if __name__ == '__main__':
    package()
