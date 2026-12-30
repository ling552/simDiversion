# simDiversion · SIM 定向分流

双卡手机上，让**选定的 App 走副卡（定向流量卡）**，其余 App 继续用主卡的通用流量 —— 不需要把系统默认数据卡切到副卡。

这是一个 **LSPosed 模块 + Root 守护进程**：真实流量出口由内核策略路由（`ip rule`）控制，`system_server` 里的 Hook 负责让被选中的应用「看到」正确的活动网络。

> ⚠️ 免流/定向计费最终由运营商规则决定。本模块只决定流量从哪张卡出去，不修改 APN、不伪造 Host/SNI、不做中间人，也**不保证**定向流量一定命中。

---

## 功能

- 按应用（UID）指定移动数据出口：所选应用走定向卡，其余应用走系统默认数据卡
- 不切换系统默认数据卡（不会打断主卡数据）
- 副卡数据通道自动建立与自愈：受限请求 / 兼容模式（MTK `ril.multisim.dualdata_status`）自动切换重试
- 内核按 UID 路由：IPv4/IPv6、失败阻断（fail-closed）防泄漏、局域网直连放行
- LSPosed 侧校正 `ConnectivityService`：被选应用通过 `ConnectivityManager` 看到的网络与实际出口一致
- 总开关、定向卡选择、应用列表、诊断页（Hook 状态 / 通道详情 / ip rule / 一键复制报告）
- 开机自动恢复（`/data/adb/service.d`），关闭/卸载自动清理
- Wi-Fi 连接时默认不干预；可切换为强制走定向卡

## 运行要求

| 项目 | 要求 |
| --- | --- |
| Root | Magisk / KernelSU / APatch（启动守护进程、`ip rule` 需要） |
| Xposed 框架 | LSPosed 2.0.1+（支持 libxposed API 101） |
| 模块作用域 | **系统框架（system）** |
| Android | 11（API 30）及以上；重点适配 13–17 |
| 硬件前提 | 机型/ROM/运营商需支持**双卡并发数据**（两张卡可同时建立数据连接）。不支持这一点的设备，软件无法让两个 App 同时分别走两张卡 |

## 安装

1. 从 GitHub Releases 下载 `simDiversion-v*.apk` 安装。
2. 在 LSPosed 管理器中启用 **SIM 定向分流**，作用域勾选 **系统框架**，重启设备。
3. 打开 App，授予「读取电话状态」和 Root（su）权限。
4. 首页 → 选择**定向卡**（默认选中非默认数据卡）→ 「管理应用」勾选要走定向流量的 App → 打开总开关。
5. 首页状态显示「副卡通道：在线（分流生效中）」即生效；可在「诊断」页确认。

## 页面说明

- **首页**：总开关、副卡通道状态、定向卡选择、LSPosed 模块状态、已选应用数
- **应用**：搜索/筛选，勾选走定向卡的应用（默认隐藏系统应用）
- **诊断**：Hook 状态、副卡通道详情（subId / 接口 / netId / IPv4 / IPv6 / DNS / 尝试次数 / 最近错误）、`rules.json` 快照、设备信息、本模块的 `ip rule`、副卡接口路由表；可复制脱敏诊断报告
- **设置**：Wi-Fi 下暂停分流、局域网直连放行、失败阻断（fail-closed）、通道模式（自动 / 受限请求 / 兼容模式）、停止并清理、清除分流规则

## 工作原理（简述）

```
管理 App ──su──> 写 /data/system/simdiversion/desired.json
                        │
          root 守护进程 (app_process)
          · requestNetwork(TelephonyNetworkSpecifier(副卡 subId))，受限请求 / 兼容模式
          · 拿到副卡接口后写 rules.json，并写 ip rule：
              14420  LAN 直连放行（lookup main / fe80 lookup local）
              14520  uidrange <uid> lookup <iface> + unreachable（fail-closed）
          · 写 daemon.json（状态）
                        │
system_server (LSPosed) 读取 rules.json（1.5s TTL）
          · Hook ConnectivityService.getDefaultNetworkForUid(int)
          · Hook ConnectivityService.getActiveNetworkForUidInternal(int, boolean)
          · 让选中 UID 的 getActiveNetwork()/默认网络返回副卡 Network
```

文件位置（均为 root 生成，0644/0755）：

| 路径 | 说明 |
| --- | --- |
| `/data/system/simdiversion/desired.json` | App 写入的期望配置（含解析后的 UID） |
| `/data/system/simdiversion/rules.json` | daemon 写的生效快照，供 system_server Hook 读取 |
| `/data/system/simdiversion/daemon.json` | daemon 运行状态，供 App 诊断 |
| `/data/system/simdiversion/daemon.log` | 守护进程 stdout/stderr |
| `/data/adb/service.d/01-simdiversion.sh` | 开机恢复脚本（卸载后下次开机会自删） |

Hook 状态写在 `Settings.Global` 的 `simdiversion_hook_status`（App 无需 root 即可读取）。

## 兼容性与限制

- **硬前提**：机型必须支持双卡并发数据。守护进程会依次尝试：受限请求（去掉 `NOT_RESTRICTED`，带 `TelephonyNetworkSpecifier`）→ INTERNET+MMS 变体 → 兼容模式（设置 `ril.multisim.dualdata_status=1` 后普通请求）。全部失败时状态显示「无法建立副卡通道」，不会安装任何路由规则。
- **定向计费**：广告、统计、第三方 CDN、外链等非定向地址仍可能扣通用流量；部分运营商要求特定 APN 才免流（模块不改 APN）。
- **DNS**：首版沿系统默认网络（主卡）解析域名；应用的数据包仍从副卡出去。个别依赖 DNS 判定的定向规则可能不命中。
- **IPv6**：副卡接口没有 IPv6 默认路由时，所选应用的 IPv6 会被 `unreachable` 阻断，回落到 IPv4，避免 IPv6 漏到主卡。
- **VPN**：检测到 VPN 开启时自动暂停分流与通道（避免规则被 VPN 覆盖或串流）。
- **Wi-Fi**：默认连 Wi-Fi 时暂停（全部走 Wi-Fi）；可在设置中关闭「Wi-Fi 连接时暂停分流」强制所选应用在 Wi-Fi 下仍走定向卡（部分 ROM 需开启开发者选项「移动数据始终保持连接」）。
- **不在首版范围**：应用分身/工作资料、热点共享分流、按域名分流、多 VPN 共存、Android 10 及以下。
- **LSPosed 作用域**只需勾选「系统框架」。Hook 失败时（ROM 结构不同）真实转发仍可能由内核规则生效，但应用 `getActiveNetwork()` 可能仍显示主卡网络。

## 排障

- 首页显示「无法建立副卡通道」：机型/ROM 可能不支持双卡并发数据，或需要换通道模式再试（设置 → 副卡通道模式）。
- 「模块未激活」：确认 LSPosed 已启用模块、作用域勾选「系统框架」并已重启；更新 APK 后需重启设备让 system_server 重新加载模块。
- 查看日志：`su -c 'logcat -d -s SimDiversion SimDiversion-Hook SimDiversion-Module'`，或 `/data/system/simdiversion/daemon.log`。
- 手动清理：关闭总开关，或在设置页点「停止守护进程并清理规则」；仍异常时可执行：
  ```sh
  su -c 'while /system/bin/ip rule del pref 14520 2>/dev/null; do :; done; while /system/bin/ip rule del pref 14420 2>/dev/null; do :; done; while /system/bin/ip -6 rule del pref 14520 2>/dev/null; do :; done; while /system/bin/ip -6 rule del pref 14420 2>/dev/null; do :; done; rm -f /data/adb/service.d/01-simdiversion.sh'
  ```

## 构建

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

Release 签名材料不进仓库，按以下任一方式提供（都缺失时回退 debug 签名）：

- 环境变量：`SIMDIV_STORE_FILE`、`SIMDIV_STORE_PASSWORD`、`SIMDIV_KEY_ALIAS`、`SIMDIV_KEY_PASSWORD`
- 仓库根目录 `keystore.properties`（已 `.gitignore`）：`storeFile`、`storePassword`、`keyAlias`、`keyPassword`

GitHub Actions：

- `.github/workflows/ci.yml`：push / PR 跑单测并上传 debug APK
- `.github/workflows/release.yml`：推送 `v*` 标签或手动触发；从 Secrets（`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`）解码签名库，构建并校验签名后上传 artifact，标签构建会创建 GitHub Release

工具链：AGP 9.5.0 + Gradle 9.8.2 + Kotlin 2.4.21，compileSdk 37 / targetSdk 36 / minSdk 30，JDK 17。

## 隐私

- 无联网权限以外的网络访问（`INTERNET` 仅为系统 API 声明保留，模块本身不发起网络请求、无遥测）
- 不保存 ICCID、手机号、账号信息；配置文件只有卡槽/subId/包名/UID/选项
- 诊断报告只含设备指纹摘要、Hook 与路由状态，复制前可自行检查

## 许可

Apache-2.0，见 [LICENSE](LICENSE)。

设计文档见 [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)。
