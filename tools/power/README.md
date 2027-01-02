# 在同一台 Android 手机上比较后台运行

这个工具用两次只读采样比较一个时间窗口，不安装应用、不改设置、不清空电池记录。它分别报告整机放电和应用 UID 的 CPU 与流量。系统电池页的 18% 是该统计周期内的用电占比，不能直接换算成减少了 18 个电量百分点，也不能单靠它判断差异来自内核。

## 先约定对照条件

用同一台手机、同一系统、同一网络与信号强度，电量和温度接近。关闭无线调试，保持省电模式、通知频道、屏幕刷新率和其他应用活动一致。记录构建提交、配置类型和测试时长，不记录订阅地址、密码或实际目标。每个条件至少重复三轮，轮换版本先后。一次只改一个因素。先确认 VPN 在测试期间持续可用，锁屏后仍能建立新连接。

| 场景参数 | 准备 |
| --- | --- |
| `stopped` | Sigma 停止，退出前台。记录设备自身和其他应用的基线。 |
| `minimal` | 预先准备安静的本地测试配置。保持 VPN 运行，没有自定义探测任务和人为负载。 |
| `normal` | 使用正常配置，保持相同节点、出站模式、探测周期和规则。保留实际健康检查。 |
| `active` | 使用同一配置和同一批可重复的受控请求，单独记录成功数、超时数与传输量。 |

场景由操作者设置。工具不切换节点、启停服务或验证流量路径。测试空闲时让启动、首次测速和订阅更新先完成。不要让手机和电脑持续交互。每轮至少 30–60 分钟，有长周期更新时需要覆盖多个周期。

## 采集

使用 Python 3.9+ 和 Android Platform Tools。只连接一台已授权的测试机。脚本默认使用 Alpha 包 `com.github.metacubex.clash.alpha`，Meta 包请在两条采集命令末尾都加 `--flavor meta`。还可按下文显式指定其他 VPN 与一个业务应用。输出文件保存在自己的临时目录中，路径不可复用。

1. 设好场景，连接 USB。在仓库目录运行第一次采样。手机可提前熄屏。
2. **实际拔掉 USB，移离无线充电板。** 让屏幕保持关闭。在外部计时，期间不运行 ADB。不要用 `dumpsys battery unplug` 模拟断电。USB 供电和 ADB 本身会影响深度休眠。
3. 到时再接线，立即采第二次，尽量减少亮屏和插电时间。期间不要重装、切换用户、重启或重置系统电池统计。若 Android 自行重置，重新采一轮。
4. 使用 compare 离线对比。每一对文件来自同一版本、同一窗口。更换版本前完成本轮两次采样。

```sh
python3 tools/power/measure.py sample normal /tmp/sigma-a1-start.json
# 拔线，计时，测试结束后再接线
python3 tools/power/measure.py sample normal /tmp/sigma-a1-end.json
python3 tools/power/measure.py compare /tmp/sigma-a1-start.json /tmp/sigma-a1-end.json
```

脚本默认只读取当前用户、目标包 UID、安装更新时间和 `dumpsys batterystats -c --charged` 中匹配的数值行（`l` 表示自上次统计重置以来）。首列 `9` 是历史行标记，不是真正的格式版本；可选扩展另检查 `vers`。不用会清除上次报告的 `--checkin`。不保存原始系统输出、应用列表、网络内容或序列号。仅在本地存储采样文件。请勿把采样、跟踪文件、配置或设备标识提交进仓库。

## 解读结果

- `battery_minutes` 为整机处于电池供电的分钟数。`off_minutes` 是其中屏幕关闭的分钟数。`device_off_awake_s` 是这段息屏时间内设备未挂起的秒数。以上来自 `bt` 两次累计值的差。
- `device_mah` 和 `device_off_mah` 是 `dc` 提供的整机和息屏放电量，系统已取整为 mAh，二者有包含关系。零变化、缺失或低于分辨率时显示 null。不要把两者相加或当成应用独占电量。比较等长窗口的中位数和波动范围，短时间测试很容易被量化误差淹没。
- `uid_cpu_ms` 为 `cpu` 的 BatteryStats 用户态加系统态归因 CPU 毫秒数，`uid_cpu_ms_per_battery_hour` 按电池供电时间折算。UID 包含界面与后台进程，后台进程又包含 JVM、原生核心和其他服务。AOSP 在某些 partial wakelock 状态还会将 CPU 统计分摊给持锁者，因此不保证等于应用 PID 实际执行 CPU 时间，也不等于能耗。
- `uid_mobile_bytes` 和 `uid_wifi_bytes` 为 `nt` 的对应收发总量。Android 会对 VPN 流量重新归因。这些数值用于发现负载不一致，不能作为实际转发量或请求次数。没有对应记录时显示 null。
- 若 warnings 提示明显插电、过短或频繁亮屏，应先重测。检查节点可用性、后台是否被系统杀死、业务成功率与流量是否相同。停止代理、跳过探测或业务请求失败带来的低数字不能算作优化。某些系统会推迟计数刷新或改变输出，无法验证时应标记缺失。

建议保留每轮的结果和本地条件说明。按场景分别汇总，不能把息屏静置与活跃传输混在一起。

| 版本 | 场景 | 次序 | 放电时长 min | 息屏 min | 整机 mAh | 息屏 mAh | UID CPU ms/h | Wi-Fi / 移动字节 | 成功 / 超时 | 警告 |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | --- | --- | --- |
| | | | | | | | | | | |

## 可选的 TUN 接口计数

同样是直连（DIRECT），应用可能经过 TUN，也可能通过 VPN 提供的本机 HTTP 代理建立 CONNECT 隧道。只看 UID 流量无法区分。要核对视频播放期间虚拟接口实际处理了多少数据，可以在两次采样时都加 `--tun-interface`。这个选项每次只多读一次指定接口的链路统计，无需在手机后台运行采集服务。

先确认测试用户、工作资料和 VPN。下面假设目标接口是 `tun0`，可在准备阶段用 `adb shell ip -s link show dev tun0` 核对该接口随目标 VPN 启停出现和消失。若不能确认归属，请省略此选项。正式采样前重新连接并预热。按前文核对业务包名，固定播放内容、码率、缓存状态、网络及出站。另记播放时长、成功字节和卡顿。

```sh
python3 tools/power/measure.py sample active /tmp/sigma-play-start.json --workload-package tv.danmaku.bili --tun-interface tun0
# 拔线，在同一条 VPN 连接上播放。计时结束后再接线
python3 tools/power/measure.py sample active /tmp/sigma-play-end.json --workload-package tv.danmaku.bili --tun-interface tun0
python3 tools/power/measure.py compare /tmp/sigma-play-start.json /tmp/sigma-play-end.json
```

- 报告中的 `tun_link` 单列内核的 RX、TX 字节数、包数、错误与丢弃增量。对 Android TUN 来说，RX 通常是 VPN 写回内核的包，TX 是内核交给 VPN 的包。它们包含包头、控制包以及共用接口的其他应用流量。请勿与 UID 或 Wi-Fi 计数相加，也不能从链路丢弃值推算端到端丢包率。
- 大量播放数据同时伴随大量 TUN 流量时，可以继续对照 TUN 处理成本。若接口计数很小，先排查缓存、其他入口、分流或选错接口。仅凭计数不能断定哪个应用使用了 CONNECT、命中了哪个节点，或测出电池损耗的原因。接口与电池统计是先后读取的，短窗口会受采样间隔影响。
- 仅接受形如 `tun0` 的单个已启用点对点接口。系统需允许 ADB 读取 `ip -s link` 并输出受支持的完整计数表。对端缺项、接口名、索引或 MTU 变化、计数回退时不能配对。即使编号相同，若发生重建或切换也请重测。旧系统仅提供 32 位计数时有回绕风险，建议缩短单轮流量或省略此项。设备不兼容时可去掉参数重新采两端。停止 VPN 的对照组直接省略此项。

## 可选：区分唤醒锁与无线网络活动

两端采样都加 `--diagnostics`，原有命令、基础报告与拔线流程不变。例如先在同一 Wi-Fi、近似信号/温度/电量下关闭 Sigma，连续息屏 60 分钟：

```sh
python3 tools/power/measure.py sample stopped /tmp/sigma-off-start.json --diagnostics
# 真实拔线、息屏静置 60 分钟
python3 tools/power/measure.py sample stopped /tmp/sigma-off-end.json --diagnostics
python3 tools/power/measure.py compare /tmp/sigma-off-start.json /tmp/sigma-off-end.json
```

接着开启 Sigma 并选择直连出站（VPN/TUN 仍工作，而不是把测试应用加入绕过列表），确保初始化和测速已结束，改用 `minimal` 参数及全新文件名重复 60 分钟；最后按同样流程做 `normal`（实际 AnyTLS 配置，不记录节点凭据）。

活跃视频测试另做 `active` 窗口，同一视频、码率、播放时长、亮度、信号/网络条件；核实请求确实走预定路径、成功传输量和超时相近。至少重复三轮，轮换先后顺序；一次对照只用于发现线索。空闲和播放的整机 mAh 不可直接混算。可仅分享 `compare` 的 JSON 结果，不需要提供快照、原始系统记录或订阅。

### 同一窗口分别看 VPN 和视频应用

给 `sample` 加 `--workload-package` 可以同时测一个业务应用。VPN 仍默认为 Alpha，可用 `--flavor meta` 切到 Meta。比较其他 VPN 时用 `--vpn-package`，它与 `--flavor` 互斥。脚本不会启动、切换或验证 VPN，也不会判断哪个应用在播放。

先在同一台已授权设备上只核对准备使用的包。下面以 FlClash 的[发行包候选](https://github.com/concord-net/FlClash/blob/3bd22c49e67c1ae805a6278d102bd317435ad844/android/app/build.gradle.kts#L35-L38)和一个视频应用为例。分发渠道和开发版包名可能不同。每条应只返回一行匹配项。没有精确结果时，先从应用详情或发行方确认实际包名，避免把另一个版本算进去。

```sh
adb shell 'pm list packages -U --user "$(am get-current-user)" com.follow.clash | grep -E "^package:com[.]follow[.]clash uid:[0-9]+$"'
adb shell 'pm list packages -U --user "$(am get-current-user)" tv.danmaku.bili | grep -E "^package:tv[.]danmaku[.]bili uid:[0-9]+$"'
```

下例的每一对是一个独立的 `active` 播放窗口。在开始采集前选定 VPN、出站和清晰度并完成预热。中间拔线，同一段视频播放相同时长，再接线采集。两轮之间手动切换 VPN，原 VPN 完全退出后再预热。

```sh
python3 tools/power/measure.py sample active /tmp/sigma-video-start.json --workload-package tv.danmaku.bili --diagnostics
# 使用 Sigma，拔线并播放指定内容，再接线
python3 tools/power/measure.py sample active /tmp/sigma-video-end.json --workload-package tv.danmaku.bili --diagnostics
python3 tools/power/measure.py compare /tmp/sigma-video-start.json /tmp/sigma-video-end.json

python3 tools/power/measure.py sample active /tmp/fl-video-start.json --vpn-package com.follow.clash --workload-package tv.danmaku.bili --diagnostics
# 使用 FlClash，在相同网络条件下重复实验
python3 tools/power/measure.py sample active /tmp/fl-video-end.json --vpn-package com.follow.clash --workload-package tv.danmaku.bili --diagnostics
python3 tools/power/measure.py compare /tmp/fl-video-start.json /tmp/fl-video-end.json
```

- 每个端点只执行一次 `dumpsys batterystats -c --charged`。设备端只放行必要的整机计数、指定 UID 的数字行以及可选的格式编号。脚本在读取前后核验当前用户、包名、UID、反查唯一性和安装更新时间。只接受当前用户下独立的普通应用 UID。共享 UID、缺失身份、设备不支持反查或读取中途换包时放弃该次采集。
- 指定任一包名选项时快照为 schema 2，本地含所选包名、UID 和安装时间，请保密。旧选项仍写 schema 1，原有成对快照可继续使用。两端必须是同一模式、角色、统计起点和安装身份。分别运行 `compare`，再比较两份结果，不跨 VPN 直接相减。
- 新报告在顶层只给一次整机统计。分别查看 `roles.vpn` 和 `roles.workload` 下的 CPU 时间、移动与 Wi-Fi 字节及可选的 `diagnostics.metrics`。未指定业务应用时只有 VPN 角色。数值为 null 时检查对应警告，不能按零计算。报告省略包名与 UID。
- Android 可能把经过 VPN 的字节重新归属给原应用，多个 UID 也会共享无线电活跃时间。不能把两个角色的值相加作为整机消耗、VPN 独占能量或视频有效吞吐。另记实际播放进度、成功载荷、卡顿与失败次数。缓存命中、码率、广告或线路差异明显的两轮不宜直接比较。

### 读取扩展计数

扩展报告中的 `diagnostics.metrics` 是同一统计周期两次累计计数的差。单位在字段名中标出；原始微秒计数先相减再转成毫秒。所有字段均可为 null；缺行、重复、未知布局、ROM 改动、不可用硬件计数或计数回退时不假定零（两端均存在且无增长的合法计数才显示 0）。两端缺失/混用扩展或版本不一致时，仍可看原有基础报告，扩展指标不做推断。

| 扩展字段 | 含义与局限 |
| --- | --- |
| `uid_partial_wakelock_ms` / `uid_bg_partial_wakelock_ms` | 同 UID 持有任一 partial wakelock 的累计时长；后台是子集，不能相加。不是独占 CPU 或硬件清醒时间；不累加可能重叠的单个锁。 |
| `device_mobile_radio_active_ms` / `device_mobile_radio_active_count` / `device_mobile_radio_unknown_ms` | 整机移动射频活跃时间、活跃计数及未归因时间，不等于 Sigma 独占时间。 |
| `uid_mobile_radio_active_ms` / `uid_mobile_radio_active_count` / `uid_mobile_radio_ap_wakeups` / `uid_wifi_radio_ap_wakeups` | 系统归因给该 UID 的移动射频时长、事件次数及 radio 引发的 AP（应用处理器）唤醒计数，不是全部硬件唤醒；不能把归因值与整机值相加。 |
| `device_wifi_on_ms` / `device_wifi_running_ms` | 整机 Wi-Fi 启用/运行时长，不等于射频收发时长。 |
| `device_wifi_controller_rx_ms` / `device_wifi_controller_tx_ms`、对应 `uid_...` | Wi-Fi 控制器收发计数；UID 版本经过系统归因，仅支持提供这些计数的设备，不用于估算独占电量。 |
| `uid_wifi_lock_ms` / `uid_wifi_running_ms` / `uid_wifi_scan_ms` / `uid_wifi_scan_actual_ms` / `uid_bg_wifi_scan_actual_ms` / scan count | UID 的 Wi-Fi 锁、运行、被归因/实际扫描、后台扫描及次数；后台包含于总量，不相加。 |
| `device_..._bytes` / `device_..._packets` / `uid_..._packets` | 整机与 UID 的网络活动对照。VPN 原始 TUN 流量会被系统重新归因，不是实际转发字节/包数。 |
| `device_deep_idle_ms` | 整机 deep-idle（Doze）时长，不等同于深度睡眠或应用唤醒。 |

版本检查：按 AOSP Android 9、10、11、12、12.1、13、14、15、16 的发布源码核对（实际 `CHECKIN_VERSION` 依次为 32、34、35、35、35、35、36、36、36）。`m/gn/gwfl/awl/nt/wfl` 数字布局在这些标签中一致；`gwfcd/wfcd` 从 Android 10 起多一个控制器电荷字段，不能按 Android 9 的下标读 Tx。额外只读取 SDK 整数及允许的数字行；不保存 `vers` 的平台字符串、锁/进程名、其他 UID 或原始输出。该格式仍需 Honor 等实际 ROM 验证。

参考：[Android 9 BatteryStats](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-9.0.0_r1/core/java/android/os/BatteryStats.java#L3625-L3660)，[Android 15 全局与 UID 统计输出](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/os/BatteryStats.java#L4537-L4573)、[网络字段](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/os/BatteryStats.java#L4760-L4827)、[聚合唤醒锁](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/os/BatteryStats.java#L4885-L4892)、[Wi-Fi 控制器](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/os/BatteryStats.java#L4086-L4108)、[CPU 持锁归因](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/services/core/java/com/android/server/power/stats/BatteryStatsImpl.java#L14367-L14461)、[VPN 流量重归因](https://android.googlesource.com/platform/packages/modules/Connectivity/+/a0fa137d8524f41932bde5449a0db14254db4a7b/service-t/src/com/android/server/net/NetworkStatsFactory.java#179)。

## 单独定位 CPU 时间

只在支持的测试机上做独立的短时诊断，**不要和放电对照同时运行**。先看 `adb shell perfetto --help` 是否提供 `--background-wait`。不支持时跳过。系统跟踪包含其他进程及线程名，仅可在本机检查，不要上传。采样只请求调度、挂起事件与初始进程信息，缓冲区 16 MiB，环形覆盖，持续时间设为两分钟。

```sh
name="sigma-$(date -u +%Y%m%dT%H%M%SZ).perfetto-trace"
remote="/data/misc/perfetto-traces/$name"
adb shell perfetto --background-wait --txt -c - -o "$remote" < tools/power/cpu.pbtxt
# 会话开始后拔线，等待采集结束，再接线取回
adb pull "$remote" "/tmp/$name"
```

不同系统计时是否包含挂起时间可能不同，若仍在采集请等到正常结束再读取。用本地 Perfetto Trace Processor 或已离线的查看器打开。检查数据丢失和真实覆盖时段，再按相同时间区间对照进程 CPU。以下查询只汇总目标 Alpha 的两个进程，Meta 包请修改后缀。

```sql
SELECT p.name, round(sum(s.dur) / 1e6, 2) AS scheduled_ms, count(*) AS slices
FROM sched AS s
JOIN thread AS t USING (utid)
JOIN process AS p USING (upid)
WHERE s.dur > 0 AND p.name IN
 ('com.github.metacubex.clash.alpha', 'com.github.metacubex.clash.alpha:background')
GROUP BY p.name
```

调度片段数不是硬件唤醒数。要定位单个 Go 函数，另在隔离环境用合成数据执行对应包的 benchmark、race 或 pprof。结束后清理自己创建的测试文件。脚本不在设备上留守，也不启动任何定时任务。

## 离线测试工具

```sh
python3 -B -m unittest discover -s tools/power -p 'test_*.py'
```

测试使用合成数值，在 POSIX 系统同时覆盖模拟 ADB 命令入口。仍需实际手机验证 ROM 支持的字段和休眠行为。
