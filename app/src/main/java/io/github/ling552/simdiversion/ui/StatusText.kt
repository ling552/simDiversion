package io.github.ling552.simdiversion.ui

import io.github.ling552.simdiversion.data.HookStatus

/** Chinese labels for daemon states, shared by the UI and unit tests. */
object StatusText {
    fun daemon(state: String?): String = when (state) {
        "online" -> "在线（分流生效中）"
        "requesting" -> "正在请求副卡数据通道…"
        "offline" -> "副卡通道断开，正在重连…"
        "failed" -> "无法建立副卡通道"
        "paused_wifi" -> "已暂停：Wi-Fi 已连接"
        "paused_vpn" -> "已暂停：VPN 已开启"
        "paused_target_is_default" -> "已暂停：定向卡当前是系统默认数据卡"
        "paused_single_sim" -> "未检测到两张活动 SIM 卡"
        "no_target" -> "未找到所选的定向卡"
        "disabled" -> "已关闭"
        "error" -> "运行出错"
        "starting" -> "启动中"
        null, "" -> "未运行"
        else -> state
    }

    fun hook(hook: HookStatus?, appVersionCode: Int): String {
        if (hook == null || hook.stage.isEmpty()) {
            return "未检测到 LSPosed 模块激活。请在 LSPosed 中启用本模块，作用域勾选「系统框架」，然后重启设备。"
        }
        if (hook.versionCode != 0 && hook.versionCode != appVersionCode) {
            return "系统框架中运行的模块版本（${hook.versionName.ifEmpty { hook.versionCode.toString() }}）与当前 App 不一致，请重启设备。"
        }
        return if (hook.hooks <= 0) {
            "模块已加载，但尚未在 ConnectivityService 上安装 Hook（可能仍在等待系统服务启动，或 ROM 结构不同）。"
        } else {
            "已激活：Hook ${hook.methods.joinToString("、").ifEmpty { "${hook.hooks} 个方法" }}"
        }
    }

    fun hookActive(hook: HookStatus?, appVersionCode: Int): Boolean =
        hook != null && hook.hooks > 0 && (hook.versionCode == 0 || hook.versionCode == appVersionCode)

    fun mode(mode: String?): String = when (mode) {
        "request" -> "受限请求"
        "compat" -> "兼容模式"
        "auto" -> "自动"
        else -> mode ?: "自动"
    }
}
