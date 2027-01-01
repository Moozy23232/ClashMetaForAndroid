import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from measure import capture, decode, decode_diagnostics, difference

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
      echo '9,0,i,vers,36,216,private.sdk,private.sdk'
      echo '9,10131,l,wl,private.lock,1,p,1,0,0,1'
      echo '9,10993,l,awl,888881,888882'
      if test "$FIXTURE" = begin; then
          echo '9,0,l,bt,2,1000000,100000,1100000,101111,1234,900000,89000,4500'
          echo '9,0,l,dc,7,10,3,4,48,32,0,0'
          echo '9,10131,l,cpu,123,78,0'
          echo '9,10131,l,nt,8000,4500,1200,600,1,2,3,4,1000,5,0,0,6,7,0,0,0,0,0,0,0,0'
          echo '9,10131,l,awl,1000,500'
          echo '9,0,l,m,0,0,0,0,1200,0,0,0,0,800,0,0,0,4,50,0,0,0,0,0,0'
          echo '9,10131,l,wfl,1000,2000,3000,4,0,0,0,1,2,1'
          echo '9,0,l,gwfcd,1000,125,0.01,0.02,150'
      else
          echo '9,0,l,bt,2,4600000,155000,4715000,156111,1234,4460000,115000,4500'
          echo '9,0,l,dc,12,14,3,9,71,50,0,0'
          echo '9,10131,l,cpu,533,168,0'
          echo '9,10131,l,nt,8020,4501,1600,635,2,3,5,8,4500,6,0,0,8,9,0,0,0,0,0,0,0,0'
          echo '9,10131,l,awl,3400,1900'
          echo '9,0,l,m,0,0,0,0,3200,0,0,0,0,1600,0,0,0,5,150,0,0,0,0,0,0'
          echo '9,10131,l,wfl,4000,3500,9000,6,0,0,0,2,5,2'
          echo '9,0,l,gwfcd,1200,135,0.02,0.03,165'
      fi ;;
    *) exit 1 ;;
 esac
}
case "$2" in
 "pm list packages -U --user 0 com.github.metacubex.clash.alpha") pm ;;
 "am get-current-user") am ;;
 "getprop ro.build.version.sdk") echo 35 ;;
 "dumpsys package com.github.metacubex.clash.alpha | grep -E '^[[:space:]]*lastUpdateTime='")
   dumpsys package com.github.metacubex.clash.alpha | grep -E '^[[:space:]]*lastUpdateTime=' ;;
 "dumpsys batterystats -c --charged com.github.metacubex.clash.alpha | grep -E '^9,(0,l,(bt|dc)|10131,l,(cpu|nt)),'")
   dumpsys batterystats -c --charged com.github.metacubex.clash.alpha | grep -E '^9,(0,l,(bt|dc)|10131,l,(cpu|nt)),' ;;
 "dumpsys batterystats -c --charged com.github.metacubex.clash.alpha | grep -E '^9,(0,i,vers|0,l,(bt|dc|m|gn|gwfl|gwfcd)|10131,l,(cpu|nt|awl|wfl|wfcd)),'")
   dumpsys batterystats -c --charged com.github.metacubex.clash.alpha | grep -E '^9,(0,i,vers|0,l,(bt|dc|m|gn|gwfl|gwfcd)|10131,l,(cpu|nt|awl|wfl|wfcd)),' ;;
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
            self.assertNotIn("diagnostics", result)

            # Explicitly opt in at both endpoints. Existing metrics are unchanged.
            da, db = base / "diag-a.json", base / "diag-b.json"
            one = cli("sample", "normal", da, "--diagnostics")
            self.assertEqual(one.returncode, 0, one.stderr)
            for private in (b"private.", b"888881", b"888882"):
                self.assertNotIn(private, da.read_bytes())
            self.assertEqual(da.stat().st_mode & 0o077, 0)
            two = cli("sample", "normal", db, "--diagnostics", fixture="end")
            self.assertEqual(two.returncode, 0, two.stderr)
            self.assertNotEqual(cli("sample", "normal", da, "--diagnostics").returncode, 0)
            report = cli("compare", da, db)
            self.assertEqual(report.returncode, 0, report.stderr)
            extended = json.loads(report.stdout)
            diag = extended.pop("diagnostics")
            self.assertEqual(extended, result)
            self.assertEqual(diag["checkin_version"], 36)
            metrics = diag["metrics"]
            self.assertEqual(metrics["uid_partial_wakelock_ms"], 2400)
            self.assertEqual(metrics["uid_bg_partial_wakelock_ms"], 1400)
            self.assertEqual(metrics["device_mobile_radio_active_ms"], 2000)
            self.assertEqual(metrics["uid_mobile_radio_active_ms"], 3.5)
            self.assertEqual(metrics["uid_wifi_scan_ms"], 1.5)
            self.assertEqual(metrics["uid_wifi_radio_ap_wakeups"], 2)
            self.assertEqual(metrics["device_wifi_controller_tx_ms"], 15)
            self.assertIsNone(metrics["uid_wifi_controller_tx_ms"])
            self.assertTrue(diag["warnings"])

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

    def test_diagnostic_formats_and_controller_positions(self):
        # The public line marker 9 is unchanged even when report version
        # and controller layout change. Use actual AOSP row widths.
        for sdk, version in ((28, 32), (29, 34), (30, 35), (33, 35), (34, 36), (35, 36), (36, 36)):
            with self.subTest(sdk=sdk):
                controller = "90,80,1,70" if sdk == 28 else "90,80,2.0E-5,0.2,70"
                text = f"9,0,i,vers,{version},100,start,end\n9,0,l,gwfcd,{controller}\n"
                text += "9,0,l,gwfl,100,200,0,0,0\n"
                text += "9,0,l,gn,1,2,3,4,5,6,7,8,9,10\n"
                text += "9,12345,l,wfl,1000,1200,1700,1,0,0,0,1,2,1\n"
                text += "9,12345,l,awl,100,50\n"
                text += "9,12346,l,awl,999,998\n"
                parsed = decode_diagnostics(text, 12345, sdk)
                c = parsed["counters"]
                self.assertEqual(parsed["checkin_version"], version)
                self.assertEqual(c["device_wifi_controller_tx_ms"], 70)
                self.assertEqual(c["device_wifi_controller_rx_ms"], 80)
                self.assertEqual(c["device_wifi_running_ms"], 200)
                self.assertEqual(c["device_mobile_rx_packets"], 5)
                self.assertEqual(c["uid_wifi_scan_us"], 1200)
                self.assertEqual(c["uid_bg_partial_wakelock_ms"], 50)
                self.assertNotIn("uid_mobile_radio_active_us", c)

    def test_diagnostic_unknown_version_and_mixed_pairs(self):
        known = "9,0,i,vers,36,200,start,end\n9,12345,l,awl,123,12\n"
        for source, sdk in ((known, 28), (known, 99), (known.replace(",36,", ",99,"), 35),
                            (known + "9,0,i,vers,36,200,start,end\n", 35),
                            (known.replace(",200,", ",unknown,"), 35),
                            (known.split("\n", 1)[1], 35)):
            with self.subTest(sdk=sdk, source=source):
                self.assertEqual(decode_diagnostics(source, 12345, sdk)["counters"], {})
        before = dict(self.start, diagnostics=decode_diagnostics(known, 12345, 35))
        after = dict(self.end, diagnostics=decode_diagnostics(
            known.replace(",36,", ",32,"), 12345, 28))
        mixed = difference(before, after)
        self.assertIsNone(mixed["diagnostics"]["metrics"]["uid_partial_wakelock_ms"])
        self.assertTrue(mixed["diagnostics"]["warnings"])
        self.assertIsNone(difference(before, self.end)["diagnostics"]["metrics"]["uid_partial_wakelock_ms"])
        self.assertEqual(mixed["battery_minutes"], difference(self.start, self.end)["battery_minutes"])

    def test_diagnostic_malformed_rows_fail_closed(self):
        head = "9,0,i,vers,36,200,start,end\n"
        for bad in ("9,12345,l,awl,5,6\n", "9,12345,l,awl,1,-1\n",
                    "9,12345,l,awl,3,1,2\n", "9,12345,l,awl,3,1\n9,12345,l,awl,5,2\n",
                    "9,12346,l,awl,5,2\n", "9,12345,l,awl\n", ""):
            parsed = decode_diagnostics(head + bad + "9,0,l,gwfl,100,50,0,0,0\n",
                                        12345, 35)
            self.assertNotIn("uid_partial_wakelock_ms", parsed["counters"])
            self.assertEqual(parsed["counters"]["device_wifi_running_ms"], 50)
        # No Wi-Fi controller transmission is inferred from compatibility / power fields.
        wrong = decode_diagnostics(head + "9,0,l,gwfcd,12,13,14,15\n", 12345, 35)
        self.assertNotIn("device_wifi_controller_tx_ms", wrong["counters"])

    def test_diagnostic_counter_resets_and_zero_deltas(self):
        def sample(raw):
            return decode_diagnostics("9,0,i,vers,36,100,start,end\n" + raw, 12345, 35)
        aa = sample("9,12345,l,awl,100,50\n9,0,l,gwfl,100,200,0,0,0\n")
        bb = sample("9,12345,l,awl,110,65\n9,0,l,gwfl,99,200,0,0,0\n")
        report = difference(dict(self.start, diagnostics=aa), dict(self.end, diagnostics=bb))
        d = report["diagnostics"]["metrics"]
        self.assertIsNone(d["uid_partial_wakelock_ms"])
        self.assertIsNone(d["uid_bg_partial_wakelock_ms"])
        self.assertIsNone(d["device_wifi_on_ms"])
        self.assertEqual(d["device_wifi_running_ms"], 0)
        self.assertTrue(report["diagnostics"]["warnings"])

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
