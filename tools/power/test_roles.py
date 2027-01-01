import copy
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from measure import PACKAGES, capture_roles, difference

SCRIPT = Path(__file__).resolve().with_name("measure.py")
VPN = "com.follow.clash"
PLAYER = "org.example.player"
STAMP = "2027-01-02 12:00:03"
BT = "9,0,l,bt,1,1250,1250,1250,1250,100,1250,1250"

# Exercise the actual device-side sed programs, with no eval or ADB device.
ADB = r"""#!/bin/sh
set -eu
test "$1" = shell
case "$2" in
    "am get-current-user") echo 11; exit 0 ;;
    "getprop ro.build.version.sdk") echo 35; exit 0 ;;
esac
rows() {
    case "$1" in
        "pm list packages -U --user 11 com.follow.clash")
            echo 'package:com.follow.clash.dev uid:1110123'
            echo 'package:com.follow.clash uid:1110131' ;;
        "pm list packages -U --user 11 --uid 1110131")
            echo 'package:com.follow.clash uid:1110131'
            if test "$PHASE" = shared; then echo 'package:private.shared uid:1110131'; fi ;;
        "pm list packages -U --user 11 org.example.player"|"pm list packages -U --user 11 --uid 1110167")
            echo 'package:org.example.player uid:1110167' ;;
        "dumpsys package com.follow.clash"|"dumpsys package org.example.player")
            echo '  lastUpdateTime=2027-01-02 12:00:03'
            echo '  private.package' ;;
        "dumpsys batterystats -c --charged")
            echo read >> checkins
            echo '9,0,i,vers,36,216,private.sdk,private.build'
            echo '9,0,i,uid,1110131,private.package'
            echo '9,1110131,l,wl,private.lock,2,p'
            echo '9,1110167,l,pr,private.process,2,3'
            echo '9,10131,l,cpu,888881,888882'
            echo '9,11101670,l,cpu,888881,888882'
            echo '9,1110167,c,cpu,888881,888882'
            if test "$PHASE" = begin; then
                echo '9,0,l,bt,2,1000000,100000,1100000,101111,1234,900000,89000'
                echo '9,0,l,dc,7,10,3,4,48,32'
                echo '9,0,l,m,0,0,0,0,1200,0,0,0,0,800,0,0,0,4,50,0,0,0,0,0,0'
                echo '9,1110131,l,cpu,123,78,0'
                echo '9,1110131,l,nt,8000,4500,1200,600,1,2,3,4,1000,5,0,0,6,7,0,0,0,0,0,0,0,0'
                echo '9,1110167,l,cpu,3000,40,0'
                echo '9,1110167,l,nt,8,5,10,25,1,2,3,4,50,5,0,0,6,7,0,0,0,0,0,0,0,0'
                echo '9,1110167,l,awl,100,20'
            else
                echo '9,0,l,bt,2,4600000,155000,4715000,156111,1234,4460000,115000'
                echo '9,0,l,dc,12,14,3,9,71,50'
                echo '9,0,l,m,0,0,0,0,3200,0,0,0,0,1600,0,0,0,5,150,0,0,0,0,0,0'
                echo '9,1110131,l,cpu,533,168,0'
                echo '9,1110131,l,nt,8020,4501,1600,635,2,3,5,8,4500,6,0,0,8,9,0,0,0,0,0,0,0,0'
                echo '9,1110167,l,cpu,3900,140,0'
                echo '9,1110167,l,nt,9,7,130,45,1,2,8,4,100,5,0,0,6,7,0,0,0,0,0,0,0,0'
                echo '9,1110167,l,awl,700,50'
            fi ;;
        *) exit 1 ;;
    esac
}
filter=${2#* | sed }
flag=${filter%% *}
script=${filter#* \'}
rows "${2%% | sed *}" | sed "$flag" "${script%\'}" | tee -a sent
"""


class RoleCaptureTest(unittest.TestCase):
    @unittest.skipIf(os.name != "posix", "uses a synthetic POSIX device shell")
    def test_two_roles_one_checkin_per_endpoint(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            device = path / "adb"
            device.write_text(ADB)
            device.chmod(0o700)

            def cli(*args, phase="begin"):
                env = dict(os.environ, PATH=tmp + os.pathsep + os.environ["PATH"], PHASE=phase)
                return subprocess.run([sys.executable, str(SCRIPT), *args], env=env, cwd=tmp,
                                      capture_output=True, text=True, timeout=10)

            options = ("--vpn-package", VPN, "--workload-package", PLAYER, "--diagnostics")
            for phase in ("begin", "end"):
                call = cli("sample", "active", phase, *options, phase=phase)
                self.assertEqual(call.returncode, 0, call.stderr)
                self.assertEqual((path / phase).stat().st_mode & 0o077, 0)
            result = cli("compare", "begin", "end")
            self.assertEqual(result.returncode, 0, result.stderr)
            report = json.loads(result.stdout)
            self.assertEqual(report["device_mah"], 23)
            self.assertNotIn("uid_cpu_ms", report)
            device_metrics = report["diagnostics"]["metrics"]
            self.assertEqual(device_metrics["device_mobile_radio_active_ms"], 2000)
            self.assertTrue(all(k.startswith("device_") for k in device_metrics))
            for role, cpu, mobile, wifi, radio in (("vpn", 500, 21, 435, 3.5),
                                                    ("workload", 1000, 3, 140, .05)):
                row = report["roles"][role]
                self.assertEqual(row["uid_cpu_ms"], cpu)
                self.assertEqual(row["uid_cpu_ms_per_battery_hour"], cpu)
                self.assertEqual(row["uid_mobile_bytes"], mobile)
                self.assertEqual(row["uid_wifi_bytes"], wifi)
                counters = row["diagnostics"]["metrics"]
                self.assertTrue(all(k.startswith("uid_") for k in counters))
                self.assertEqual(counters["uid_mobile_radio_active_ms"], radio)
                self.assertEqual(counters["uid_partial_wakelock_ms"], 600 if role == "workload" else None)
            for bad in (VPN, PLAYER, "1110131", "1110167"):
                self.assertNotIn(bad, result.stdout)
            for extra, phase in ((("--flavor", "alpha"), "begin"), ((), "shared")):
                self.assertNotEqual(cli("sample", "active", "bad", *options, *extra,
                                        phase=phase).returncode, 0)
                self.assertFalse((path / "bad").exists())
            self.assertEqual((path / "checkins").read_text().splitlines(), ["read", "read"])
            for file in ("begin", "end", "sent"):
                self.assertNotRegex((path / file).read_text(), r"private\.|88888")

    @unittest.skipIf(os.name != "posix", "uses a synthetic POSIX device shell")
    def test_default_meta_and_custom_package_choices(self):
        for flavor, options, workload in (("alpha", [], True), ("meta", ["--flavor", "meta"], True),
                                          (None, ["--vpn-package", VPN], False)):
            package = PACKAGES[flavor] if flavor else VPN
            if workload:
                options += ["--workload-package", PLAYER]
            with self.subTest(vpn=package), tempfile.TemporaryDirectory() as tmp:
                device = Path(tmp) / "adb"
                device.write_text(ADB.replace(VPN, package))
                device.chmod(0o700)
                env = dict(os.environ, PATH=tmp + os.pathsep + os.environ["PATH"], PHASE="begin")
                args = [sys.executable, str(SCRIPT), "sample", "active", "snapshot", *options]
                result = subprocess.run(args, env=env, cwd=tmp, capture_output=True, timeout=10)
                self.assertEqual(result.returncode, 0, result.stderr)
                row = json.loads((Path(tmp) / "snapshot").read_text())
                self.assertEqual(row["roles"]["vpn"]["package"], package)
                self.assertEqual("workload" in row["roles"], workload)
                self.assertNotIn("diagnostics", row)
                self.assertEqual((Path(tmp) / "checkins").read_text().splitlines(), ["read"])
                self.assertNotRegex((Path(tmp) / "sent").read_text(), r",awl,|,m,|,vers,|private\.")

    def test_invalid_names_never_reach_shell(self):
        for name in ("app", "com.9foo", "", "org..app", "-x.y", "a.a'b", "a.b$()", "a.b;id",
                     "a.b\n", "a.b/c", "a.b*", "应用.测试", "a." + "b" * 254):
            with self.subTest(name=name), patch("measure.adb") as shell:
                with self.assertRaises(ValueError):
                    capture_roles("active", name)
                with self.assertRaises(ValueError):
                    capture_roles("active", VPN, name)
                shell.assert_not_called()

    def test_unconfirmed_owner_or_install(self):
        for rows in (["0", ""], ["0", "10101\n10101"], ["0", "10101", "one\nother"],
                     ["0", "10101", "one", ""], ["0", "10101", "one", STAMP + "\nshared"],
                     ["0", "10101", "one", "2027-02-31 00:00:00"], ["0", "10101", "other"],
                     ["0", "1110101", "one", STAMP], ["0", "90000", "one", STAMP]):
            with self.subTest(rows=rows), patch("measure.adb", side_effect=rows), self.assertRaises(ValueError):
                capture_roles("active", VPN)

    def test_ambiguous_or_changed_mid_capture(self):
        first, last = ["10101", "one", STAMP], ["10102", "one", STAMP]
        for workload, rows in ((PLAYER, ["0"] + first * 2),
                               (None, ["0"] + first + [BT] + last),
                               (None, ["0"] + first + [BT, "10101", "one", "2027-01-03 12:00:03"]),
                               (None, ["0"] + first + [BT] + first + ["1"])):
            with patch("measure.adb", side_effect=rows), self.assertRaises(ValueError):
                capture_roles("active", VPN, workload)
        with patch("measure.adb") as shell, self.assertRaises(ValueError):
            capture_roles("active", VPN, VPN)
        shell.assert_not_called()


class RoleCompareTest(unittest.TestCase):
    def setUp(self):
        pair = ["10131", "one", STAMP, "10201", "one", STAMP]
        lines = BT + "\n9,10131,l,cpu,17,35\n9,10131,l,nt,3,4,1,2\n"
        with patch("measure.adb", side_effect=["0"] + pair + [lines] + pair + ["0"]):
            self.a = capture_roles("active", PACKAGES["alpha"], PLAYER)
        self.b = dict(copy.deepcopy(self.a), battery_ms=3601250, elapsed_ms=3601250)

    def test_missing_and_zero_are_distinct(self):
        result = difference(self.a, self.b)
        self.assertNotIn("diagnostics", result)
        self.assertEqual(result["roles"]["vpn"]["uid_cpu_ms"], 0)
        self.assertEqual(result["roles"]["vpn"]["uid_mobile_bytes"], 0)
        self.assertIsNone(result["roles"]["workload"]["uid_cpu_ms"])
        self.assertIsNone(result["roles"]["workload"]["uid_wifi_bytes"])
        self.assertTrue(result["roles"]["workload"]["warnings"])

    def test_vpn_only_and_mixed_modes(self):
        one = copy.deepcopy(self.a)
        del one["roles"]["workload"]
        end = dict(one, elapsed_ms=3601250, battery_ms=3601250)
        self.assertEqual(set(difference(one, end)["roles"]), {"vpn"})
        for other in (self.b, dict(end, schema=1), dict(end, case="normal"),
                      dict(end, user=1), dict(end, start_count=2), dict(end, stats_start_ms=420)):
            with self.assertRaises(ValueError):
                difference(one, other)

    def test_incomplete_or_non_numeric_samples(self):
        for key, value in (("schema", 2.0), ("start_count", True), ("stats_start_ms", "100"),
                           ("case", "bad"), ("roles", {}), ("user", False)):
            with self.subTest(key=key), self.assertRaises(ValueError):
                difference(dict(self.a, **{key: value}), dict(self.b, **{key: value}))
        for key in ("stats_start_ms", "battery_ms", "off_ms"):
            sample = self.b.copy()
            del sample[key]
            with self.assertRaises(ValueError):
                difference(self.a, sample)
        self.a["roles"]["workload"]["rx_mobile"] = 10
        self.b["roles"]["workload"]["rx_mobile"] = 6
        with self.assertRaises(ValueError):
            difference(self.a, self.b)

    def test_both_role_identities_and_counters(self):
        for role in ("vpn", "workload"):
            for field, value in (("package", "org.changed.app"), ("uid", 10555),
                                 ("installed", "2027-01-03 12:00:03")):
                other = copy.deepcopy(self.b)
                other["roles"][role][field] = value
                with self.assertRaises(ValueError):
                    difference(self.a, other)
        for field in ("package", "uid"):
            a, b = copy.deepcopy(self.a), copy.deepcopy(self.b)
            for item in (a, b):
                item["roles"]["workload"][field] = item["roles"]["vpn"][field]
            with self.assertRaises(ValueError):
                difference(a, b)
        self.b["roles"]["vpn"]["system_ms"] = 34
        with self.assertRaises(ValueError):
            difference(self.a, self.b)


if __name__ == "__main__":
    unittest.main()
