package io.github.ling552.simdiversion.data

import android.content.Context
import android.content.pm.ApplicationInfo

data class AppEntry(
    val packageName: String,
    val label: String,
    val uid: Int,
    val isSystem: Boolean,
)

object AppListRepository {
    fun load(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val infos = try {
            pm.getInstalledApplications(0)
        } catch (t: Throwable) {
            return emptyList()
        }
        val self = context.packageName
        return infos.asSequence()
            .filter { it.packageName != self }
            .map { info ->
                val label = try {
                    pm.getApplicationLabel(info).toString()
                } catch (t: Throwable) {
                    info.packageName
                }
                AppEntry(
                    packageName = info.packageName,
                    label = label.ifBlank { info.packageName },
                    uid = info.uid,
                    isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                )
            }
            .sortedWith(compareBy<AppEntry> { it.isSystem }.thenBy { it.label.lowercase() })
            .toList()
    }
}
