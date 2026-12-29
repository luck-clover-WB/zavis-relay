"""Offline tests. Uses a fake Mac and a temporary directory, never touches a device."""
import contextlib
import datetime as dt
import io
import json
import os
from pathlib import Path
import plistlib
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import package_renewal as pack
import watch_renew as r

NOW = 1_800_000_000
H = r.HOUR
UID = "00000000-0000000000000001"
TEAM = "TEST123456"
BUNDLE = "example.relay.watchkitapp"
PROFILE = {"TeamIdentifier": [TEAM], "ApplicationIdentifierPrefix": [TEAM],
           "ProvisionedDevices": [UID],
           "Entitlements": {"application-identifier": TEAM + "." + BUNDLE}}


def date(seconds):
    return dt.datetime.fromtimestamp(seconds, dt.timezone.utc).replace(tzinfo=None)


def fake_settings(bundle=BUNDLE, team=TEAM):
    return {"objects": {
        "target": {"isa": "PBXNativeTarget", "name": "WatchRelay", "buildConfigurationList": "list"},
        "list": {"buildConfigurations": ["dbg"]},
        "dbg": {"name": "Debug", "buildSettings": {
            "DEVELOPMENT_TEAM": team, "PRODUCT_BUNDLE_IDENTIFIER": bundle,
            "MARKETING_VERSION": "1.1", "CURRENT_PROJECT_VERSION": "1"}}}}


class Mac:
    def __init__(self):
        self.commands = []
        self.alerts = []
        self.clock = NOW
        self.end = NOW + 7 * 24 * H
        self.running = False
        self.no_bootstrap = False
        self.disconnected = False
        self.deny_signing = False
        self.deny_install = False
        self.deny_launch = False
        self.bad_ack = False
        self.miss_readback = False
        self.install_count = 0
        self.build_count = 0
        self.team = TEAM
        self.uid = UID
        self.platform = "watchOS"
        self.paired = "paired"
        self.reality = "physical"
        self.app = {"bundleIdentifier": BUNDLE, "version": "1.1", "bundleVersion": "1", "teamIdentifier": TEAM}

    def command(self, args, timeout=60, reason="tools"):
        cmd = list(map(str, args))
        self.commands.append(cmd)
        if cmd[0] == r.LAUNCHCTL:
            if cmd[1] == "print" and not self.running:
                raise r.Problem("agent")
            if cmd[1] == "bootstrap":
                if self.no_bootstrap:
                    self.no_bootstrap = False
                    raise r.Problem("agent")
                self.running = True
            if cmd[1] == "bootout":
                self.running = False
        elif cmd[0] == "/usr/bin/osascript":
            self.alerts.append(cmd[-1])
        elif cmd[0] == "/usr/bin/plutil":
            return plistlib.dumps(fake_settings())
        elif cmd[0] == r.PYTHON:
            assert cmd[-1] == "--verify" and Path(cmd[-2]).is_file()
        elif cmd[0] == "/usr/bin/codesign":
            assert cmd[1:3] == ["--verify", "--strict"]
        elif cmd[0] == "/usr/bin/security":
            assert cmd[1:4] == ["cms", "-D", "-i"]
            data = dict(PROFILE, ExpirationDate=date(self.end), TeamIdentifier=[self.team])
            Path(cmd[-1]).write_bytes(plistlib.dumps(data))
        elif cmd[1] == "xcodebuild":
            self.build_count += 1
            assert "platform=watchOS,id=" + UID in cmd
            assert "-allowProvisioningUpdates" in cmd and "-allowProvisioningDeviceRegistration" in cmd
            assert "DEVELOPMENT_TEAM=" + TEAM in cmd and "PRODUCT_BUNDLE_IDENTIFIER=" + BUNDLE in cmd
            project = Path(cmd[cmd.index("-project") + 1])
            assert (project / "project.pbxproj").is_file() and r.BASE in project.parents
            if self.deny_signing:
                raise r.Problem("sign")
            app = Path(cmd[cmd.index("-derivedDataPath") + 1]) / "Build/Products/Debug-watchos/WatchRelay.app"
            app.mkdir(parents=True)
            (app / "embedded.mobileprovision").write_bytes(b"test")
            (app / "Info.plist").write_bytes(plistlib.dumps({
                "WKApplication": True, "WKWatchOnly": True, "CFBundleIdentifier": BUNDLE,
                "CFBundleShortVersionString": "1.1", "CFBundleVersion": "1"}))
        elif cmd[1] == "devicectl":
            if cmd[2:4] == ["list", "devices"]:
                result = {"devices": [{"connectionProperties": {"pairingState": self.paired},
                                       "deviceProperties": {"developerModeStatus": "enabled", "name": "Test Watch"},
                                       "hardwareProperties": {"platform": self.platform, "udid": self.uid,
                                                              "reality": self.reality}}]}
            else:
                assert cmd[cmd.index("--device") + 1] == UID
                if self.disconnected:
                    raise r.Problem(reason)
                if cmd[3:5] == ["info", "apps"]:
                    assert cmd[cmd.index("--bundle-id") + 1] == BUNDLE
                    if self.install_count and self.miss_readback:
                        raise r.Problem("locked")
                    result = {"apps": [self.app] if self.app else []}
                elif cmd[3:5] == ["install", "app"]:
                    if self.deny_install:
                        raise r.Problem("install")
                    self.install_count += 1
                    result = {"installedApplications": [{"bundleID": "wrong" if self.bad_ack else BUNDLE}]}
                elif cmd[3:5] == ["process", "launch"]:
                    if self.deny_launch:
                        raise r.Problem("launch")
                    result = {"process": {"processIdentifier": 1}}
                else:
                    raise AssertionError(cmd[:5])
            output = Path(cmd[cmd.index("--json-output") + 1])
            output.write_text(json.dumps({"info": {"outcome": "success"}, "result": result}), encoding="utf-8")
        else:
            raise AssertionError(cmd[:3])
        return b""


class Tests(unittest.TestCase):
    def setUp(self):
        stack = contextlib.ExitStack()
        self.addCleanup(stack.close)
        self.root = Path(stack.enter_context(tempfile.TemporaryDirectory())) / "테스트 계정"
        self.mac = Mac()
        home = self.root / "Support Folder"
        home.mkdir(parents=True)
        self.archive = pack.package(self.root / "다운로드" / "renew.pyz")
        stack.enter_context(patch.multiple(
            r, BASE=home, PROGRAM=home / "renew.pyz", STATE=home / "state.json",
            ARCHIVE=self.archive, PLIST=self.root / "LaunchAgents" / "kr.zavis.relay.watch-renew.plist",
            command=self.mac.command, configure_xcode=lambda: None, gui=lambda: "gui/1000"))
        stack.enter_context(patch.object(r.time, "time", side_effect=lambda: self.mac.clock))
        self.initial = {"team": TEAM, "bundle": BUNDLE, "watch": UID, "expires": 0}
        self.end = NOW + 23 * H
        r.save(dict(self.initial, expires=self.end, result="initial",
                    attempted=NOW - 6*24*H, next_check=NOW-1, installed=NOW - 6*24*H))

    def test_setup_and_remove_with_localized_paths(self):
        r.STATE.unlink()
        with contextlib.redirect_stdout(io.StringIO()), patch.object(
                r, "choose_project", return_value=(TEAM, BUNDLE)), patch("builtins.input", return_value="1"):
            r.setup()
            self.assertTrue(r.registered())
            self.assertEqual(r.load()["expires"], self.mac.end)
            self.assertEqual(r.load()["result"], "initial")
            self.assertEqual(self.mac.install_count, 1)
            self.assertEqual(r.PROGRAM.read_bytes(), self.archive.read_bytes())
            plist = plistlib.loads(r.PLIST.read_bytes())
            self.assertEqual(plist["ProgramArguments"], [r.PYTHON, "-I", "-B", str(r.PROGRAM), "--tick"])
            self.assertEqual([e["Minute"] for e in plist["StartCalendarInterval"]], [0, 15, 30, 45])
            self.assertTrue(plist["RunAtLoad"])
            self.assertNotIn(UID.encode(), r.PLIST.read_bytes())
            self.assertNotIn(TEAM.encode(), r.PLIST.read_bytes())
            r.remove()
        self.assertFalse(self.mac.running)
        self.assertFalse(any(p.exists() for p in [r.STATE, r.PROGRAM, r.PLIST]))
        self.assertTrue(self.archive.exists())
        self.assertFalse(any("uninstall" in cmd for cmd in self.mac.commands))

    def test_early_tick_does_not_call_xcode(self):
        r.save(dict(r.load(), next_check=NOW + 5*24*H, expires=NOW+6*24*H))
        self.assertTrue(r.check())
        self.assertEqual(self.mac.commands, [])

    def test_success_then_skip_until_last_day(self):
        self.assertTrue(r.check())
        new = r.load()
        self.assertEqual(new["result"], "updated")
        self.assertEqual(new["expires"], self.mac.end)
        self.assertEqual(new["next_check"], self.mac.end-24*H)
        self.assertFalse(any(r.BASE.glob("building-*")))
        self.assertTrue(r.check())
        self.assertEqual(self.mac.install_count, 1)
        self.assertEqual(self.mac.build_count, 1)
        self.assertNotIn(UID, self.mac.alerts[0])

    def test_cached_profile_does_not_count_as_renewal(self):
        self.mac.end = self.end
        self.assertFalse(r.check())
        self.assertEqual(r.load()["result"], "same")
        self.assertEqual(r.load()["expires"], self.end)
        self.assertEqual(r.load()["next_check"], NOW + H)
        self.assertEqual(self.mac.install_count, 0)
        self.assertEqual(self.mac.alerts, [])

    def test_stale_then_fresh_after_deadline(self):
        self.mac.clock = self.end - 5*60
        self.mac.end = self.end
        self.assertFalse(r.check())
        self.assertEqual(r.load()["next_check"], self.mac.clock + 15*60)
        self.mac.clock += 15*60
        self.mac.end = self.mac.clock + 7*24*H
        self.assertTrue(r.check())
        self.assertEqual(self.mac.install_count, 1)
        self.assertEqual(r.load()["expires"], self.mac.end)

    def test_rejects_other_hardware_and_watch(self):
        for key, value in (("uid", UID[:-1]+"9"), ("platform", "iOS"), ("reality", "simulator"),
                           ("paired", "unpaired")):
            old = getattr(self.mac, key)
            setattr(self.mac, key, value)
            self.assertFalse(r.check(force=True))
            self.assertEqual(r.load()["result"], "watch")
            setattr(self.mac, key, old)
        self.assertEqual(self.mac.build_count, 0)

    def test_offline_alerts_throttled_then_reconnect(self):
        self.mac.clock = self.end - 4*H
        self.mac.disconnected = True
        for _ in range(3):
            self.assertFalse(r.check())
            self.mac.clock += H
        self.assertEqual(len(self.mac.alerts), 1)
        self.assertEqual(self.mac.build_count, 0)
        self.mac.disconnected = False
        self.assertTrue(r.check())
        self.assertEqual(self.mac.install_count, 1)

    def test_no_app_or_different_app_never_overwritten(self):
        for key, value, reason in (("version", "1.2", "source"), ("bundleVersion", "2", "source"),
                                   ("bundleIdentifier", "other", "missing"), ("teamIdentifier", "OTHER", "team")):
            with patch.dict(self.mac.app, {key: value}):
                self.assertFalse(r.check(force=True))
                self.assertEqual(r.load()["result"], reason)
        self.mac.app = None
        self.assertFalse(r.check(force=True))
        self.assertEqual(self.mac.build_count, 0)

    def test_bad_signed_product_stops_before_install(self):
        self.mac.team = "OTHERT1234"
        self.assertFalse(r.check())
        self.assertEqual(r.load()["result"], "profile")
        self.assertEqual(self.mac.install_count, 0)

    def test_failed_install_or_build_never_updates_expiry(self):
        for flag, code in (("deny_signing", "sign"), ("deny_install", "install"), ("bad_ack", "install")):
            setattr(self.mac, flag, True)
            self.assertFalse(r.check(force=True))
            self.assertEqual(r.load()["result"], code)
            self.assertEqual(r.load()["expires"], self.end)
            setattr(self.mac, flag, False)

    def test_lost_readback_reverified_without_reinstall(self):
        self.mac.miss_readback = True
        self.assertFalse(r.check())
        self.assertEqual(r.load()["expires"], self.end)
        self.assertIn("pending", r.load())
        self.mac.miss_readback = False
        self.mac.clock += H
        self.assertTrue(r.check())
        self.assertEqual(self.mac.install_count, 1)
        self.assertEqual(r.load()["expires"], self.mac.end)
        self.assertNotIn("pending", r.load())

    def test_launch_failure_has_own_status_after_verified_install(self):
        self.mac.deny_launch = True
        self.assertTrue(r.check())
        self.assertEqual(r.load()["result"], "launch")
        self.assertEqual(r.load()["expires"], self.mac.end)

    def test_initial_failure_leaves_agent_untouched(self):
        self.mac.deny_signing = True
        old = r.STATE.read_bytes()
        with self.assertRaises(r.Problem):
            r.check(True, initial=self.initial)
        self.assertEqual(r.STATE.read_bytes(), old)
        self.assertFalse(r.PLIST.exists())

    def test_registration_failure_restores_previous_files_and_job(self):
        r.deploy(r.load())
        previous = {p: p.read_bytes() for p in (r.PROGRAM, r.STATE, r.PLIST)}
        self.mac.no_bootstrap = True
        with self.assertRaises(r.Problem):
            r.deploy(dict(r.load(), expires=NOW+3*H))
        self.assertTrue(r.registered())
        self.assertTrue(all(p.read_bytes() == old for p, old in previous.items()))

    def test_derivation_from_original_signed_project_and_reject_modified_source(self):
        source = self.root / "원래 프로젝트"
        with zipfile.ZipFile(self.archive) as z:
            for name in r.snapshot(z):
                path = source / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(z.read("source/" + name))
        project = source / r.PROJECT
        for path in (project, source, project/"project.xcworkspace"):
            self.assertEqual(r.project_from(path), project.resolve())
        with patch.object(r, "find_projects", return_value=[project]):
            self.assertEqual(r.choose_project(), (TEAM, BUNDLE))
        with contextlib.redirect_stdout(io.StringIO()), patch.object(r, "find_projects", return_value=[]), \
                patch("builtins.input", return_value=str(project)):
            self.assertEqual(r.choose_project(), (TEAM, BUNDLE))
        (source / "WatchRelay Watch App/Protocol.swift").write_bytes(b"modified")
        with self.assertRaisesRegex(r.Problem, r.NOTES["source"]):
            r.project_identity(project)

    def test_profile_datetime_or_ttl_and_application_authorization(self):
        end = r.expiry(dict(PROFILE, ExpirationDate=date(NOW+H)), self.initial)
        self.assertEqual(end, NOW+H)
        end = r.expiry(dict(PROFILE, CreationDate=date(NOW), TimeToLive=7), self.initial)
        self.assertEqual(end, NOW+7*24*H)
        for changes in ({"TeamIdentifier": ["wrong"]}, {"ApplicationIdentifierPrefix": ["other"]},
                        {"ProvisionedDevices": ["other"]}, {"Entitlements": {}},
                        {"Entitlements": {"application-identifier": TEAM + ".wrong"}},
                        {"ExpirationDate": "not a date"}):
            with self.assertRaises(r.Problem):
                r.expiry({**PROFILE, "ExpirationDate": date(NOW), **changes}, self.initial)
        wildcard = {"application-identifier": TEAM + ".example.*"}
        self.assertEqual(r.expiry(dict(PROFILE, Entitlements=wildcard, ExpirationDate=date(NOW)), self.initial), NOW)

    def test_no_input_when_no_compatible_device(self):
        self.mac.platform = "iOS"
        with self.assertRaises(r.Problem):
            r.select("watch", list(r.watches().values()))
        self.assertFalse(self.mac.running)

    def test_wrong_team_or_corrupted_state_blocks_every_command(self):
        r.save(dict(r.load(), watch="unknown --xcode"))
        with self.assertRaises(r.Problem):
            r.check()
        self.assertEqual(self.mac.commands, [])

    def test_old_or_expired_profile_cannot_replace_a_newer_build(self):
        self.mac.end = self.end-20*60
        self.assertFalse(r.check())
        self.assertEqual(r.load()["result"], "same")
        self.mac.end = NOW-60
        with self.assertRaises(r.Problem):
            r.check(True, self.initial)
        self.assertEqual(self.mac.install_count, 0)

    def test_user_cancellation_does_not_install_or_change_schedule(self):
        before = r.STATE.read_bytes()
        with patch.object(r, "choose_project", return_value=(TEAM, BUNDLE)), \
                patch("builtins.input", return_value=""), contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaises(KeyboardInterrupt):
                r.setup()
        self.assertEqual(r.STATE.read_bytes(), before)
        self.assertEqual(self.mac.install_count, 0)
        self.assertFalse(self.mac.running)

    def test_many_weeks_including_missed_ticks(self):
        self.assertTrue(r.check())
        for week in range(1, 9):
            deadline = self.mac.end
            self.mac.clock = deadline - 26*H
            self.assertTrue(r.check())
            self.assertEqual(self.mac.install_count, week)
            self.mac.clock = deadline + (H if week % 2 == 0 else -6*H)
            self.mac.end = self.mac.clock + 7*24*H
            self.assertTrue(r.check())
            self.assertEqual(r.load()["expires"], self.mac.end)
            self.assertEqual(self.mac.install_count, week+1)

    @unittest.skipIf(os.name != "posix", "POSIX-only lock")
    def test_overlap_blocked(self):
        with r.exclusive():
            with self.assertRaises(r.Problem):
                with r.exclusive():
                    self.fail("second operation acquired the lock")


if __name__ == "__main__":
    unittest.main()
