"""Build the Mac renewal tool from one known, public WatchRelay snapshot. Python 3.9+."""
import hashlib
import json
from pathlib import Path
import re
import zipfile

ROOT = Path(__file__).resolve().parents[1]
FILES = [
    "WatchRelay.xcodeproj/project.pbxproj",
    "WatchRelay.xcodeproj/project.xcworkspace/contents.xcworkspacedata",
    "WatchRelay.xcodeproj/xcshareddata/xcschemes/WatchRelay.xcscheme",
] + ["WatchRelay Watch App/" + name for name in [
    "ContentView.swift", "Info.plist", "LinkSession.swift", "Protocol.swift",
    "WatchAppDelegate.swift", "WatchLinkModel.swift", "WatchRelayApp.swift",
    "Assets.xcassets/AccentColor.colorset/Contents.json", "Assets.xcassets/Contents.json",
    "Assets.xcassets/AppIcon.appiconset/Contents.json", "Assets.xcassets/AppIcon.appiconset/icon.png",
]]
# Public ZAVIS Relay v1.2.0, watchOS 1.1 build 1. Never include a local Team or modified project.
WATCH_HASH = "87f66e7200393481e2b8187b53359825f2566cc4416aec92efe847f76a49331e"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def archive_bytes(path):
    if path.is_symlink() or not path.is_file() or ROOT not in path.resolve().parents:
        raise ValueError(path.name)
    raw = path.read_bytes()
    return raw if path.suffix == ".png" else raw.replace(b"\r\n", b"\n")


def package(dest):
    source = {name: archive_bytes(ROOT / "watchos" / name) for name in FILES}
    manifest = json.dumps({k: digest(v) for k, v in source.items()}, sort_keys=True).encode()
    if digest(manifest) != WATCH_HASH:
        raise ValueError("Expected an unmodified public WatchRelay project. Do not package personal settings.")
    files = {"source/" + name: blob for name, blob in source.items()}
    files.update({"sources.json": manifest, "__main__.py": b"import watch_renew\nraise SystemExit(watch_renew.run())\n",
                  "watch_renew.py": archive_bytes(ROOT / "macos/watch_renew.py"),
                  "LICENSE": archive_bytes(ROOT / "LICENSE"),
                  "NOTICE.md": archive_bytes(ROOT / "NOTICE.md")})
    for name, raw in files.items():
        if not name.endswith(".png") and re.search(
            rb"(?i)-----BEGIN [A-Z ]*PRIVATE KEY|github_pat_[a-z0-9_]{16}|gh[opusr]_[a-z0-9]{24}|[A-Z]:[\\/]Users[\\/]|/Users/[^/]+/", raw
        ):
            raise ValueError("Local or secret material found in " + name)
    dest = Path(dest)
    dest.parent.mkdir(exist_ok=True, parents=True)
    with zipfile.ZipFile(dest, "w") as z:
        for name, raw in sorted(files.items()):
            entry = zipfile.ZipInfo(name, (2026, 12, 29, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            z.writestr(entry, raw, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    with zipfile.ZipFile(dest) as z:
        if z.testzip() or {p: z.read(p) for p in z.namelist()} != files:
            raise ValueError("Archive mismatch")
    return dest


if __name__ == "__main__":
    path = package(ROOT.parent / "dist/ZAVIS-Watch-Renew.pyz")
    checksum = digest(path.read_bytes()) + "  " + path.name + "\n"
    path.with_suffix(".sha256").write_bytes(checksum.encode("ascii"))
    print(checksum.strip())
