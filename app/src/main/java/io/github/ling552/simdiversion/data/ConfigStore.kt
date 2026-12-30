package io.github.ling552.simdiversion.data

import android.content.Context

class ConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("simdiversion_config", Context.MODE_PRIVATE)

    fun load(): AppConfig = AppConfig.fromJson(prefs.getString(KEY, null))

    fun save(config: AppConfig) {
        prefs.edit().putString(KEY, config.toJson()).apply()
    }

    companion object {
        private const val KEY = "config"
    }
}
