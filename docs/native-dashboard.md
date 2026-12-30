# Android 原生界面对照与验收计划

比对基准为 [FlClash 3bd22c4](https://github.com/concord-net/FlClash/tree/3bd22c49e67c1ae805a6278d102bd317435ad844/lib/views) 以及该提交引用的 [prism_ui c661c80](https://github.com/chen08209/prism_ui/tree/c661c8040033daac613f12e8bedae0f4d061e69f/lib)。两项目均提供 GPLv3 许可。这里记录尺寸和交互行为，使用 Android View、RecyclerView 和本仓库的图形资源独立实现，保留 ClashMeta 名称、原创猫图标和现有应用标识。参考录屏、用户数据、品牌素材和 Flutter 代码均不入库。

## 逐页实施顺序

| 阶段 | 对照文件 | Android 落点与验收 |
| --- | --- | --- |
| 1A 仪表盘编辑 | dashboard/dashboard.dart、flow.dart、edit.dart、widget_registry.dart、status_settings.dart | DashboardBoard 管理单列和添加列表。铅笔进入、对勾保存，右上减号移除，状态卡只显示设置。长按拖动和点按上移下移均可排序。返回或叉号撤销，重置后仍须确认。状态卡始终保留启停入口。 |
| 1B 仪表盘快捷面板 | dashboard/widgets/profile_detail.dart、profiles.dart、proxy_groups.dart、prism_ui/sheet.dart 和 sheet_header.dart | 配置摘要、订阅进度、截止日期、更新和查看入口。组面板使用独立搜索、按组选择、显式测速和只读离线预览。关闭后保持原页面查询、滚动和选择。不可用的数据行隐藏。 |
| 1C 卡片细化 | dashboard/style.dart、widgets/status_card.dart、traffic.dart、outbound_mode.dart | 核对运行态、地址和组织排版、上下行数据、历史曲线、分段出站选择和配置进度。保留真实启停回调、IPQuery 授权、详情入口和切换失败反馈。检查平板分栏。 |
| 2 代理 | proxies/proxies.dart、group_tabs.dart、tab.dart、list.dart、unfold.dart、card.dart | 对齐搜索、分组、排序、布局、定位与用户发起的测速，保留远跳单次过渡和分组记忆。每次点击仅触发对应操作，离线预览不能写入选择。 |
| 3 配置 | profiles/profiles.dart 和同目录的详情、编辑视图 | 对齐配置卡、网格、导入、编辑、刷新和切换，保留文件、外部配置和二维码入口。取消不得写入，刷新失败不得切换当前配置。 |
| 4 工具和子页 | tools.dart、config/general.dart、network.dart、tun.dart、dns.dart、access.dart、logs.dart | 复用分节标题、行、开关和弹窗。逐页检查应用、网络、覆写、Meta、访问控制、日志和帮助的原首选项键与依赖，保留更新红点、前台通知和权限提示。 |
| 5 跨页面 | navigation.dart、prism_ui/navigation_dock.dart、typography.dart、sheet.dart | 统一顶栏渐隐、底栏单滑块、键盘焦点、按压和跨项触感。模糊仅在支持的硬件上使用实际控件边界，低版本使用渐变。保留系统动画开关和 RTL。 |

## 已落实的基础尺度和差异

参考手机端列宽上限 560，左右留白至少 16，外卡圆角 34、内块 22，常规内边距 20 × 18。Android 以 dp 表示几何尺寸，文字使用 sp。编辑徽章可见圆直径 26，触控区域扩至 48。可添加行最小高度 64，行间距 8。参考标题、正文和注释分别取 28/34、17/22 和 13/18 的字号/行高比例。当前按系统字体自然行高排版，窄屏或大字时标题与工具按钮可分行，速度块上下排列。宽屏先维持单列，后续再验证双栏。保留既有主题对比度和焦点环。

状态设置支持单独收起出口和时长。收起出口会停止该入口的自动检测，不更改此前的授权偏好。参考中的持续摇摆、常驻光效和不同风格预览未启用。编辑期是本地草稿，卡片的数据订阅在保存时更新。重新进入页面按稳定字符串键恢复，未知键忽略，重复键去重，缺失状态卡时恢复默认。

## 数据边界

| 卡片或字段 | 当前数据来源与限制 |
| --- | --- |
| 状态与 VPN | 原服务生命周期、StatusClient 的运行起点和 vpnReady，VPN 卡另列设置值。停止不代表当前公网出口属于某个代理。 |
| 网络速度和流量统计 | 沿用前台仪表盘原有采样。只保留流量卡时仅读取本次服务的累计流量。无每日跨会话历史。 |
| 配置和策略组 | 使用活动 Profile、代理组查询和既有离线解析器。离线只代表本地配置，外部资源可能尚未加载。 |
| 内网 IP | 系统提供的非 VPN 无线和以太网链路地址。无对外请求、扫描或网络绑定。 |
| 内存 | Debug.getPss() 为当前界面进程的快照。未提供服务和核心的合并内存。 |
| 待决定 | IClashManager 未提供活动连接、最近请求、DNS 查询历史及完整运行时规则列表。若需要这类统计，先决定数据接口、隐私范围、保留期限和成本。未加入空入口或虚构数值。 |

## 各阶段验收

- 对照 320、360、412 和 720dp，1.0、1.3 和 2.0 字号，中英文、明暗及 RTL，检查长地址、长配置名、系统栏及输入法遮挡。测试图片只使用合成数据。
- 用 Robolectric 真实控件回放点击、取消、快速切换和拖动。运行对应模块单测和 Build Debug。模拟控件结果与真机结论分别记录。
- 真机检查 Android 5.x 渐变、Android 12 以上硬件合成、滚动帧时间和导航冲突。服务启动、停止、后台恢复、配置变动、断网和拒绝权限均需保留原有行为。
- 不引入第二套运行时、后台轮询、周期截图和持续动效。视觉与功能稳定后，才在同一设备、配置、流量和亮度下比较 CPU、GPU、唤醒与耗电。现阶段不预设功耗原因。
