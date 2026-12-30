package io.github.ling552.simdiversion

import io.github.ling552.simdiversion.data.HookStatus
import io.github.ling552.simdiversion.ui.StatusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusTextTest {

    @Test
    fun daemonLabels() {
        assertEquals("在线（分流生效中）", StatusText.daemon("online"))
        assertEquals("未运行", StatusText.daemon(null))
        assertEquals("已暂停：Wi-Fi 已连接", StatusText.daemon("paused_wifi"))
        assertEquals("weird", StatusText.daemon("weird"))
    }

    @Test
    fun hookStates() {
        assertTrue(StatusText.hook(null, 1).contains("未检测到"))
        assertFalse(StatusText.hookActive(null, 1))

        val loaded = HookStatus(stage = "loaded", versionCode = 1, hooks = 0)
        assertTrue(StatusText.hook(loaded, 1).contains("尚未"))
        assertFalse(StatusText.hookActive(loaded, 1))

        val ok = HookStatus(stage = "hooks", versionCode = 1, hooks = 2, methods = listOf("getDefaultNetworkForUid"))
        assertTrue(StatusText.hookActive(ok, 1))
        assertTrue(StatusText.hook(ok, 1).contains("getDefaultNetworkForUid"))
        assertFalse(StatusText.hookActive(ok, 2))
        assertTrue(StatusText.hook(ok, 2).contains("不一致"))
    }

    @Test
    fun modeLabels() {
        assertEquals("自动", StatusText.mode("auto"))
        assertEquals("兼容模式", StatusText.mode("compat"))
    }
}
