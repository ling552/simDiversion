package io.github.ling552.simdiversion

/**
 * Shared constants for the app, the root daemon and the system_server hook.
 * Keep this file free of Android framework / Compose references: it is loaded in
 * system_server (via the Xposed module) and in the app_process daemon as well.
 */
object Core {
    const val DIR = "/data/system/simdiversion"
    const val DESIRED_PATH = "$DIR/desired.json"
    const val DAEMON_PATH = "$DIR/daemon.json"
    const val RULES_PATH = "$DIR/rules.json"
    const val PID_PATH = "$DIR/daemon.pid"
    const val LOG_PATH = "$DIR/daemon.log"
    const val COMPAT_ORIG_PATH = "$DIR/compat.orig"
    const val COMPAT_APPLIED_PATH = "$DIR/compat.applied"

    const val BOOT_SCRIPT_PATH = "/data/adb/service.d/01-simdiversion.sh"

    /** Settings.Global key where the system_server hook publishes its state. */
    const val HOOK_STATUS_KEY = "simdiversion_hook_status"

    /**
     * ip rule preference levels (see netd RouteController priorities):
     * Android 13+ leaves 14000..14999 free, Android 11 has 14000 (output interface,
     * fwmark based) and 15000 (legacy system). MultiRoute uses 14400/14500, so we
     * stay in the same gap but pick adjacent distinct values to coexist.
     */
    const val PREF_LAN = 14420
    const val PREF_UID = 14520

    const val TAG = "SimDiversion"
    const val DAEMON_CLASS = "io.github.ling552.simdiversion.cellular.SecondarySimDaemon"
    const val SOCKET_PREFIX = "simdiversion.daemon."
    const val COMPAT_PROP = "ril.multisim.dualdata_status"

    val IFACE_REGEX = Regex("^[A-Za-z0-9_.-]{1,32}$")
    const val MAX_UID = 199999

    const val PKG = "io.github.ling552.simdiversion"
}
