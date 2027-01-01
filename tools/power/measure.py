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


def capture(flavor, case):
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
    lines = adb(f"dumpsys batterystats -c --charged {package} | "
                f"grep -E '^9,(0,l,(bt|dc)|{uid},l,(cpu|nt)),'")
    return {"schema": 1, "case": case, "package": package, "uid": uid,
            "installed": stamps.pop(), **decode(lines, uid)}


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
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    snap = commands.add_parser("sample")
    snap.add_argument("case", choices=CASES)
    snap.add_argument("output", type=Path)
    snap.add_argument("--flavor", choices=tuple(PACKAGES), default="alpha")
    diff = commands.add_parser("compare")
    diff.add_argument("start", type=Path)
    diff.add_argument("end", type=Path)
    args = parser.parse_args()
    if args.command == "sample":
        data = capture(args.flavor, args.case)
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
