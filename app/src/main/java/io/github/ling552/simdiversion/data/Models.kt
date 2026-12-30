package io.github.ling552.simdiversion.data

import org.json.JSONArray
import org.json.JSONObject

internal fun JSONArray?.stringList(): List<String> {
    if (this == null) return emptyList()
    val out = ArrayList<String>(length())
    for (i in 0 until length()) {
        val s = optString(i, "")
        if (s.isNotEmpty()) out.add(s)
    }
    return out
}

internal fun JSONArray?.intList(): List<Int> {
    if (this == null) return emptyList()
    val out = ArrayList<Int>(length())
    for (i in 0 until length()) {
        val v = optInt(i, -1)
        if (v >= 0) out.add(v)
    }
    return out
}

/** User configuration stored in the app's private SharedPreferences. */
data class AppConfig(
    val enabled: Boolean = false,
    val targetSlot: Int = -1,
    val targetSubId: Int = -1,
    val packages: List<String> = emptyList(),
    val wifiBypass: Boolean = true,
    val lanBypass: Boolean = true,
    val failClosed: Boolean = true,
    val autoStart: Boolean = true,
    val mode: String = "auto",
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("version", 1)
        o.put("enabled", enabled)
        o.put("targetSlot", targetSlot)
        o.put("targetSubId", targetSubId)
        o.put("packages", JSONArray(packages))
        o.put("wifiBypass", wifiBypass)
        o.put("lanBypass", lanBypass)
        o.put("failClosed", failClosed)
        o.put("autoStart", autoStart)
        o.put("mode", sanitizeMode(mode))
        return o.toString()
    }

    fun uidsOf(uidByPackage: Map<String, Int>): List<Int> =
        packages.mapNotNull { uidByPackage[it] }.filter { it in 0..199999 }.distinct().sorted()

    companion object {
        val MODES = listOf("auto", "request", "compat")
        fun sanitizeMode(m: String?): String = if (m != null && m in MODES) m else "auto"

        fun fromJson(json: String?): AppConfig {
            if (json.isNullOrBlank()) return AppConfig()
            return try {
                val o = JSONObject(json)
                AppConfig(
                    enabled = o.optBoolean("enabled", false),
                    targetSlot = o.optInt("targetSlot", -1),
                    targetSubId = o.optInt("targetSubId", -1),
                    packages = o.optJSONArray("packages").stringList().distinct(),
                    wifiBypass = o.optBoolean("wifiBypass", true),
                    lanBypass = o.optBoolean("lanBypass", true),
                    failClosed = o.optBoolean("failClosed", true),
                    autoStart = o.optBoolean("autoStart", true),
                    mode = sanitizeMode(o.optString("mode", "auto")),
                )
            } catch (_: Throwable) {
                AppConfig()
            }
        }
    }
}

/** Snapshot the app (via root) hands to the daemon. */
data class DesiredConfig(
    val enabled: Boolean = false,
    val targetSlot: Int = -1,
    val targetSubId: Int = -1,
    val packages: List<String> = emptyList(),
    val uids: List<Int> = emptyList(),
    val wifiBypass: Boolean = true,
    val lanBypass: Boolean = true,
    val failClosed: Boolean = true,
    val autoStart: Boolean = true,
    val mode: String = "auto",
    val updatedAt: Long = 0L,
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("version", 1)
        o.put("enabled", enabled)
        o.put("targetSlot", targetSlot)
        o.put("targetSubId", targetSubId)
        o.put("packages", JSONArray(packages))
        o.put("uids", JSONArray(uids))
        o.put("wifiBypass", wifiBypass)
        o.put("lanBypass", lanBypass)
        o.put("failClosed", failClosed)
        o.put("autoStart", autoStart)
        o.put("mode", AppConfig.sanitizeMode(mode))
        o.put("updatedAt", updatedAt)
        return o.toString()
    }

    companion object {
        fun from(config: AppConfig, uids: List<Int>, now: Long = System.currentTimeMillis()): DesiredConfig =
            DesiredConfig(
                enabled = config.enabled,
                targetSlot = config.targetSlot,
                targetSubId = config.targetSubId,
                packages = config.packages,
                uids = uids.filter { it in 0..199999 }.distinct().sorted(),
                wifiBypass = config.wifiBypass,
                lanBypass = config.lanBypass,
                failClosed = config.failClosed,
                autoStart = config.autoStart,
                mode = AppConfig.sanitizeMode(config.mode),
                updatedAt = now,
            )

        fun fromJson(json: String?): DesiredConfig? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                DesiredConfig(
                    enabled = o.optBoolean("enabled", false),
                    targetSlot = o.optInt("targetSlot", -1),
                    targetSubId = o.optInt("targetSubId", -1),
                    packages = o.optJSONArray("packages").stringList(),
                    uids = o.optJSONArray("uids").intList().filter { it in 0..199999 }.distinct().sorted(),
                    wifiBypass = o.optBoolean("wifiBypass", true),
                    lanBypass = o.optBoolean("lanBypass", true),
                    failClosed = o.optBoolean("failClosed", true),
                    autoStart = o.optBoolean("autoStart", true),
                    mode = AppConfig.sanitizeMode(o.optString("mode", "auto")),
                    updatedAt = o.optLong("updatedAt", 0L),
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

/** Effective routing snapshot written by the daemon and read by the system_server hook. */
data class RuleSnapshot(
    val active: Boolean = false,
    val uids: Set<Int> = emptySet(),
    val iface: String? = null,
    val netId: Int = -1,
    val targetSubId: Int = -1,
    val updatedAt: Long = 0L,
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("version", 1)
        o.put("active", active)
        o.put("uids", JSONArray(uids.sorted()))
        o.put("iface", iface ?: "")
        o.put("netId", netId)
        o.put("targetSubId", targetSubId)
        o.put("updatedAt", updatedAt)
        return o.toString()
    }

    companion object {
        fun fromJson(json: String?): RuleSnapshot? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                val iface = o.optString("iface", "").takeIf { it.isNotEmpty() && Regex("^[A-Za-z0-9_.-]{1,32}$").matches(it) }
                RuleSnapshot(
                    active = o.optBoolean("active", false),
                    uids = o.optJSONArray("uids").intList().toSet(),
                    iface = iface,
                    netId = o.optInt("netId", -1),
                    targetSubId = o.optInt("targetSubId", -1),
                    updatedAt = o.optLong("updatedAt", 0L),
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

/** Status file written by the daemon for the app UI / diagnostics. */
data class DaemonStatus(
    val versionCode: Int = 0,
    val versionName: String = "",
    val pid: Int = 0,
    val state: String = "unknown",
    val message: String = "",
    val updatedAt: Long = 0L,
    val startedAt: Long = 0L,
    val targetSlot: Int = -1,
    val targetSubId: Int = -1,
    val defaultDataSubId: Int = -1,
    val iface: String = "",
    val netId: Int = -1,
    val ipv4: List<String> = emptyList(),
    val ipv6: List<String> = emptyList(),
    val dns: List<String> = emptyList(),
    val ipv6DefaultRoute: Boolean = false,
    val mode: String = "auto",
    val effectiveMode: String = "",
    val uids: List<Int> = emptyList(),
    val rulesApplied: Boolean = false,
    val rulesKind: String = "none",
    val wifiConnected: Boolean = false,
    val vpnActive: Boolean = false,
    val attempts: Int = 0,
    val lastError: String = "",
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("version", 1)
        o.put("versionCode", versionCode)
        o.put("versionName", versionName)
        o.put("pid", pid)
        o.put("state", state)
        o.put("message", message.take(400))
        o.put("updatedAt", updatedAt)
        o.put("startedAt", startedAt)
        o.put("targetSlot", targetSlot)
        o.put("targetSubId", targetSubId)
        o.put("defaultDataSubId", defaultDataSubId)
        o.put("iface", iface)
        o.put("netId", netId)
        o.put("ipv4", JSONArray(ipv4))
        o.put("ipv6", JSONArray(ipv6))
        o.put("dns", JSONArray(dns))
        o.put("ipv6DefaultRoute", ipv6DefaultRoute)
        o.put("mode", mode)
        o.put("effectiveMode", effectiveMode)
        o.put("uids", JSONArray(uids))
        o.put("rulesApplied", rulesApplied)
        o.put("rulesKind", rulesKind)
        o.put("wifiConnected", wifiConnected)
        o.put("vpnActive", vpnActive)
        o.put("attempts", attempts)
        o.put("lastError", lastError.take(400))
        return o.toString()
    }

    companion object {
        fun fromJson(json: String?): DaemonStatus? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                DaemonStatus(
                    versionCode = o.optInt("versionCode", 0),
                    versionName = o.optString("versionName", ""),
                    pid = o.optInt("pid", 0),
                    state = o.optString("state", "unknown"),
                    message = o.optString("message", ""),
                    updatedAt = o.optLong("updatedAt", 0L),
                    startedAt = o.optLong("startedAt", 0L),
                    targetSlot = o.optInt("targetSlot", -1),
                    targetSubId = o.optInt("targetSubId", -1),
                    defaultDataSubId = o.optInt("defaultDataSubId", -1),
                    iface = o.optString("iface", ""),
                    netId = o.optInt("netId", -1),
                    ipv4 = o.optJSONArray("ipv4").stringList(),
                    ipv6 = o.optJSONArray("ipv6").stringList(),
                    dns = o.optJSONArray("dns").stringList(),
                    ipv6DefaultRoute = o.optBoolean("ipv6DefaultRoute", false),
                    mode = o.optString("mode", "auto"),
                    effectiveMode = o.optString("effectiveMode", ""),
                    uids = o.optJSONArray("uids").intList(),
                    rulesApplied = o.optBoolean("rulesApplied", false),
                    rulesKind = o.optString("rulesKind", "none"),
                    wifiConnected = o.optBoolean("wifiConnected", false),
                    vpnActive = o.optBoolean("vpnActive", false),
                    attempts = o.optInt("attempts", 0),
                    lastError = o.optString("lastError", ""),
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

/** Status the module publishes from system_server through Settings.Global. */
data class HookStatus(
    val stage: String = "",
    val versionCode: Int = 0,
    val versionName: String = "",
    val hooks: Int = 0,
    val methods: List<String> = emptyList(),
    val className: String = "",
    val classLoader: String = "",
    val updatedAt: Long = 0L,
    val message: String = "",
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("stage", stage)
        o.put("versionCode", versionCode)
        o.put("versionName", versionName)
        o.put("hooks", hooks)
        o.put("methods", JSONArray(methods))
        o.put("className", className)
        o.put("classLoader", classLoader)
        o.put("updatedAt", updatedAt)
        o.put("message", message.take(300))
        return o.toString()
    }

    companion object {
        fun fromJson(json: String?): HookStatus? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                HookStatus(
                    stage = o.optString("stage", ""),
                    versionCode = o.optInt("versionCode", 0),
                    versionName = o.optString("versionName", ""),
                    hooks = o.optInt("hooks", 0),
                    methods = o.optJSONArray("methods").stringList(),
                    className = o.optString("className", ""),
                    classLoader = o.optString("classLoader", ""),
                    updatedAt = o.optLong("updatedAt", 0L),
                    message = o.optString("message", ""),
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}
