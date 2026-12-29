"""ZAVIS Relay: limited Windows-to-Galaxy/Mac transfer, only while explicitly running."""
from __future__ import annotations

import base64
import hashlib
import ipaddress
import json
import secrets
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from package_release import NAME as VERSION, VERSION as DISPLAY_VERSION
DIST = Path(__file__).resolve().parents[2] / "dist"
TYPES = {VERSION+'.apk': 'application/vnd.android.package-archive',
         VERSION+'.zip': 'application/zip', 'INSTALL-KO.html': 'text/html; charset=utf-8'}
TTL = 3600

def private_interface():
    query = r"""
    $ErrorActionPreference='Stop'
    $data = @(Get-NetConnectionProfile | Where-Object { $_.NetworkCategory -eq 'Private' -and $_.IPv4Connectivity -in @('Internet','LocalNetwork') } |
        ForEach-Object { Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex $_.InterfaceIndex |
            Where-Object { $_.AddressState -eq 'Preferred' -and !$_.SkipAsSource } |
            Select-Object -Property IPAddress,PrefixLength })
    ConvertTo-Json -InputObject $data -Compress
    """
    interfaces = json.loads(subprocess.check_output(
        ['powershell.exe', '-NoProfile', '-NonInteractive', '-Command', query], timeout=18))
    for item in interfaces:
        ip = ipaddress.ip_interface(item["IPAddress"] + '/' + str(item["PrefixLength"]))
        if any(ip.ip in ipaddress.ip_network(subnet) for subnet in ('10.0.0.0/8','172.16.0.0/12','192.168.0.0/16')):
            return ip
    raise RuntimeError("개인 네트워크를 찾지 못했습니다. 유선 연결과 Wi-Fi를 확인하거나 USB로 파일을 옮기세요.")

def load_files():
    expected = dict(line.split('  ', 1)[::-1] for line in (DIST/'SHA256SUMS.txt').read_text('ascii').splitlines())
    payloads = {}
    for name in TYPES:
        p = DIST / name
        if p.resolve().parent != DIST.resolve() or p.is_symlink():
            raise RuntimeError('경로 오류 · ' + name)
        data = p.read_bytes()
        if hashlib.sha256(data).hexdigest() != expected.get(name):
            raise RuntimeError('파일 무결성 확인 실패 · ' + name)
        payloads[name] = data
    return payloads

def landing(url, files):
    try:
        import zxingcpp as z
        qr = z.write_barcode_to_svg(z.create_barcode(url, z.BarcodeFormat.QRCode), scale=8)
        symbol = '<img src="data:image/svg+xml;base64,' + base64.b64encode(qr.encode()).decode() + '" alt="갤럭시에서 스캔할 전송 주소">'
    except (ImportError, AttributeError):
        symbol = ''
    digest = hashlib.sha256(files[VERSION+'.apk']).hexdigest()
    return f"""<!doctype html><html lang="ko">
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>ZAVIS Relay · 설치 파일</title><style>
*{{box-sizing:border-box}}body{{color:#103331;background:#eef4f0;letter-spacing:-.015em;font:16px/1.55 -apple-system,BlinkMacSystemFont,"Malgun Gothic",sans-serif;margin:0;word-break:keep-all}}
main{{width:min(800px,92%);margin:5vh auto}}header{{padding:8px 3px 16px}}h1{{font-size:clamp(28px,5vw,40px);line-height:1.2;margin:8px 0 12px;letter-spacing:-.04em}}
nav{{display:grid;grid-template-columns:1fr 1fr;gap:14px}}small{{color:#006752;font-weight:700;letter-spacing:.04em}}
article,aside{{background:white;border-radius:18px;padding:22px}}article{{display:flex;flex-direction:column;gap:10px}}
b{{font-size:21px}}p{{margin:0 0 10px}}a{{color:#006b56}}nav a{{background:#006b56;color:white;font-weight:bold;text-decoration:none;border-radius:12px;padding:14px 12px;text-align:center;margin-top:auto}}article+article a{{background:#173836}}
aside{{display:flex;gap:24px;align-items:center;margin:16px 0}}img{{width:190px;height:auto;flex-shrink:0}}code{{font-family:ui-monospace,Consolas,monospace;font-size:1.05em;overflow-wrap:anywhere}}footer{{padding:7px 5px;color:#48615c;font-size:14px}}footer code{{font-size:12px;word-break:break-all}}
@media(max-width:650px){{main{{margin:12px auto}}nav{{grid-template-columns:1fr}}aside img{{display:none}}nav a{{font-size:17px}}article{{padding:18px}}}}
</style><main><header><small>ZAVIS RELAY &nbsp; / &nbsp; {DISPLAY_VERSION}</small><h1>기기에 맞는 파일을 받으세요</h1>
<p>아이폰과 워치의 페어링을 유지하세요. 두 기기에서 설치한 다음 갤럭시의 연결 코드를 워치에 입력합니다.</p></header>
<nav><article><small>01 &nbsp; GALAXY S25+</small><b>갤럭시 앱</b><p>APK를 설치한 뒤 연결 스위치를 켜고 근처 기기와 알림 접근을 허용하세요.</p>
<a download href="{url}/{VERSION}.apk">APK 다운로드</a></article>
<article><small>02 &nbsp; MACBOOK</small><b>애플워치 앱과 전체 소스</b><p>ZIP을 풀고 watchos 폴더의 WatchRelay.xcodeproj를 여세요. Personal Team과 실제 워치를 선택합니다.</p>
<a download href="{url}/{VERSION}.zip">Xcode 프로젝트 다운로드</a></article></nav>
<aside>{symbol}<div><b>같은 Wi-Fi에서 접속</b><p>갤럭시로 PC의 QR을 스캔하거나 맥북 Safari에서 아래 주소를 입력하세요.</p>
<code>{url}</code><p style="margin:14px 0 0"><a href="{url}/INSTALL-KO.html">설치 순서와 문제 해결 보기 →</a></p></div></aside>
<footer>PC 전송 창을 닫거나 시작 후 60분이 지나면 이 주소는 만료됩니다. 신뢰하는 개인 네트워크에서만 사용하세요.<br>
APK SHA-256 &nbsp; <code>{digest}</code></footer></main></html>""".encode('utf-8')

def create(ip):
    files = load_files()
    token = '/' + ''.join(secrets.choice('abcdefghjkmnpqrstuvwxyz23456789') for _ in range(12))
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass  # The URL is temporary and is not written to an access log.
        def setup(self):
            super().setup()
            self.connection.settimeout(8)
        def do_HEAD(self):
            self.do_GET()
        def do_GET(self):
            if self.headers.get('Host') != host:
                self.send_error(404)
                return
            if self.path in (token, token + '/'):
                name = ''
                mime = 'text/html; charset=utf-8'
                blob = page
            elif self.path in routes:
                name = routes[self.path]
                mime, blob = TYPES[name], files[name]
            else:
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header('Content-Length', str(len(blob)))
            self.send_header('Content-Type', mime)
            self.send_header('X-Content-Type-Options','nosniff')
            self.send_header('Cache-Control','no-store')
            self.send_header('Referrer-Policy','no-referrer')
            self.send_header('Content-Security-Policy',"default-src 'none'; img-src data:; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'")
            if name.endswith(('.apk','.zip')):
                self.send_header('Content-Disposition', 'attachment; filename="' + name + '"')
            self.end_headers()
            if self.command == 'GET':
                try:
                    self.wfile.write(blob)
                except (BrokenPipeError, ConnectionResetError, TimeoutError):
                    pass
    class Server(ThreadingHTTPServer):
        def verify_request(self, request, client_address):
            return ipaddress.ip_address(client_address[0]) in ip.network
    server = Server((str(ip.ip), 0),Handler)
    host = f'{ip.ip}:{server.server_port}'
    url = 'http://' + host + token
    routes = {token+'/'+name:name for name in files}
    page = landing(url, files)
    return server, url

def check():
    from contextlib import closing
    with closing_server(ipaddress.ip_interface('127.0.0.1/32')) as (server, url):
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        def fetch(target):
            with closing(opener.open(target,timeout=5)) as response:
                return response.read()
        assert 'ZAVIS'.encode() in fetch(url)
        for name, data in load_files().items():
            assert fetch(url+'/'+name) == data
        for path in ('/','/unlisted', '/..%2Fprivate','/INSTALL-KO.html?other','/../README.md','/tools/sign-local.ps1'):
            try:
                fetch(url.rsplit('/',1)[0]+'/' if path=='/' else url+path)
                raise RuntimeError('Invalid route accepted')
            except urllib.error.HTTPError as e:
                assert e.code == 404
        print('PASS: loopback, exact downloads, path restrictions')

from contextlib import contextmanager
@contextmanager
def closing_server(ip):
    server,url = create(ip)
    thread = threading.Thread(target=server.serve_forever,daemon=True)
    thread.start()
    try:
        yield server,url
    finally:
        server.shutdown()
        server.server_close()
        thread.join()

def run():
    with closing_server(private_interface()) as (_,url):
        print('ZAVIS Relay · 갤럭시와 맥북을 PC와 같은 개인 네트워크에 연결하세요.')
        print('PC에서 열린 페이지의 QR을 스캔하거나 아래 주소를 입력하세요.\n\n  '+url+'\n')
        print('전송 창을 닫거나 Ctrl+C를 누르면 즉시 종료됩니다. 최대 60분 동안만 유효합니다.')
        webbrowser.open(url)
        time.sleep(TTL)

if __name__ == '__main__':
    try:
        if sys.argv[1:]==['--check']:
            check()
        elif not sys.argv[1:]:
            run()
        else:
            raise SystemExit('Unsupported argument')
    except KeyboardInterrupt:
        pass
