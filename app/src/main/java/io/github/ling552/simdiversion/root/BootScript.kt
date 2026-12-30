package io.github.ling552.simdiversion.root

/** Content of `/data/adb/service.d/01-simdiversion.sh`, installed by the app with root. */
object BootScript {
    val CONTENT: String = """
#!/system/bin/sh
# simDiversion boot helper. Managed by the app; removes itself after uninstall.
MOD=io.github.ling552.simdiversion
DIR=/data/system/simdiversion
IP=/system/bin/ip
(
  i=0
  while [ "${'$'}(getprop sys.boot_completed)" != "1" ] && [ ${'$'}i -lt 450 ]; do
    sleep 2
    i=${'$'}((i+1))
  done
  sleep 4
  apk=${'$'}(pm path ${'$'}MOD 2>/dev/null | head -n 1 | cut -d: -f2)
  if [ -z "${'$'}apk" ] || [ ! -f "${'$'}apk" ]; then
    rm -rf ${'$'}DIR
    rm -f /data/adb/service.d/01-simdiversion.sh
    exit 0
  fi
  [ -f ${'$'}DIR/desired.json ] || exit 0
  grep -q '"enabled":true' ${'$'}DIR/desired.json || exit 0
  if [ -f ${'$'}DIR/daemon.pid ]; then
    old=${'$'}(cat ${'$'}DIR/daemon.pid 2>/dev/null)
    if [ -n "${'$'}old" ] && [ -r /proc/${'$'}old/cmdline ] && tr '\0' ' ' < /proc/${'$'}old/cmdline | grep -q SecondarySimDaemon; then
      exit 0
    fi
    rm -f ${'$'}DIR/daemon.pid
  fi
  while ${'$'}IP rule del pref 14420 2>/dev/null; do :; done
  while ${'$'}IP -6 rule del pref 14420 2>/dev/null; do :; done
  while ${'$'}IP rule del pref 14520 2>/dev/null; do :; done
  while ${'$'}IP -6 rule del pref 14520 2>/dev/null; do :; done
  if command -v setsid >/dev/null 2>&1; then
    CLASSPATH="${'$'}apk" setsid nohup app_process /system/bin io.github.ling552.simdiversion.cellular.SecondarySimDaemon >> ${'$'}DIR/daemon.log 2>&1 < /dev/null &
  else
    CLASSPATH="${'$'}apk" nohup app_process /system/bin io.github.ling552.simdiversion.cellular.SecondarySimDaemon >> ${'$'}DIR/daemon.log 2>&1 < /dev/null &
  fi
  echo ${'$'}! > ${'$'}DIR/daemon.pid
) >/dev/null 2>&1 &
exit 0
""".trimStart()

    private const val DELIM = "SIMDIV_BOOT_EOF_7f3a"

    /** Root script that (re)writes the boot script; tolerates systems without /data/adb. */
    fun installScript(): String = buildString {
        appendLine("mkdir -p /data/adb/service.d 2>/dev/null")
        appendLine("if [ -d /data/adb ]; then")
        appendLine("cat > /data/adb/service.d/01-simdiversion.sh <<'$DELIM'")
        append(CONTENT)
        if (!CONTENT.endsWith("\n")) appendLine()
        appendLine(DELIM)
        appendLine("chmod 0755 /data/adb/service.d/01-simdiversion.sh")
        appendLine("fi")
    }
}
