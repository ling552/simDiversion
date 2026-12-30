package io.github.ling552.simdiversion

import io.github.ling552.simdiversion.root.RuleKind
import io.github.ling552.simdiversion.root.RuleScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleScriptTest {

    @Test
    fun activePlanWithLanAndFailClosedCountsRules() {
        val plan = RuleScript.plan(
            kind = RuleKind.ACTIVE,
            rawUids = listOf(10123),
            iface = "rmnet_data1",
            lanBypass = true,
            failClosed = true,
            ipv6DefaultRoute = false,
        )
        // IPv4: 4 LAN rules + lookup + unreachable = 6
        assertEquals(6, plan.expectedV4)
        // IPv6: 1 LAN (fe80) + 1 unreachable (no v6 default route) = 2
        assertEquals(2, plan.expectedV6)
        assertTrue(plan.script.contains("ip rule add uidrange 10123-10123 lookup rmnet_data1 pref 14520"))
        assertTrue(plan.script.contains("ip rule add unreachable uidrange 10123-10123 pref 14520"))
        assertTrue(plan.script.contains("ip -6 rule add unreachable uidrange 10123-10123 pref 14520"))
        assertFalse(plan.script.contains("ip -6 rule add uidrange 10123-10123 lookup"))
        assertTrue(plan.script.contains("while /system/bin/ip rule del pref 14420"))
        assertTrue(plan.script.contains("while /system/bin/ip -6 rule del pref 14520"))
    }

    @Test
    fun activePlanWithIpv6RouteUsesLookupRule() {
        val plan = RuleScript.plan(
            kind = RuleKind.ACTIVE,
            rawUids = listOf(10123),
            iface = "rmnet_data2",
            lanBypass = false,
            failClosed = false,
            ipv6DefaultRoute = true,
        )
        assertEquals(1, plan.expectedV4)
        assertEquals(1, plan.expectedV6)
        assertTrue(plan.script.contains("ip -6 rule add uidrange 10123-10123 lookup rmnet_data2 pref 14520"))
        assertFalse(plan.script.contains("unreachable"))
        assertFalse(plan.script.contains("rule add uidrange 10123-10123 to 192.168"))
        assertFalse(plan.script.contains("lookup main"))
    }

    @Test
    fun invalidInterfaceNameProducesNoUidRules() {
        val plan = RuleScript.plan(
            kind = RuleKind.ACTIVE,
            rawUids = listOf(10123),
            iface = "rmnet_data1; rm -rf /",
            lanBypass = false,
            failClosed = true,
            ipv6DefaultRoute = false,
        )
        assertEquals(0, plan.expectedV4)
        assertEquals(0, plan.expectedV6)
        assertFalse(plan.script.contains("lookup rmnet"))
        assertFalse(plan.script.contains("rm -rf"))
    }

    @Test
    fun uidsAreDeduplicatedFilteredAndSorted() {
        val plan = RuleScript.plan(
            kind = RuleKind.BLOCK,
            rawUids = listOf(10200, 10100, 10200, -5, 999999),
            iface = null,
            lanBypass = false,
            failClosed = true,
            ipv6DefaultRoute = false,
        )
        assertEquals(2, plan.uidCount)
        assertEquals(2, plan.expectedV4)
        assertEquals(2, plan.expectedV6)
        val first = plan.script.indexOf("10100-10100")
        val second = plan.script.indexOf("10200-10200")
        assertTrue(first in 1 until second)
    }

    @Test
    fun noneKindOnlyDeletesOurRules() {
        val plan = RuleScript.plan(
            kind = RuleKind.NONE,
            rawUids = listOf(10123),
            iface = "rmnet_data1",
            lanBypass = true,
            failClosed = true,
            ipv6DefaultRoute = true,
        )
        assertEquals(0, plan.expectedV4)
        assertEquals(0, plan.expectedV6)
        assertTrue(plan.script.contains("rule del pref 14420"))
        assertFalse(plan.script.contains("rule add"))
    }

    @Test
    fun emptyUidListDegradesToCleanup() {
        val plan = RuleScript.plan(
            kind = RuleKind.BLOCK,
            rawUids = emptyList(),
            iface = null,
            lanBypass = true,
            failClosed = true,
            ipv6DefaultRoute = false,
        )
        assertEquals(0, plan.expectedV4)
        assertFalse(plan.script.contains("rule add"))
    }

    @Test
    fun countRulesParsesIpRuleShowOutput() {
        val out = """
            0:	from all lookup local
            14400:	from all fwmark 0xc0000/0xd0000 lookup legacy_system
            14420:	from all uidrange 10123-10123 to 192.168.0.0/16 lookup main
            14520:	from all uidrange 10123-10123 lookup rmnet_data1
            15000:	from all fwmark 0x0/0x10000 lookup legacy_system
        """.trimIndent()
        assertEquals(1, RuleScript.countRules(out, 14420))
        assertEquals(1, RuleScript.countRules(out, 14520))
        assertEquals(2, RuleScript.countAll(out))
        assertEquals(0, RuleScript.countRules(out, 14401))
    }
}
