package io.github.ling552.simdiversion

import io.github.ling552.simdiversion.data.AppConfig
import io.github.ling552.simdiversion.data.DaemonStatus
import io.github.ling552.simdiversion.data.DesiredConfig
import io.github.ling552.simdiversion.data.HookStatus
import io.github.ling552.simdiversion.data.RuleSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {

    @Test
    fun appConfigRoundTrip() {
        val cfg = AppConfig(
            enabled = true,
            targetSlot = 1,
            targetSubId = 7,
            packages = listOf("com.tencent.mm", "com.ss.android.ugc.aweme"),
            wifiBypass = false,
            lanBypass = true,
            failClosed = false,
            mode = "compat",
        )
        val parsed = AppConfig.fromJson(cfg.toJson())
        assertEquals(cfg, parsed)
    }

    @Test
    fun appConfigRejectsUnknownModeAndBadJson() {
        assertEquals("auto", AppConfig.fromJson("""{"mode":"bogus"}""").mode)
        assertEquals(AppConfig(), AppConfig.fromJson("not json"))
        assertEquals(AppConfig(), AppConfig.fromJson(null))
    }

    @Test
    fun desiredConfigRoundTripKeepsUids() {
        val d = DesiredConfig.from(
            AppConfig(enabled = true, targetSlot = 0, targetSubId = 2, packages = listOf("a.b", "c.d")),
            uids = listOf(10200, 10100, 10200, -1),
        )
        val json = d.toJson()
        assertTrue(json.contains("\"enabled\":true"))
        val back = DesiredConfig.fromJson(json)
        assertNotNull(back)
        assertEquals(listOf(10100, 10200), back!!.uids)
        assertEquals("a.b", back.packages[0])
    }

    @Test
    fun ruleSnapshotParsesAndRejectsUnsafeIface() {
        val snap = RuleSnapshot(active = true, uids = setOf(10123), iface = "rmnet_data1", netId = 105, targetSubId = 2)
        val back = RuleSnapshot.fromJson(snap.toJson())
        assertNotNull(back)
        assertEquals("rmnet_data1", back!!.iface)
        assertTrue(back.active)
        assertEquals(setOf(10123), back.uids)

        val bad = RuleSnapshot.fromJson("""{"active":true,"uids":[1],"iface":"bad iface;x"}""")
        assertNull(bad?.iface)
    }

    @Test
    fun ruleSnapshotInactiveHasNoIface() {
        val snap = RuleSnapshot(active = false)
        assertNull(snap.iface)
        assertFalse(snap.active)
        assertNull(RuleSnapshot.fromJson(""))
    }

    @Test
    fun daemonStatusRoundTrip() {
        val s = DaemonStatus(
            versionCode = 3,
            versionName = "0.1.0",
            pid = 1234,
            state = "online",
            message = "副卡通道在线",
            iface = "rmnet_data1",
            netId = 105,
            ipv4 = listOf("10.1.2.3/32"),
            dns = listOf("10.1.2.4"),
            uids = listOf(10123),
            rulesApplied = true,
            rulesKind = "active",
        )
        val back = DaemonStatus.fromJson(s.toJson())!!
        assertEquals("online", back.state)
        assertEquals(105, back.netId)
        assertEquals(listOf("10.1.2.3/32"), back.ipv4)
        assertEquals(listOf(10123), back.uids)
        assertTrue(back.rulesApplied)
    }

    @Test
    fun hookStatusRoundTrip() {
        val h = HookStatus(stage = "hooks", versionCode = 1, versionName = "0.1.0", hooks = 2, methods = listOf("getDefaultNetworkForUid"), className = "com.android.server.ConnectivityService")
        val back = HookStatus.fromJson(h.toJson())!!
        assertEquals(2, back.hooks)
        assertEquals(listOf("getDefaultNetworkForUid"), back.methods)
        assertNull(HookStatus.fromJson("{}").let { if (it?.stage == "" && it.hooks == 0) null else it })
    }
}
