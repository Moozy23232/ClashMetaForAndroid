#!/usr/bin/env python3
"""Compare local, unplugged Android runs without changing system settings."""

import argparse
import json
import os
import re
import subprocess
import sys
from pathlib import Path

PACKAGES = {flavor: "com.github.metacubex.clash." + flavor for flavor in ("alpha", "meta")}
CASES = ("stopped", "minimal", "normal", "active")
IDENTITY = ("package", "uid", "installed", "case", "stats_start_ms", "start_count")
FIELDS = ("battery_ms", "uptime_ms", "elapsed_ms", "off_ms", "off_uptime_ms",
          "device_mah", "device_off_mah", "user_ms", "system_ms", "rx_mobile",
          "tx_mobile", "rx_wifi", "tx_wifi")

# Verified against AOSP release tags from Android 9 through 16 (see README).
# The leading 9 is an old line marker; the actual format is in `vers`.
CHECKIN_BY_SDK = {28: 32, 29: 34, 30: 35, 31: 35, 32: 35, 33: 35,
                  34: 36, 35: 36, 36: 36}
# All indices are relative to the payload after version, UID, category, tag.
# Values are raw cumulative counters; convert microseconds only after subtraction.
DIAGNOSTIC_ROWS = {
    "m": (21, {"device_mobile_radio_active_ms": 4,
               "device_mobile_radio_active_count": 13,
               "device_mobile_radio_unknown_ms": 14, "device_deep_idle_ms": 9}),
    "gn": (10, {"device_mobile_rx_bytes": 0, "device_mobile_tx_bytes": 1,
                "device_wifi_rx_bytes": 2, "device_wifi_tx_bytes": 3,
                "device_mobile_rx_packets": 4, "device_mobile_tx_packets": 5,
                "device_wifi_rx_packets": 6, "device_wifi_tx_packets": 7}),
    "gwfl": (5, {"device_wifi_on_ms": 0, "device_wifi_running_ms": 1}),
    "awl": (2, {"uid_partial_wakelock_ms": 0, "uid_bg_partial_wakelock_ms": 1}),
    "nt": (22, {"uid_mobile_rx_packets": 4, "uid_mobile_tx_packets": 5,
                "uid_wifi_rx_packets": 6, "uid_wifi_tx_packets": 7,
                "uid_mobile_radio_active_us": 8, "uid_mobile_radio_active_count": 9,
                "uid_mobile_radio_ap_wakeups": 12, "uid_wifi_radio_ap_wakeups": 13}),
    "wfl": (10, {"uid_wifi_lock_us": 0, "uid_wifi_scan_us": 1,
                 "uid_wifi_running_us": 2, "uid_wifi_scan_count": 3,
                 "uid_bg_wifi_scan_count": 7, "uid_wifi_scan_actual_ms": 8,
                 "uid_bg_wifi_scan_actual_ms": 9}),
}
DEVICE_DIAGNOSTIC_TAGS = {"m", "gn", "gwfl", "gwfcd"}
DIAGNOSTIC_FIELDS = tuple(key for _, fields in DIAGNOSTIC_ROWS.values() for key in fields) + (
    "device_wifi_controller_rx_ms", "device_wifi_controller_tx_ms",
    "uid_wifi_controller_rx_ms", "uid_wifi_controller_tx_ms",
)


def adb(command):
    # Never forward stderr, package dumps, or raw checkin lines into results.
    result = subprocess.run(["adb", "shell", command], capture_output=True,
                            timeout=45, check=False)
    if result.returncode:
        raise ValueError("ADB 读取失败。请检查单台已授权设备、当前用户、安装版本与系统支持。")
    return result.stdout.decode("utf-8", "replace")


def values(line, count):
    if len(line) < count or any(not re.fullmatch(r"[0-9]{1,20}", v) for v in line[:count]):
        raise ValueError("统计字段格式不匹配，放弃本次采集。")
    return list(map(int, line[:count]))


def decode(text, uid):
    # Android BatteryStats.dumpCheckinLocked format 9, since charged ('l').
    data = {}
    allowed = {("0", "bt"), ("0", "dc"), (str(uid), "cpu"), (str(uid), "nt")}
    for line in text.splitlines():
        parts = line.strip().split(",")
        if len(parts) < 5 or parts[0] != "9" or parts[2] != "l":
            continue
        tag = parts[3]
        if (parts[1], tag) not in allowed:
            continue
        if tag in data:
            raise ValueError("统计行不唯一，无法比较。")
        data[tag] = parts[4:]
    if "bt" not in data:
        raise ValueError("未识别到系统放电计时，需 Android checkin v9。")
    starts, battery, uptime, elapsed, _, epoch, off, awake = values(data["bt"], 8)
    if not epoch:
        raise ValueError("无法确定本轮电池统计的起点。")
    out = dict(start_count=starts, stats_start_ms=epoch, battery_ms=battery,
               uptime_ms=uptime, elapsed_ms=elapsed, off_ms=off, off_uptime_ms=awake)
    # Some vendors omit discharge or UID fields. Absent values stay unknown.
    if "dc" in data and len(data["dc"]) >= 6:
        for index, key in ((4, "device_mah"), (5, "device_off_mah")):
            number = data["dc"][index]
            if re.fullmatch(r"[0-9]{1,10}", number):
                out[key] = int(number)
    if "cpu" in data:
        out["user_ms"], out["system_ms"] = values(data["cpu"], 2)
    if "nt" in data:
        (out["rx_mobile"], out["tx_mobile"],
         out["rx_wifi"], out["tx_wifi"]) = values(data["nt"], 4)
    return out


def decode_diagnostics(text, uid, sdk):
    # AOSP Android 9-16 has the same numeric row layouts below. Do not
    # interpret a vendor/unknown format merely because its first column is 9.
    rows = {}
    for line in text.splitlines():
        parts = line.strip().split(",")
        if len(parts) < 4 or parts[0] != "9":
            continue
        tag = parts[3]
        if tag == "vers":
            if parts[1:3] != ["0", "i"]:
                continue
        else:
            if tag not in DIAGNOSTIC_ROWS and tag not in ("gwfcd", "wfcd"):
                continue
            if parts[2] != "l" or parts[1] != ("0" if tag in DEVICE_DIAGNOSTIC_TAGS else str(uid)):
                continue
        rows.setdefault(tag, []).append(parts[4:])

    counters = {}
    warnings = []
    versions = rows.get("vers", [])
    version = None
    if len(versions) == 1 and len(versions[0]) == 4:
        number = versions[0][0]
        if re.fullmatch(r"[0-9]{1,3}", number) and re.fullmatch(r"[0-9]{1,10}", versions[0][1]):
            version = int(number)
    snapshot = dict(sdk=sdk, checkin_version=version, counters=counters, warnings=warnings)
    if CHECKIN_BY_SDK.get(sdk) != version or version is None:
        warnings.append("未识别 Android 扩展统计格式")
        return snapshot

    for tag, (width, fields) in DIAGNOSTIC_ROWS.items():
        row = rows.get(tag, [])
        try:
            if len(row) != 1 or len(row[0]) != width:
                raise ValueError()
            numbers = values(row[0], width)
            # Zero-only compatibility slots must not be mistaken for controller time.
            if tag == "gwfl" and any(numbers[2:]):
                raise ValueError()
            if tag == "wfl" and any(numbers[4:7]):
                raise ValueError()
            if tag == "awl" and numbers[1] > numbers[0]:
                raise ValueError()
            counters.update({key: numbers[index] for key, index in fields.items()})
        except ValueError:
            warnings.append(f"{tag}: 缺失、重复或格式不匹配")

    # Wi-Fi has one transmit level; Android 10 added a charge field
    # before Tx. Power/charge themselves are not used for app energy.
    for tag, scope in (("gwfcd", "device"), ("wfcd", "uid")):
        width = 4 if sdk == 28 else 5
        row = rows.get(tag, [])
        try:
            if len(row) != 1 or len(row[0]) != width:
                raise ValueError()
            data = row[0]
            values(data, 2)
            values(data[-1:], 1)
            if not all(re.fullmatch(r"[0-9]{1,20}(?:\.[0-9]{1,20})?(?:[Ee][+-]?[0-9]{1,3})?", x)
                       for x in data[2:-1]):
                raise ValueError()
            counters[f"{scope}_wifi_controller_rx_ms"] = int(data[1])
            counters[f"{scope}_wifi_controller_tx_ms"] = int(data[-1])
        except ValueError:
            warnings.append(f"{tag}: 缺失、重复或格式不匹配")
    return snapshot


def diagnostic_difference(start, end):
    # Do not change the base report or invent values when either endpoint
    # is missing / malformed / from another source format.
    output = {(key[:-3] + "_ms" if key.endswith("_us") else key): None
              for key in DIAGNOSTIC_FIELDS}
    report = dict(metrics=output, warnings=[])
    a = start.get("diagnostics")
    b = end.get("diagnostics")
    if not isinstance(a, dict) or not isinstance(b, dict):
        report["warnings"].append("两次采集均需使用 --diagnostics")
        return report
    sdk, version = a.get("sdk"), a.get("checkin_version")
    if (type(sdk) is not int or type(version) is not int
            or CHECKIN_BY_SDK.get(sdk) != version
            or sdk != b.get("sdk") or version != b.get("checkin_version")):
        report["warnings"].append("扩展统计格式不受支持或两端不一致")
        return report
    report.update(sdk=sdk, checkin_version=version)
    ca, cb = a.get("counters"), b.get("counters")
    if not isinstance(ca, dict) or not isinstance(cb, dict):
        report["warnings"].append("扩展统计计数缺失")
        return report
    unavailable = []
    for key in DIAGNOSTIC_FIELDS:
        first, last = ca.get(key), cb.get(key)
        if type(first) is not int or type(last) is not int or not 0 <= first <= last:
            unavailable.append(key)
            continue
        diff = last - first
        result_key = key[:-3] + "_ms" if key.endswith("_us") else key
        output[result_key] = round(diff / 1000, 3) if key.endswith("_us") else diff
    if unavailable:
        report["warnings"].append("缺失、格式不匹配或计数回退: " + ", ".join(unavailable))
    # Totals are inclusive of background. Never report contradictory deltas.
    full, bg = output["uid_partial_wakelock_ms"], output["uid_bg_partial_wakelock_ms"]
    if full is not None and bg is not None and bg > full:
        output["uid_partial_wakelock_ms"] = output["uid_bg_partial_wakelock_ms"] = None
        report["warnings"].append("UID partial wakelock 统计不一致")
    return report


def capture(flavor, case, diagnostics=False):
    package = PACKAGES[flavor]
    user = adb("am get-current-user").strip()
    if not re.fullmatch(r"[0-9]{1,6}", user):
        raise ValueError("无法识别当前 Android 用户。")
    listing = adb(f"pm list packages -U --user {user} {package}")
    match = re.findall(r"(?m)^package:" + re.escape(package) + r"[ \t]+uid:(\d+)\s*$", listing)
    if len(match) != 1 or int(match[0]) // 100000 != int(user):
        raise ValueError("当前用户下未找到唯一的目标应用。")
    uid = int(match[0])
    install = adb(f"dumpsys package {package} | grep -E '^[[:space:]]*lastUpdateTime='")
    stamps = set(re.findall(r"lastUpdateTime=(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)", install))
    if len(stamps) != 1:
        raise ValueError("未能确定安装时间，请核对系统版本。")
    if diagnostics:
        try:
            sdk_text = adb("getprop ro.build.version.sdk").strip()
        except ValueError:
            sdk_text = ""
        sdk = int(sdk_text) if re.fullmatch(r"[0-9]{1,3}", sdk_text) else None
        lines = adb(f"dumpsys batterystats -c --charged {package} | "
                    f"grep -E '^9,(0,i,vers|0,l,(bt|dc|m|gn|gwfl|gwfcd)|{uid},l,(cpu|nt|awl|wfl|wfcd)),'")
    else:
        lines = adb(f"dumpsys batterystats -c --charged {package} | "
                    f"grep -E '^9,(0,l,(bt|dc)|{uid},l,(cpu|nt)),'")
    result = {"schema": 1, "case": case, "package": package, "uid": uid,
              "installed": stamps.pop(), **decode(lines, uid)}
    if diagnostics:
        result["diagnostics"] = decode_diagnostics(lines, uid, sdk)
    return result


def difference(start, end):
    if start.get("schema") != 1 or end.get("schema") != 1:
        raise ValueError("快照格式不受支持。")
    if any(start.get(k) is None or start[k] != end.get(k) for k in IDENTITY):
        raise ValueError("设备统计周期、应用、用户或场景发生变化，不能配对。")
    delta = {}
    for k in FIELDS:
        if k not in start or k not in end:
            continue
        if any(type(v) is not int or v < 0 for v in (start[k], end[k])) or end[k] < start[k]:
            raise ValueError(f"{k} 计数无效或回退，请重新采集。")
        delta[k] = end[k] - start[k]
    elapsed, battery, off = (delta[k] for k in ("elapsed_ms", "battery_ms", "off_ms"))
    if not 0 < battery <= elapsed + 1000 or off > battery + 1000:
        raise ValueError("无有效放电时段，或系统计时不一致。")
    if delta["off_uptime_ms"] > off + 1000:
        raise ValueError("息屏运行时间异常。")
    flags = []
    if battery < 20 * 60 * 1000:
        flags.append("电池供电少于 20 分钟，仅供调试")
    if battery < elapsed * 0.95:
        flags.append("插电占比超过 5%，请排查充电或调试线")
    if start["case"] != "active" and off < battery * 0.95:
        flags.append("息屏占比低于 95%，不适合评估锁屏运行")
    result = {
        "battery_minutes": round(battery / 60000, 2),
        "off_minutes": round(off / 60000, 2),
        "device_off_awake_s": round(delta["off_uptime_ms"] / 1000, 3),
        "device_off_mah": delta.get("device_off_mah") or None,
        "device_mah": delta.get("device_mah") or None,
        "uid_cpu_ms": None, "uid_cpu_ms_per_battery_hour": None,
        "uid_mobile_bytes": None, "uid_wifi_bytes": None, "warnings": flags,
    }
    if result["device_mah"] is None:
        flags.append("整机放电量不可用或不足计量分辨率")
    if "user_ms" in delta and "system_ms" in delta:
        cpu = delta["user_ms"] + delta["system_ms"]
        result["uid_cpu_ms"] = cpu
        result["uid_cpu_ms_per_battery_hour"] = round(cpu * 3600000 / battery, 2)
    else:
        flags.append("缺少 UID CPU 记录")
    for net in ("mobile", "wifi"):
        if "rx_" + net in delta and "tx_" + net in delta:
            result["uid_" + net + "_bytes"] = delta["rx_" + net] + delta["tx_" + net]
    if "diagnostics" in start or "diagnostics" in end:
        result["diagnostics"] = diagnostic_difference(start, end)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    snap = commands.add_parser("sample")
    snap.add_argument("case", choices=CASES)
    snap.add_argument("output", type=Path)
    snap.add_argument("--flavor", choices=tuple(PACKAGES), default="alpha")
    snap.add_argument("--diagnostics", action="store_true", help="额外只读网络及唤醒锁统计")
    diff = commands.add_parser("compare")
    diff.add_argument("start", type=Path)
    diff.add_argument("end", type=Path)
    args = parser.parse_args()
    if args.command == "sample":
        data = capture(args.flavor, args.case, args.diagnostics)
        with open(args.output, "x", encoding="utf8", opener=lambda p, f: os.open(p, f, 0o600)) as dest:
            json.dump(data, dest, indent=2)
            dest.write("\n")
    else:
        pair = [json.loads(p.read_text(encoding="utf8")) for p in (args.start, args.end)]
        print(json.dumps(difference(*pair), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    try:
        main()
    except ValueError as exc:
        sys.exit(str(exc))
    except (KeyError, TypeError, AttributeError, OSError, subprocess.TimeoutExpired):
        sys.exit("采集失败，请检查 ADB、输入快照、输出路径或设备响应。已有文件不会被覆盖。")
