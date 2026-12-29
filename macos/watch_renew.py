#!/usr/bin/env python3
"""ZAVIS Relay — local Personal Team renewal for the installed watchOS app (AGPL-3.0)."""
from __future__ import annotations

import contextlib
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import plistlib
import re
import shlex
import subprocess
import sys
import tempfile
import time
import zipfile

VERSION = "1.0.0"
WATCH_VERSION = "1.1"
WATCH_BUILD = "1"
ARCHIVE = Path(sys.argv[0]).resolve()
LABEL = "kr.zavis.relay.watch-renew"
BASE = Path.home() / "Library/Application Support/ZAVIS Relay/WatchRenewal"
PLIST = Path.home() / "Library/LaunchAgents" / (LABEL + ".plist")
PROGRAM = BASE / "ZAVIS-Watch-Renew.pyz"
STATE = BASE / "state.json"
PROJECT = "WatchRelay.xcodeproj"
APP = "WatchRelay.app"
HOUR = 3600
EARLY = 24 * HOUR
PYTHON = "/usr/bin/python3"
XCRUN = "/usr/bin/xcrun"
LAUNCHCTL = "/bin/launchctl"
ENV = {k: v for k, v in os.environ.items() if k in {
    "HOME", "USER", "LOGNAME", "TMPDIR", "LANG", "SHELL", "__CF_USER_TEXT_ENCODING",
}}
ENV.update({"PATH": "/usr/bin:/bin:/usr/sbin:/sbin", "LC_ALL": "en_US.UTF-8"})

NOTES = {
    "watch": "선택한 워치를 찾을 수 없습니다. 워치를 잠금 해제하고 Xcode의 기기 연결을 확인하세요.",
    "locked": "워치에 접근하지 못했습니다. 아이폰과 워치를 맥 가까이 두고 잠금과 신뢰 설정을 확인하세요.",
    "team": "설치에 사용한 프로젝트의 Team과 Bundle Identifier를 확인하세요.",
    "source": "현재 워치 앱과 배포 프로젝트가 다릅니다. 해당 버전에 맞는 도구로 다시 설정하세요.",
    "missing": "기존 워치 앱을 확인할 수 없습니다. Xcode에서 원래 앱을 실행한 뒤 다시 시도하세요.",
    "tools": "맥의 Xcode, watchOS 플랫폼 및 명령줄 도구를 확인하세요.",
    "sign": "Xcode 서명 또는 빌드에 실패했습니다. Xcode 계정 로그인과 인증서, 키체인 접근을 확인하세요.",
    "profile": "서명, 팀, 기기 또는 프로파일 만료일을 검증하지 못해 설치를 중단했습니다.",
    "same": "Xcode가 기존 만료일을 유지했습니다. 새 프로파일이 발급될 때까지 다시 시도합니다.",
    "install": "워치 설치를 확인하지 못했습니다. 워치의 잠금과 연결을 확인하세요.",
    "launch": "설치는 확인했습니다. 워치에서 ZAVIS Relay를 직접 한 번 열어 주세요.",
    "busy": "다른 갱신 작업이 진행 중입니다.",
    "agent": "맥의 백그라운드 등록을 확인하세요. 시스템 설정에서 로그인 항목과 확장 프로그램을 확인하세요.",
    "state": "설정 파일이 없거나 올바르지 않습니다. 설치 도구로 다시 설정하세요.",
    "internal": "점검 중 오류가 발생했습니다. 설치 도구의 상태 확인을 이용하세요.",
    "initial": "기존 워치 앱에 덮어쓰고 만료일을 확인했습니다.",
    "updated": "새 만료일의 프로파일로 워치 앱을 갱신하고 설치를 확인했습니다.",
}


class Problem(Exception):
    def __init__(self, code):
        self.code = code
        super().__init__(NOTES[code])


def require(condition, code):
    if not condition:
        raise Problem(code)


def command(args, timeout=60, reason="tools"):
    # No shell, no credentials, and no command output written to logs.
    try:
        result = subprocess.run([str(x) for x in args], env=ENV, stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                timeout=timeout, check=False)
    except (OSError, subprocess.TimeoutExpired):
        raise Problem(reason) from None
    if result.returncode:
        if reason == "sign":
            text = (result.stdout + result.stderr).lower()
            if any(key in text for key in (b"unable to find a destination", b"device is locked",
                                           b"not available because", b"waiting for all destinations")):
                raise Problem("locked")
            if b"platform is not installed" in text or b"requires xcode" in text:
                raise Problem("tools")
        raise Problem(reason)
    return result.stdout


def configure_xcode():
    try:
        selected = Path(command(["/usr/bin/xcode-select", "-p"]).decode().strip())
    except Problem:
        selected = Path("/")
    if not (selected / "usr/bin/xcodebuild").is_file():
        selected = Path("/Applications/Xcode.app/Contents/Developer")
    require((selected / "usr/bin/xcodebuild").is_file(), "tools")
    ENV["DEVELOPER_DIR"] = str(selected)
    command([XCRUN, "--sdk", "watchos", "--show-sdk-version"])
    command([XCRUN, "--find", "devicectl"])


def device(*args, timeout=60, reason="locked"):
    with tempfile.TemporaryDirectory(prefix="watch-device-") as temp:
        output = Path(temp) / "result.json"
        command([XCRUN, "devicectl", *args, "--json-output", output], timeout, reason)
        try:
            raw = json.loads(output.read_bytes())
            require(raw["info"]["outcome"] == "success", reason)
            require(isinstance(raw["result"], dict), reason)
            return raw["result"]
        except (ValueError, TypeError, KeyError, OSError):
            raise Problem(reason) from None


def watches():
    result = {}
    for item in device("list", "devices", reason="watch").get("devices", []):
        hw = item.get("hardwareProperties") or {}
        props = item.get("deviceProperties") or {}
        link = item.get("connectionProperties") or {}
        uid = hw.get("udid", "")
        if (hw.get("platform", "").lower() != "watchos" or hw.get("reality") != "physical"
                or link.get("pairingState") != "paired" or props.get("developerModeStatus") == "disabled"
                or not re.fullmatch(r"[A-Fa-f0-9-]{16,64}", uid)):
            continue
        name = props.get("name") or hw.get("marketingName") or "Apple Watch"
        result[uid] = "".join(c for c in name if c.isprintable())[:60]
    return result


def app_info(uid, bundle, team):
    apps = device("device", "info", "apps", "--device", uid, "--bundle-id", bundle).get("apps", [])
    matches = [x for x in apps if x.get("bundleIdentifier") == bundle]
    require(len(matches) == 1, "missing")
    current = matches[0]
    require(current.get("teamIdentifier", team) == team, "team")
    require(str(current.get("version")) == WATCH_VERSION and
            str(current.get("bundleVersion")) == WATCH_BUILD, "source")
    return current


def plist(binary, code):
    try:
        data = plistlib.loads(binary)
        require(isinstance(data, dict), code)
        return data
    except (ValueError, TypeError, plistlib.InvalidFileException):
        raise Problem(code) from None


def expiry(profile, identity):
    """Read the expiration of the actual signed product. Never assume now + seven days."""
    team, bundle, uid = identity["team"], identity["bundle"], identity["watch"]
    entitlements = profile.get("Entitlements") or {}
    identifier = entitlements.get("application-identifier", "")
    prefix, _, pattern = identifier.partition(".")
    allowed = pattern == bundle or (pattern.endswith("*") and bundle.startswith(pattern[:-1]))
    require(profile.get("TeamIdentifier") == [team] and
            prefix in profile.get("ApplicationIdentifierPrefix", [team]) and allowed and
            entitlements.get("com.apple.developer.team-identifier", team) == team and
            uid.upper() in {value.upper() for value in profile.get("ProvisionedDevices", [])}, "profile")
    end = profile.get("ExpirationDate")
    if end is None:
        issued = profile.get("CreationDate")
        days = profile.get("TimeToLive")
        require(isinstance(issued, dt.datetime) and type(days) is int and 0 < days <= 366, "profile")
        end = issued + dt.timedelta(days=days)
    require(isinstance(end, dt.datetime), "profile")
    if end.tzinfo is None:
        end = end.replace(tzinfo=dt.timezone.utc)
    return int(end.timestamp())


def check_signed(app, identity):
    info = plist((app / "Info.plist").read_bytes(), "profile")
    require(info.get("WKApplication") is True and info.get("WKWatchOnly") is True and
            info.get("CFBundleIdentifier") == identity["bundle"] and
            info.get("CFBundleShortVersionString") == WATCH_VERSION and
            str(info.get("CFBundleVersion")) == WATCH_BUILD, "profile")
    command(["/usr/bin/codesign", "--verify", "--strict", app], reason="profile")
    embedded = app / "embedded.mobileprovision"
    require(embedded.is_file(), "profile")
    with tempfile.TemporaryDirectory(prefix="watch-profile-") as temp:
        out = Path(temp) / "profile.plist"
        command(["/usr/bin/security", "cms", "-D", "-i", embedded, "-o", out], reason="profile")
        return expiry(plist(out.read_bytes(), "profile"), identity)


def build(directory, identity):
    # Only the reviewed snapshot in this archive is ever built. No remote pulls or project hooks.
    with zipfile.ZipFile(ARCHIVE) as archive:
        for name, expected in snapshot(archive).items():
            blob = archive.read("source/" + name)
            require(hashlib.sha256(blob).hexdigest() == expected, "source")
            file = directory / "src" / name
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(blob)
    derived = directory / "build"
    command([XCRUN, "xcodebuild", "-project", directory / "src" / PROJECT, "-scheme", "WatchRelay",
             "-configuration", "Debug", "-destination", "platform=watchOS,id=" + identity["watch"],
             "-destination-timeout", "60", "-derivedDataPath", derived,
             "-allowProvisioningUpdates", "-allowProvisioningDeviceRegistration",
             "CODE_SIGN_STYLE=Automatic", "DEVELOPMENT_TEAM=" + identity["team"],
             "PRODUCT_BUNDLE_IDENTIFIER=" + identity["bundle"], "build"], timeout=600, reason="sign")
    app = derived / "Build/Products/Debug-watchos" / APP
    require(app.is_dir(), "sign")
    return app, check_signed(app, identity)


def install_product(app, state):
    uid, bundle = state["watch"], state["bundle"]
    app_info(uid, bundle, state["team"])  # May have changed or been removed while we built.
    reply = device("device", "install", "app", "--device", uid, app, timeout=240, reason="install")
    installed = reply.get("installedApplications") or []
    require(len(installed) == 1 and installed[0].get("bundleID") == bundle, "install")



def perform(state, initial=False):
    configure_xcode()
    uid = state["watch"]
    require(uid in watches(), "watch")
    app_info(uid, state["bundle"], state["team"])
    pending = state.get("pending")
    if pending and pending["expires"] > time.time():
        # An install was acknowledged earlier but its readback was interrupted.
        end = pending["expires"]
        installed = pending["installed"]
    else:
        state.pop("pending", None)
        with tempfile.TemporaryDirectory(dir=BASE, prefix="building-") as tmp:
            app, end = build(Path(tmp), state)
            require(end > state["expires"] or (initial and end == state["expires"]), "same")
            require(end > time.time() + 60, "profile")
            install_product(app, state)
            installed = int(time.time())
            if not initial:
                state["pending"] = {"expires": end, "installed": installed}
                save(state)
            try:
                app_info(uid, state["bundle"], state["team"])
            except Problem:
                raise Problem("install") from None
    state.pop("pending", None)
    state.update(expires=end, installed=installed, next_check=end - EARLY)
    try:
        device("device", "process", "launch", "--device", uid, state["bundle"], reason="launch")
    except Problem:
        return "launch"
    return "initial" if initial else "updated"


def snapshot(archive):
    manifest = json.loads(archive.read("sources.json"))
    require(isinstance(manifest, dict) and PROJECT + "/project.pbxproj" in manifest, "source")
    for name in manifest:
        require(name.startswith(("WatchRelay Watch App/", PROJECT + "/")) and
                not any(p in ("", ".", "..") for p in name.split("/")) and
                "\\" not in name and ":" not in name, "source")
    return manifest


def checked_identity(state):
    require(isinstance(state, dict) and
            re.fullmatch(r"[A-Z0-9]{10}", state.get("team", "")) and
            re.fullmatch(r"[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+", state.get("bundle", "")) and
            re.fullmatch(r"[A-Fa-f0-9-]{16,64}", state.get("watch", "")), "state")
    return state


def project_from(path):
    path = Path(path).expanduser().resolve()
    for candidate in (path, *path.parents):
        if candidate.name == PROJECT:
            return candidate
    if (path / "watchos" / PROJECT).is_dir():
        return path / "watchos" / PROJECT
    return path / PROJECT


def project_identity(project):
    """Read signing settings only. Never evaluate or build a project selected by the user."""
    root = project.parent
    require(project.name == PROJECT and (project / "project.pbxproj").is_file(), "team")
    with zipfile.ZipFile(ARCHIVE) as archive:
        manifest = snapshot(archive)
    src = root / "WatchRelay Watch App"
    # Avoid overwriting edits or silently pinning a different build of the same version.
    require(src.is_dir() and {f.relative_to(root).as_posix() for f in src.rglob("*.swift")} ==
            {n for n in manifest if n.endswith(".swift")}, "source")
    for name, expected in manifest.items():
        if name.startswith("WatchRelay Watch App/"):
            path = root / name
            require(path.is_file() and hashlib.sha256(path.read_bytes()).hexdigest() == expected, "source")
    data = plist(command(["/usr/bin/plutil", "-convert", "xml1", "-o", "-",
                          project / "project.pbxproj"], reason="team"), "team")
    try:
        objects = data["objects"]
        targets = [value for value in objects.values() if value.get("isa") == "PBXNativeTarget"
                   and value.get("name") == "WatchRelay"]
        require(len(targets) == 1, "team")
        config = objects[targets[0]["buildConfigurationList"]]
        debug = [objects[key]["buildSettings"] for key in config["buildConfigurations"]
                 if objects[key].get("name") == "Debug"]
        require(len(debug) == 1, "team")
        settings = debug[0]
        require(settings.get("MARKETING_VERSION") == WATCH_VERSION and
                str(settings.get("CURRENT_PROJECT_VERSION")) == WATCH_BUILD, "source")
        team = settings.get("DEVELOPMENT_TEAM", "")
        bundle = settings.get("PRODUCT_BUNDLE_IDENTIFIER", "")
        require(re.fullmatch(r"[A-Z0-9]{10}", team) and
                re.fullmatch(r"[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+", bundle), "team")
        return team, bundle
    except (KeyError, TypeError, AttributeError):
        raise Problem("team") from None


def find_projects():
    derived = Path.home() / "Library/Developer/Xcode/DerivedData"
    found = []
    for entry in derived.glob("WatchRelay-*/info.plist"):
        try:
            workspace = plist(entry.read_bytes(), "team").get("WorkspacePath")
            if workspace:
                project = project_from(workspace)
                if project.is_dir() and project not in found:
                    found.append(project)
        except (OSError, ValueError, Problem):
            continue
    return found


def select(title, options):
    require(bool(options), "watch")
    if len(options) == 1:
        return 0
    print(title)
    for idx, label in enumerate(options, 1):
        print(f"  {idx}. {label}")
    response = input("번호를 입력하세요. 취소하려면 Enter를 누르세요. ").strip()
    if not response.isdigit() or not 1 <= int(response) <= len(options):
        raise KeyboardInterrupt
    return int(response) - 1


def choose_project():
    choices = {}
    for candidate in find_projects():
        try:
            choices[project_identity(candidate)] = candidate
        except (Problem, OSError):
            pass
    if choices:
        keys = list(choices)
        return keys[select("워치에 설치할 때 사용한 프로젝트를 선택하세요.",
                           [str(choices[key]) for key in keys])]
    print("처음 설치할 때 Team을 선택한 WatchRelay.xcodeproj가 필요합니다.")
    print("Finder에서 그 프로젝트를 터미널로 끌어 놓고 Enter를 누르세요.")
    line = input("프로젝트 위치 › ").strip()
    if not line:
        raise KeyboardInterrupt
    if not Path(line).expanduser().is_dir():
        tokens = shlex.split(line)
        require(len(tokens) == 1, "team")
        line = tokens[0]
    return project_identity(project_from(line))


def stamp(value):
    return dt.datetime.fromtimestamp(value).strftime("%Y-%m-%d %H:%M %Z").strip() if value else "미확인"


def atomic(path, blob):
    path.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as file:
        tmp = Path(file.name)
        file.write(blob)
    try:
        os.chmod(tmp, 0o600)
        os.replace(tmp, path)
    finally:
        if tmp.exists():
            tmp.unlink()


def save(state):
    atomic(STATE, json.dumps(state, ensure_ascii=False, sort_keys=True).encode("utf-8"))


def load():
    try:
        state = checked_identity(json.loads(STATE.read_bytes()))
        require(all(type(state.get(key)) is int and state[key] >= 0
                    for key in ("expires", "installed", "next_check", "attempted")), "state")
        require(state.get("result") in NOTES, "state")
        if "pending" in state:
            p = state["pending"]
            require(isinstance(p, dict) and isinstance(p.get("expires"), int) and
                    isinstance(p.get("installed"), int) and p["expires"] > state["expires"], "state")
        return state
    except (OSError, TypeError, ValueError):
        raise Problem("state") from None


@contextlib.contextmanager
def exclusive():
    import fcntl
    BASE.mkdir(parents=True, mode=0o700, exist_ok=True)
    require(not BASE.is_symlink() and BASE.stat().st_uid == os.getuid(), "state")
    os.chmod(BASE, 0o700)
    with (BASE / "operation.lock").open("ab") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Problem("busy") from None
        yield


def alert(text):
    # Pass text as an argument, never as AppleScript code.
    script = ('on run argv\n'
              'display notification (item 1 of argv) with title "ZAVIS Relay · 워치 서명"\n'
              'end run')
    with contextlib.suppress(Problem):
        command(["/usr/bin/osascript", "-e", script, text], timeout=10)


def retry_time(expires, now):
    remaining = expires - now
    if remaining < -24 * HOUR:
        return now + HOUR
    if remaining <= 2 * HOUR:
        return now + 15 * 60
    return now + HOUR


def check(force=False, initial=None):
    state = initial if initial is not None else load()
    now = int(time.time())
    if not force and now < state["next_check"]:
        return True
    state["attempted"] = now
    # Quota and battery guard: do nothing until the last 24 hours, even after waking up.
    try:
        outcome = perform(state, initial=initial is not None)
    except Exception as error:
        code = error.code if isinstance(error, Problem) else "internal"
        if initial is not None:
            raise Problem(code) from None
        state["result"] = code
        now = int(time.time())
        state["next_check"] = retry_time(state["expires"], now)
        # Never stretch the retry window beyond the deadline on a manual check.
        if state["expires"] - now > EARLY:
            state["next_check"] = state["expires"] - EARLY
        if now >= state["expires"] - 12 * HOUR and now >= state.get("alert_after", 0):
            alert(NOTES[code] + " 만료 " + stamp(state["expires"]))
            state["alert_after"] = now + 6 * HOUR
        save(state)
        return False
    state.update(result=outcome, alert_after=0)
    if state["next_check"] <= now:
        state["next_check"] = retry_time(state["expires"], now)
    if initial is None:
        save(state)
        alert(NOTES[outcome] + " 만료 " + stamp(state["expires"]))
    return True


def agent_spec():
    # Coalesce missed calendar ticks on wake. No daemon running between checks.
    return {"Label": LABEL,
            "ProgramArguments": [PYTHON, "-I", "-B", str(PROGRAM), "--tick"],
            "RunAtLoad": True,
            "StartCalendarInterval": [{"Minute": m} for m in (0, 15, 30, 45)],
            "ProcessType": "Background",
            "LimitLoadToSessionType": "Aqua",
            "Umask": 0o077}


def gui():
    return "gui/" + str(os.getuid())


def registered():
    try:
        command([LAUNCHCTL, "print", gui() + "/" + LABEL], reason="agent")
        return True
    except Problem:
        return False


def unregister():
    if registered():
        command([LAUNCHCTL, "bootout", gui() + "/" + LABEL], reason="agent")
    require(not registered(), "agent")


def register():
    command([LAUNCHCTL, "bootstrap", gui(), PLIST], reason="agent")
    require(registered(), "agent")


def deploy(state):
    targets = [PROGRAM, STATE, PLIST]
    require(not any(p.is_symlink() for p in targets), "agent")
    previous = {p: p.read_bytes() if p.is_file() else None for p in targets}
    running = registered()
    if previous[PLIST]:
        require(plist(previous[PLIST], "agent").get("Label") == LABEL, "agent")
    require(not running or previous[PLIST] is not None, "agent")
    blob = ARCHIVE.read_bytes()
    unregister()
    try:
        atomic(PROGRAM, blob)
        command([PYTHON, "-I", "-B", PROGRAM, "--verify"], reason="agent")
        save(state)
        atomic(PLIST, plistlib.dumps(agent_spec()))
        register()
    except Exception:
        with contextlib.suppress(Problem):
            unregister()
        for path, old in previous.items():
            if old is None:
                path.unlink(missing_ok=True)
            else:
                atomic(path, old)
        if running:
            with contextlib.suppress(Problem):
                register()
        raise Problem("agent") from None


def status():
    state = load()
    print("백그라운드 등록  ", "정상" if registered() else "확인 필요")
    print("워치 앱 확인     ", stamp(state["installed"]))
    print("프로파일 만료    ", stamp(state["expires"]))
    print("다음 갱신 시도   ", stamp(state["next_check"]), "이후 맥이 깨어 있을 때")
    print("최근 확인        ", stamp(state["attempted"]))
    print(NOTES[state["result"]])
    if state["expires"] <= time.time():
        print("확인한 프로파일이 만료되었습니다. 워치 연결 후 지금 다시 확인하세요.")


def setup():
    print("\n갤럭시와 연결한 워치를 손목에 차고 잠금을 풀어 주세요.")
    print("아이폰과 워치가 Xcode의 기기 목록에 보이는 상태로 진행하세요.")
    configure_xcode()
    team, bundle = choose_project()
    available = watches()
    uid = list(available)[select("자동 갱신할 워치를 선택하세요.", list(available.values()))]
    app_info(uid, bundle, team)
    state = checked_identity({"team": team, "bundle": bundle, "watch": uid, "expires": 0})
    if STATE.is_file():
        old = load()
        if all(state[key] == old[key] for key in ("team", "bundle", "watch")):
            state["expires"] = old["expires"]
        else:
            print("기존 갱신 대상이 아래 기기와 앱으로 변경됩니다.")
    print("\n워치  ", available[uid], "\n앱    ", bundle, "·", WATCH_VERSION)
    print("지금 같은 앱을 한 번 서명해 덮어쓰고 맥 로그인 계정에 갱신 도구를 등록합니다.")
    print("기기 등록이 만료되면 Xcode가 선택한 워치를 같은 팀에 다시 등록할 수 있습니다.")
    print("만료 24시간 전부터 갱신합니다. 앱이나 기존 Xcode 프로젝트는 삭제하지 않습니다.")
    print("실행 후 워치에서 연결 상태를 확인하세요. Apple 계정 암호는 입력하지 마세요.")
    if input("진행하려면 1을 입력하고 Enter를 누르세요. ").strip() != "1":
        raise KeyboardInterrupt
    print("맥에서 서명과 워치 설치를 확인하고 있습니다. 몇 분 걸릴 수 있습니다.", flush=True)
    check(force=True, initial=state)
    deploy(state)
    print("\n자동 갱신 설정 완료")
    status()
    print("상태 확인과 해제는 이 파일을 다시 실행하세요.")


def remove():
    if input("워치 앱은 유지하고 이 맥의 자동 갱신만 해제합니다. 진행하려면 1을 입력하세요. ").strip() != "1":
        raise KeyboardInterrupt
    if PLIST.exists():
        require(not PLIST.is_symlink() and plist(PLIST.read_bytes(), "agent").get("Label") == LABEL, "agent")
    unregister()
    for path in (PLIST, PROGRAM, STATE):
        path.unlink(missing_ok=True)
    print("자동 갱신을 해제했습니다. 기존 앱과 Xcode 프로젝트는 그대로입니다.")


def main(args):
    if args == ["--version"]:
        print("ZAVIS Watch Renew", VERSION)
        return 0
    if args == ["--verify"]:
        with zipfile.ZipFile(ARCHIVE) as z:
            manifest = snapshot(z)
            require(z.testzip() is None and all(hashlib.sha256(z.read("source/" + k)).hexdigest() == v
                    for k, v in manifest.items()), "source")
        print("워치 프로젝트 파일 검사 통과", len(manifest))
        return 0
    require(sys.platform == "darwin" and sys.version_info >= (3, 9) and os.geteuid() != 0, "tools")
    os.umask(0o077)
    if not args:
        print("ZAVIS Relay · Apple Watch 자동 갱신", VERSION)
        if STATE.exists():
            print("1  상태 확인\n2  지금 갱신 시도\n3  다시 설정\n4  자동 갱신 해제")
            option = input("번호를 선택하세요. Enter만 누르면 상태를 확인합니다. ").strip() or "1"
            if option not in ("1", "2", "3", "4"):
                raise KeyboardInterrupt
            args = [["--status"], ["--now"], ["--install"], ["--uninstall"]][int(option) - 1]
        else:
            args = ["--install"]
    if args == ["--status"]:
        status()
        return 0
    with exclusive():
        if args == ["--tick"]:
            check()
        elif args == ["--now"]:
            ok = check(force=True)
            status()
            return 0 if ok else 1
        elif args == ["--install"]:
            setup()
        elif args == ["--uninstall"]:
            remove()
        else:
            print("--status | --now | --install | --uninstall | --verify | --version")
            return 2
    return 0


def run():
    try:
        return main(sys.argv[1:])
    except (KeyboardInterrupt, EOFError):
        print("\n작업을 취소했습니다.")
        return 1
    except Problem as error:
        if sys.argv[1:] == ["--tick"]:
            return 0 if error.code == "busy" else 1
        print("\n점검 필요 ·", error.code)
        print(str(error))
        return 1
    except Exception as error:
        print(NOTES["internal"], type(error).__name__)
        return 1


if __name__ == "__main__":
    sys.exit(run())
