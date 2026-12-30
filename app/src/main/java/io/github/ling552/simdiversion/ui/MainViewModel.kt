package io.github.ling552.simdiversion.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.ling552.simdiversion.Core
import io.github.ling552.simdiversion.control.DaemonController
import io.github.ling552.simdiversion.data.AppConfig
import io.github.ling552.simdiversion.data.AppEntry
import io.github.ling552.simdiversion.data.AppListRepository
import io.github.ling552.simdiversion.data.ConfigStore
import io.github.ling552.simdiversion.data.DaemonStatus
import io.github.ling552.simdiversion.data.HookStatus
import io.github.ling552.simdiversion.data.RuleSnapshot
import io.github.ling552.simdiversion.root.RootShell
import io.github.ling552.simdiversion.sim.SimInfo
import io.github.ling552.simdiversion.sim.SimRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class UiState(
    val loading: Boolean = true,
    val config: AppConfig = AppConfig(),
    val sims: List<SimInfo> = emptyList(),
    val apps: List<AppEntry> = emptyList(),
    val hasPhonePermission: Boolean = false,
    val rootOk: Boolean? = null,
    val daemon: DaemonStatus? = null,
    val rules: RuleSnapshot? = null,
    val daemonAlive: Boolean = false,
    val hook: HookStatus? = null,
    val diagnostics: Map<String, String>? = null,
    val busy: Boolean = false,
    val lastRefreshAt: Long = 0L,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = ConfigStore(app)
    private val controller = DaemonController(app)
    private val applyMutex = Mutex()

    private val _ui = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _ui.asStateFlow()

    @Volatile
    private var lastDesiredWriteAt = 0L

    @Volatile
    private var lastHealAt = 0L

    init {
        _ui.update { it.copy(config = store.load()) }
        viewModelScope.launch { refreshInternal(full = true) }
    }

    fun onPhonePermission(granted: Boolean) {
        _ui.update { it.copy(hasPhonePermission = granted) }
        viewModelScope.launch { loadSimsAndApps() }
    }

    fun refresh() {
        viewModelScope.launch { refreshInternal(full = false) }
    }

    private suspend fun refreshInternal(full: Boolean) {
        val app = getApplication<Application>()
        if (full) {
            val granted = app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED
            val root = withContext(Dispatchers.IO) { RootShell.isRoot() }
            _ui.update { it.copy(hasPhonePermission = granted, rootOk = root) }
            loadSimsAndApps()
        }
        refreshStatusFromRoot()
        healIfNeeded()
    }

    private suspend fun refreshStatusFromRoot() {
        val hook = readHookStatus()
        val st = withContext(Dispatchers.IO) { runCatching { controller.readState() }.getOrNull() }
        _ui.update {
            it.copy(
                loading = false,
                hook = hook,
                daemon = st?.daemon,
                rules = st?.rules,
                daemonAlive = st?.alive ?: false,
                lastRefreshAt = System.currentTimeMillis(),
            )
        }
    }

    private suspend fun loadSimsAndApps() {
        val app = getApplication<Application>()
        val pair = withContext(Dispatchers.IO) {
            runCatching { SimRepository.load(app) to AppListRepository.load(app) }
                .getOrDefault(emptyList<SimInfo>() to emptyList<AppEntry>())
        }
        _ui.update { it.copy(sims = pair.first, apps = pair.second) }

        val cfg = _ui.value.config
        val sims = pair.first
        if (sims.isNotEmpty()) {
            val stillValid = sims.any { it.subId == cfg.targetSubId } || sims.any { it.slotIndex == cfg.targetSlot }
            if (!stillValid) {
                val pick = sims.firstOrNull { !it.isDefaultData } ?: sims.first()
                val updated = cfg.copy(targetSubId = pick.subId, targetSlot = pick.slotIndex)
                _ui.update { it.copy(config = updated) }
                store.save(updated)
                if (updated.enabled) {
                    withContext(Dispatchers.IO) {
                        applyMutex.withLock {
                            controller.writeDesired(updated, computedUids(), installBoot = true)
                            lastDesiredWriteAt = System.currentTimeMillis()
                            controller.ensureDaemon()
                        }
                    }
                }
            }
        }
    }

    private fun computedUids(): List<Int> {
        val map = _ui.value.apps.associate { it.packageName to it.uid }
        return _ui.value.config.packages.mapNotNull { map[it] }.filter { it in 0..Core.MAX_UID }.distinct().sorted()
    }

    private fun readHookStatus(): HookStatus? = try {
        val ctx = getApplication<Application>()
        HookStatus.fromJson(Settings.Global.getString(ctx.contentResolver, Core.HOOK_STATUS_KEY))
    } catch (t: Throwable) {
        null
    }

    private suspend fun healIfNeeded() {
        val s = _ui.value
        val rootOk = s.rootOk == true
        if (!rootOk) return
        val now = System.currentTimeMillis()
        try {
            if (s.config.enabled) {
                val needStart = !s.daemonAlive && now - lastHealAt > 10_000L
                val uids = computedUids()
                val appsKnown = s.apps.isNotEmpty() || s.config.packages.isEmpty()
                val daemonUids = s.daemon?.uids
                val staleUids = s.daemonAlive && appsKnown && daemonUids != null && daemonUids != uids &&
                    now - lastDesiredWriteAt > 4_000L
                if (needStart) {
                    lastHealAt = now
                    withContext(Dispatchers.IO) {
                        applyMutex.withLock {
                            controller.writeDesired(s.config, uids, installBoot = true)
                            lastDesiredWriteAt = System.currentTimeMillis()
                            controller.ensureDaemon()
                        }
                    }
                    delay(600)
                    refreshStatusFromRoot()
                } else if (staleUids) {
                    withContext(Dispatchers.IO) {
                        applyMutex.withLock {
                            controller.writeDesired(s.config, uids, installBoot = true)
                            lastDesiredWriteAt = System.currentTimeMillis()
                        }
                    }
                }
            } else if (s.daemonAlive && now - lastHealAt > 5_000L) {
                lastHealAt = now
                withContext(Dispatchers.IO) { applyMutex.withLock { controller.stopDaemon() } }
                refreshStatusFromRoot()
            }
        } catch (_: Throwable) {
        }
    }

    fun updateConfig(transform: (AppConfig) -> AppConfig) {
        val old = _ui.value.config
        val new = transform(old).let {
            it.copy(packages = it.packages.distinct().sorted(), mode = AppConfig.sanitizeMode(it.mode))
        }
        if (new == old) return
        _ui.update { it.copy(config = new) }
        store.save(new)
        viewModelScope.launch {
            _ui.update { it.copy(busy = true) }
            try {
                withContext(Dispatchers.IO) {
                    applyMutex.withLock { applyToRoot(old, new) }
                }
                delay(450)
                refreshStatusFromRoot()
                healIfNeeded()
            } catch (_: Throwable) {
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    private fun applyToRoot(old: AppConfig, new: AppConfig) {
        val installBoot = new.enabled || old.enabled || new.packages.isNotEmpty()
        controller.writeDesired(new, computedUids(), installBoot)
        lastDesiredWriteAt = System.currentTimeMillis()
        if (new.enabled && !old.enabled) {
            controller.ensureDaemon()
        } else if (!new.enabled && old.enabled) {
            controller.stopDaemon()
        }
    }

    fun setEnabled(enabled: Boolean) = updateConfig { it.copy(enabled = enabled) }

    fun selectTarget(sim: SimInfo) = updateConfig { it.copy(targetSlot = sim.slotIndex, targetSubId = sim.subId) }

    fun togglePackage(pkg: String) = updateConfig { c ->
        if (pkg in c.packages) c.copy(packages = c.packages - pkg) else c.copy(packages = c.packages + pkg)
    }

    fun setPackages(packages: List<String>) = updateConfig { it.copy(packages = packages) }

    fun setMode(mode: String) = updateConfig { it.copy(mode = mode) }

    fun setWifiBypass(v: Boolean) = updateConfig { it.copy(wifiBypass = v) }

    fun setLanBypass(v: Boolean) = updateConfig { it.copy(lanBypass = v) }

    fun setFailClosed(v: Boolean) = updateConfig { it.copy(failClosed = v) }

    fun clearRules() = updateConfig { it.copy(enabled = false, packages = emptyList()) }

    fun stopAndCleanup() {
        viewModelScope.launch {
            _ui.update { it.copy(busy = true) }
            try {
                withContext(Dispatchers.IO) { applyMutex.withLock { controller.stopDaemon() } }
                delay(300)
                refreshStatusFromRoot()
            } catch (_: Throwable) {
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    fun runDiagnostics() {
        viewModelScope.launch {
            _ui.update { it.copy(busy = true) }
            try {
                val iface = _ui.value.daemon?.iface?.takeIf { it.isNotEmpty() }
                val sections = withContext(Dispatchers.IO) { controller.diagnostics(iface) }
                _ui.update { it.copy(diagnostics = sections) }
            } catch (_: Throwable) {
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }
}
