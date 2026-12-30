package io.github.ling552.simdiversion.cellular

import android.content.Context
import android.net.ConnectivityManager
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TelephonyNetworkSpecifier
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.util.Log
import io.github.ling552.simdiversion.BuildConfig
import io.github.ling552.simdiversion.Core
import io.github.ling552.simdiversion.data.DaemonStatus
import io.github.ling552.simdiversion.data.DesiredConfig
import io.github.ling552.simdiversion.data.RuleSnapshot
import io.github.ling552.simdiversion.root.RuleKind
import io.github.ling552.simdiversion.root.RuleScript
import java.io.File
import kotlin.system.exitProcess

/**
 * Root daemon (started with `app_process`) that brings up a data connection on the
 * non-default SIM and steers the selected UIDs to it with kernel policy routing.
 *
 * All mutable state is confined to the main looper: ConnectivityManager callbacks are
 * re-posted onto it, so no locks are needed.
 */
class SecondarySimDaemon private constructor(
    private val context: Context,
    private val cm: ConnectivityManager,
) {
    companion object {
        private const val TICK_MS = 2_000L
        private const val REQUEST_TIMEOUT_MS = 15_000L
        private const val V6_CHECK_INTERVAL_MS = 15_000L
        private const val STATUS_HEARTBEAT_MS = 10_000L
        private const val MAX_ATTEMPTS = 4

        @JvmStatic
        fun main(args: Array<String>) {
            try {
                Looper.prepareMainLooper()
                initTelephony()
                val ctx = systemContext()
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                    ?: throw IllegalStateException("ConnectivityManager unavailable")
                val daemon = SecondarySimDaemon(ctx, cm)
                daemon.start()
                Looper.loop()
                exitProcess(0)
            } catch (t: Throwable) {
                Log.e(Core.TAG, "daemon fatal", t)
                exitProcess(1)
            }
        }

        private fun initTelephony() {
            try {
                val initializer = Class.forName("android.telephony.TelephonyFrameworkInitializer")
                if (initializer.getMethod("getTelephonyServiceManager").invoke(null) == null) {
                    val manager = Class.forName("android.os.TelephonyServiceManager")
                    initializer.getMethod("setTelephonyServiceManager", manager)
                        .invoke(null, manager.getConstructor().newInstance())
                }
            } catch (t: Throwable) {
                Log.w(Core.TAG, "telephony initializer skipped: ${t.message}")
            }
        }

        private fun systemContext(): Context {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("systemMain").invoke(null)
            return at.getMethod("getSystemContext").invoke(thread) as Context
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val startedAt = System.currentTimeMillis()

    /** Set once shutdown started; all loops stop. */
    private var stopped = false

    private val tickRunnable = Runnable { tick() }

    // ---- desired config ----
    private var desired: DesiredConfig? = null
    private var desiredStamp: Pair<Long, Long>? = null

    // ---- channel ----
    private var effectiveMode = "request"
    private var lastGoodMode = ""
    private var channelSub = -1
    private var attempts = 0
    private var requestStartedAt = 0L
    private var nextAttemptAt = 0L
    private var requestGeneration = 0
    private val callbacks = ArrayList<ConnectivityManager.NetworkCallback>()
    private val available = LinkedHashSet<Network>()
    private var everOnline = false
    private var compatApplied = false
    private var originalCompatValue = ""

    // ---- routing ----
    private var appliedKey: String? = null
    private var rulesApplied = false
    private var appliedKind = RuleKind.NONE
    private var ipv6DefaultRoute = false
    private var ipv6CheckedIface = ""
    private var ipv6CheckedAt = 0L

    // ---- status ----
    private var state = "starting"
    private var stateMessage = ""
    private var targetSlot = -1
    private var targetSub = -1
    private var defaultSub = -1
    private var iface = ""
    private var netId = -1
    private var ipv4: List<String> = emptyList()
    private var ipv6: List<String> = emptyList()
    private var dns: List<String> = emptyList()
    private var wifiConnected = false
    private var vpnActive = false
    private var lastError = ""
    private var lastStatusBody: String? = null
    private var lastStatusWriteAt = 0L
    private var lastRuleBody: String? = null

    private var appUid = -1

    fun start() {
        try {
            File(Core.PID_PATH).writeText(Process.myPid().toString())
        } catch (t: Throwable) {
            Log.w(Core.TAG, "cannot write pid file: ${t.message}")
        }
        appUid = try {
            context.packageManager.getApplicationInfo(Core.PKG, 0).uid
        } catch (t: Throwable) {
            -1
        }
        startControlSocket()
        Runtime.getRuntime().addShutdownHook(Thread {
            // Best-effort cleanup when the JVM is asked to terminate.
            runCatching { exec("/system/bin/sh", "-c", RuleScript.cleanupScript(), timeoutMs = 3000) }
            runCatching { restoreCompatProperty() }
        })
        Log.i(Core.TAG, "daemon started pid=${Process.myPid()} appUid=$appUid")
        handler.post(tickRunnable)
    }

    // ------------------------------------------------------------------ tick

    private fun tick() {
        if (stopped) return
        try {
            reloadDesiredIfChanged()
            val d = desired
            if (d == null || !d.enabled) {
                shutdown("disabled", "总开关已关闭")
                return
            }
            val subs = activeSubs()
            defaultSub = defaultDataSubId()
            val resolved = resolveTarget(d, subs, defaultSub)
            targetSlot = d.targetSlot
            targetSub = resolved ?: -1

            val activeCaps = cm.activeNetwork?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
            vpnActive = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            wifiConnected = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true

            if (resolved == null) {
                dropChannel()
                applyRouting(RuleKind.NONE, null, d)
                setState(
                    if (subs.size < 2) "paused_single_sim" else "no_target",
                    if (subs.size < 2) "未检测到两张活动 SIM 卡" else "未找到所选的定向卡",
                )
                publishAndReschedule()
                return
            }
            if (resolved == defaultSub) {
                dropChannel()
                applyRouting(RuleKind.NONE, null, d)
                setState("paused_target_is_default", "定向卡当前是系统默认数据卡，暂不分流")
                publishAndReschedule()
                return
            }
            if (vpnActive) {
                dropChannel()
                applyRouting(RuleKind.NONE, null, d)
                setState("paused_vpn", "检测到 VPN 已开启，分流已暂停")
                publishAndReschedule()
                return
            }
            if (wifiConnected && d.wifiBypass) {
                dropChannel()
                applyRouting(RuleKind.NONE, null, d)
                setState("paused_wifi", "Wi-Fi 已连接，暂不分流")
                publishAndReschedule()
                return
            }

            if (channelSub != resolved) {
                if (channelSub != -1) dropChannel()
                channelSub = resolved
                attempts = 0
                nextAttemptAt = 0L
                effectiveMode = when {
                    d.mode == "compat" -> "compat"
                    d.mode == "request" -> "request"
                    lastGoodMode.isNotEmpty() -> lastGoodMode
                    else -> effectiveMode
                }
            }

            val online = pickOnlineNetwork()
            if (online != null) {
                val lp = runCatching { cm.getLinkProperties(online) }.getOrNull()
                val ifc = lp?.interfaceName ?: ""
                if (lp != null && Core.IFACE_REGEX.matches(ifc)) {
                    attempts = 0
                    everOnline = true
                    lastGoodMode = effectiveMode
                    iface = ifc
                    netId = netIdOf(online)
                    ipv4 = lp.linkAddresses.filter { !it.address.hostAddress.orEmpty().contains(':') }
                        .mapNotNull { a -> a.address?.hostAddress?.let { "$it/${a.prefixLength}" } }
                    ipv6 = lp.linkAddresses.filter { it.address.hostAddress.orEmpty().contains(':') }
                        .mapNotNull { a -> a.address?.hostAddress?.let { "$it/${a.prefixLength}" } }
                    dns = lp.dnsServers.mapNotNull { it.hostAddress }
                    refreshIpv6DefaultRoute(ifc)
                    val ok = applyRouting(RuleKind.ACTIVE, ifc, d)
                    setState(
                        if (ok) "online" else "error",
                        if (ok) {
                            if (ipv6DefaultRoute) "副卡通道在线" else "副卡通道在线（副卡无 IPv6，已阻断所选应用的 IPv6）"
                        } else {
                            lastError
                        },
                    )
                } else {
                    lastError = "副卡网络缺少可用接口"
                    setState("requesting", lastError)
                    ensureRequest(d, resolved)
                }
            } else {
                iface = ""
                netId = -1
                ipv4 = emptyList()
                ipv6 = emptyList()
                dns = emptyList()
                ensureRequest(d, resolved)
                val kind = if (d.failClosed) RuleKind.BLOCK else RuleKind.NONE
                applyRouting(kind, null, d)
                setState(
                    when {
                        attempts >= MAX_ATTEMPTS -> "failed"
                        everOnline -> "offline"
                        else -> "requesting"
                    },
                    when {
                        attempts >= MAX_ATTEMPTS ->
                            "无法在副卡建立并发数据通道（已尝试 $attempts 次）；机型或 ROM 可能不支持双卡并发数据"
                        everOnline -> "副卡通道断开，正在重连"
                        else -> "正在请求副卡数据通道…"
                    },
                )
            }
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            state = "error"
            stateMessage = "内部错误: $lastError"
            Log.w(Core.TAG, "tick error", t)
        }
        publishAndReschedule()
    }

    private fun publishAndReschedule() {
        try {
            publishStatus()
            publishRuleSnapshot()
        } catch (t: Throwable) {
            Log.w(Core.TAG, "publish failed: ${t.message}")
        }
        if (!stopped) {
            handler.removeCallbacks(tickRunnable)
            handler.postDelayed(tickRunnable, TICK_MS)
        }
    }

    private fun setState(newState: String, message: String) {
        state = newState
        stateMessage = message
    }

    private fun reloadDesiredIfChanged() {
        val f = File(Core.DESIRED_PATH)
        if (!f.exists()) {
            desiredStamp = null
            desired = null
            return
        }
        val stamp = f.lastModified() to f.length()
        if (desiredStamp == stamp && desired != null) return
        val parsed = DesiredConfig.fromJson(runCatching { f.readText() }.getOrNull())
        desiredStamp = stamp
        desired = parsed
    }

    // ------------------------------------------------------------------ channel

    private fun activeSubs(): List<SubscriptionInfo> {
        return try {
            context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList ?: emptyList()
        } catch (t: Throwable) {
            Log.w(Core.TAG, "activeSubscriptionInfoList failed: ${t.message}")
            emptyList()
        }
    }

    private fun defaultDataSubId(): Int = try {
        SubscriptionManager.getDefaultDataSubscriptionId()
    } catch (t: Throwable) {
        -1
    }

    private fun resolveTarget(d: DesiredConfig, subs: List<SubscriptionInfo>, def: Int): Int? {
        if (d.targetSubId > 0 && subs.any { it.subscriptionId == d.targetSubId }) return d.targetSubId
        if (d.targetSlot >= 0) subs.firstOrNull { it.simSlotIndex == d.targetSlot }?.let { return it.subscriptionId }
        if (d.targetSubId <= 0 && d.targetSlot < 0) {
            subs.firstOrNull { it.subscriptionId != def }?.let { return it.subscriptionId }
        }
        return null
    }

    private fun ensureRequest(d: DesiredConfig, subId: Int) {
        val now = SystemClock.elapsedRealtime()
        if (callbacks.isNotEmpty()) {
            if (now - requestStartedAt > REQUEST_TIMEOUT_MS) onRequestTimeout(d)
            return
        }
        if (now < nextAttemptAt) return
        startRequest(d, subId)
    }

    private fun startRequest(d: DesiredConfig, subId: Int) {
        releaseCallbacks()
        val want = when (d.mode) {
            "compat" -> "compat"
            "request" -> "request"
            else -> if (effectiveMode == "compat") "compat" else "request"
        }
        if (want == "compat") enableCompatProperty() else restoreCompatProperty()
        effectiveMode = want
        channelSub = subId
        requestStartedAt = SystemClock.elapsedRealtime()
        val restricted = want == "request"
        val generation = ++requestGeneration
        var registered = 0
        for (mms in booleanArrayOf(false, true)) {
            try {
                val builder = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                if (mms) builder.addCapability(NetworkCapabilities.NET_CAPABILITY_MMS)
                builder.setNetworkSpecifier(
                    TelephonyNetworkSpecifier.Builder().setSubscriptionId(subId).build()
                )
                if (restricted) builder.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        handler.post { if (!stopped && generation == requestGeneration) onNetAvailable(network) }
                    }

                    override fun onLost(network: Network) {
                        handler.post { if (!stopped && generation == requestGeneration) onNetLost(network) }
                    }

                    override fun onUnavailable() {
                        handler.post { if (!stopped && generation == requestGeneration) onRequestUnavailable(d) }
                    }
                }
                cm.requestNetwork(builder.build(), cb)
                callbacks.add(cb)
                registered++
            } catch (t: Throwable) {
                lastError = "requestNetwork($mms): ${t.message}"
                Log.w(Core.TAG, lastError, t)
            }
        }
        if (registered == 0) {
            attempts++
            nextAttemptAt = SystemClock.elapsedRealtime() + backoffMs(attempts)
            releaseCallbacks()
        }
        Log.i(Core.TAG, "request sub=$subId mode=$effectiveMode restricted=$restricted registered=$registered attempt=$attempts")
    }

    private fun onNetAvailable(network: Network) {
        available.add(network)
        attempts = 0
        nextAttemptAt = 0L
        Log.i(Core.TAG, "network available: $network")
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
    }

    private fun onNetLost(network: Network) {
        Log.i(Core.TAG, "network lost: $network")
        available.remove(network)
        if (available.isEmpty()) {
            // Drop the callbacks so the next tick starts a fresh request in the same mode.
            releaseCallbacks()
            nextAttemptAt = SystemClock.elapsedRealtime() + 1_000L
            handler.removeCallbacks(tickRunnable)
            handler.post(tickRunnable)
        }
    }

    private fun onRequestUnavailable(d: DesiredConfig) {
        Log.w(Core.TAG, "request unavailable (sub=$channelSub mode=$effectiveMode)")
        attempts++
        lastError = "系统拒绝了副卡网络请求"
        releaseCallbacks()
        if (d.mode == "auto") {
            effectiveMode = if (effectiveMode == "compat") "request" else "compat"
        }
        nextAttemptAt = SystemClock.elapsedRealtime() + backoffMs(attempts)
    }

    private fun onRequestTimeout(d: DesiredConfig) {
        Log.w(Core.TAG, "request timeout (sub=$channelSub mode=$effectiveMode attempt=$attempts)")
        attempts++
        lastError = if (effectiveMode == "compat") "兼容模式请求超时" else "受限请求超时"
        releaseCallbacks()
        if (d.mode == "auto") {
            effectiveMode = if (effectiveMode == "compat") "request" else "compat"
        }
        nextAttemptAt = SystemClock.elapsedRealtime() + backoffMs(attempts)
    }

    private fun backoffMs(attempt: Int): Long = when {
        attempt <= 1 -> 2_000L
        attempt == 2 -> 5_000L
        attempt == 3 -> 10_000L
        else -> 30_000L
    }

    private fun releaseCallbacks() {
        requestGeneration++
        for (cb in callbacks) runCatching { cm.unregisterNetworkCallback(cb) }
        callbacks.clear()
        available.clear()
    }

    private fun dropChannel() {
        releaseCallbacks()
        channelSub = -1
        attempts = 0
        nextAttemptAt = 0L
        iface = ""
        netId = -1
        ipv4 = emptyList()
        ipv6 = emptyList()
        dns = emptyList()
        restoreCompatProperty()
    }

    private fun pickOnlineNetwork(): Network? {
        val sub = channelSub
        for (n in available.toList()) {
            val caps = runCatching { cm.getNetworkCapabilities(n) }.getOrNull() ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            if (sub > 0 && !networkMatchesSub(caps, sub)) continue
            val lp = runCatching { cm.getLinkProperties(n) }.getOrNull() ?: continue
            val ifc = lp.interfaceName ?: ""
            if (!Core.IFACE_REGEX.matches(ifc)) continue
            return n
        }
        return null
    }

    private fun networkMatchesSub(caps: NetworkCapabilities, subId: Int): Boolean {
        return try {
            when (val spec = caps.networkSpecifier) {
                null -> true
                is TelephonyNetworkSpecifier -> spec.subscriptionId == subId
                else -> true
            }
        } catch (t: Throwable) {
            true
        }
    }

    private fun netIdOf(network: Network): Int = try {
        val f = Network::class.java.getDeclaredField("netId")
        f.isAccessible = true
        f.getInt(network)
    } catch (t: Throwable) {
        -1
    }

    private fun refreshIpv6DefaultRoute(ifc: String) {
        val now = SystemClock.elapsedRealtime()
        if (ifc == ipv6CheckedIface && now - ipv6CheckedAt < V6_CHECK_INTERVAL_MS) return
        val out = runCatching {
            exec("/system/bin/ip", "-6", "route", "show", "table", ifc, timeoutMs = 3000).out
        }.getOrDefault("")
        ipv6DefaultRoute = out.lineSequence().any { it.trimStart().startsWith("default") }
        ipv6CheckedIface = ifc
        ipv6CheckedAt = now
    }

    // ------------------------------------------------------------------ routing

    private fun applyRouting(kind: RuleKind, ifc: String?, d: DesiredConfig): Boolean {
        val effectiveKind = if (d.uids.isEmpty()) RuleKind.NONE else kind
        if (effectiveKind == RuleKind.ACTIVE && (ifc == null || !Core.IFACE_REGEX.matches(ifc))) return false
        val key = if (effectiveKind == RuleKind.NONE) {
            "NONE"
        } else {
            listOf(
                effectiveKind.name,
                ifc ?: "",
                d.uids.sorted().joinToString(","),
                d.lanBypass.toString(),
                d.failClosed.toString(),
                if (effectiveKind == RuleKind.ACTIVE) ipv6DefaultRoute.toString() else "-",
            ).joinToString("|")
        }
        if (key == appliedKey && rulesApplied) return true

        val plan = RuleScript.plan(
            kind = effectiveKind,
            rawUids = d.uids,
            iface = ifc,
            lanBypass = d.lanBypass,
            failClosed = d.failClosed,
            ipv6DefaultRoute = ipv6DefaultRoute,
        )
        val res = exec("/system/bin/sh", "-c", plan.script, timeoutMs = 8000)
        val v4 = RuleScript.countAll(exec("/system/bin/ip", "rule", "show", timeoutMs = 3000).out)
        val v6 = RuleScript.countAll(exec("/system/bin/ip", "-6", "rule", "show", timeoutMs = 3000).out)
        val ok = v4 == plan.expectedV4 && v6 == plan.expectedV6
        if (ok) {
            appliedKey = key
            appliedKind = effectiveKind
            rulesApplied = true
            if (res.code != 0) lastError = "规则脚本部分命令失败(${res.code}): ${res.err.take(120)}"
        } else {
            appliedKey = null
            rulesApplied = false
            lastError = "规则校验失败：v4=$v4(期望 ${plan.expectedV4}) v6=$v6(期望 ${plan.expectedV6}) ${res.err.take(80)}"
        }
        return ok
    }

    // ------------------------------------------------------------------ compat property

    private fun enableCompatProperty() {
        if (compatApplied) return
        try {
            val sp = Class.forName("android.os.SystemProperties")
            val get = sp.getMethod("get", String::class.java, String::class.java)
            val set = sp.getMethod("set", String::class.java, String::class.java)
            val orig = get.invoke(null, Core.COMPAT_PROP, "") as? String ?: ""
            originalCompatValue = orig
            if (orig != "1") {
                set.invoke(null, Core.COMPAT_PROP, "1")
                compatApplied = true
                runCatching {
                    File(Core.COMPAT_ORIG_PATH).writeText(orig)
                    File(Core.COMPAT_APPLIED_PATH).writeText("1")
                }
                Log.i(Core.TAG, "compat property ${Core.COMPAT_PROP}=1 (original='$orig')")
            }
        } catch (t: Throwable) {
            lastError = "无法设置兼容属性: ${t.message}"
            Log.w(Core.TAG, lastError, t)
        }
    }

    private fun restoreCompatProperty() {
        if (!compatApplied) return
        compatApplied = false
        try {
            val sp = Class.forName("android.os.SystemProperties")
            val set = sp.getMethod("set", String::class.java, String::class.java)
            set.invoke(null, Core.COMPAT_PROP, originalCompatValue)
        } catch (t: Throwable) {
            Log.w(Core.TAG, "cannot restore compat property: ${t.message}")
        }
        runCatching {
            File(Core.COMPAT_ORIG_PATH).delete()
            File(Core.COMPAT_APPLIED_PATH).delete()
        }
    }

    // ------------------------------------------------------------------ status files

    private fun status(): DaemonStatus = DaemonStatus(
        versionCode = BuildConfig.VERSION_CODE,
        versionName = BuildConfig.VERSION_NAME,
        pid = Process.myPid(),
        state = state,
        message = stateMessage,
        updatedAt = System.currentTimeMillis(),
        startedAt = startedAt,
        targetSlot = targetSlot,
        targetSubId = targetSub,
        defaultDataSubId = defaultSub,
        iface = iface,
        netId = netId,
        ipv4 = ipv4,
        ipv6 = ipv6,
        dns = dns,
        ipv6DefaultRoute = ipv6DefaultRoute,
        mode = desired?.mode ?: "auto",
        effectiveMode = effectiveMode,
        uids = desired?.uids ?: emptyList(),
        rulesApplied = rulesApplied && appliedKind != RuleKind.NONE,
        rulesKind = appliedKind.name.lowercase(),
        wifiConnected = wifiConnected,
        vpnActive = vpnActive,
        attempts = attempts,
        lastError = lastError,
    )

    private fun publishStatus() {
        val s = status()
        val body = s.copy(updatedAt = 0L).toJson()
        val now = System.currentTimeMillis()
        val terminal = state == "disabled"
        if (terminal || body != lastStatusBody || now - lastStatusWriteAt > STATUS_HEARTBEAT_MS) {
            writeAtomically(Core.DAEMON_PATH, s.toJson())
            lastStatusBody = body
            lastStatusWriteAt = now
        }
    }

    private fun publishRuleSnapshot() {
        val d = desired
        val active = state == "online" && rulesApplied && iface.isNotEmpty()
        val snap = RuleSnapshot(
            active = active,
            uids = if (active) (d?.uids ?: emptyList()).toSet() else emptySet(),
            iface = if (active) iface else null,
            netId = if (active) netId else -1,
            targetSubId = if (active) targetSub else -1,
            updatedAt = System.currentTimeMillis(),
        )
        val body = snap.copy(updatedAt = 0L).toJson()
        if (body != lastRuleBody) {
            writeAtomically(Core.RULES_PATH, snap.toJson())
            lastRuleBody = body
        }
    }

    private fun writeAtomically(path: String, content: String) {
        try {
            val f = File(path)
            val tmp = File(path + ".tmp")
            tmp.writeText(content)
            tmp.setReadable(true, false)
            if (!tmp.renameTo(f)) {
                f.writeText(content)
                f.setReadable(true, false)
                tmp.delete()
            }
        } catch (t: Throwable) {
            Log.w(Core.TAG, "write $path failed: ${t.message}")
        }
    }

    // ------------------------------------------------------------------ shutdown

    private fun shutdown(finalState: String, message: String) {
        if (stopped) return
        stopped = true
        handler.removeCallbacks(tickRunnable)
        state = finalState
        stateMessage = message
        releaseCallbacks()
        runCatching { exec("/system/bin/sh", "-c", RuleScript.cleanupScript(), timeoutMs = 5000) }
        rulesApplied = false
        appliedKey = null
        appliedKind = RuleKind.NONE
        iface = ""
        netId = -1
        restoreCompatProperty()
        runCatching { publishStatus() }
        runCatching { File(Core.RULES_PATH).delete() }
        runCatching { File(Core.DAEMON_PATH + ".tmp").delete() }
        runCatching { File(Core.RULES_PATH + ".tmp").delete() }
        runCatching {
            val pid = File(Core.PID_PATH)
            if (pid.exists() && pid.readText().trim() == Process.myPid().toString()) pid.delete()
        }
        runCatching { serverSocket?.close() }
        Log.i(Core.TAG, "daemon shutdown: $finalState ($message)")
        handler.postDelayed({ Looper.getMainLooper().quitSafely() }, 50)
    }

    // ------------------------------------------------------------------ control socket

    private var serverSocket: LocalServerSocket? = null

    private fun startControlSocket() {
        try {
            val ss = LocalServerSocket(Core.SOCKET_PREFIX + Process.myPid())
            serverSocket = ss
            val t = Thread {
                while (!stopped) {
                    var client: LocalSocket? = null
                    try {
                        client = ss.accept() ?: break
                        val peer = client.peerCredentials?.uid ?: -1
                        if (peer != 0 && peer != appUid) {
                            client.close()
                            continue
                        }
                        client.soTimeout = 3000
                        val cmd = client.inputStream.bufferedReader().readLine()?.trim()?.uppercase() ?: ""
                        val reply = when (cmd) {
                            "PING" -> "OK ${Core.TAG} pid=${Process.myPid()} state=$state"
                            "STOP" -> {
                                handler.post { shutdown("disabled", "收到停止命令") }
                                "OK STOP"
                            }
                            "REARM" -> {
                                handler.post {
                                    attempts = 0
                                    nextAttemptAt = 0L
                                    releaseCallbacks()
                                    if (!stopped) handler.post(tickRunnable)
                                }
                                "OK REARM"
                            }
                            else -> "ERR unknown"
                        }
                        client.outputStream.use { it.write((reply + "\n").toByteArray()); it.flush() }
                    } catch (t: Throwable) {
                        if (!stopped) Log.w(Core.TAG, "control socket: ${t.message}")
                    } finally {
                        runCatching { client?.close() }
                    }
                }
            }
            t.isDaemon = true
            t.name = "simdiversion-control"
            t.start()
        } catch (t: Throwable) {
            Log.w(Core.TAG, "control socket unavailable: ${t.message}")
        }
    }

    // ------------------------------------------------------------------ exec

    private data class ExecResult(val code: Int, val out: String, val err: String)

    private fun exec(vararg args: String, timeoutMs: Long = 5000L): ExecResult {
        val start = SystemClock.elapsedRealtime()
        return try {
            val pb = ProcessBuilder(*args)
            val p = pb.start()
            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } } }
            val t2 = Thread { runCatching { p.errorStream.bufferedReader().forEachLine { err.appendLine(it) } } }
            t1.isDaemon = true
            t2.isDaemon = true
            t1.start()
            t2.start()
            val finished = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                p.destroy()
                t1.join(300)
                t2.join(300)
                return ExecResult(-1, out.toString(), "timeout (${SystemClock.elapsedRealtime() - start}ms)")
            }
            t1.join(500)
            t2.join(500)
            ExecResult(p.exitValue(), out.toString(), err.toString())
        } catch (t: Throwable) {
            ExecResult(-2, "", t.message ?: t.javaClass.simpleName)
        }
    }
}
