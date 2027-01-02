"""Offline TUN counters. All device output is synthetic."""
import copy
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from measure import capture_tun, difference, tun_difference
from test_measure import FAKE_ADB
from test_roles import ADB, PLAYER, VPN

SCRIPT = Path(__file__).resolve().with_name("measure.py")
LINK = """19: tun7: <POINTOPOINT,NOARP,UP,LOWER_UP> mtu 9000 qdisc fq_codel state UNKNOWN mode DEFAULT
    link/none
    alias private.label
    RX:       bytes     packets errors dropped  missed   mcast
        4294967299       20001      3       2       0       0
    TX: bytes packets errors dropped carrier collsns
    40 2 0 0 0 0
"""
LATER = LINK.replace("4294967299       20001", "8590967299       30002").replace(
    "40 2 0 0", "90 4 1 2")

# Exercise the device-side sed filter, never invoke ip or evaluate command text.
DEVICE = r"""
case "$2" in
    'out=$(LC_ALL=C ip -s link show dev tun7) && '*)
        echo link >> calls
        filter=${2#* | sed }
        flag=${filter%% *}
        script=${filter#* \'}
        sed "$flag" "${script%\'}" input | tee -a filtered
        exit 0 ;;
esac
"""


@unittest.skipUnless(os.name == "posix", "requires a POSIX device fixture")
class TunCliTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def run_cli(self, *args, phase="begin"):
        env = dict(os.environ, PHASE=phase, FIXTURE=phase,
                   PATH=str(self.root) + os.pathsep + os.environ["PATH"])
        return subprocess.run([sys.executable, str(SCRIPT), *args], env=env,
                              cwd=self.root, capture_output=True, text=True, timeout=12)

    def device(self, base):
        path = self.root / "adb"
        path.write_text(base.replace("set -eu\n", "set -eu\n" + DEVICE, 1))
        path.chmod(0o700)

    def test_same_link_both_schemas_and_no_default_query(self):
        for schema, base, argv in [
            (1, FAKE_ADB, []),
            (2, ADB, ["--vpn-package", VPN, "--workload-package", PLAYER, "--diagnostics"]),
        ]:
            self.device(base)
            for phase, fixture in [("begin", LINK), ("end", LATER)]:
                (self.root / "input").write_text(fixture)
                result = self.run_cli("sample", "active", phase + str(schema),
                                      *argv, "--tun-interface", "tun7", phase=phase)
                self.assertEqual(result.returncode, 0, result.stderr)
                text = (self.root / (phase + str(schema))).read_text()
                self.assertNotIn("private.", text)
                self.assertEqual(json.loads(text)["schema"], schema)
            result = self.run_cli("compare", "begin" + str(schema), "end" + str(schema))
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(json.loads(result.stdout)["tun_link"],
                             dict(rx_bytes=4296000000, rx_packets=10001, rx_errors=0, rx_dropped=0,
                                  tx_bytes=50, tx_packets=2, tx_errors=1, tx_dropped=2))
            self.assertNotIn("private.", (self.root / "filtered").read_text())
            result = self.run_cli("sample", "active", "default" + str(schema), *argv)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertNotIn("tun_link", json.loads((self.root / ("default" + str(schema))).read_text()))
        self.assertEqual((self.root / "calls").read_text().splitlines(), ["link"] * 4)

    def test_invalid_device_output_never_creates_snapshot(self):
        self.device(FAKE_ADB)
        for fixture in ("", LINK + LINK, LINK.replace("tun7", "tun5"),
                        LINK.replace(",UP,", ","), LINK.replace("link/none", "link/ether"),
                        LINK.replace("POINTOPOINT", "MULTICAST"), LINK.replace("TX:", "RX:"),
                        LINK.replace("packets errors", "errors packets"),
                        LINK.replace("4294967299", "invalid"), LINK.replace("4294967299", str(2**64))):
            (self.root / "input").write_text(fixture)
            result = self.run_cli("sample", "active", "bad", "--tun-interface", "tun7")
            self.assertNotEqual(result.returncode, 0)
            self.assertNotIn("private.", result.stderr)
            self.assertFalse((self.root / "bad").exists())
        result = self.run_cli("sample", "stopped", "bad", "--tun-interface", "tun7")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.root / "bad").exists())


class TunPairTests(unittest.TestCase):
    def test_name_checked_before_adb(self):
        with patch("measure.adb") as adb:
            for name in ("", "tun01", "tun0@x", "tun0;id", "tun0\n", "tun２", "wlan0", "../tun2"):
                with self.assertRaises(ValueError):
                    capture_tun(name)
            adb.assert_not_called()

    def test_interface_changes_and_regressions_are_not_traffic(self):
        with patch("measure.adb", return_value="19 POINTOPOINT,UP 9000\nnone\nRX\n90 12 0 1\nTX\n8 9 0 0"):
            row = capture_tun("tun0")
        self.assertEqual(set(tun_difference(row, row).values()), {0})
        for field, val in (("interface", "tun1"), ("index", 20), ("mtu", 1500),
                           ("rx_bytes", 80), ("tx_bytes", False), ("rx_packets", 2**64)):
            with self.assertRaises(ValueError):
                tun_difference(row, dict(row, **{field: val}))
        sample = dict(schema=1, case="active", package="p", uid=1, installed="1",
                      stats_start_ms=1, start_count=1, elapsed_ms=1, battery_ms=1,
                      off_ms=0, off_uptime_ms=0)
        end = dict(sample, elapsed_ms=2000, battery_ms=2000, tun_link=row)
        with self.assertRaises(ValueError):
            difference(sample, end)
        sample["tun_link"] = copy.copy(row)
        del sample["tun_link"]["tx_dropped"]
        with self.assertRaises(ValueError):
            difference(sample, end)


if __name__ == "__main__":
    unittest.main()
