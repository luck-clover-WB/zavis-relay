#!/usr/bin/env python3
"""Fetch a verified watchOS project into a NEW directory. Never builds, signs or erases."""
from __future__ import annotations
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import stat
import subprocess
import sys
import tempfile
import urllib.parse
import urllib.request
import zipfile

REPO = 'luck-clover-WB/zavis-relay'
PROJECT = 'WatchRelay.xcodeproj'
PBX = PROJECT + '/project.pbxproj'
LIMIT = 32 * 1024 * 1024
HERE = Path(__file__).resolve().parent

class GitHubRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        dest = urllib.parse.urlsplit(newurl)
        if dest.scheme != 'https' or dest.netloc not in {
            'release-assets.githubusercontent.com', 'objects.githubusercontent.com',
            'github-releases.githubusercontent.com'
        }:
            raise ValueError("GitHub 배포 주소를 확인할 수 없습니다.")
        return super().redirect_request(req, fp, code, msg, headers, newurl)

def get(url, limit):
    request = urllib.request.Request(url, headers={'User-Agent': 'ZAVIS-Relay'})
    with urllib.request.build_opener(GitHubRedirect).open(request, timeout=40) as response:
        data = response.read(limit + 1)
        if response.status != 200 or len(data) > limit:
            raise ValueError("배포 파일 크기 또는 응답이 올바르지 않습니다.")
        return data

def fetch():
    release = json.loads(get(f'https://api.github.com/repos/{REPO}/releases/latest', 1024 * 1024))
    tag = release['tag_name']
    if release['draft'] or release['prerelease'] or not re.fullmatch(r'v[1-9]\d{0,3}\.\d{1,2}\.\d{1,2}', tag):
        raise ValueError('정식 버전을 확인하지 못했습니다.')
    name = 'ZAVIS-Relay-' + tag[1:]
    matches = [a for a in release['assets'] if a['name'] == name + '.zip']
    if len(matches) != 1:
        raise ValueError('버전에 맞는 ZIP을 찾지 못했습니다.')
    item = matches[0]
    url = f'https://github.com/{REPO}/releases/download/{tag}/{name}.zip'
    if item.get('state') != 'uploaded' or item['browser_download_url'] != url or not 0 < item['size'] <= LIMIT:
        raise ValueError('배포 위치 또는 파일 크기가 올바르지 않습니다.')
    archive = get(url, item['size'])
    if len(archive) != item['size'] or item['digest'] != 'sha256:' + hashlib.sha256(archive).hexdigest():
        raise ValueError('ZIP 검증에 실패했습니다.')
    return name, archive

def carry_signing(earlier, fresh):
    # Only copy the two signing identifiers. No secrets, build settings or files are uploaded.
    for field in ('DEVELOPMENT_TEAM','PRODUCT_BUNDLE_IDENTIFIER'):
        pattern = r'(?m)^(\s*' + field + r'\s*=\s*)"?([a-zA-Z0-9._-]*)"?;'
        values = {value for _, value in re.findall(pattern, earlier) if value}
        if len(values) == 1:
            value = values.pop()
            fresh = re.sub(pattern, lambda match: match[1] + value + ';', fresh)
            if field == 'DEVELOPMENT_TEAM':
                fresh = fresh.replace('DevelopmentTeam = "";', 'DevelopmentTeam = ' + value + ';')
    return fresh

def prepare(name, archive, existing, parent):
    files = {}
    with zipfile.ZipFile(io.BytesIO(archive)) as z:
        entries = z.infolist()
        if len(entries) > 2500 or sum(item.file_size for item in entries) > 96 * 1024 * 1024:
            raise ValueError('비정상적인 ZIP 크기입니다.')
        for entry in entries:
            if entry.is_dir():
                continue
            path = PurePosixPath(entry.filename)
            if (path.is_absolute() or '..' in path.parts or '\\' in entry.filename or ':' in entry.filename or
                    stat.S_ISLNK(entry.external_attr >> 16) or not path.parts or path.parts[0] != name):
                raise ValueError('압축 경로를 확인할 수 없습니다.')
            if len(path.parts) >= 3 and path.parts[1] == 'watchos':
                rel = '/'.join(path.parts[2:])
                if rel in files:
                    raise ValueError('중복 파일이 있습니다.')
                files[rel] = z.read(entry)
    if PBX not in files or 'WatchRelay Watch App/Info.plist' not in files:
        raise ValueError('워치 프로젝트를 찾지 못했습니다.')
    previous = existing / PBX
    if previous.is_file():
        files[PBX] = carry_signing(previous.read_text(encoding='utf-8'),files[PBX].decode('utf-8')).encode('utf-8')
    parent.mkdir(parents=True,exist_ok=True)
    dest = Path(tempfile.mkdtemp(prefix=name+'-Watch-', dir=parent))
    for rel, data in files.items():
        target = dest / rel
        target.parent.mkdir(parents=True,exist_ok=True)
        with target.open('xb') as f:
            f.write(data)
        if target.name in ('Update-Watch.command','verify.command'):
            target.chmod(0o755)
    return dest / PROJECT

def main():
    check = sys.argv[1:] == ['--check']
    if not check and (sys.argv[1:] or sys.platform != 'darwin'):
        raise SystemExit('macOS에서 실행하세요. 파일을 생성하지 않는 검사는 --check를 사용합니다.')
    name, data = fetch()
    print('GitHub ZIP 검증 완료 ·', name)
    if check:
        with tempfile.TemporaryDirectory() as root:
            project = prepare(name, data, HERE, Path(root))
            if not (project/'project.pbxproj').is_file():
                raise ValueError('프로젝트 확인 실패')
        print('워치 프로젝트 확인 완료')
        return
    project = prepare(name,data,HERE,Path.home()/'Downloads')
    print('새 프로젝트 위치',project)
    print('기존 워치 앱과 같은 Team 및 Bundle Identifier를 확인하고 워치를 선택해 ⌘R로 설치하세요.')
    subprocess.run(['/usr/bin/open','-a','Xcode',str(project)],check=True)

if __name__ == '__main__':
    try:
        main()
    except Exception as exc:
        print('업데이트를 중단했습니다. 기존 프로젝트는 그대로 유지됩니다.', type(exc).__name__, file=sys.stderr)
        print('https://github.com/'+REPO+'/releases/latest', file=sys.stderr)
        sys.exit(1)
