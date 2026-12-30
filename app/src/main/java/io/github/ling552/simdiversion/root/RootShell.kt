package io.github.ling552.simdiversion.root

import java.util.concurrent.TimeUnit

/**
 * Minimal root shell bridge. Every call runs `su -c sh` with a fixed script on stdin;
 * nothing from user input is ever concatenated into a command line.
 */
object RootShell {
    data class Result(val code: Int, val out: String, val err: String) {
        val ok: Boolean get() = code == 0
    }

    fun run(script: String, timeoutMs: Long = 20_000L): Result {
        var proc: Process? = null
        return try {
            val pb = ProcessBuilder("su", "-c", "sh")
            pb.redirectErrorStream(false)
            proc = pb.start()
            val stdin = proc.outputStream
            Thread {
                runCatching {
                    stdin.write(script.toByteArray(Charsets.UTF_8))
                    stdin.write("\nexit\n".toByteArray(Charsets.UTF_8))
                    stdin.flush()
                }
                runCatching { stdin.close() }
            }.apply { isDaemon = true }.start()

            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread { runCatching { proc.inputStream.bufferedReader().forEachLine { out.append(it).append('\n') } } }
            val t2 = Thread { runCatching { proc.errorStream.bufferedReader().forEachLine { err.append(it).append('\n') } } }
            t1.isDaemon = true
            t2.isDaemon = true
            t1.start()
            t2.start()
            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroy()
                return Result(-1, out.toString(), "timeout")
            }
            t1.join(1500)
            t2.join(1500)
            Result(proc.exitValue(), out.toString(), err.toString())
        } catch (t: Throwable) {
            Result(-2, "", t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { proc?.destroy() }
        }
    }

    fun isRoot(): Boolean = run("id", 8_000).out.contains("uid=0")
}
