# simDiversion 开发文档

| 项目 | 内容 |
| --- | --- |
| 项目名 | simDiversion（中文名暂定：SIM 定向分流） |
| 仓库 | https://github.com/ling552/simDiversion |
| 文档版本 | v0.1（设计评审稿）+ v0.2 实现记录（第 14 节） |
| 日期 | 2026-12-30 |
| 许可证 | Apache-2.0 |
| 当前状态 | v0.1.0 工程与流水线已完成，待真机验证 |

---

## 1. 项目概述

### 1.1 背景

双卡手机上，很多用户的主卡是通用流量卡，副卡只有某个 App 的定向流量（例如视频/社交 App 免流）。Android 默认同一时刻只有一张"默认数据卡"，所有 App 的移动数据都走它。

只要把副卡设为默认数据卡，系统服务、其他 App、推送、后台流量也会走副卡，于是触发套外计费或扣通用流量；把副卡一直关着，定向流量又用不上。用户需要的是：

> 只让选定的 App 用副卡（定向流量卡）上网，其余所有 App 继续用主卡的通用流量。

### 1.2 目标

1. 在已 Root 且安装 LSPosed 的 Android 设备上，按应用（UID）指定移动数据出口 SIM。
2. 被选中的应用走副卡（定向卡），未选中的应用走主卡；**不切换系统的默认数据卡**。
3. 两张卡尽量保持同时在线的数据通道，互不打断。
4. 提供简洁的管理界面：选定向卡、勾选应用、总开关、状态与诊断。
5. 开机自动恢复；关闭或卸载后清理干净，不残留路由规则、守护进程和系统属性。
6. 完整源码、CI 构建、签名 Release 一条龙。

### 1.3 非目标

- 不破解或绕过运营商计费规则，不修改 APN、不伪造 Host/SNI、不做中间人。
- 不承诺"所有流量一定计入定向包"——计费判定在运营商，模块只负责选择出口 SIM。
- 不支持未 Root、无 LSPosed 的设备。
- 首版不做：热点共享分流、双 Wi-Fi、应用内按域名分流、多 VPN 共存、iOS 风格"仅 Wi-Fi 下某个 App 走蜂窝"的完整策略引擎。
- 首版只覆盖当前用户的主空间；应用分身/工作资料放后续版本。

### 1.4 典型场景

- 卡槽 1：主卡，通用流量，系统默认数据卡；卡槽 2：副卡，腾讯系/阿里系/视频 App 定向流量。
- 在模块里只勾选对应 App。打开该 App 时，它的 socket 从副卡接口出站；微信后台、浏览器、系统更新、其他 App 继续走主卡。
- Wi-Fi 已连接且已验证时，默认不干预，全部走 Wi-Fi；可选"Wi-Fi 下仍强制定向卡"。

---

## 2. 关键结论（先看这里）

1. **可行，但有一个硬前提**：设备/ROM/运营商必须允许"主卡保持数据连接的同时，副卡也能建立数据连接"（双卡双数据 / DSDA / 双通，或厂商的并发数据实现）。如果硬件或 ROM 同一时刻只能有一张卡有数据，任何模块都无法让两个 App 同时分别走两张卡，只能退化为"切默认数据卡"。
2. **必须 Root + LSPosed**：Android 没有公开的"按应用选 SIM"API。真实流量出口只能在 root/netd 层改变，LSPosed 负责在 `system_server` 里校正系统视图。
3. **核心机制不是单纯 Hook Java**：原生库、Cronet/QUIC、WebRTC 的流量不经过 Java socket，必须用内核路由（`ip rule`）或 netd 的按 UID 默认网络。
4. **定向流量判定在运营商**：如果所选 App 去连了非定向地址（广告、统计、第三方图床、外链），这部分仍可能扣通用流量。模块文档会明确提示。
5. **推荐架构**：副卡数据通道（root 进程）+ 按 UID 内核路由 + `system_server` 视图校正 + 管理 App。netd 原生按 UID 默认网络作为增强/兜底方案，由 M0 探测结果决定首版走哪条。
6. **目标环境**：Android 11+（API 30+），重点验证 Android 13–16；LSPosed 2.0.1+（libxposed API 101）；arm64。最终以真机探测为准。

---

## 3. 约束与可行性分析

### 3.1 Android 网络模型要点

- **DDS（默认数据卡）**：Android 通常只在一张订阅（默认数据卡）上建立互联网 PDN。通过 `SubscriptionManager.setDefaultDataSubId()` 切卡需要系统权限，并且会打断数据连接。
- **双卡并发**：部分机型支持两张卡同时保持数据连接（DSDA / 双数据）。具体取决于基带、厂商 RIL、运营商配置和 ROM。系统对"非默认卡 Internet 连接"的支持方式在 Android 12–16 之间也有变化。
- **按 UID 路由**：netd 原生支持按 UID 范围把流量导向某个 Network。Android 11+ 的 `ConnectivityService` 有 per-UID default network 机制（OEM network preference、mobile data preferred UIDs 等），最终会调用 netd 为指定 UID 写规则、设置 socket mark 与 DNS。
- **公开 API 的缺口**：`ConnectivityManager.requestNetwork()` 可以用 `TelephonyNetworkSpecifier(subId)` 请求某张卡的网络，但普通 App 无法把它设为其他 App 的默认网络，也无法持久地按 UID 绑定。`bindProcessToNetwork()` 只影响当前进程，且会被 App 自己的网络请求覆盖。
- **类加载器**：Android 12+ 的 `ConnectivityService` 可能由 Connectivity APEX 加载，不在默认 boot classloader 中，Hook 前必须用多策略解析真实类。

### 3.2 技术路线对比

| 路线 | 原理 | 优点 | 缺点 | 结论 |
| --- | --- | --- | --- | --- |
| A. 前台切换默认数据卡 | 检测前台 App，调 `setDefaultDataSubId()` 切到副卡，退出后切回 | 不依赖双数据；实现简单 | 切卡需数秒、断网；后台 App 在窗口期内会走副卡造成泄漏；无法并行；体验差 | 仅作为不支持双数据机型的"降级模式"（首版不做） |
| B. App 进程内 Hook | 注入目标 App，替换 OkHttp/socket/TelephonyManager | 无需改路由 | 漏掉原生/Cronet/QUIC；LSPosed 要勾选所有 App；维护成本高；无法真正改出口 | 不采用 |
| C. Root 按 UID 策略路由 + LSPosed 视图校正 | 副卡通道负责拉起数据；`ip rule uidrange` 按 UID 选接口；Hook `ConnectivityService` 让 App 看到正确网络 | 对原生流量生效；一台设备只 Hook 系统框架；已有实践验证 | 依赖 Root 与双数据；DNS/IPv6/VPN 需要处理；隐藏 API 需按版本适配 | **首版主方案** |
| D. ConnectivityService 原生 per-UID 默认网络 | Hook 内部 per-app default request，把选中 UID 绑定到带 `TelephonyNetworkSpecifier` 的副卡网络 | DNS、callbacks、socket mark 全部走系统原生链路，最干净 | 深度依赖 `ConnectivityService` 内部方法、请求工厂与网络排序器；不同 Android 版本/ROM 差异大 | **增强方案**：M0 探测可行时用于替换/补强路由层 |

**首版决策**：采用 C；把 D 作为可选增强，等 M0 探测确认目标机型上 `ConnectivityService` 内部接口的可用性后再排期。两者的对外行为一致，都从同一份 UID 配置读取策略。

### 3.3 定向流量的边界

模块只能保证"这个 App 的 IP 包从哪张卡出去"。以下因素可能让流量不被计入定向包，文档和 UI 都要明示：

- App 访问了定向规则之外的目的地址（广告 SDK、统计、第三方图片/视频 CDN、外链）。
- 定向包限定了 APN/接入点，或要求特定 APN 才能免流（模块不改 APN；若副卡已有专用 APN，需要真机确认走的是哪个 APN）。
- IPv6 流量：如果副卡没有 IPv6，必须阻断选中 App 的 IPv6，避免回落到主卡泄漏。
- DNS 走主卡：不影响绝大多数按目的 IP/域名计费的定向规则，但个别运营商可能在意；因此 DNS 策略单列。
- DoT/DoH 等加密 DNS：无法被简单 DNS 重定向覆盖。
- 代理/VPN/热点共享：会改变实际出口，首版不保证。

---

## 4. 总体架构

```
                    ┌──────────────────────────────┐
                    │      管理 App（Compose）      │
                    │ 定向卡选择 / 应用列表 / 开关   │
                    │ 状态 / 诊断 / 配置导入导出     │
                    └───────┬───────────────┬──────┘
                            │ 写配置/快照     │ su（固定命令白名单）
                            ▼               ▼
┌─────────────────────────────────┐   ┌────────────────────────────────┐
│ system_server（LSPosed API 101） │   │  root 辅助进程（app_process）   │
│ SimDiversionModule              │   │ SecondarySimDaemon             │
│  - 读取 /data/system 规则快照    │   │  - requestNetwork(副卡 subId)  │
│  - Hook ConnectivityService     │   │  - 持有回调，维持副卡数据通道    │
│  - 把选中 UID 映射到副卡 Network │   │  - 断线重连、兼容属性、状态快照  │
│  - 写 hook 状态供 App 显示       │   │  - 通道变化时重放路由规则        │
└───────────────┬─────────────────┘   └───────────────┬────────────────┘
                │ 查询/校正                            │ 应用/清理
                ▼                                      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ 转发层：netd 按 UID 规则 / ip rule uidrange lookup <iface>            │
│         IPv6 防泄漏 / LAN 直连放行 / 可选 DNS 重定向                  │
└───────────────┬──────────────────────────────────┬───────────────────┘
                ▼                                  ▼
     主卡（通用流量，默认数据卡）          副卡（定向流量卡，非默认）
```

### 4.1 组件职责

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| 管理 App | `app` 模块，普通应用进程 | SIM/应用列表、配置、总开关、启动 daemon、调用 root 清理、诊断报告 |
| Xposed 入口 | `xposed/SimDiversionModule`（运行于 `system_server`） | 解析并 Hook `ConnectivityService`，按 UID 返回副卡 Network，维护激活状态 |
| 通道守护进程 | 同一 APK 的 `SecondarySimDaemon`，以 `app_process` 在 root 下运行 | 请求并维持副卡数据承载，检测接口名/netId，断线重连，写运行状态 |
| 路由应用器 | daemon 内（root）或 App 通过 su（视 ROM SELinux 策略） | 生成并执行固定格式的 `ip rule`/`ip -6 rule`（后续可切到 netd binder） |
| 配置存储 | App 私有 `config.json` + `/data/system/simdiversion/rules.json` | 用户配置与 system_server 可读的运行快照 |
| 开机脚本 | `/data/adb/service.d/01-simdiversion.sh` | 开机恢复、软件卸载后的自清理 |

### 4.2 数据流

1. 用户在 App 里选好定向卡（卡槽）和要分流的应用，打开总开关。
2. App 通过 su 写入运行快照，启动/更新 root 守护进程。
3. daemon 请求副卡网络；成功后拿到接口名（如 `rmnet_data1`），写状态文件并应用 UID 路由规则。
4. system_server 里的 Hook 读取同一份快照，对选中 UID 的 `ConnectivityManager` 查询返回副卡 Network。
5. 未选 App 不命中自定义 UID 规则，继续走系统默认数据卡（主卡）。
6. 网络切换/副卡重连/配置变化时，daemon 与 Hook 各自重新同步；关闭开关或卸载时清理。

---

## 5. 核心机制设计

### 5.1 SIM 识别与目标卡

- 使用 `SubscriptionManager.getActiveSubscriptionInfoList()` 获取活动 SIM（需要 `READ_PHONE_STATE`；敏感的号码/ICCID 字段不读）。
- 展示：卡槽、运营商名、显示名；用卡槽号作为持久标识。**不保存 ICCID、手机号**。
- 运行时解析：`getActiveSubscriptionInfoForSimSlotIndex(slotIndex)` 取当前 `subscriptionId`。如果用户换卡导致运营商/卡槽不匹配，UI 提示重新选择。
- 默认规则：系统默认数据卡之外的另一张活动 SIM 作为"定向卡"候选；单卡设备直接提示不支持。
- 换卡、开关飞行模式、系统切换默认数据卡后，重新校验目标 subId 与默认数据卡；如果目标卡变成默认数据卡，暂停自定义路由并提示（避免把"主卡"误路由）。

### 5.2 副卡数据通道

**目标**：在默认数据卡保持为主卡的前提下，让副卡也获得一个可用的 Internet 网络。

**做法**：一个以 root 身份运行的 `app_process` 守护进程。

启动方式（App 用 su 执行）：

```
CLASSPATH=<base.apk> app_process /system/bin \
  io.github.ling552.simdiversion.cellular.SecondarySimDaemon <mode> <subId>
```

其中 `mode` 首版支持 `request` / `compat`，`auto` 可后加。

守护进程流程：

1. `Looper.prepareMainLooper()`；通过 `ActivityThread.systemMain()` 和 `getSystemContext()` 拿到系统 Context。
2. 调用 `ConnectivityManager.requestNetwork()`：
   - `addTransportType(TRANSPORT_CELLULAR)`
   - `addCapability(NET_CAPABILITY_INTERNET)`
   - `setNetworkSpecifier(new TelephonyNetworkSpecifier.Builder().setSubscriptionId(targetSubId).build())`
   - 移除 `NET_CAPABILITY_NOT_RESTRICTED`（构造"受限请求"）。在非默认数据卡上发起普通不受限请求通常无法匹配；受限请求是实践中拉起副卡数据通道的关键，M0 真机确认。
3. `onAvailable(Network)`：从 `LinkProperties` 读取接口名、IPv4/IPv6、DNS；记录 netId。写状态文件并通过 LocalSocket 通知控制端。
4. 持有 `NetworkCallback` 不注销，副卡数据通道即保持；`onLost` / `onUnavailable` 时按退避重试，并重新检查目标 subId 和默认数据卡。
5. **兼容模式**：部分 MediaTek 机型可设置系统属性 `ril.multisim.dualdata_status=1` 打开双数据；只在 request 模式失败时尝试，保存原值，停止时恢复。其他厂商属性不写死，按需在版本适配中增加。
6. 退出：注销回调、恢复属性、删除状态文件；LocalSocket 控制通道校验对端 uid 必须为 0。

**约束与处理**：

- 若设备在请求副卡后仍无法在默认数据卡不变的情况下拿到可用网络，daemon 上报 `unsupported`，UI 明确提示"机型/ROM 不支持并行双数据"，不继续安装规则。
- Android 16 上已知 `requestNetwork` + `TelephonyNetworkSpecifier` 不再自动开启关闭状态的移动数据（AOSP issue 458206055）；如果 M0 在 Android 16 机型复现，则尝试：先确认该副卡"移动数据"开关已开且系统未修改默认数据卡，再考虑 telephony 内部接口或 compat 属性；两种都失败则该机型不支持。
- 请求需要 root 或 system 权限；普通 App 直接请求受限网络会被拒绝。
- 该方案参考了公开项目 MultiRoute 的"副卡通道"思路（仅思路参考，不复制其 GPL 代码）。

### 5.3 按 UID 路由

应用包名 → UID 的映射来自 App 配置阶段的 `PackageManager`；运行快照里只存 UID 数组，避免 system_server 高频查包名。首版只处理当前用户的主 UID；分身/工作资料 UID 后续版本支持。

#### 5.3.1 首版：root 策略路由

由 root daemon 执行（全部使用绝对路径 `/system/bin/ip` / `/system/bin/ip6tables` 等）：

- 预留优先级段 `14400–14599`，避开 netd 的 UID 规则段（约 15000+，以真机 `ip rule show` 为准）：
  - `14400`：LAN 直连放行（见下）
  - `14500`：UID → 副卡接口
  - `14501`：IPv6 防泄漏（unreachable）
- 对每个选中 UID：
  - IPv4：`ip rule add uidrange <uid>-<uid> lookup <副卡接口> pref 14500`
  - IPv6：`ip -6 rule add uidrange <uid>-<uid> lookup <副卡接口> pref 14500`
  - 如果副卡接口路由表中没有 IPv6 默认路由：追加 `ip -6 rule add unreachable uidrange <uid>-<uid> pref 14501`，让 App 立即回落到 IPv4，而不是漏到主卡的 IPv6。
- LAN 直连：在 `14400` 为选中 UID 添加私有网段（`192.168.0.0/16`、`10.0.0.0/8`、`172.16.0.0/12`、`169.254.0.0/16`）`lookup main` 的放行规则；IPv6 链路本地 `fe80::/10 lookup local`。Wi-Fi 下投屏/局域网访问不被副卡规则劫持。
- 重放规则前，先清理本模块优先级段内的旧规则；同一时刻只保留一套规则。
- 接口名与 UID 都做严格白名单校验（接口名 `[A-Za-z0-9_.-]+`，UID 为非负整数），所有 `exec` 使用参数数组，不拼接未校验字符串。
- 通道断开时：删除 `14500` 规则，改为对选中 UID 添加 `unreachable` 规则（fail-closed），防止流量漏回主卡扣通用流量；也可配置 fail-open（回主卡）。默认 fail-closed。
- 接口名变化（重连后可能从 `rmnet_data1` 变 `rmnet_data2`）：daemon 监听 `onAvailable`，重新生成并应用规则。

**为什么不用系统 `ConnectivityManager` 直接绑定？** `bindProcessToNetwork` 只对当前 App 进程生效，且需要逐个 App 注入；native 代码产生的流量与 App 自建 socket 无法保证。内核按 UID 规则对所有 socket 生效。

#### 5.3.2 增强：netd 原生按 UID 默认网络

如果在 M0 中确认以下路径在目标机型可用，则用它替换/补强 5.3.1 的转发部分：

- 在 system_server Hook 里通过 `ConnectivityService` 的 `mNetd`（`INetd`）调用 `networkAddUidRanges(netId2, uidRanges)`，把选中 UID 绑定到副卡 Network；断开时 `networkRemoveUidRanges`。
- netd 会同时生成 UID 路由规则、socket mark 和按 UID 的 DNS 服务器选择，DNS 问题自然解决。
- 更彻底的做法（M4 评估）：Hook `ConnectivityService` 里基于 `mobile_data_preferred_uids` 的 per-UID 默认网络请求构造，把选中 UID 的请求指定为带 `TelephonyNetworkSpecifier(subId2)` 的副卡网络，必要时对网络排序器做精确过滤。这样默认网络回调、`getActiveNetwork()`、DNS 全部原生一致。
- 风险：`NetworkRequestInfo`、`UidRangeParcel` 等均为隐藏类，Android 版本/ROM 差异大；必须在真机验证后才能启用，并保留 5.3.1 作为回退。

#### 5.3.3 DNS 策略

- 使用 netd 路径（5.3.2）时：netd 自动让选中 UID 的 DNS 走副卡网络的 DNS。
- 使用 `ip rule` 路径时：App 的 DNS 查询由 netd 代发，默认走主卡 DNS，但流量仍从副卡出。**首版接受此行为**并在文档说明。
- M4 可选：IPv4 DNS 重定向（`iptables -t nat` 按 UID 把 UDP/TCP 53 改到副卡 DNS，并配合 fwmark 保证回程从副卡出）。IPv6 DNS、DoT(853)、DoH 不保证；仅在真机确认有需要时开启。
- DNS 泄漏不会改变应用 TCP/UDP 数据出口；如果运营商定向规则依赖 DNS 结果，请优先使用 netd 路径。

### 5.4 system_server 视图校正（LSPosed）

**作用**：让选中 App 通过 `ConnectivityManager` 看到的默认网络与真实出口一致，避免 App 走错、绑定错网络或误判离线；同时给 UI 提供 Hook 激活状态。它不负责真实转发（真实转发由 5.3 完成）。

**Hook 目标**：`ConnectivityService`（类位置随版本变化，可能是 boot classloader，也可能是 Connectivity APEX classloader）。通过多种策略解析：

1. 默认 classloader 查找 `com.android.server.ConnectivityService` 及其 APEX 版本类名；
2. 从 `ServiceManager.getService("connectivity")` 的 Binder 实现类反查；
3. Hook `SystemServiceManager.startService()`，在 Connectivity 服务启动时用其 classloader 解析并安装。

**首版 Hook 方法**（具体签名按 Android 版本适配，按方法名 + 参数数量匹配）：

| 方法 | 行为 |
| --- | --- |
| `getDefaultNetworkForUid(int uid)` | 若模块启用、uid 在策略表中且副卡 Network 可用，返回副卡 Network；否则调用原方法 |
| `getActiveNetworkForUidInternal(int uid, ...)` | 同上 |
| `getMobileDataPreferredUids()` | 可选；仅在启用 netd/系统默认网络路径时需要，把选中 UID 并入集合 |

**实现要点**：

- 使用 LibXposed API 101 的 `hook(method).intercept(chain -> ...)`；必要时 `deoptimize` 防止 ART 内联绕过。
- 用 `volatile` 不可变快照保存 `uid -> 是否选中`、`targetSubId`、`secondaryNetwork`；Hook 热路径只做 Map 查找，不做文件 IO、不调 Binder、不取系统服务锁。
- 副卡 Network 的获取：从 ConnectivityService 的网络列表中按 `NetworkCapabilities` 的 `TelephonyNetworkSpecifier.getSubscriptionId()==targetSubId`（或 `TelephonyTransportInfo`）且含 `NET_CAPABILITY_INTERNET` 匹配；必要时用反射读取 `NetworkAgentInfo` 字段。
- 所有回调、反射、规则同步全部 `try/catch Throwable`，仅记录日志，绝不向 `system_server` 抛异常。
- 模块未启用、配置读取失败、副卡不在线时一律走原方法，保证"失败即回退系统默认"。
- Hook 安装后在 `/data/system/simdiversion/hook_status.json` 写状态（版本号、构建指纹、Hook 数量、时间），App 用它显示"模块已激活 / 仅加载未 Hook / 旧版本需重启"。
- **首版不做的**：不 Hook 其他 App、不改 `NetworkCapabilities` 的 metered/validated 字段、不碰 VPN。默认网络回调 (`registerDefaultNetworkCallback`) 在首版可能仍跟随系统默认网络；如果真机测试发现某些目标 App 因此不可用，则在 M4 升级到真正的 per-UID default request（见 5.3.2）。

### 5.5 配置存储与同步

**用户配置**（App 私有目录，`noBackupFilesDir/config.json`）：版本、总开关、定向卡卡槽、选中的应用包名、选项。由用户主动导出/导入。

**运行快照**（`/data/system/simdiversion/rules.json`，root 写入，权限 0644，原子替换）：

```json
{
  "version": 1,
  "enabled": true,
  "targetSlot": 1,
  "targetSubId": 2,
  "iface": "rmnet_data1",
  "netId": 105,
  "uids": [10123, 10124],
  "options": {
    "wifiBypass": true,
    "lanBypass": true,
    "failClosed": true
  }
}
```

- 快照不含 ICCID、手机号、账号信息；只有 UID、接口名和卡槽。
- system_server 侧按 `mtime`/大小缓存，TTL 1.5 秒；变化后下个 Hook 调用即生效，不依赖广播。
- 通道状态单独写 `/data/system/simdiversion/daemon.json`（pid、状态、接口、netId、DNS、错误原因、更新时间），App 通过 root 读取用于 UI 和诊断。
- 配置变化：App 写 `config.json` → 用 root 重新生成快照并重启/通知 daemon → daemon 重放规则 → UI 等待状态文件确认。system_server 在 1.5 秒内跟随。

### 5.6 启动、触发与自愈

- **App 首次启用**：
  1. 检查 root（`su -c id` 返回 uid=0）。
  2. 检查 LSPosed 激活状态（Hook 状态文件；未激活则引导去 LSPosed 勾选"系统框架"并重启）。
  3. 写配置与快照，安装开机脚本 `/data/adb/service.d/01-simdiversion.sh`。
  4. 启动 daemon；拿到副卡接口后应用规则；刷新 UI 状态。
- **开机**：开机脚本等待 `sys.boot_completed=1`；若 App 已被卸载则清理脚本和残留文件；若启用则启动 daemon（`setsid` 方式脱离会话）并恢复规则。system_server Hook 独立随 LSPosed 启动。
- **网络变化**：daemon 的 `NetworkCallback` 收到 `onAvailable/onLost` 后自动重连并重放规则；system_server Hook 的快照里接口/netId 更新后自动匹配新 Network。
- **默认数据卡变化**：daemon 检测到 `getDefaultDataSubscriptionId()` 等于目标副卡时，暂停规则并显示"目标卡已成为默认数据卡"；切回后恢复。
- **守护**：daemon 是独立 root 进程，App 不在前台也能工作。App 可选提供"前台守护服务"（低优先级通知）用于极端 ROM 杀进程时拉起；首版默认关闭，由开机脚本和 daemon 自愈为主。
- **LSPosed 重新启用/系统软重启**：Hook 重新注入即可读取快照恢复；不需要重新配置。

### 5.7 关闭、清理与卸载

- **关闭总开关**：停止 daemon（校验进程命令行与 pid 后发送停止命令），清理本模块优先级段的全部 ip rule，恢复 compat 属性，删除状态文件；Hook 见 `enabled=false` 即全部走原方法。
- **切换定向卡/改应用列表**：先清理旧规则再按新快照重放（make-before-break 可选）；不重启 daemon 的话只需切换 request 的 subId，或重启 daemon。
- **卸载**：开机脚本检测到 `pm path <包名>` 失败时删除自身和状态文件，并在下一次开机时清理规则（规则不持久化，重启即消失）。卸载后建议重启一次；文档会写明。
- **异常退出**：daemon 收到 SIGTERM 时通过 shutdown hook 清理规则与属性；进程被强杀时由开机脚本/下次启动清理陈旧规则。
- **测试要求**：连续开关 100 次、网络切换、拔卡插卡、卸载重装后，`ip rule show` 中不得残留 14400–14599 的自定义规则。

### 5.8 安全与隐私

- root 命令只使用固定可执行文件和参数数组；UID 为整数，接口名用严格正则校验；不执行配置里的任意字符串。
- LocalSocket 控制接口校验对端 `getPeerCredentials().getUid() == 0`。
- 运行快照不含个人敏感信息，权限 0644；配置只在本地，无遥测、无后台上传。
- 出口探测/测速类功能只在用户手动点击时发起请求。
- CI 签名密钥只存在 GitHub Secrets；日志不打印密钥；工作流结束删除临时 keystore。

---

## 6. 管理 App 界面

**技术**：Kotlin + Jetpack Compose（Material 3），单 Activity；不引入重型 DI/数据库，`SharedPreferences` + JSON 文件 + `StateFlow` 即可。

### 6.1 页面

1. **首页**
   - 状态卡片：模块激活（LSPosed API / Hook 状态 / 版本是否一致）、Root、双卡识别、副卡通道状态（在线 / 重连中 / 不支持 / 已暂停）。
   - "定向卡"选择：列出两张活动 SIM（卡槽、运营商、是否默认数据卡）；默认选中非默认数据卡；单卡提示不支持。
   - 总开关：仅在模块已激活 + Root 可用 + 双卡时可用。
   - 分流应用数量、当前接口名；进入应用列表。
2. **应用列表**
   - 搜索、筛选（已分流 / 全部 / 系统应用）；App 图标、名称、包名、UID。
   - 左滑/复选/长按多选批量设置"走定向卡"；显示"已选择"计数。
   - 系统应用默认折叠，展开后可选；模块自身不列出。
3. **诊断**
   - 设备/系统/Root/LSPosed 版本、SIM 列表、默认数据卡、活动数据卡。
   - 副卡通道详情：状态、subId、netId、接口、IPv4/IPv6、DNS、最近错误。
   - Hook 状态：类加载器路径、已 Hook 方法、版本指纹、最后同步时间。
   - 路由检查：`ip rule` 摘要（仅显示本模块相关优先级）、`ip route show table <iface>` 摘要；一键生成可复制的脱敏诊断报告。
   - 可选"出口验证"按钮：分别以选中 UID 和普通 UID 访问一个中立 IP 回显服务，显示出口卡/接口（仅在点击时联网，首版可后置）。
4. **设置**
   - Wi-Fi 下不干预（默认开）；Wi-Fi 下仍强制定向卡（互斥选项）。
   - 局域网直连放行（默认开）。
   - 失败策略：阻断（fail-closed，默认）/ 回落主卡。
   - 开机自动恢复（默认开）；前台守护服务（默认关）。
   - 导出/导入配置；清除所有规则；查看开源许可与免责声明。

### 6.2 权限

| 权限 | 用途 |
| --- | --- |
| `QUERY_ALL_PACKAGES` | 列出已安装应用，供用户勾选 |
| `READ_PHONE_STATE` | 读取活动 SIM 与订阅信息（仅用 subId/卡槽/运营商名） |
| `INTERNET` | 仅出口验证功能使用；模块主体不联网 |
| `POST_NOTIFICATIONS` | 可选前台守护服务的通知（Android 13+） |
| Root（su） | 由 Magisk/KernelSU/APatch 授权，启动 daemon 与执行固定命令 |

### 6.3 首次使用引导

1. 安装 APK → 打开，授予读取 SIM/应用列表权限。
2. 在 LSPosed 管理器中启用模块，作用域勾选 **系统框架（system）**，重启设备。
3. 回到 App：授权 root → 选择定向卡 → 勾选 App → 打开总开关 → 查看诊断"副卡通道在线"。
4. 说明文字：若运营商定向规则未命中，仍可能产生通用流量；模块不绕过计费。

---

## 7. 工程结构

```
simDiversion/
├─ .github/
│  └─ workflows/
│     ├─ ci.yml                 # push/PR：单测 + debug 构建
│     └─ release.yml            # tag/手动：签名 release + GitHub Release
├─ app/
│  ├─ build.gradle.kts
│  ├─ proguard-rules.pro
│  └─ src/
│     ├─ main/
│     │  ├─ AndroidManifest.xml
│     │  ├─ java/io/github/ling552/simdiversion/
│     │  │  ├─ MainActivity.kt
│     │  │  ├─ ui/              # 首页、应用列表、诊断、设置
│     │  │  ├─ data/            # ConfigStore、SnapshotStore、AppListRepository
│     │  │  ├─ cellular/        # SecondarySimDaemon、DaemonController、SimRepository
│     │  │  ├─ root/            # RootShell、RuleApplier
│     │  │  ├─ probe/           # 出口验证（可选）
│     │  │  └─ xposed/          # SimDiversionModule、ConnectivityHooks、RuleSnapshot
│     │  └─ resources/
│     │     └─ META-INF/xposed/
│     │        ├─ module.prop
│     │        ├─ java_init.list
│     │        └─ scope.list
│     └─ test/                  # JVM 单测：规则生成、配置、UID 决策
├─ docs/
│  └─ DEVELOPMENT.md            # 本文档
├─ gradle/ + gradlew*
├─ build.gradle.kts
├─ settings.gradle.kts
├─ gradle.properties
├─ .gitignore
└─ LICENSE
```

### 7.1 技术选型

| 项 | 选择 |
| --- | --- |
| 语言 | Kotlin（JVM target 17） |
| UI | Jetpack Compose + Material 3 |
| Xposed API | `io.github.libxposed:api:101.0.1`（`compileOnly`），`minApiVersion=101`、`targetApiVersion=101` |
| 模块作用域 | `system`（仅系统框架；`staticScope=false`，仍由用户在 LSPosed 中勾选） |
| 包名 | `io.github.ling552.simdiversion`（待确认） |
| 模块入口 | `io.github.ling552.simdiversion.xposed.SimDiversionModule` |
| compileSdk / targetSdk / minSdk | 36 / 36 / 30 |
| 构建 | AGP 8.x + Gradle 8.x Wrapper；JDK 17 toolchain（当前构建机 JDK 21 可用） |
| 混淆 | Release 开启 R8；保留 Xposed 入口、daemon 入口与反射目标（规则文件维护） |

### 7.2 模块元数据

`app/src/main/resources/META-INF/xposed/module.prop`：

```properties
minApiVersion=101
targetApiVersion=101
staticScope=false
```

`java_init.list`：

```
io.github.ling552.simdiversion.xposed.SimDiversionModule
```

`scope.list`：

```
system
```

应用 label 作为模块名，`android:description` 作为模块描述（现代 API 不再使用旧的 `xposedmodule` 元数据）。LSPosed 要求 **2.0.1+**（推荐当前 2.0.3 或更新）以完整支持 API 101。

### 7.3 关键类草案

| 类 | 说明 |
| --- | --- |
| `SimDiversionModule` | `XposedModule` 子类；加载配置、安装 Hook、写状态 |
| `ConnectivityHooks` | 多策略定位 `ConnectivityService`，安装/卸载 Hook，解析副卡 Network |
| `RuleSnapshot` | 解析 `rules.json`，缓存 UID 集合，线程安全的不可变快照 |
| `SecondarySimDaemon` | root `app_process` 入口：`main(String[] args)`；请求/保持副卡网络并维护规则 |
| `RuleApplier` | 生成并执行 ip/ip6tables 命令；清理、重放、校验、失败回滚 |
| `RootShell` | App 侧执行固定 su 命令的封装（超时、输出读取） |
| `SimRepository` / `AppListRepository` | SIM 与应用清单 |
| `ConfigStore` | 用户配置读写、导入导出 |

---

## 8. 构建、签名与 CI

### 8.1 本地构建

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

本地 Release 签名二选一：

- 在仓库根目录放 `keystore.properties`（已 `.gitignore`）：`storeFile`、`storePassword`、`keyAlias`、`keyPassword`；
- 或使用环境变量（CI 用）：`SIMDIV_STORE_FILE`、`SIMDIV_KEY_ALIAS`、`SIMDIV_STORE_PASSWORD`、`SIMDIV_KEY_PASSWORD`。

两者都没有时，Release 构建退回 debug 签名并输出警告，方便外部贡献者编译。

### 8.2 GitHub Actions

**ci.yml**（push / pull_request）：

- checkout → setup-java 17 → setup-android（platform 36、build-tools 36.0.0）→ Gradle cache → `testDebugUnitTest assembleDebug` → 上传 debug APK artifact（PR 可用，不发布）。
- 不依赖任何 Secrets，fork 也能通过。

**release.yml**（推送 `v*` 标签或手动 `workflow_dispatch`）：

1. 解码 keystore：

```yaml
- name: Decode keystore
  env:
    KEYSTORE_BASE64: ${{ secrets.KEYSTORE_BASE64 }}
  run: |
    mkdir -p "$RUNNER_TEMP/signing"
    printf '%s' "$KEYSTORE_BASE64" | base64 -d > "$RUNNER_TEMP/signing/release.keystore"
```

2. 签名构建（环境变量由 Secrets 注入，不写入仓库）：

| Secret | 构建变量 | 用途 |
| --- | --- | --- |
| `KEYSTORE_BASE64` | 解码到 `$RUNNER_TEMP/signing/release.keystore` | JKS 签名库 |
| `KEYSTORE_PASSWORD` | `SIMDIV_STORE_PASSWORD` | 签名库密码 |
| `KEY_ALIAS` | `SIMDIV_KEY_ALIAS` | 密钥别名 |
| `KEY_PASSWORD` | `SIMDIV_KEY_PASSWORD` | 密钥密码 |

3. `./gradlew :app:assembleRelease`；
4. `apksigner verify --print-certs` 校验签名；确认 APK 未打进 keystore、未包含调试号；
5. 上传 artifact，创建 GitHub Release：`simDiversion-v<version>.apk`（version 来自标签）；
6. 清理 `$RUNNER_TEMP/signing` 和 Gradle 临时文件。

注意：

- 当前 GitHub PAT 无权读取 Actions Secrets 列表（API 403），但仓库页面截图确认四个 Secret 已配置；工作流直接按上述名称引用即可。
- Release 工作流只在标签/手动触发时运行；`main` 分支的普通 push 不会消耗正式签名，也不会误发版。
- 发布前建议在 `main` 上先跑一次 `workflow_dispatch` 验证 Release 构建和签名证书指纹。

### 8.3 版本号

- `versionName`：`0.1.0` 起步，Git 标签 `v0.1.0`；可选按 `git describe` 自动生成。
- `versionCode`：单调递增整数，CI 标签构建可用 `10000 + 提交数` 或 `MAJOR*10000+MINOR*100+PATCH`；写入 `BuildConfig`，Hook 状态文件与 App 对比判断是否"system_server 仍在跑旧版本"。

---

## 9. 测试与验收

### 9.1 JVM 单元测试

- `RuleApplier`：UID → ip rule 命令生成；接口名校验；优先级清理；IPv6 规则；fail-closed 切换；空 UID 列表。
- `ConfigStore`/`RuleSnapshot`：JSON 序列化/反序列化、版本迁移、非法输入拒绝。
- `ConnectivityHooks` 的纯逻辑部分：UID 命中/不命中、副卡离线回退、禁用回退、过期快照回退。
- `SimRepository`：SIM 选择/换卡识别（可抽接口后用假数据）。
- `AppListRepository`：过滤自身、系统应用标记、排序。

### 9.2 M0 真机探测（先于功能开发）

目标：用最小探测 APK（或调试命令）回答"这台机器能不能做并行双数据"。

| 检查项 | 期望结果 |
| --- | --- |
| 两张卡均激活；记录默认数据卡 subId | 主卡为默认数据卡 |
| 记录启动前 `ip rule`/`ip route` 与接口 | 留有基线 |
| root daemon 发 `requestNetwork(TelephonyNetworkSpecifier(副卡))` | `onAvailable` 返回网络；默认数据卡仍为主卡 |
| 读 `LinkProperties`：接口名、IPv4/IPv6、DNS | 副卡接口有可用地址 |
| `ip route show table <副卡接口>` | 有 default 路由 |
| 用 `ip rule uidrange` 临时把测试 UID 指向副卡接口 | 测试 App 出口变化（可用 IP 回显/抓包验证） |
| 同时另一 App 访问网络 | 仍从主卡出，不中断 |
| 复测 Android 16 / 厂商 ROM 特性 | 记录是否需 compat 属性或无法支持 |
| 撤销临时规则、停止 daemon | `ip rule` 恢复基线，能力无残留 |

若第 3 或第 6 项失败，停止"并行双卡"承诺，只保留可行性报告与降级方案建议。

### 9.3 真机验收（v0.1.0）

1. 只勾选 App A；App A 的出口是副卡接口，App B（未勾选）仍是主卡接口；系统默认数据卡始终是主卡。
2. 关闭总开关后，所有流量回到主卡；`ip rule show` 无 14400–14599 自定义规则；daemon 进程退出；compat 属性恢复。
3. 重启后自动恢复；卸载后重启无残留脚本/规则/进程。
4. 切换 Wi-Fi/移动数据、飞行模式开关、副卡重连 10 次，规则自动跟随新接口名；失败期间选中 App 无流量泄漏到主卡（fail-closed）。
5. 连续 100 次开关总开关/修改应用列表，`system_server` 无崩溃、无 Watchdog、无明显掉帧卡顿（Hook 热路径无阻塞）。
6. Hook 未激活、LSPosed 作用域未勾选、Root 未授权时，App 明确显示原因，且不影响系统正常上网。
7. `dumpsys connectivity`、logcat（TAG `SimDiversion`）无密钥/敏感信息。

### 9.4 测试矩阵

- 首选：项目作者的真机（型号/ROM/Android 版本由 M0 提供）。
- 尽量覆盖：Android 12 / 13 / 14 / 15 / 16；AOSP 类 ROM 与一家国产 ROM；arm64。
- 已知不在 v0.1 保证范围：x86、Android 10 及以下、应用分身/工作资料、VPN 开启、热点共享。

---

## 10. 里程碑

| 阶段 | 内容 | 产出 | 进入下一阶段的条件 |
| --- | --- | --- | --- |
| M0 | 真机信息收集 + 副卡通道探针 | 探测 APK / 报告：是否支持并行双数据、接口、netId、Android 版本差异 | 并行双数据可建立；否则重定范围 |
| M1 | 工程骨架、libxposed API 101、CI（ci.yml + release.yml 签名） | 可安装的 debug APK + 首个签名 release 验证 | CI 能产出并校验签名 APK |
| M2 | `SecondarySimDaemon` 通道 + 状态文件 + 诊断页雏形 | 通道在线/断线/重连状态可见 | 副卡通道稳定，默认数据卡不变 |
| M3 | 应用列表、配置快照、`RuleApplier`、开机脚本、清理 | 可选 App 分流；开关/重启恢复 | 真机验收 1–4 通过 |
| M4 | `ConnectivityService` Hooks、Hook 状态、可选 netd 增强/DNS | 视图校正完成；必要时启用 netd 路径 | 验收 5–7 通过 |
| M5 | UI 打磨、免责说明、README、安装文档、首版 tag | v0.1.0 GitHub Release | 用户真机确认 |
| 后续 | 应用分身/工作资料、VPN 冲突处理、netd 原生 per-UID 默认网络、DNS 重定向、快速设置磁贴 | 迭代版本 | 按需 |

> 不设不切实际的工期承诺；每个里程碑结束交付可安装 APK 和验证结果。M0 需要项目作者提供设备信息并配合在真机上运行探测。

---

## 11. 风险与限制

| 风险 | 影响 | 应对 |
| --- | --- | --- |
| 设备不支持双卡并发数据（DSDA/双通） | 核心功能不成立 | M0 前置验证；不支持的机型明确告知，不强行发布 |
| Android 16 对 `requestNetwork` 的行为变化 / 厂商 RIL 差异 | 副卡通道拉不起来 | M0 真机验证；compat 属性、telephony 内部接口作为按机型适配；失败即报 unsupported |
| `ConnectivityService` 位于 APEX、方法签名变化 | Hook 失败或崩溃 | 多策略类解析、按方法名/参数适配、`try/catch Throwable`、deoptimize、功能降级回原方法 |
| `ip rule` 与 netd 原生 UID 规则/其他模块冲突 | 路由不生效或串流 | 固定优先级段并清理；真机 `ip rule show` 校验；netd 原生路径作为替代 |
| DNS 仍走主卡 | 个别定向规则不命中；DNS 泄漏 | 首版说明；netd 路径或 iptables DNS 重定向（M4） |
| IPv6 从主卡泄漏 | 消耗通用流量 | 副卡无 IPv6 默认路由时 `unreachable` 规则；诊断输出 IPv6 状态 |
| VPN/代理开启 | 选中 App 被 VPN 接管，规则被覆盖 | 首版检测到活跃 VPN 时提示并暂停分流；后续做 VPN UID 排除 |
| 运营商定向计费规则判定 | 部分流量仍扣通用 | README/首页显著说明；模块不承诺免流成功率 |
| 规则/daemon 残留 | 关闭后仍走副卡或耗电 | 清理路径覆盖关闭、异常退出、开机、卸载；验收必测 |
| `/data/adb` 或 `/data/system` SELinux 限制 | 配置读取/开机脚本失败 | 配置放 `/data/system/simdiversion`（0644）；开机脚本放 service.d；真机验证 |
| 充电/省电/墓碑冻结 | 应用被冻结但 daemon 独立运行不受影响 | daemon 独立 root 进程；可选前台守护服务 |
| 系统 OTA 或 LSPosed 版本升级 | Hook 失效 | App 显示版本/状态；在 README 写兼容范围 |

---

## 12. 待确认事项（需要项目作者提供）

1. **设备信息**：手机型号、ROM 名称与版本、Android 版本、LSPosed 版本（是否为 2.0.1+ / 2.0.3）。
2. **双卡情况**：两张卡运营商、卡槽分配、哪张是定向流量卡；定向流量类型（哪个 App/哪家运营商）；系统里是否有"双卡双通/双数据/智能切换上网卡"等选项。
3. **使用环境**：是否愿意给本模块授予 su 权限；平时是否开 VPN/代理；是否使用应用分身/工作资料；两张卡是否都开启 VoLTE/移动数据开关。
4. **命名**：应用名（"SIM 定向分流"？）和包名 `io.github.ling552.simdiversion` 是否确认；界面是否只要中文。
5. **Wi-Fi 行为**：Wi-Fi 连接时，选中的 App 是应该继续走 Wi-Fi（推荐默认），还是强制走定向卡？
6. **仓库流程**：是否直接把文档和后续代码推到 `main`；Release 是否用 `v*` 标签自动发布；仓库当前是 public。

---

## 13. 参考

- AOSP ConnectivityService（per-UID default network、`addPerAppDefaultNetworkRequests`）
  https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java
- AOSP INetd.aidl（`networkAddUidRanges` 等）
  https://android.googlesource.com/platform/packages/modules/Connectivity/+/android-15.0.0_r1/staticlibs/netd/binder/android/net/INetd.aidl
- AOSP netd RouteController（按 UID 路由规则）
  https://android.googlesource.com/platform/system/netd/+/refs/heads/main/server/RouteController.cpp
- LSPosed Wiki — Develop Xposed Modules Using Modern Xposed API
  https://github.com/LSPosed/LSPosed/wiki/Develop-Xposed-Modules-Using-Modern-Xposed-API
- libxposed API
  https://github.com/libxposed/api
- Android Developers — TelephonyNetworkSpecifier
  https://developer.android.com/reference/android/net/TelephonyNetworkSpecifier
- 公开先例项目 MultiRoute（GPL-3.0，仅用于了解同类问题的技术边界与双卡通道思路；本项目为 Apache-2.0，不复用其代码）
  https://github.com/Linoleic/MultiRoute
- Android 16 requestNetwork/TelephonyNetworkSpecifier 行为变更讨论
  https://issuetracker.google.com/issues/458206055

---

*文档结束。v0.1 为设计评审稿，M0 探测结果会在仓库中以"决策记录"形式回填到本文档。*


---

## 14. v0.2 实现记录（2026-12-30）

本节记录按 v0.1 落地的实际代码与差异；后续以实现记录为准。

### 14.1 已实现（代码位置）

| 模块 | 文件 |
| --- | --- |
| 常量/路径 | `Core.kt` |
| 配置/快照模型（org.json） | `data/Models.kt`、`data/ConfigStore.kt` |
| 应用/SIM 清单 | `data/AppListRepository.kt`、`sim/SimRepository.kt` |
| 规则脚本生成（纯 Kotlin，可单测） | `root/RuleScript.kt` |
| 开机脚本 | `root/BootScript.kt` |
| root 操作脚本 | `root/RootShell.kt`、`root/RootOps.kt`、`control/DaemonController.kt` |
| 副卡通道守护进程 | `cellular/SecondarySimDaemon.kt` |
| LSPosed 入口 / Hook / 状态发布 | `xposed/SimDiversionModule.kt`、`xposed/ConnectivityHooks.kt`、`xposed/SnapshotCache.kt`、`xposed/SystemServerEnv.kt` |
| UI / 状态机 | `ui/MainViewModel.kt`、`ui/Screens.kt`、`ui/StatusText.kt`、`MainActivity.kt` |
| 测试 | `RuleScriptTest`、`ModelsTest`、`StatusTextTest`（17 项） |
| CI | `.github/workflows/ci.yml`、`.github/workflows/release.yml` |

### 14.2 与 v0.1 的差异

- **路由优先级**：实际使用 `14420`（LAN 直连放行）与 `14520`（UID 路由 / 阻断），仍在 14400–14599 段内；避开 MultiRoute 使用的 14400/14500 便于共存。
- **compileSdk = 37**（Compose BOM 2026.09.00 / material3 1.4.0 的 AAR 元数据要求）；targetSdk 36、minSdk 30。
- **Hook 状态**发布到 `Settings.Global` 的 `simdiversion_hook_status`（不写 /data/system，避开 system_server 的权限/标签问题），App 无需 root 读取。
- **通道模式**：`auto` / `request` / `compat`。auto 先受限请求，超时或不可用后切 compat，并记住上次成功模式（`lastGoodMode`）。
- **请求变体**：同时提交 INTERNET 与 INTERNET+MMS 两个 `requestNetwork` 变体。
- **控制通道**：daemon 提供 `LocalServerSocket("simdiversion.daemon.<pid>")`，支持 PING / REARM / STOP，仅接受 uid 0 或本应用 uid。
- **自愈 tick**：daemon 每 2 秒重读 desired.json、校验默认数据卡 / Wi-Fi / VPN、按需重放规则；规则执行后用 `ip rule show` 校验 14420/14520 的条数与期望一致。
- **通道断开**：onLost 后注销旧回调并在 1 秒后同模式重发请求；连续失败（15 秒超时/不可用）按退避重试，≥4 次后状态置 `failed` 但仍每 30 秒重试。
- **Wi-Fi / VPN / 目标卡是默认数据卡 / 单卡**：暂停状态，移除全部规则并释放通道；规则快照 `active=false`，Hook 回退原方法。
- **R8 关闭**（`isMinifyEnabled=false`）：保住 Xposed 入口、app_process daemon 入口与反射路径，后续版本再评估。

### 14.3 待真机验证（M0 项）

1. 目标机型上 `requestNetwork(TelephonyNetworkSpecifier(副卡))` 是否能拉起副卡数据（受限请求 / compat 属性两种模式）。
2. `ConnectivityService` 类（`com.android.server.ConnectivityService` / `android.net.connectivity.com.android.server.ConnectivityService`）及 `getDefaultNetworkForUid` / `getActiveNetworkForUidInternal`、`mNetworkForNetId` 字段在目标 ROM 是否匹配（代码动态解析，失败回退原方法并如实显示状态）。
3. `ril.multisim.dualdata_status` 是否可写、目标 ROM 是否需要额外厂商属性。
4. `ip rule` 与 ROM netd 优先级是否冲突（诊断页可看本模块规则）。
5. 卸载清理、开机恢复、Wi-Fi / VPN / 飞行模式切换、双卡插拔。
6. Hook 返回副卡 Network 后，目标应用的 `getNetworkCapabilities` / `getLinkProperties` 行为是否符合预期（Android 11–17 逐版本确认）。

### 14.4 已完成的验证

- 本地（无真机、无 /dev/kvm）：`./gradlew :app:testDebugUnitTest :app:assembleDebug` 通过，17 项 JVM 单测通过，产出 `app-debug.apk`。
- GitHub Actions：`ci.yml`（单测 + debug APK）与 `release.yml`（Secrets 解码签名库 → assembleRelease → `apksigner verify --print-certs` → artifact / GitHub Release）。
- 真机行为、性能、Hook 兼容性尚未验证。
