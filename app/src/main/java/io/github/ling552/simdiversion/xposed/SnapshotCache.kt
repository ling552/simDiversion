package io.github.ling552.simdiversion.xposed

import android.os.SystemClock
import io.github.ling552.simdiversion.Core
import io.github.ling552.simdiversion.data.RuleSnapshot
import java.io.File

/**
 * Reads /data/system/simdiversion/rules.json with a 1.5s TTL using mtime + size.
 * Runs inside system_server, so it only touches a small file and never blocks on Binder.
 */
internal class SnapshotCache {
    private val lock = Any()

    @Volatile
    private var cached: RuleSnapshot? = null

    @Volatile
    private var lastCheckAt = 0L

    private var lastMtime = -1L
    private var lastLength = -1L

    fun current(): RuleSnapshot? {
        val now = SystemClock.elapsedRealtime()
        if (now - lastCheckAt < TTL_MS) return cached
        synchronized(lock) {
            val again = SystemClock.elapsedRealtime()
            if (again - lastCheckAt < TTL_MS) return cached
            try {
                val f = File(Core.RULES_PATH)
                if (!f.exists()) {
                    cached = null
                    lastMtime = -1L
                    lastLength = -1L
                } else {
                    val mtime = f.lastModified()
                    val length = f.length()
                    if (cached == null || mtime != lastMtime || length != lastLength) {
                        cached = RuleSnapshot.fromJson(f.readText())
                        lastMtime = mtime
                        lastLength = length
                    }
                }
            } catch (_: Throwable) {
                // Keep the last good snapshot on transient read errors.
            }
            lastCheckAt = again
            return cached
        }
    }

    companion object {
        private const val TTL_MS = 1_500L
    }
}
