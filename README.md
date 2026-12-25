# 热点管理中枢（hotspot_sched）

> v1.7.0 起由「定时热点」更名为「热点管理中枢」，包名 `com.hotspot.sched` 与签名不变，可直接覆盖安装。

按自定义时间段自动开启 / 关闭 Android 手机热点。无需 App、无需 Xposed，root（Magisk / KernelSU / APatch）即可。

- 运行时：Android 11+（依赖 `cmd wifi start-softap`）
- 架构：常驻守护进程每 20 秒判断一次，不依赖 cron，改配置即生效（热更新）
- 依赖：`cmd`、`svc`、`dumpsys`（系统自带）

## 两种交付

| 形态 | 文件 | 说明 |
|---|---|---|
| App 面板（推荐） | `app/发行版/热点管理中枢-1.7.0.apk` | 装到手机上，面板授权 root，自动读取系统热点数据并配置时段 |
| 纯脚本刷包 | `hotspot_sched_magisk_v1.0.zip` | 不想装 App 时用，手动编辑配置文件 |

### App 面板

- 安装 APK 后首次打开会自动调用 `su` 申请 Root 授权，顶栏右侧文字显示授权状态（未授权可点击重试）。
- 界面采用 Inkline 墨线设计系统：白色画布 + 浅灰面差卡片，底部悬浮 Dock 滑块切换「首页 / 设置」（≥600dp 自动变为左侧 Rail，≥840dp 双列），设置页顶部「外观」可切浅色 / 深色 / 跟随系统（状态栏图标与 WebView 底色同步）。
- 边到边显示（v1.6.0）：页面铺到状态栏与系统手势小横条下方滚动，顶栏、Dock、Toast 按系统栏/刘海尺寸自动让位（原生层把 Insets 通过 `--sat/--sab/--sal/--sar` 下发给页面），键盘弹出时 WebView 只让出输入法高度。
- 自动获取的数据（每次打开 / 刷新 / 操作后）：
  - 系统当前热点名称、密码、频段：依次读 `/data/misc/apexdata/com.android.wifi/WifiConfigStoreSoftAp.xml`（Android 12+ 热点配置实际位置）、`/data/misc/wifi/WifiConfigStoreSoftAp.xml`、`WifiConfigStore.xml`、`/data/misc/wifi/WifiApConfigStore.xml`（Android 9 旧格式）与 `softap.conf`；兼容 Android 13+ 的 `WifiSsid` 标签与 `BandChannelMap` 频段段；密码被系统加密时回退到 App 自己的配置（守护进程就是用它开热点的），最后用 `dumpsys wifi` 的 `SoftApConfiguration{...}` 兜底
  - 热点实时状态：看 `dumpsys wifi` 的 `Dump of SoftApManager` 段（`current StateMachine mode` / `mIfaceIsUp`，该段只在热点启动期间存在）与 `cmd wifi status`；没有该段且 wifi dump 正常即判定未开启
  - 热点运行状态：`cmd wifi status` / `dumpsys wifi`
  - 移动网络类型与运营商：`gsm.network.type` / `gsm.operator.alpha`
  - 守护进程状态（pid / 上次动作）、运行日志尾部、已有配置
- 界面分两页（v1.4.0 起）：首页展示热点状态、系统当前热点、卡信息、快捷操作（开/关热点、立即推送）与运行日志；底部 Dock 切换到设置页，放外观、时段、热点参数、自动读取与钉钉推送配置；系统返回键可从设置页回到首页。
- 点「保存并应用」会自动把内嵌的 `hotspot_schedule.sh` 部署到 `/data/local/hotspot_sched/`、写 `/data/adb/service.d/hotspot_sched.sh`（Magisk 开机自启）、重启守护。
- 包名 `com.hotspot.sched`，minSdk 28，targetSdk 35；签名证书 SHA-256 前缀 `30dd97fc`。
- v1.1.0 修复：`cmd wifi start-softap/stop-softap` 成功时输出里含 `failure reason: 0`，旧版按 `fail` 子串误判为失败并连开 3 次；现改为以退出码为准、只匹配明确错误措辞，日志压缩为单行。
- v1.2.0 新增「卡信息」与「钉钉推送」：
  - 静默获取运营商（SIM 列表 + MCC/MNC 识别移动/联通/电信/广电），USSD 静默查询话费与流量（`TelephonyManager.sendUssdRequest`，不弹拨号界面），以及本月已用移动流量（`NetworkStatsManager`，root 自动 `appops` 授权）。
  - 打开 App 时通过 root 自动 `pm grant` 授予 `CALL_PHONE` / `READ_PHONE_STATE`，无需手动点权限弹窗。
  - 钉钉自定义机器人 Webhook 推送：支持加签（SEC 密钥）、自定义关键词、自定义间隔（1–1440 分钟）、勾选推送内容（话费/流量/本月已用/运营商/热点状态），支持立即推送测试；AlarmManager 定时触发，开机自动恢复。
  - 话费/流量查询码按运营商给出默认值（移动 `*100#`、联通 `*10010#`、电信 `*10001#`、广电 `*10099#`），可自行修改；解析不到时面板保留运营商原始返回。
- v1.3.0 修复 USSD 被 ROM 拒绝（`code=1`），改为 UniSIM 式无障碍读取：
  - 新增 `CardA11yService` 无障碍服务，监听移动/联通/电信 App 的「余量查询 / 余额查询」页，收集可见文本后解析出剩余流量与话费余额（规则参考 MIT 项目 Lw5959/hyper-china-mobile-usage）。
  - 面板「用运营商 App 读取」直接打开当前 SIM 对应的运营商 App；进入查询页即自动读取并写回面板。解析失败/页面不对时面板显示原因。
  - App 启动时通过 root 自动把本服务追加进 `enabled_accessibility_services`（保留已有服务），无需手动去设置里开无障碍。
  - v1.3.0 曾保留 USSD 作辅助，v1.4.0 已彻底移除 USSD 与 `CALL_PHONE` 权限。
- v1.4.0 改动：
  - 移除 USSD：面板不再有查询码输入，`TelephonyManager.sendUssdRequest` 相关调用与 `CALL_PHONE` 权限全部删除；话费与剩余流量统一由无障碍读取运营商 App 得到，本月已用由系统流量统计得到。
  - 修复「系统当前热点无法读取」：Android 11+ 配置在 `/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml`，旧版只读了 `/data/misc/wifi/`；现多路径读取 + 明文/实体引号/Base64 兼容 + `dumpsys wifi` 兜底。
  - 修复钉钉推送 `UnknownHostException: oapi.dingtalk.com`：发送前挑选可用网络并临时 `bindProcessToNetwork`（优先已验证互联网、其次蜂窝，避免连到无外网 WiFi），DNS/网络失败自动重试 3 次（间隔 1.2s/2.4s），失败信息改为中文原因；关闭 Java 负缓存。
  - 新增 UniSIM 式自动读取：`AutoReader` 通过 root `am start` 打开运营商 App → 无障碍服务读取余量页（自动点击「余量查询/余额查询」等入口）→ 回到桌面/本 App。定时任务（`AutoScheduler`/`AutoReceiver`，AlarmManager）只在息屏时执行：先尝试不亮屏静默读取，失败且开启「息屏时允许点亮屏幕」时再点亮屏幕并 `wm dismiss-keyguard` 读取，结束后恢复息屏；有锁屏密码时会被挡住。在首页点「立即读取」可随时手动触发自动读取；也可在设置页手动打开运营商 App 读取。
  - 设置页新增「卡信息与自动读取」：开关、间隔（1–1440 分钟）、息屏点亮屏幕开关、SIM 卡选择、读取服务状态与上次自动读取结果；推送前若数据超过 5 分钟且开启自动读取，会先尝试自动读取再发送。
- v1.5.0 界面整改（按 inkline-design 设计系统）：
  - 引入 Inkline tokens（`assets/tokens/tokens.css`）与自托管字体 Outfit / Nunito（`assets/fonts/`，附 OFL 许可）；界面全部改用 `var(--ink-*)` 语义色、11 档字阶与 4pt 间距，去掉旧版蓝色实底按钮与卡片阴影。
  - 首页改为概览仪表盘：唯一 `display-xl` 当前时间 + 热点状态胶囊、系统热点/守护行、卡信息列表卡、「立即读取」淡底主键组、快捷操作与运行日志（`surface-alt` 内嵌块）。
  - 导航从右上角「设置」按钮改为底部悬浮 Dock（2 格 150dp、34dp 滑块、图标不变色只靠滑块位移表达选中；≥600dp 为左侧 84dp Rail 带标签，≥840dp 双列），键盘左右方向键可切页。
  - 设置页按 T3 模板排序：外观（浅色/深色/跟随，立即生效并写入 `localStorage`）→ 开启时段 → 热点设置 → 卡信息与自动读取 → 钉钉推送；卡片内发丝线仅用于行间，按钮统一 44dp 高、次级按钮白底描边、仅「保存并应用」为淡底主键。
  - 时段行改用内嵌面 + 40dp 时间输入框 + 36×21 开关（仅开）+ 44dp 删除键，320dp 窄屏时间也能完整显示；Toast 改为反色胶囊并贴在 Dock 上沿 +12，加载遮罩用 scrim + 反色胶囊。
  - `MainActivity` 开启 DOM Storage、关闭算法暗色，新增 `setTheme(dark|light)` 桥同步状态栏/导航栏图标明暗与 WebView 底色；`styles.xml` 主色改 `#3F49AD`、窗口底色 `#FFFFFF`。版本 1.5.0 / versionCode 6，同签名 `30dd97fc`。
- v1.5.1 修复钉钉推送 DNS 解析失败：
  - 根因一：Android libcore 的 DNS 负缓存默认 10 秒，旧版在 `CardFetcher` 静态块用 `Security.setProperty`（libcore 读的是 `System` 属性，且在 `InetAddress` 类初始化时读一次）不生效，失败后的 3 次重试（间隔 1.2s/2.4s）全部命中负缓存，根本没有重新查询。现新增 `HotspotApp`（`Application`），在 `onCreate` 最早执行 `System.setProperty("networkaddress.cache.negative.ttl", "0")`。
  - 根因二：旧版把整个进程 `bindProcessToNetwork` 到同一个"最优"网络并在失败后反复绑回，网络 DNS 不通时没有退路。现 `dingPost` 改为候选网络轮询（validated 蜂窝 → validated 非 VPN → validated VPN → 未验证，最多 3 个）各试一次 + 系统默认路由兜底一次；单次连接用 `Network.getAllByName` + `Network.openConnection` 走指定网络，不再改进程绑定。
  - 新增 DoH 兜底：所有网络都报 `UnknownHostException` 时，`Doh` 按 IP 直连公共 DoH（阿里 `223.5.5.5`/`223.6.6.6`，腾讯 `1.12.12.12`/`120.53.53.53`，RFC 8484 wire 格式）解析 webhook 域名的 A 记录，`TlsHttp` 再按 IP 直连 HTTPS（SNI + 系统 TrustManager 验证书链 + SAN 主机名校验，支持通配符）。失败提示会附上 DoH 失败原因。版本 1.5.1 / versionCode 7，同签名 `30dd97fc`。
- v1.5.2 钉钉推送限定在热点开启时段内：
  - 定时推送只在 `SLOTS` 开启时段（与 `hotspot_schedule.sh` 的 `slot_on` 语义一致：左闭右开、支持跨午夜与「仅开」型）内发送；不在时段内时 `PushReceiver` 触发会跳过本次并在推送卡片显示「不在热点开启时段，已跳过」。`PushScheduler` 触发点若落在时段外，自动挪到下一个时段起点（`Logic.nextSlotStart`）。
  - 时段来源：保存配置 / 探测时缓存 `conf_slots`、`conf_text`，缺失时回退 `cat /data/local/hotspot_sched/hotspot.conf`；未读到 SLOTS 时不做限制。
  - 手动「立即推送」不受时段限制（便于测试）；推送正文标题带热点状态，如 `【定时热点】12-24 22:40 · 热点已开启`，勾选热点项时仍保留「热点：已开启/未开启」行。
  - 设置页推送卡片新增说明行（显示当前开启时段，不在时段时提示「当前不在开启时段」），间隔标签注明「仅开启时段内生效」。版本 1.5.2 / versionCode 8，同签名 `30dd97fc`。
- v1.5.3 修复系统热点读不到与热点状态「未知」，定时推送改为热点确认开启后才开始：
  - 系统热点读取：Android 13+ 的 `WifiConfigStoreSoftAp.xml` 用 `<string name="WifiSsid">"SSID"</string>`（不再是 `SSID`），频段写在 `<BandChannelMap>` 的多个 `<BandChannel>` 里，口令可能是 `<Passphrase>` 加密段；解析器现全部兼容，并兼容旧版 `WifiApConfigStore.xml` 与新版 `dumpsys wifi` 的 `SoftApConfiguration{ssid = "...", ...}`（口令被脱敏成 `<non-empty>` 时不误读）。探测范围扩大到 5 个系统配置文件、单文件上限 1MB；系统文件读不到或密码加密时回退到本地 `hotspot.conf`（来源显示「本地配置」或继续用系统 SSID）。
  - 热点状态判定：`Logic.DETECT_SH` 统一探测（`cmd wifi status` → `dumpsys wifi` 的 `Dump of SoftApManager` 段：`current StateMachine mode` 为 Started/Enabled/Active 判开启，Idle/Stopped/Failed 判关闭，其次看 `mIfaceIsUp`；没有 SoftApManager 段但 wifi dump 正常判未开启）。脚本 `detect_state`、App 探测、推送共用同一套判定，并新增 `hotspot_schedule.sh detect` 子命令（只输出 on/off/unknown，不依赖 conf）。
  - 定时推送：`CardFetcher.pushNowLocked` 发送前先确认热点为「已开启」，未开启或未知直接跳过（记录「热点未开启，等待开启后推送」/「热点状态未知，等待确认开启后推送」）不发起网络请求；`PushScheduler` 在热点未确认开启时不按间隔计时：时段内每 60 秒重查，时段外等到下一时段开始后 30 秒再查，确认开启后立即首次推送，之后按设定间隔推送；热点已开启时触发点落在时段外仍挪到下一时段起点。手动「立即推送」不受限。面板说明同步更新。
  - 面板「系统当前热点」密码：系统加密读不到时显示「未读取到（系统已加密）」而不是误报开放热点。版本 1.5.3 / versionCode 9，同签名 `30dd97fc`。
- v1.6.0 适配悬浮小横条与黑底图标：
  - 边到边：`MainActivity` 不再给根布局加系统栏内边距，WebView 铺满到手势导航小横条下方，内容从横条下方滚动；把 `systemBars | displayCutout` 的 Insets 通过 `window.__setInsets()` 下发给页面（CSS 变量 `--sat/--sab/--sal/--sar`）。顶栏高度增加状态栏高度，悬浮 Dock 上移「小横条高度 + 8px」，Toast 跟随上移，手势/三键导航与刘海屏横屏都不遮挡；≥600dp 左侧 Rail 同样避开状态栏与底部小横条；IME 弹出时根布局只让出键盘高度。关闭导航栏/状态栏对比度遮罩，Android 10–14 透明条下也不叠灰色半透明蒙层。
  - 图标：改为纯黑底自适应图标（`#000000` 背景 + 白色 Wi-Fi 弧线与圆点前景 + Android 13 单色主题图标），同时生成 mdpi–xxxhdpi 旧式 PNG 兜底；新增 `app/make_icon.py` 可重新生成全部图标资源。版本 1.6.0 / versionCode 10，同签名 `30dd97fc`。
- v1.7.0 更名「热点管理中枢」+ 已用流量换算 + 定时读取与推送合并 + 新推送格式 + 图标缩小：
  - 更名：应用名、面板标题、无障碍服务名改为「热点管理中枢」；包名 `com.hotspot.sched` 与签名 `30dd97fc` 不变，可直接覆盖安装。APK 名改为 `热点管理中枢-1.7.0.apk`。
  - 已用流量：不再依赖系统 `NetworkStatsManager`（真机读不到），改为「已用流量 = 套餐总量 − 剩余流量」（`Logic.parseBytes` / `Logic.usedBytes`，剩余流量取自运营商 App 读取结果）；首页「本月已用」改名「已用流量」，移除「刷新统计」按钮与流量统计授权提示。
  - 合并定时任务：原「定时自动读取」与「定时推送」两套开关/间隔合并为一张「定时读取与推送」卡片（`task_enabled` / `task_interval`），到点先自动读取话费/流量（仅息屏时执行，亮屏跳过读取）再按钉钉设置推送（未填 Webhook 则只读取）；统一由 `TaskScheduler` / `TaskReceiver` 调度，沿用「仅在热点开启时段内且热点确认已开启后执行、未确认时短周期重查、确认后立即首次执行」的规则；旧版配置启动时自动迁移。
  - 推送格式改为单行紧凑文本：`12-25-15:00 中国联通剩余流量：55.29G 热点：启用`（关闭时 `热点：关闭`，未知时 `热点：未知`）；流量去掉空格与 B（`55.29 GB` → `55.29G`），运营商紧跟剩余流量；勾选话费/已用时追加 `话费：23.50元` / `已用：4.71G`；去掉 `【定时热点】` 前缀，关键词仍按需前置一行。版本 1.7.0 / versionCode 11。
  - 图标：黑底大小不变，Wi-Fi 符号整体缩小到 82%（`make_icon.py` 的 `GLYPH_SCALE`），重新生成自适应前景与各密度 PNG。
- 重启手机后守护由 `service.d` 或 App 的 `BootReceiver` 自动拉起，不依赖 App 常驻。

### 纯脚本方式

见下方「安装」两种方式（Magisk 模块 / 免刷包），配置 `hotspot.conf` 后同样生效。App 与脚本共用同一份 `hotspot_schedule.sh`。

## 安装

### 方式 A：Magisk 模块（推荐）

```bash
adb push hotspot_sched_magisk_v1.0.zip /sdcard/
# 手机 Magisk App → 模块 → 从存储安装 → 选择该 zip → 重启
```

或 KernelSU / APatch 的模块安装入口刷入同一个 zip。

刷入后配置位于 `/data/local/hotspot_sched/hotspot.conf`，需要在手机上改 SSID / 密码 / 时间段，改完保存 20 秒内生效。

### 方式 B：免刷包（脚本安装）

把整个 `hotspot_sched/` 目录推到手机，root 下执行：

```bash
adb push hotspot_sched /sdcard/
adb shell
su
sh /sdcard/hotspot_sched/install.sh
```

安装脚本会复制文件到 `/data/local/hotspot_sched/`、写入 `/data/adb/service.d/hotspot_sched.sh` 开机自启，并立即启动守护进程。

## 配置 `/data/local/hotspot_sched/hotspot.conf`

| 键 | 说明 | 示例 |
|---|---|---|
| `SSID` | 热点名称，必填 | `My5G-Hotspot` |
| `PASS` | 密码（≥8 位走 wpa2；留空 = 开放热点） | `12345678` |
| `BAND` | 频段，留空=系统自动；可填 `2` / `5` / `any` | `5` |
| `SLOTS` | 时间段列表，逗号分隔，24 小时制、左闭右开 | 见下 |
| `DATA_ENABLE` | 开启前先打开移动数据（1/0） | `1` |
| `DISABLE_WIFI` | 开启前先关 WiFi，避免抢网（1/0） | `1` |
| `FORCE_OFF` | 1=热点即使是手动开的，到结束时间也强制关；0=只关自己按计划开的 | `0` |

`SLOTS` 写法：

- 同时段：`08:00-12:00`
- 跨午夜：`22:30-07:00`（22:30 开到次日 07:00）
- 只开不关：`08:00`（到点开启后不再自动关闭）
- 多段：`SLOTS=07:00-09:00, 19:00-23:30, 22:30-07:00`

修改 `hotspot.conf` 保存即可，不用重启守护进程（每 20 秒重读一次）。

## 常用命令（root）

```bash
su
sh /data/local/hotspot_sched/hotspot_schedule.sh status   # 看配置 / 期望状态 / 实测状态 / 守护进程
sh /data/local/hotspot_sched/hotspot_schedule.sh on       # 立即开热点
sh /data/local/hotspot_sched/hotspot_schedule.sh off      # 立即关热点
sh /data/local/hotspot_sched/hotspot_schedule.sh tick     # 手动执行一次调度判断
sh /data/local/hotspot_sched/hotspot_schedule.sh stop     # 停止守护进程（不再自动开关）
sh /data/local/hotspot_sched/hotspot_schedule.sh run      # 启动守护进程（后台默认打日志）
sh /data/local/hotspot_sched/hotspot_schedule.sh test     # 诊断：打印 cmd wifi status / softap 相关 / 命令可用性
```

日志：`/data/local/hotspot_sched/hotspot.log`（超过 256KB 自动保留最后 500 行）。

## 工作原理

1. 守护进程每 20 秒 `tick` 一次：读配置 → 算当前「期望状态」→ 检测系统实际状态（`cmd wifi status` / `dumpsys wifi`）→ 只在需要时动作，结果写 `last_action`，避免重复调用。
2. 开启：`svc data enable` → `svc wifi disable` → `cmd wifi start-softap <SSID> wpa2 <PASS> [-b BAND]`，失败最多重试 3 次，失败后 120 秒内不重复刷日志。
3. 关闭：`cmd wifi stop-softap`。默认只关「自己按计划开的」热点，手动开的不碰（`FORCE_OFF=1` 可强制）。
4. 状态检测不到（部分 ROM 的 `cmd wifi status` 不打印热点状态）时，按 `last_action` 状态机继续正确工作，不会反复开关。

## 排错

先在手机 root 下跑诊断与手动测试：

```bash
su -c "sh /data/local/hotspot_sched/hotspot_schedule.sh test"
su -c "cmd wifi start-softap TestAP wpa2 12345678"
```

- 报 `SecurityException` / `not allowed` / `Permission Denial`：该 ROM 的 `cmd wifi` 不给 root 调热点，可试 `su -c "cmd wifi start-softap TestAP open"` 确认；仍失败则此方案不可用，改用 设置 → 热点 配合 Tasker/自动点击 方案。
- 热点开了但无网络：确认 5G 数据已开、SIM 卡允许热点共享（部分运营商拦截 tethering），并把 `DATA_ENABLE=1`。
- 到点没动作：看 `hotspot.log`；确认 `SLOTS` 格式为 `HH:MM-HH:MM`、没有全角冒号、等号两侧没有空格。
- 电脑端逻辑测试：`sh test/test_local.sh`（用桩命令模拟设备，47 项断言）。

## 目录结构

```
hotspot_sched/
├── hotspot_schedule.sh       主脚本（守护/调度/开关/状态）
├── hotspot.conf              示例配置
├── install.sh                免刷包安装（root 下执行）
├── build_magisk_zip.py       打包 Magisk 模块
├── hotspot_sched_magisk_v1.0.zip  成品刷包
├── magisk/                   Magisk 模块骨架（module.prop / service.sh）
├── test/                     主脚本桩环境测试（43 项）
└── app/                      App 面板
    ├── AndroidManifest.xml
    ├── build_apk.py          不依赖 Gradle 的打包脚本（aapt2/javac/d8/apksigner）
    ├── java/com/hotspot/sched/
    │   ├── MainActivity.java WebView + JS 桥 + su 执行 + 部署/控制
    │   ├── Logic.java        纯逻辑：分段解析/热点状态/系统热点配置/conf 生成/钉钉加签
    │   ├── HotspotApp.java   Application：启动最早关闭 DNS 负缓存
    │   ├── CardFetcher.java  运营商/SIM/本月已用 + 钉钉 Webhook 推送（多网络轮询 + DoH 兜底）/自动读取配置
    │   ├── Doh.java          DoH（RFC 8484 wire）查询构造与 A 记录解析（JVM 可测）
    │   ├── TlsHttp.java      IP 直连 HTTPS（SNI + 证书主机名校验 + chunked 解析）
    │   ├── CardA11yService.java 无障碍服务：读取运营商 App 余量查询/余额查询页（自动读取时点击入口）
    │   ├── CarrierPageParser.java 纯逻辑：运营商 App 页面文本解析（JVM 可测）
    │   ├── AutoReader.java   自动读取编排：root 启动运营商 App → 读取 → 返回/熄屏
    │   ├── TaskScheduler.java 统一「定时读取并推送」调度（AlarmManager，热点开启时段/状态感知）
    │   ├── TaskReceiver.java 统一任务触发：自动读取 → 刷新卡信息 → 推送钉钉 → 排下一次
    │   └── BootReceiver.java 开机兜底拉起守护 + 恢复定时任务
    ├── tests/                LogicTest.java / CarrierPageParserTest.java / DohTest.java / logic.test.js / run_all.sh（App 侧验证）
    ├── assets/
    │   ├── index.html        面板界面（Inkline 墨线设计系统）
    │   ├── logic.js          时段/配置解析逻辑（node 可测）
    │   ├── tokens/tokens.css Inkline 设计令牌（来自 inkline-design 仓库，MIT）
    │   ├── fonts/            Outfit / Nunito 字体与 OFL.txt（SIL OFL 1.1）
    │   └── hotspot_schedule.sh  内嵌脚本（打包时从仓库根同步）
    ├── make_icon.py          生成黑底启动图标（自适应图标 + 各密度 PNG，需 Pillow）
    ├── res/                  资源：自适应图标（mipmap-anydpi-v26 + 黑底前景）、各密度 PNG、xml/card_a11y.xml
    ├── keys/                 本地签名（keystore/pass 不入库）
    └── 发行版/热点管理中枢-1.7.0.apk
```

App 侧本机验证：`sh app/tests/run_all.sh`（Java 逻辑 176 项 + 运营商页面解析 41 项 + DoH 报文/主机名匹配 21 项 + JS 19 项 + 配置接入脚本集成 12 项，全部通过；含 1.7.0 新增的流量换算 `parseBytes/usedBytes`、紧凑流量 `pushTraffic`、单行推送 `buildPushLine` 用例；DoH 解析与 IP 直连已在 JVM 上实网验证通过，未在真机运行）。守护脚本本机测试：`sh test/test_local.sh`（47 项，含 `detect` 子命令 on/off/unknown）。面板边到边布局用无头 Chrome 模拟 Insets（状态栏 28px / 小横条 24px）核验：顶栏高 76px、Dock 距底 32px、底部 8px 处为卡片内容。

App 打包：`ANDROID_SDK=<Android SDK 目录> python3 app/build_apk.py`（需 JDK 17 与 build-tools 34+，产物输出到 `app/发行版/`；复用 `app/keys/` 下的 keystore 即可覆盖安装）。图标重新生成：`python3 app/make_icon.py`（需 Pillow）。
