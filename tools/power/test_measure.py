import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from measure import capture, decode, difference

SCRIPT = Path(__file__).resolve().with_name("measure.py")

# Only numerical fixtures. Exercise the same host command and device-side
# grep as the documented workflow without requiring any Android account.
FAKE_ADB = """#!/bin/sh
set -eu
test "$1" = shell
pm() { echo 'package:com.github.metacubex.clash.alpha uid:10131'; }
am() { echo '0'; }
dumpsys() {
 case "$1" in
    package) echo '    lastUpdateTime=2027-01-01 02:05:00' ;;
    batterystats)
      test "$2" = '-c'
      test "$3" = '--charged'
      test "$4" = 'com.github.metacubex.clash.alpha'
      echo '9,0,i,uid,10131,private.example'
      echo '9,10131,l,pr,private.example,17,28'
      echo '9,10993,l,cpu,888881,888882'
      if test "$FIXTURE" = begin; then
          echo '9,0,l,bt,2,1000000,100000,1100000,101111,1234,900000,89000,4500'
          echo '9,0,l,dc,7,10,3,4,48,32,0,0'
          echo '9,10131,l,cpu,123,78,0'
          echo '9,10131,l,nt,8000,4500,1200,600,1,2,3'
      else
          echo '9,0,l,bt,2,4600000,155000,4715000,156111,1234,4460000,115000,4500'
          echo '9,0,l,dc,12,14,3,9,71,50,0,0'
          echo '9,10131,l,cpu,533,168,0'
          echo '9,10131,l,nt,8020,4501,1600,635,1,2,3'
      fi ;;
    *) exit 1 ;;
 esac
}
case "$2" in
 "pm list packages -U --user 0 com.github.metacubex.clash.alpha") pm ;;
 "am get-current-user") am ;;
 "dumpsys package com.github.metacubex.clash.alpha | grep -E '^[[:space:]]*lastUpdateTime='")
   dumpsys package com.github.metacubex.clash.alpha | grep -E '^[[:space:]]*lastUpdateTime=' ;;
 "dumpsys batterystats -c --charged com.github.metacubex.clash.alpha | grep -E '^9,(0,l,(bt|dc)|10131,l,(cpu|nt)),'")
   dumpsys batterystats -c --charged com.github.metacubex.clash.alpha | grep -E '^9,(0,l,(bt|dc)|10131,l,(cpu|nt)),' ;;
 *) exit 1 ;;
esac
"""


class MeasureTest(unittest.TestCase):
    def setUp(self):
        self.start = dict(schema=1, package="alpha", uid=12345, installed="build1",
                          case="normal", stats_start_ms=2468, start_count=4,
                          battery_ms=20000, uptime_ms=15000, elapsed_ms=40000,
                          off_ms=10000, off_uptime_ms=5000, device_mah=800)
        self.end = dict(self.start, battery_ms=1820000, uptime_ms=25000,
                        elapsed_ms=1840000, off_ms=1810000, off_uptime_ms=15000)

    @unittest.skipIf(os.name != "posix", "uses a synthetic POSIX device shell")
    def test_command_line_and_output_privacy(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            device = base / "adb"
            device.write_text(FAKE_ADB)
            device.chmod(0o700)

            def cli(*args, fixture="begin"):
                env = dict(os.environ, PATH=directory + os.pathsep + os.environ["PATH"],
                           FIXTURE=fixture)
                return subprocess.run([sys.executable, str(SCRIPT), *args], env=env,
                                      capture_output=True, text=True, timeout=10)

            a, b = base / "a.json", base / "b.json"
            one = cli("sample", "normal", a)
            self.assertEqual(one.returncode, 0, one.stderr)
            original = a.read_bytes()
            self.assertNotIn(b"private.", original)
            self.assertNotIn(b"888881", original)
            self.assertEqual(a.stat().st_mode & 0o077, 0)
            self.assertNotEqual(cli("sample", "normal", a, fixture="end").returncode, 0)
            self.assertEqual(a.read_bytes(), original)
            self.assertEqual(cli("sample", "normal", b, fixture="end").returncode, 0)
            report = cli("compare", a, b)
            self.assertEqual(report.returncode, 0, report.stderr)
            result = json.loads(report.stdout)
            self.assertEqual(result["battery_minutes"], 60)
            self.assertEqual(result["device_mah"], 23)
            self.assertEqual(result["device_off_mah"], 18)
            self.assertEqual(result["device_off_awake_s"], 26)
            self.assertEqual(result["uid_cpu_ms"], 500)
            self.assertEqual(result["uid_cpu_ms_per_battery_hour"], 500)
            self.assertEqual(result["uid_wifi_bytes"], 435)
            self.assertEqual(result["uid_mobile_bytes"], 21)
            self.assertEqual(result["warnings"], [])

    def test_different_installations_sessions_and_cases(self):
        for key in ("uid", "package", "installed", "stats_start_ms", "start_count", "case"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                difference(self.start, {**self.end, key: "changed"})

    def test_android_checkin_window(self):
        # Android 9 and 15 BatteryStats dumps in a simulated environment.
        # One virtual hour on battery, 50,000 uAh change, synthetic UID.
        before = """9,0,l,bt,1,1250,1250,1250,1250,100,1250,1250,1000,4444000,4444000,0
9,0,l,dc,0,0,0,0,0,0,0,0,0,0
9,10349,l,nt,0,0,400,800,0,0,1,1,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0
9,10349,l,cpu,3210,1230,0"""
        after = """9,0,l,bt,1,3601250,3601250,3601250,3601250,100,3601250,3601250,1000,4444000,4444000,0
9,0,l,dc,0,1,0,1,50,50,0,0,0,0
9,10349,l,nt,0,0,12400,6800,0,0,2,2,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0
9,10349,l,cpu,4210,1730,0"""
        pair = [dict(schema=1, package="alpha", uid=10349, installed="build",
                     case="normal", **decode(lines, 10349)) for lines in (before, after)]
        report = difference(*pair)
        self.assertEqual(report["battery_minutes"], 60)
        self.assertEqual(report["off_minutes"], 60)
        self.assertEqual(report["device_off_mah"], 50)
        self.assertEqual(report["device_mah"], 50)
        self.assertEqual(report["uid_cpu_ms"], 1500)
        self.assertEqual(report["uid_cpu_ms_per_battery_hour"], 1500)
        self.assertEqual(report["uid_wifi_bytes"], 18000)
        self.assertEqual(report["uid_mobile_bytes"], 0)
        self.assertEqual(report["warnings"], [])

    def test_counter_reset(self):
        for update in (dict(device_mah=1), dict(elapsed_ms=20000),
                       dict(battery_ms=20000), dict(off_uptime_ms=15000, off_ms=13000)):
            with self.subTest(update=update), self.assertRaises(ValueError):
                difference(self.start, {**self.end, **update})

    def test_absent_uid_and_coarse_meter(self):
        report = difference(self.start, self.end)
        self.assertIsNone(report["uid_cpu_ms"])
        self.assertIsNone(report["uid_wifi_bytes"])
        self.assertIsNone(report["device_mah"])
        self.assertTrue(report["warnings"])

    def test_reject_wrong_schema_and_missing_fields(self):
        bt = "9,0,l,bt,2,100,50,200,55,1234,90,30\n"
        for text in (bt + bt, "9,0,l,bt,1,2", bt.replace("9,0,l", "10,0,l"),
                     bt + "9,122,l,cpu,broken,2", bt + "9,122,l,nt,1,2,-1,3"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                decode(text, 122)

    def test_short_plugged_or_lit_interval(self):
        end = dict(self.end, elapsed_ms=6000000, battery_ms=600000, off_ms=250000,
                   device_mah=804, user_ms=80, system_ms=30)
        flags = difference(dict(self.start, user_ms=1, system_ms=2), end)["warnings"]
        self.assertEqual(len(flags), 3)

    def test_profile_user_cannot_match_another_user(self):
        with patch("measure.adb", side_effect=["11", "package:com.github.metacubex.clash.meta uid:10131"]):
            with self.assertRaises(ValueError):
                capture("meta", "active")

    def test_work_profile_exact_uid_and_sentinel(self):
        with patch("measure.adb", side_effect=[
            "11", "package:com.github.metacubex.clash.meta uid:1110131",
            "lastUpdateTime=2027-01-02 03:04:05",
            "9,0,l,bt,3,100,50,200,55,1234,90,30\n9,0,l,dc,1,1,1,1,-1,-1\n"
            "9,10131,l,cpu,15,33\n9,1110131,l,cpu,17,35\n",
        ]):
            data = capture("meta", "active")
        self.assertEqual(data["user_ms"], 17)
        self.assertNotIn("device_mah", data)


if __name__ == "__main__":
    unittest.main()
