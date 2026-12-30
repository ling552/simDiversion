package io.github.ling552.simdiversion.root

import io.github.ling552.simdiversion.Core

/** Builders for every root script the app runs. All content is static except validated paths. */
object RootOps {
    private const val D = Core.DIR
    private const val DESIRED_EOF = "SIMDIV_DESIRED_EOF_91c2"

    /** Writes desired.json (via a heredoc, so no user string ever hits a command line). */
    fun writeDesiredScript(desiredJson: String, installBoot: Boolean): String = buildString {
        appendLine("mkdir -p $D 2>/dev/null")
        appendLine("chmod 0755 $D 2>/dev/null")
        appendLine("cat > $D/desired.json.tmp <<'$DESIRED_EOF'")
        appendLine(desiredJson.replace("\n", " "))
        appendLine(DESIRED_EOF)
        appendLine("chmod 0644 $D/desired.json.tmp 2>/dev/null && mv -f $D/desired.json.tmp $D/desired.json")
        if (installBoot) append(BootScript.installScript())
        appendLine("exit 0")
    }

    private fun restoreCompatLines(): String = """
if [ -f $D/compat.applied ]; then
  orig=${'$'}(cat $D/compat.orig 2>/dev/null)
  setprop ${Core.COMPAT_PROP} "${'$'}orig" 2>/dev/null
  rm -f $D/compat.applied
fi
""".trimIndent()

    fun startDaemonScript(apkPath: String): String {
        val safeApk = apkPath.replace("'", "")
        return buildString {
            appendLine("DIR=$D")
            appendLine("PIDF=${'$'}DIR/daemon.pid")
            appendLine("if [ -f ${'$'}PIDF ]; then")
            appendLine("  old=${'$'}(cat ${'$'}PIDF 2>/dev/null)")
            appendLine("  if [ -n \"${'$'}old\" ] && [ -r /proc/${'$'}old/cmdline ] && tr '\\0' ' ' < /proc/${'$'}old/cmdline | grep -q SecondarySimDaemon; then exit 0; fi")
            appendLine("  rm -f ${'$'}PIDF")
            appendLine("fi")
            appendLine("mkdir -p ${'$'}DIR")
            appendLine("chmod 0755 ${'$'}DIR 2>/dev/null")
            RuleScript.cleanupLines().forEach { appendLine(it) }
            appendLine(restoreCompatLines())
            appendLine("rm -f ${'$'}DIR/rules.json ${'$'}DIR/daemon.json")
            appendLine("if command -v setsid >/dev/null 2>&1; then")
            appendLine("  CLASSPATH='$safeApk' setsid nohup app_process /system/bin ${Core.DAEMON_CLASS} >> ${'$'}DIR/daemon.log 2>&1 < /dev/null &")
            appendLine("else")
            appendLine("  CLASSPATH='$safeApk' nohup app_process /system/bin ${Core.DAEMON_CLASS} >> ${'$'}DIR/daemon.log 2>&1 < /dev/null &")
            appendLine("fi")
            appendLine("echo ${'$'}! > ${'$'}DIR/daemon.pid")
            appendLine("exit 0")
        }
    }

    fun stopDaemonScript(): String = buildString {
        appendLine("DIR=$D")
        appendLine("PIDF=${'$'}DIR/daemon.pid")
        appendLine("if [ -f ${'$'}PIDF ]; then")
        appendLine("  pid=${'$'}(cat ${'$'}PIDF 2>/dev/null)")
        appendLine("  if [ -n \"${'$'}pid\" ] && [ -r /proc/${'$'}pid/cmdline ] && tr '\\0' ' ' < /proc/${'$'}pid/cmdline | grep -q SecondarySimDaemon; then")
        appendLine("    kill -TERM ${'$'}pid 2>/dev/null")
        appendLine("    i=0")
        appendLine("    while [ -d /proc/${'$'}pid ] && [ ${'$'}i -lt 30 ]; do sleep 0.1; i=${'$'}((i+1)); done")
        appendLine("    kill -9 ${'$'}pid 2>/dev/null")
        appendLine("  fi")
        appendLine("fi")
        appendLine("rm -f ${'$'}PIDF")
        RuleScript.cleanupLines().forEach { appendLine(it) }
        appendLine(restoreCompatLines())
        appendLine("rm -f ${'$'}DIR/rules.json ${'$'}DIR/daemon.json")
        appendLine("exit 0")
    }

    /** One round trip that returns daemon.json, rules.json and whether the daemon is alive. */
    fun readStateScript(): String = """
D=$D
echo '===DAEMON==='
cat ${'$'}D/daemon.json 2>/dev/null
echo ''
echo '===RULES==='
cat ${'$'}D/rules.json 2>/dev/null
echo ''
echo '===ALIVE==='
pid=${'$'}(cat ${'$'}D/daemon.pid 2>/dev/null)
if [ -n "${'$'}pid" ] && [ -r /proc/${'$'}pid/cmdline ]; then
  tr '\0' ' ' < /proc/${'$'}pid/cmdline
  echo ''
  echo "${'$'}pid"
else
  echo 'dead'
fi
echo '===END==='
""".trimIndent()

    fun diagnosticsScript(iface: String?): String = buildString {
        appendLine("echo '===DEVICE==='")
        appendLine("echo \"manufacturer=${'$'}(getprop ro.product.manufacturer)\"")
        appendLine("echo \"model=${'$'}(getprop ro.product.model)\"")
        appendLine("echo \"android=${'$'}(getprop ro.build.version.release)\"")
        appendLine("echo \"sdk=${'$'}(getprop ro.build.version.sdk)\"")
        appendLine("echo \"build=${'$'}(getprop ro.build.display.id)\"")
        appendLine("echo \"fingerprint=${'$'}(getprop ro.build.fingerprint)\"")
        appendLine("echo '===ROOT==='")
        appendLine("id")
        appendLine("echo '===PROPS==='")
        appendLine("echo \"dualdata_status=${'$'}(getprop ${Core.COMPAT_PROP})\"")
        appendLine("echo \"boot_completed=${'$'}(getprop sys.boot_completed)\"")
        appendLine("echo '===IPRULE4==='")
        appendLine("/system/bin/ip rule show 2>/dev/null")
        appendLine("echo '===IPRULE6==='")
        appendLine("/system/bin/ip -6 rule show 2>/dev/null")
        val safeIface = iface?.takeIf { Core.IFACE_REGEX.matches(it) }
        if (safeIface != null) {
            appendLine("echo '===ROUTETABLE4==='")
            appendLine("/system/bin/ip route show table $safeIface 2>/dev/null")
            appendLine("echo '===ROUTETABLE6==='")
            appendLine("/system/bin/ip -6 route show table $safeIface 2>/dev/null")
        }
        appendLine("echo '===END==='")
    }

    /** Parses a `===MARKER===` separated output into a map of marker -> body. */
    fun parseSections(output: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var key: String? = null
        val sb = StringBuilder()
        for (line in output.lineSequence()) {
            val m = Regex("^===([A-Z0-9_]+)===$").matchEntire(line.trim())
            if (m != null) {
                if (key != null) result[key] = sb.toString().trim()
                key = m.groupValues[1]
                sb.setLength(0)
            } else if (key != null) {
                sb.appendLine(line)
            }
        }
        if (key != null) result[key] = sb.toString().trim()
        return result
    }
}
