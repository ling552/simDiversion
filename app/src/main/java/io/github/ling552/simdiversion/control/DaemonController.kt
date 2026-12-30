package io.github.ling552.simdiversion.control

import android.app.Application
import io.github.ling552.simdiversion.data.AppConfig
import io.github.ling552.simdiversion.data.DaemonStatus
import io.github.ling552.simdiversion.data.DesiredConfig
import io.github.ling552.simdiversion.data.RuleSnapshot
import io.github.ling552.simdiversion.root.RootOps
import io.github.ling552.simdiversion.root.RootShell

/** Bridges the app and the root side (files + daemon lifecycle). */
class DaemonController(private val app: Application) {

    data class State(
        val daemon: DaemonStatus?,
        val rules: RuleSnapshot?,
        val alive: Boolean,
        val alivePid: Int?,
    )

    val apkPath: String get() = app.applicationInfo.sourceDir

    fun readState(): State {
        val res = RootShell.run(RootOps.readStateScript(), 15_000)
        val sec = RootOps.parseSections(res.out)
        val daemon = DaemonStatus.fromJson(sec["DAEMON"])
        val rules = RuleSnapshot.fromJson(sec["RULES"])
        val aliveLines = sec["ALIVE"].orEmpty().lines()
        val alive = aliveLines.any { it.contains("SecondarySimDaemon") }
        val pid = aliveLines.lastOrNull()?.trim()?.toIntOrNull()
        return State(daemon, rules, alive, pid)
    }

    fun writeDesired(config: AppConfig, uids: List<Int>, installBoot: Boolean): RootShell.Result {
        val json = DesiredConfig.from(config, uids).toJson()
        return RootShell.run(RootOps.writeDesiredScript(json, installBoot), 20_000)
    }

    fun ensureDaemon(): RootShell.Result = RootShell.run(RootOps.startDaemonScript(apkPath), 25_000)

    fun stopDaemon(): RootShell.Result = RootShell.run(RootOps.stopDaemonScript(), 25_000)

    fun diagnostics(iface: String?): Map<String, String> {
        val res = RootShell.run(RootOps.diagnosticsScript(iface), 20_000)
        return RootOps.parseSections(res.out)
    }
}
