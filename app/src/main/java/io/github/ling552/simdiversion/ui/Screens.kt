package io.github.ling552.simdiversion.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ling552.simdiversion.BuildConfig
import io.github.ling552.simdiversion.Core
import io.github.ling552.simdiversion.data.HookStatus
import io.github.ling552.simdiversion.sim.SimInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AppRoot(vm: MainViewModel, state: UiState, onRequestPhonePermission: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                val tabs = listOf("首页" to "◉", "应用" to "☰", "诊断" to "✚", "设置" to "⚙")
                tabs.forEachIndexed { index, item ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Text(item.second, fontSize = 18.sp) },
                        label = { Text(item.first) },
                    )
                }
            }
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            when (tab) {
                0 -> HomeScreen(vm, state, onOpenApps = { tab = 1 }, onRequestPhonePermission = onRequestPhonePermission)
                1 -> AppsScreen(vm, state)
                2 -> DiagScreen(vm, state)
                else -> SettingsScreen(vm, state)
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                content()
            },
        )
    }
}

@Composable
private fun KeyValue(key: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            key,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(110.dp),
        )
        Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun SimRow(sim: SimInfo, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f)) {
            Text(
                buildString {
                    append("卡槽 ${sim.slotIndex + 1}")
                    if (sim.carrier.isNotEmpty()) append(" · ${sim.carrier}")
                },
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                buildString {
                    if (sim.displayName.isNotEmpty()) append(sim.displayName)
                    if (sim.isDefaultData) {
                        if (isNotEmpty()) append(" · ")
                        append("系统默认数据卡")
                    }
                    if (isNotEmpty()) append(" · ")
                    append("subId ${sim.subId}")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun HomeScreen(
    vm: MainViewModel,
    state: UiState,
    onOpenApps: () -> Unit,
    onRequestPhonePermission: () -> Unit,
) {
    val cfg = state.config
    val daemon = state.daemon
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "SIM 定向分流",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { vm.refresh() }) { Text("刷新") }
        }

        Section("总开关") {
            ToggleRow(
                title = if (cfg.enabled) "分流已启用" else "分流已关闭",
                subtitle = when {
                    state.rootOk == false -> "未获取 Root 权限：请授予 su 权限"
                    state.rootOk == null -> "正在检查 Root…"
                    state.sims.size < 2 && !cfg.enabled -> "需要两张活动 SIM 卡"
                    else -> "开启后：所选应用走定向卡，其余应用继续走默认数据卡"
                },
                checked = cfg.enabled,
                enabled = state.rootOk == true && !state.busy,
                onChange = { vm.setEnabled(it) },
            )
            val shownState = if (cfg.enabled) daemon?.state else "disabled"
            Text(
                "副卡通道：" + StatusText.daemon(shownState),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (cfg.enabled && daemon != null) {
                if (daemon.message.isNotEmpty()) {
                    Text(
                        daemon.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (daemon.iface.isNotEmpty()) {
                    Text(
                        "接口 ${daemon.iface} · netId ${daemon.netId} · 模式 ${StatusText.mode(daemon.effectiveMode)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (cfg.enabled && !state.daemonAlive) {
                Text(
                    "守护进程未运行，正在尝试自愈…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        Section("定向卡（走定向流量的那张卡）") {
            if (state.sims.isEmpty()) {
                Text(
                    if (state.hasPhonePermission) "没有读取到活动 SIM 卡" else "需要「读取电话状态」权限才能读取 SIM 卡",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (!state.hasPhonePermission) {
                    Button(onClick = onRequestPhonePermission) { Text("授予权限") }
                }
            } else {
                state.sims.forEach { sim ->
                    val selected = cfg.targetSlot == sim.slotIndex || cfg.targetSubId == sim.subId
                    SimRow(sim = sim, selected = selected, onClick = { vm.selectTarget(sim) })
                }
                if (state.sims.size < 2) {
                    Text(
                        "只检测到一张 SIM 卡：该机型/当前卡槽配置无法使用副卡分流。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        Section("LSPosed 模块") {
            val hook = state.hook
            val active = StatusText.hookActive(hook, BuildConfig.VERSION_CODE)
            Text(
                StatusText.hook(hook, BuildConfig.VERSION_CODE),
                style = MaterialTheme.typography.bodyMedium,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            if (hook != null && hook.hooks > 0) {
                Text(
                    "Hook ${hook.hooks} 个 · ${hook.className.ifEmpty { "ConnectivityService" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "模块版本 ${hook.versionName} (${hook.versionCode})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Section("分流应用") {
            Text("已选 ${cfg.packages.size} 个应用", style = MaterialTheme.typography.bodyLarge)
            Text(
                "这些应用的移动数据走定向卡；其他应用继续走系统默认数据卡。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onOpenApps) { Text("管理应用") }
        }

        Text(
            "说明：模块只决定应用的流量从哪张卡出去；是否计入定向流量由运营商规则决定，广告、统计、第三方 CDN 等非定向地址仍可能消耗通用流量。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun AppsScreen(vm: MainViewModel, state: UiState) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedOnly by rememberSaveable { mutableStateOf(false) }
    var showSystem by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "应用列表",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text("已选 ${state.config.packages.size}", style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("搜索应用名或包名") },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = selectedOnly, onCheckedChange = { selectedOnly = it })
            Text("仅显示已选", modifier = Modifier.clickable { selectedOnly = !selectedOnly })
            Spacer(Modifier.width(10.dp))
            Checkbox(checked = showSystem, onCheckedChange = { showSystem = it })
            Text("显示系统应用", modifier = Modifier.clickable { showSystem = !showSystem })
        }
        val filtered = remember(state.apps, state.config.packages, query, selectedOnly, showSystem) {
            val q = query.trim().lowercase()
            state.apps.filter { app ->
                (!selectedOnly || app.packageName in state.config.packages) &&
                    (showSystem || !app.isSystem) &&
                    (q.isEmpty() || app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q))
            }
        }
        if (state.apps.isEmpty()) {
            Text("正在加载应用列表…", style = MaterialTheme.typography.bodyMedium)
        } else if (filtered.isEmpty()) {
            Text("没有匹配的应用", style = MaterialTheme.typography.bodyMedium)
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(filtered, key = { it.packageName }) { app ->
                val checked = app.packageName in state.config.packages
                Row(
                    Modifier.fillMaxWidth().clickable { vm.togglePackage(app.packageName) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Column(Modifier.weight(1f)) {
                        Text(
                            app.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            app.packageName + " · uid " + app.uid + (if (app.isSystem) " · 系统" else ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

private fun formatTime(ms: Long?): String {
    if (ms == null || ms <= 0L) return "—"
    return SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ms))
}

private fun ourRuleLines(output: String?): List<String> {
    if (output.isNullOrBlank()) return emptyList()
    val p1 = "${Core.PREF_LAN}:"
    val p2 = "${Core.PREF_UID}:"
    return output.lineSequence().map { it.trim() }.filter { it.startsWith(p1) || it.startsWith(p2) }.toList()
}

private fun buildReport(state: UiState): String {
    val sb = StringBuilder()
    val d = state.daemon
    val h = state.hook
    sb.appendLine("simDiversion 诊断报告")
    sb.appendLine("app: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    sb.appendLine("config: enabled=${state.config.enabled} targetSlot=${state.config.targetSlot} targetSubId=${state.config.targetSubId} packages=${state.config.packages.size} mode=${state.config.mode} wifiBypass=${state.config.wifiBypass} lanBypass=${state.config.lanBypass} failClosed=${state.config.failClosed}")
    sb.appendLine("root: ${state.rootOk}")
    sb.appendLine("hook: stage=${h?.stage} hooks=${h?.hooks} methods=${h?.methods} class=${h?.className} loader=${h?.classLoader} version=${h?.versionCode} updated=${h?.updatedAt}")
    sb.appendLine("daemon: state=${d?.state} message=${d?.message} iface=${d?.iface} netId=${d?.netId} targetSub=${d?.targetSubId} defaultDataSub=${d?.defaultDataSubId} mode=${d?.mode}/${d?.effectiveMode} attempts=${d?.attempts} rulesApplied=${d?.rulesApplied} ipv6Default=${d?.ipv6DefaultRoute} lastError=${d?.lastError}")
    sb.appendLine("daemon.ip: ipv4=${d?.ipv4} ipv6=${d?.ipv6} dns=${d?.dns}")
    sb.appendLine("rules: active=${state.rules?.active} iface=${state.rules?.iface} uids=${state.rules?.uids?.size}")
    val diag = state.diagnostics
    if (diag != null) {
        diag.forEach { (k, v) -> sb.appendLine("[$k]\n$v") }
    }
    return sb.toString()
}

private fun copyToClipboard(ctx: Context, text: String) {
    try {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("simDiversion", text))
        Toast.makeText(ctx, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
    } catch (t: Throwable) {
        Toast.makeText(ctx, "复制失败: ${t.message}", Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun DiagScreen(vm: MainViewModel, state: UiState) {
    val ctx = LocalContext.current
    val daemon = state.daemon
    val hook: HookStatus? = state.hook
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "诊断",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { vm.runDiagnostics() }) { Text("重新诊断") }
        }

        Section("LSPosed / Hook") {
            KeyValue("阶段", hook?.stage?.ifEmpty { "—" } ?: "—")
            KeyValue("Hook 数", (hook?.hooks ?: 0).toString())
            KeyValue("方法", hook?.methods?.joinToString("、")?.ifEmpty { "—" } ?: "—")
            KeyValue("类名", hook?.className?.ifEmpty { "—" } ?: "—")
            KeyValue("类加载器", hook?.classLoader?.ifEmpty { "—" } ?: "—")
            KeyValue("版本", hook?.let { "${it.versionName} (${it.versionCode})" } ?: "—")
            KeyValue("更新时间", formatTime(hook?.updatedAt))
        }

        Section("副卡通道") {
            KeyValue("状态", StatusText.daemon(daemon?.state))
            KeyValue("说明", daemon?.message?.ifEmpty { "—" } ?: "—")
            KeyValue("目标 subId", daemon?.targetSubId?.toString() ?: "—")
            KeyValue("默认数据 subId", daemon?.defaultDataSubId?.toString() ?: "—")
            KeyValue("接口", daemon?.iface?.ifEmpty { "—" } ?: "—")
            KeyValue("netId", daemon?.netId?.toString() ?: "—")
            KeyValue("IPv4", daemon?.ipv4?.joinToString(", ")?.ifEmpty { "—" } ?: "—")
            KeyValue("IPv6", daemon?.ipv6?.joinToString(", ")?.ifEmpty { "—" } ?: "—")
            KeyValue("DNS", daemon?.dns?.joinToString(", ")?.ifEmpty { "—" } ?: "—")
            KeyValue("IPv6 默认路由", if (daemon?.ipv6DefaultRoute == true) "有" else "无")
            KeyValue("模式", "${StatusText.mode(daemon?.mode)} / 实际 ${StatusText.mode(daemon?.effectiveMode)}")
            KeyValue("尝试次数", daemon?.attempts?.toString() ?: "—")
            KeyValue("最近错误", daemon?.lastError?.ifEmpty { "—" } ?: "—")
            KeyValue("更新时间", formatTime(daemon?.updatedAt))
        }

        Section("生效快照 rules.json") {
            val r = state.rules
            KeyValue("active", r?.active?.toString() ?: "—")
            KeyValue("接口", r?.iface ?: "—")
            KeyValue("netId", r?.netId?.toString() ?: "—")
            KeyValue("UID 数", r?.uids?.size?.toString() ?: "0")
            KeyValue("更新时间", formatTime(r?.updatedAt))
        }

        val diag = state.diagnostics
        if (diag == null) {
            Text(
                "点击「重新诊断」读取设备信息、ip rule 与路由表。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Section("设备") {
                val dev = diag["DEVICE"].orEmpty()
                dev.lineSequence().forEach { line ->
                    if (line.contains('=')) KeyValue(line.substringBefore('='), line.substringAfter('='))
                }
                KeyValue("root", diag["ROOT"]?.lineSequence()?.firstOrNull() ?: "—")
                val prop = diag["PROPS"].orEmpty().lineSequence()
                    .firstOrNull { it.startsWith("dualdata_status=") }?.substringAfter('=') ?: ""
                KeyValue("dualdata_status", prop.ifEmpty { "(空)" })
            }
            Section("本模块 ip rule") {
                val lines = ourRuleLines(diag["IPRULE4"]) + ourRuleLines(diag["IPRULE6"])
                if (lines.isEmpty()) {
                    Text("无（分流未生效）", style = MaterialTheme.typography.bodySmall)
                } else {
                    lines.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                }
            }
            if (diag.containsKey("ROUTETABLE4") || diag.containsKey("ROUTETABLE6")) {
                Section("副卡接口路由表 ${daemon?.iface ?: ""}") {
                    Text(
                        "IPv4:\n" + diag["ROUTETABLE4"].orEmpty().ifEmpty { "(空)" },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                    Text(
                        "IPv6:\n" + diag["ROUTETABLE6"].orEmpty().ifEmpty { "(空)" },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                }
            }
        }

        Button(onClick = { copyToClipboard(ctx, buildReport(state)) }) { Text("复制诊断报告") }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun SettingsScreen(vm: MainViewModel, state: UiState) {
    val cfg = state.config
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("设置", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)

        Section("分流行为") {
            ToggleRow(
                title = "Wi-Fi 连接时暂停分流",
                subtitle = "默认开启：连上 Wi-Fi 后所有应用直接走 Wi-Fi，不干预",
                checked = cfg.wifiBypass,
                onChange = { vm.setWifiBypass(it) },
            )
            ToggleRow(
                title = "放行局域网直连",
                subtitle = "让所选应用仍可访问 192.168.x.x / 10.x 等局域网地址",
                checked = cfg.lanBypass,
                onChange = { vm.setLanBypass(it) },
            )
            ToggleRow(
                title = "失败时阻断所选应用",
                subtitle = "副卡通道不可用时阻断其流量防止漏回主卡；关闭则回落到主卡",
                checked = cfg.failClosed,
                onChange = { vm.setFailClosed(it) },
            )
        }

        Section("副卡通道模式") {
            val modes = listOf(
                "auto" to "自动（先受限请求，失败后尝试兼容模式）",
                "request" to "受限请求（标准 Android，优先尝试）",
                "compat" to "兼容模式（设置 MTK 双数据系统属性）",
            )
            modes.forEach { (value, label) ->
                Row(
                    Modifier.fillMaxWidth().clickable { vm.setMode(value) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = cfg.mode == value, onClick = { vm.setMode(value) })
                    Text(label, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        Section("维护") {
            Button(onClick = { vm.stopAndCleanup() }, enabled = !state.busy) {
                Text("停止守护进程并清理规则")
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = { vm.clearRules() }, enabled = !state.busy) {
                Text("清除分流规则（清空应用并关闭）")
            }
        }

        Section("关于") {
            KeyValue("版本", "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            Text(
                "免责声明：本模块只负责选择应用的出口 SIM，不改变 APN、不修改运营商计费规则，也不保证定向流量一定命中；广告、统计、第三方 CDN 等仍可能消耗通用流量。请自行确认运营商规则。",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "需要 Root（Magisk / KernelSU / APatch）+ LSPosed（libxposed API 101，作用域：系统框架）。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}
