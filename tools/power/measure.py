#!/usr/bin/env python3
"""Compare local, unplugged Android runs without changing system settings."""

import argparse
import json
import os
import re
import subprocess
import sys
from datetime import datetime
from pathlib import Path

PACKAGES = {flavor: "com.github.metacubex.clash." + flavor for flavor in ("alpha", "meta")}
CASES = ("stopped", "minimal", "normal", "active")
IDENTITY = ("package", "uid", "installed", "case", "stats_start_ms", "start_count")
FIELDS = ("battery_ms", "uptime_ms", "elapsed_ms", "off_ms", "off_uptime_ms",
          "device_mah", "device_off_mah")
UID_FIELDS = ("user_ms", "system_ms", "rx_mobile", "tx_mobile", "rx_wifi", "tx_wifi")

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


def decode_diagnostics(text, uid, sdk, scope=None):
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
        if scope and (tag in DEVICE_DIAGNOSTIC_TAGS) != (scope == "device"):
            continue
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
    for tag, source in (("gwfcd", "device"), ("wfcd", "uid")):
        if scope and source != scope:
            continue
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
            counters[f"{source}_wifi_controller_rx_ms"] = int(data[1])
            counters[f"{source}_wifi_controller_tx_ms"] = int(data[-1])
        except ValueError:
            warnings.append(f"{tag}: 缺失、重复或格式不匹配")
    return snapshot


def diagnostic_difference(start, end, scope=None):
    # Do not change the base report or invent values when either endpoint
    # is missing / malformed / from another source format.
    keys = [key for key in DIAGNOSTIC_FIELDS if not scope or key.startswith(scope + "_")]
    output = {(key[:-3] + "_ms" if key.endswith("_us") else key): None
              for key in keys}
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
    for key in keys:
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
    full, bg = output.get("uid_partial_wakelock_ms"), output.get("uid_bg_partial_wakelock_ms")
    if full is not None and bg is not None and bg > full:
        output["uid_partial_wakelock_ms"] = output["uid_bg_partial_wakelock_ms"] = None
        report["warnings"].append("UID partial wakelock 统计不一致")
    return report


def valid_name(package):
    # Package names reach a remote shell and an anchored regular expression.
    return (isinstance(package, str) and len(package) <= 255
            and re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+", package))


def current_user():
    user = adb("am get-current-user").strip()
    if not re.fullmatch(r"0|[1-9][0-9]{0,4}", user):
        raise ValueError("无法识别当前 Android 用户。")
    return int(user)


def valid_uid(user, uid):
    return (type(uid) is int and 0 < uid <= 2147483647
            and uid // 100000 == user and 10000 <= uid % 100000 <= 19999)


def check_identity(user, identity):
    stamp = identity.get("installed")
    if not valid_name(identity.get("package")) or not valid_uid(user, identity.get("uid")):
        raise ValueError("目标须是当前用户下独立的应用 UID。")
    if not isinstance(stamp, str) or not re.fullmatch(
            r"[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}", stamp):
        raise ValueError("无法确认应用安装时间或存在共享 UID。")
    try:
        datetime.strptime(stamp, "%Y-%m-%d %H:%M:%S")
    except ValueError:
        raise ValueError("无法确认应用安装时间。") from None


def identify(package, user):
    if not valid_name(package):
        raise ValueError("请指定完整的 Android 应用包名。")
    # pm's package filter matches substrings. Filter on device, then require
    # that the reverse lookup has exactly one row for the requested package.
    name = package.replace(".", "[.]")
    query = f"pm list packages -U --user {user}"
    match = adb(f"{query} {package} | sed -nE "
                rf"'s/^package:{name}[[:space:]]+uid:([0-9]+)$/\1/p'").strip()
    if not re.fullmatch(r"[1-9][0-9]{4,9}", match) or not valid_uid(user, int(match)):
        raise ValueError("当前用户下未找到唯一的目标应用。")
    owner = adb(f"{query} --uid {match} | sed -E "
                f"'s/^package:{name}[[:space:]]+uid:{match}$/one/; /^one$/!s/.*/other/'")
    if owner.splitlines() != ["one"]:
        raise ValueError("UID 共享或无法核实包名与 UID 的一一对应关系。")
    stamp = adb(f"dumpsys package {package} | sed -nE "
                r"'s/^[[:space:]]*lastUpdateTime=([0-9: -]+)$/\1/p; "
                r"s/^[[:space:]]*sharedUser(Id)?=.*/shared/p'").strip()
    identity = dict(package=package, uid=int(match), installed=stamp)
    check_identity(user, identity)
    return identity


def capture_roles(case, vpn_package, workload_package=None, diagnostics=False):
    packages = {"vpn": vpn_package}
    if workload_package is not None:
        packages["workload"] = workload_package
    if not all(map(valid_name, packages.values())) or len(set(packages.values())) != len(packages):
        raise ValueError("请指定不同的完整 Android 应用包名。")
    user = current_user()
    roles = {key: identify(name, user) for key, name in packages.items()}
    uids = [row["uid"] for row in roles.values()]
    if len(set(uids)) != len(roles):
        raise ValueError("VPN 和业务应用不能共用 UID。")
    global_tags = "bt|dc"
    uid_tags = "cpu|nt"
    version_filter = ""
    if diagnostics:
        sdk = get_sdk()
        global_tags += "|m|gn|gwfl|gwfcd"
        uid_tags += "|awl|wfl|wfcd"
        version_filter = r"s/^9,0,i,vers,([0-9]+),([0-9]+),[^,]*,[^,]*$/9,0,i,vers,\1,\2,,/p; "
    # No package argument: both roles must come from one checkin. Restrict
    # the data on device before ADB returns it. No raw package/lock rows.
    selected = "|".join(map(str, uids))
    lines = adb("dumpsys batterystats -c --charged | sed -nE "
                f"'{version_filter}/^9,(0,l,({global_tags})|({selected}),l,({uid_tags})),[-0-9+.,Ee]+$/p'")
    for key, identity in roles.items():
        if identify(packages[key], user) != identity:
            raise ValueError("采样期间应用身份变化。")
    if current_user() != user:
        raise ValueError("采样期间 Android 用户发生变化。")

    sample = dict(schema=2, case=case, user=user, roles=roles)
    for identity in roles.values():
        fields = decode(lines, identity["uid"])
        for key, value in fields.items():
            (identity if key in UID_FIELDS else sample)[key] = value
        if diagnostics:
            identity["diagnostics"] = decode_diagnostics(lines, identity["uid"], sdk, "uid")
    if diagnostics:
        sample["diagnostics"] = decode_diagnostics(lines, 0, sdk, "device")
    return sample


def check_roles(sample):
    user, roles = sample.get("user"), sample.get("roles")
    if (type(user) is not int or user < 0 or not isinstance(roles, dict)
            or set(roles) not in ({"vpn"}, {"vpn", "workload"})):
        raise ValueError("应用角色或用户信息不完整。")
    for role in roles.values():
        if not isinstance(role, dict):
            raise ValueError("应用身份缺失。")
        check_identity(user, role)
    for field in ("uid", "package"):
        if len({role[field] for role in roles.values()}) != len(roles):
            raise ValueError("应用角色不独立。")
    return roles


def get_sdk():
    try:
        sdk_text = adb("getprop ro.build.version.sdk").strip()
    except ValueError:
        return None
    return int(sdk_text) if re.fullmatch(r"[0-9]{1,3}", sdk_text) else None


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
        sdk = get_sdk()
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


def changes(start, end, fields):
    delta = {}
    for k in fields:
        if k not in start or k not in end:
            continue
        if any(type(v) is not int or v < 0 for v in (start[k], end[k])) or end[k] < start[k]:
            raise ValueError(f"{k} 计数无效或回退，请重新采集。")
        delta[k] = end[k] - start[k]
    return delta


# Kernel counters for the requested virtual link, never per application.
TUN_COUNTERS = tuple(f"{side}_{name}" for side in ("rx", "tx")
                     for name in ("bytes", "packets", "errors", "dropped"))


def valid_tun(name):
    return isinstance(name, str) and re.fullmatch(r"tun(0|[1-9][0-9]{0,5})", name)


def check_tun(row):
    if (not isinstance(row, dict) or not valid_tun(row.get("interface"))
            or type(row.get("index")) is not int or not 0 < row["index"] < 2**31
            or type(row.get("mtu")) is not int or not 68 <= row["mtu"] <= 65535
            or not all(type(row.get(k)) is int and 0 <= row[k] < 2**64 for k in TUN_COUNTERS)):
        raise ValueError("缺少有效的 TUN 接口标识、MTU 或计数。")


def capture_tun(name):
    if not valid_tun(name):
        raise ValueError("请指定单个 TUN 接口名，例如 tun0。")
    # Query just this link. Strip unrelated columns/aliases before returning
    # anything over ADB. Older iproute2 builds do not support JSON output.
    raw = adb(f"out=$(LC_ALL=C ip -s link show dev {name}) && "
              "printf '%s\\n' \"$out\" | sed -nE '"
              rf"s/^[[:space:]]*([0-9]+): {name}: <([A-Z_,0-9]+)> mtu ([0-9]+)( .*)?$/\1 \2 \3/p; "
              r"s@^[[:space:]]*link/none[[:space:]]*$@none@p; "
              r"s/^[[:space:]]*(RX|TX):[[:space:]]+bytes[[:space:]]+packets[[:space:]]+"
              r"errors[[:space:]]+dropped([[:space:]].*)?$/\1/p; "
              r"s/^[[:space:]]*([0-9]+)[[:space:]]+([0-9]+)[[:space:]]+([0-9]+)[[:space:]]+"
              r"([0-9]+)([[:space:]]+[0-9]+)*[[:space:]]*$/\1 \2 \3 \4/p'")
    lines = raw.splitlines()
    link = re.fullmatch(r"([0-9]{1,10}) ([A-Z_,0-9]+) ([0-9]{1,5})", lines[0]) if lines else None
    if (not link or not {"UP", "POINTOPOINT"} <= set(link[2].split(","))
            or len(lines) != 6 or lines[1:3] != ["none", "RX"] or lines[4] != "TX"
            or any(len(lines[i].split()) != 4 for i in (3, 5))):
        raise ValueError("TUN 接口未启用或系统不支持此计数格式。可去掉 --tun-interface 重新采样。")
    row = dict(interface=name, index=int(link[1]), mtu=int(link[3]))
    row.update(zip(TUN_COUNTERS, values(lines[3].split() + lines[5].split(), 8)))
    check_tun(row)
    return row


def tun_difference(start, end):
    check_tun(start)
    check_tun(end)
    if any(start[k] != end[k] for k in ("interface", "index", "mtu")):
        raise ValueError("TUN 接口或 MTU 已变，不能比较。")
    return changes(start, end, TUN_COUNTERS)


def uid_difference(start, end, battery, warnings):
    delta = changes(start, end, UID_FIELDS)
    result = {
        "uid_cpu_ms": None, "uid_cpu_ms_per_battery_hour": None,
        "uid_mobile_bytes": None, "uid_wifi_bytes": None,
    }
    if "user_ms" in delta and "system_ms" in delta:
        cpu = delta["user_ms"] + delta["system_ms"]
        result["uid_cpu_ms"] = cpu
        result["uid_cpu_ms_per_battery_hour"] = round(cpu * 3600000 / battery, 2)
    else:
        warnings.append("缺少 UID CPU 记录")
    for net in ("mobile", "wifi"):
        if "rx_" + net in delta and "tx_" + net in delta:
            result["uid_" + net + "_bytes"] = delta["rx_" + net] + delta["tx_" + net]
    return result


def difference(start, end):
    schema = start.get("schema")
    if (type(schema) is not int or type(end.get("schema")) is not int
            or schema not in (1, 2) or end["schema"] != schema):
        raise ValueError("快照格式不受支持或两端模式不同。")
    identity = IDENTITY if schema == 1 else ("user", "case", "stats_start_ms", "start_count")
    for sample in (start, end):
        epoch, count = sample.get("stats_start_ms"), sample.get("start_count")
        if (sample.get("case") not in CASES or type(epoch) is not int or epoch <= 0
                or type(count) is not int or count < 0):
            raise ValueError("缺少有效的统计起点或场景。")
    if any(start.get(k) is None or start[k] != end.get(k) for k in identity):
        raise ValueError("设备统计周期、应用、用户或场景发生变化，不能配对。")
    delta = changes(start, end, FIELDS)
    if not {"elapsed_ms", "battery_ms", "off_ms", "off_uptime_ms"} <= delta.keys():
        raise ValueError("快照缺少电池计时。")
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
        "warnings": flags,
    }
    if result["device_mah"] is None:
        flags.append("整机放电量不可用或不足计量分辨率")
    if schema == 1:
        result.update(uid_difference(start, end, battery, flags))
    else:
        a, b = check_roles(start), check_roles(end)
        if a.keys() != b.keys():
            raise ValueError("两端采集的应用角色不同。")
        result["roles"] = {}
        for role, first in a.items():
            last = b[role]
            if any(first[k] != last[k] for k in ("uid", "package", "installed")):
                raise ValueError(f"{role} 的包名、用户、UID 或安装版本发生变化。")
            warnings = []
            item = uid_difference(first, last, battery, warnings)
            if item["uid_mobile_bytes"] is None or item["uid_wifi_bytes"] is None:
                warnings.append("缺少 UID 流量记录")
            item["warnings"] = warnings
            if "diagnostics" in first or "diagnostics" in last:
                item["diagnostics"] = diagnostic_difference(first, last, "uid")
            result["roles"][role] = item
    if "diagnostics" in start or "diagnostics" in end:
        result["diagnostics"] = diagnostic_difference(start, end, "device" if schema == 2 else None)
    if "tun_link" in start or "tun_link" in end:
        if start["case"] == "stopped":
            raise ValueError("停止场景不能指定 TUN 接口。")
        result["tun_link"] = tun_difference(start.get("tun_link"), end.get("tun_link"))
        flags.append("TUN 数值涵盖整个虚拟接口，无法归属到某一应用，也不能与 UID 流量相加")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    snap = commands.add_parser("sample")
    snap.add_argument("case", choices=CASES)
    snap.add_argument("output", type=Path)
    vpn = snap.add_mutually_exclusive_group()
    vpn.add_argument("--flavor", choices=tuple(PACKAGES), help="Sigma 版本，默认 alpha")
    vpn.add_argument("--vpn-package", help="指定一个已安装的 VPN 应用包名")
    snap.add_argument("--workload-package", help="同时测量一个独立业务应用的 UID")
    snap.add_argument("--tun-interface", help="可选，仅采指定 TUN 接口的链路计数，例如 tun0")
    snap.add_argument("--diagnostics", action="store_true", help="额外只读网络及唤醒锁统计")
    diff = commands.add_parser("compare")
    diff.add_argument("start", type=Path)
    diff.add_argument("end", type=Path)
    args = parser.parse_args()
    if args.command == "sample":
        if args.tun_interface is not None and (args.case == "stopped" or not valid_tun(args.tun_interface)):
            raise ValueError("仅在 VPN 运行时指定单个 TUN 接口名，例如 tun0。")
        flavor = args.flavor or "alpha"
        if args.vpn_package is None and args.workload_package is None:
            data = capture(flavor, args.case, args.diagnostics)
        else:
            vpn_package = PACKAGES[flavor] if args.vpn_package is None else args.vpn_package
            data = capture_roles(args.case, vpn_package, args.workload_package, args.diagnostics)
        if args.tun_interface is not None:
            data["tun_link"] = capture_tun(args.tun_interface)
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
