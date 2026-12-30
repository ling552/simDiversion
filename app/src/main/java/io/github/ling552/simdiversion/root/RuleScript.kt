package io.github.ling552.simdiversion.root

import io.github.ling552.simdiversion.Core

enum class RuleKind { NONE, ACTIVE, BLOCK }

data class RulePlan(val script: String, val expectedV4: Int, val expectedV6: Int, val uidCount: Int)

/**
 * Pure builder for the kernel policy-routing rules used by the secondary SIM channel.
 * No Android dependencies, so it is covered by plain JVM unit tests.
 */
object RuleScript {
    const val IP = "/system/bin/ip"
    val LAN_V4 = listOf("192.168.0.0/16", "10.0.0.0/8", "172.16.0.0/12", "169.254.0.0/16")

    fun cleanupLines(): List<String> = listOf(
        "while $IP rule del pref ${Core.PREF_LAN} 2>/dev/null; do :; done",
        "while $IP -6 rule del pref ${Core.PREF_LAN} 2>/dev/null; do :; done",
        "while $IP rule del pref ${Core.PREF_UID} 2>/dev/null; do :; done",
        "while $IP -6 rule del pref ${Core.PREF_UID} 2>/dev/null; do :; done",
    )

    fun cleanupScript(): String = buildString {
        appendLine("#!/system/bin/sh")
        cleanupLines().forEach { appendLine(it) }
        appendLine("exit 0")
    }

    fun plan(
        kind: RuleKind,
        rawUids: List<Int>,
        iface: String? = null,
        lanBypass: Boolean = true,
        failClosed: Boolean = true,
        ipv6DefaultRoute: Boolean = false,
    ): RulePlan {
        val uids = rawUids.asSequence()
            .filter { it in 0..Core.MAX_UID }
            .distinct()
            .sorted()
            .toList()
        val lines = ArrayList<String>(64)
        var v4 = 0
        var v6 = 0
        lines.add("#!/system/bin/sh")
        lines.addAll(cleanupLines())

        fun add4(cmd: String) {
            lines.add("$IP $cmd")
            v4++
        }

        fun add6(cmd: String) {
            lines.add("$IP -6 $cmd")
            v6++
        }

        if (kind != RuleKind.NONE && uids.isNotEmpty()) {
            if (lanBypass) {
                for (u in uids) {
                    for (prefix in LAN_V4) {
                        add4("rule add uidrange $u-$u to $prefix lookup main pref ${Core.PREF_LAN}")
                    }
                    add6("rule add uidrange $u-$u to fe80::/10 lookup local pref ${Core.PREF_LAN}")
                }
            }
            when (kind) {
                RuleKind.ACTIVE -> {
                    val ifc = iface
                    if (ifc != null && Core.IFACE_REGEX.matches(ifc)) {
                        for (u in uids) {
                            add4("rule add uidrange $u-$u lookup $ifc pref ${Core.PREF_UID}")
                            if (failClosed) {
                                // Same preference, added after the lookup rule: if the interface
                                // table has no route the packet must not fall through to the main SIM.
                                add4("rule add unreachable uidrange $u-$u pref ${Core.PREF_UID}")
                            }
                            if (ipv6DefaultRoute) {
                                add6("rule add uidrange $u-$u lookup $ifc pref ${Core.PREF_UID}")
                                if (failClosed) add6("rule add unreachable uidrange $u-$u pref ${Core.PREF_UID}")
                            } else {
                                // Secondary SIM has no IPv6 default route: never leak IPv6 to the main SIM.
                                add6("rule add unreachable uidrange $u-$u pref ${Core.PREF_UID}")
                            }
                        }
                    }
                }

                RuleKind.BLOCK -> {
                    for (u in uids) {
                        add4("rule add unreachable uidrange $u-$u pref ${Core.PREF_UID}")
                        add6("rule add unreachable uidrange $u-$u pref ${Core.PREF_UID}")
                    }
                }

                RuleKind.NONE -> Unit
            }
        }
        lines.add("exit 0")
        return RulePlan(lines.joinToString("\n") + "\n", v4, v6, uids.size)
    }

    /** Counts rules at [pref] in the output of `ip rule show` / `ip -6 rule show`. */
    fun countRules(output: String, pref: Int): Int {
        val prefix = "$pref:"
        return output.lineSequence().count { it.trimStart().startsWith(prefix) }
    }

    fun countAll(output: String): Int =
        countRules(output, Core.PREF_LAN) + countRules(output, Core.PREF_UID)
}
