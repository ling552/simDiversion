package io.github.ling552.simdiversion.xposed

import android.content.Context
import android.provider.Settings
import io.github.ling552.simdiversion.Core
import io.github.ling552.simdiversion.data.HookStatus

internal object SystemServerEnv {
    /** The system_server Context, used for Settings.Global publishes. */
    fun systemContext(): Context? = try {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("currentActivityThread").invoke(null)
        if (thread == null) null else at.getMethod("getSystemContext").invoke(thread) as? Context
    } catch (_: Throwable) {
        null
    }
}

/** Publishes the hook state through Settings.Global (readable by the app without root). */
internal class HookStatusPublisher(private val hooks: ConnectivityHooks) {
    fun publish(stage: String, message: String = "") {
        try {
            val json = HookStatus(
                stage = stage,
                versionCode = io.github.ling552.simdiversion.BuildConfig.VERSION_CODE,
                versionName = io.github.ling552.simdiversion.BuildConfig.VERSION_NAME,
                hooks = hooks.hookCount,
                methods = hooks.hookedNames,
                className = hooks.resolvedClassName,
                classLoader = hooks.resolvedClassLoaderName,
                updatedAt = System.currentTimeMillis(),
                message = message,
            ).toJson()
            val ctx = SystemServerEnv.systemContext()
            if (ctx != null) {
                Settings.Global.putString(ctx.contentResolver, Core.HOOK_STATUS_KEY, json)
            }
        } catch (_: Throwable) {
            // Never let status reporting disturb system_server.
        }
    }
}
