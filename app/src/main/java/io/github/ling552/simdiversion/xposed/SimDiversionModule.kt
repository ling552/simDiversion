package io.github.ling552.simdiversion.xposed

import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * LibXposed API 101 entry point. LSPosed loads this class into system_server
 * (scope: system); it installs the ConnectivityService hooks and publishes its state.
 */
class SimDiversionModule : XposedModule() {

    private val hooks: ConnectivityHooks by lazy { ConnectivityHooks(this) }
    private val publisher: HookStatusPublisher by lazy { HookStatusPublisher(hooks) }

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        super.onModuleLoaded(param)
        try {
            if (param.isSystemServer) {
                log(Log.INFO, TAG, "module loaded in system_server")
                publisher.publish("loaded")
            }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "onModuleLoaded: ${t.message}")
        }
    }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        super.onSystemServerStarting(param)
        try {
            val loader = param.classLoader
            hooks.installWith(loader)
            publisher.publish(if (hooks.isInstalled) "hooks" else "loaded")
            val handler = Handler(Looper.getMainLooper())
            if (!hooks.isInstalled) installSystemServiceStartHook(loader, handler)
            // Late publishes cover the case where the system context was not ready yet.
            for (delay in longArrayOf(5_000L, 30_000L, 120_000L)) {
                handler.postDelayed({
                    try {
                        publisher.publish(if (hooks.isInstalled) "hooks" else "loaded")
                    } catch (_: Throwable) {
                    }
                }, delay)
            }
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "onSystemServerStarting failed", t)
        }
    }

    /**
     * Fallback for ROMs that load ConnectivityService from an APEX class loader after
     * system_server startup: watch SystemServiceManager.startService and retry.
     */
    private fun installSystemServiceStartHook(loader: ClassLoader, handler: Handler) {
        try {
            val ssm = Class.forName("com.android.server.SystemServiceManager", false, loader)
            var hooked = 0
            for (m in ssm.declaredMethods.filter { it.name == "startService" }) {
                try {
                    m.isAccessible = true
                    deoptimize(m)
                    hook(m).intercept { chain ->
                        val result = chain.proceed()
                        try {
                            val arg = chain.args.firstOrNull()
                            val name = when (arg) {
                                is Class<*> -> arg.name
                                is String -> arg
                                else -> result?.javaClass?.name ?: ""
                            }
                            val targetLoader = when (arg) {
                                is Class<*> -> arg.classLoader
                                else -> result?.javaClass?.classLoader
                            }
                            if (targetLoader != null && name.contains("ConnectivityService") && !hooks.isInstalled) {
                                handler.post {
                                    try {
                                        if (hooks.installWith(targetLoader)) {
                                            publisher.publish("hooks", "installed via SystemServiceManager")
                                        }
                                    } catch (_: Throwable) {
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                        }
                        result
                    }
                    hooked++
                } catch (_: Throwable) {
                }
            }
            log(Log.INFO, TAG, "SystemServiceManager fallback hooks: $hooked")
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "SystemServiceManager fallback unavailable: ${t.message}")
        }
    }

    companion object {
        private const val TAG = "SimDiversion-Module"
    }
}
