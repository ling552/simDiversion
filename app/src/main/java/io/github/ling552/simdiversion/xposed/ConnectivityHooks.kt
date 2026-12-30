package io.github.ling552.simdiversion.xposed

import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.util.SparseArray
import io.github.ling552.simdiversion.Core
import io.github.ling552.simdiversion.data.RuleSnapshot
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Hooks ConnectivityService inside system_server so that apps whose UID is routed to the
 * secondary SIM also *see* the secondary network as their active/default network.
 *
 * The real packet steering is done by the root daemon (ip rule); this class only corrects
 * the framework's view. Every hook falls back to the original method on any error.
 */
internal class ConnectivityHooks(private val module: XposedModule) {

    @Volatile
    var isInstalled: Boolean = false
        private set

    @Volatile
    var hookCount: Int = 0
        private set

    @Volatile
    var hookedNames: List<String> = emptyList()
        private set

    @Volatile
    var resolvedClassName: String = ""
        private set

    @Volatile
    var resolvedClassLoaderName: String = ""
        private set

    private val snapshot = SnapshotCache()
    private val fieldLookup = ConcurrentHashMap<String, Field?>()
    private val registryFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()
    private val installing = Any()

    fun installWith(loader: ClassLoader): Boolean {
        if (isInstalled) return true
        for (name in CS_CLASS_CANDIDATES) {
            try {
                val cls = Class.forName(name, false, loader)
                if (installOn(cls)) return true
            } catch (_: ClassNotFoundException) {
                // Try the next candidate name.
            } catch (t: Throwable) {
                module.log(android.util.Log.WARN, TAG, "resolve $name failed: ${t.message}")
            }
        }
        return false
    }

    fun installOn(cls: Class<*>): Boolean {
        synchronized(installing) {
            if (isInstalled) return true
            val names = ArrayList<String>()
            var count = 0

            val defaultMethod = cls.declaredMethods.firstOrNull {
                it.name == "getDefaultNetworkForUid" &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            if (defaultMethod != null && hookDefaultNetworkForUid(defaultMethod)) {
                count++
                names.add("getDefaultNetworkForUid")
            }

            val activeMethod = cls.declaredMethods.firstOrNull {
                it.name == "getActiveNetworkForUidInternal" &&
                    it.parameterTypes.size == 2 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[1] == Boolean::class.javaPrimitiveType
            }
            if (activeMethod != null && hookActiveNetworkForUid(activeMethod)) {
                count++
                names.add("getActiveNetworkForUidInternal")
            }

            if (count > 0) {
                resolvedClassName = cls.name
                resolvedClassLoaderName = cls.classLoader?.javaClass?.name ?: "boot"
                hookCount = count
                hookedNames = names.toList()
                isInstalled = true
                module.log(android.util.Log.INFO, TAG, "installed $count hook(s) on ${cls.name}: $names")
            }
            return isInstalled
        }
    }

    private fun hookDefaultNetworkForUid(method: java.lang.reflect.Method): Boolean {
        return try {
            method.isAccessible = true
            module.deoptimize(method)
            module.hook(method).intercept { chain ->
                try {
                    val uid = chain.getArg(0) as Int
                    val snap = snapshot.current()
                    if (snap != null && snap.active && snap.uids.contains(uid)) {
                        val agent = findAgent(chain.thisObject, snap)
                        if (agent != null) return@intercept agent
                    }
                } catch (t: Throwable) {
                    module.log(android.util.Log.WARN, TAG, "getDefaultNetworkForUid hook: ${t.message}")
                }
                chain.proceed()
            }
            true
        } catch (t: Throwable) {
            module.log(android.util.Log.WARN, TAG, "cannot hook getDefaultNetworkForUid: ${t.message}")
            false
        }
    }

    private fun hookActiveNetworkForUid(method: java.lang.reflect.Method): Boolean {
        return try {
            method.isAccessible = true
            module.deoptimize(method)
            module.hook(method).intercept { chain ->
                try {
                    val uid = chain.getArg(0) as Int
                    val snap = snapshot.current()
                    if (snap != null && snap.active && snap.uids.contains(uid)) {
                        val agent = findAgent(chain.thisObject, snap)
                        val network = agent?.let { fieldValue(it, "network") } as? Network
                        if (network != null) return@intercept network
                    }
                } catch (t: Throwable) {
                    module.log(android.util.Log.WARN, TAG, "getActiveNetworkForUidInternal hook: ${t.message}")
                }
                chain.proceed()
            }
            true
        } catch (t: Throwable) {
            module.log(android.util.Log.WARN, TAG, "cannot hook getActiveNetworkForUidInternal: ${t.message}")
            false
        }
    }

    // ------------------------------------------------------------- NetworkAgentInfo lookup

    private fun findAgent(service: Any, snap: RuleSnapshot): Any? {
        val iface = snap.iface ?: return null
        for (agent in agentsOf(service)) {
            val network = fieldValue(agent, "network") as? Network
            if (snap.netId >= 0 && network != null && netIdOf(network) == snap.netId) return agent
            val lp = fieldValue(agent, "linkProperties") as? LinkProperties
            if (lp?.interfaceName == iface) {
                val nc = fieldValue(agent, "networkCapabilities") as? NetworkCapabilities
                if (nc == null || nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return agent
            }
        }
        return null
    }

    private fun agentsOf(service: Any): List<Any> {
        val out = ArrayList<Any>()
        for (f in registryFields(service.javaClass)) {
            try {
                when (val v = f.get(service)) {
                    null -> Unit
                    is SparseArray<*> -> synchronized(v) {
                        for (i in 0 until v.size()) v.valueAt(i)?.let { out.add(it) }
                    }
                    is Map<*, *> -> for (x in v.values) if (x != null) out.add(x)
                    is Collection<*> -> for (x in v) if (x != null) out.add(x)
                }
            } catch (_: Throwable) {
            }
        }
        return out
    }

    private fun registryFields(cls: Class<*>): List<Field> = registryFieldsCache.getOrPut(cls) {
        val all = generateSequence(cls) { it.superclass }
            .takeWhile { it != Any::class.java }
            .flatMap { it.declaredFields.asSequence() }
            .filter { !Modifier.isStatic(it.modifiers) }
            .toList()
        val named = all.filter { it.name == "mNetworkForNetId" || it.name == "mNetworkAgentInfos" }
        val chosen = if (named.isNotEmpty()) named else all.filter {
            SparseArray::class.java.isAssignableFrom(it.type) || Map::class.java.isAssignableFrom(it.type)
        }
        chosen.onEach { runCatching { it.isAccessible = true } }.toList()
    }

    private fun fieldValue(target: Any, name: String): Any? {
        val key = target.javaClass.name + "#" + name
        val field = fieldLookup.getOrPut(key) {
            generateSequence(target.javaClass) { it.superclass }
                .takeWhile { it != Any::class.java }
                .flatMap { it.declaredFields.asSequence() }
                .firstOrNull { it.name == name }
                ?.also { runCatching { it.isAccessible = true } }
        }
        return try {
            field?.get(target)
        } catch (_: Throwable) {
            null
        }
    }

    private fun netIdOf(network: Network): Int {
        val v = fieldValue(network, "netId")
        return (v as? Int) ?: -1
    }

    companion object {
        const val TAG = "SimDiversion-Hook"

        val CS_CLASS_CANDIDATES = listOf(
            "android.net.connectivity.com.android.server.ConnectivityService",
            "com.android.server.ConnectivityService",
        )

        @Suppress("unused")
        val PREF_UID = Core.PREF_UID
    }
}
