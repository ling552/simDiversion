package io.github.ling552.simdiversion.sim

import android.content.Context
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager

data class SimInfo(
    val slotIndex: Int,
    val subId: Int,
    val carrier: String,
    val displayName: String,
    val isDefaultData: Boolean,
)

object SimRepository {
    fun load(context: Context): List<SimInfo> {
        val sm = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        val defaultSub = try {
            SubscriptionManager.getDefaultDataSubscriptionId()
        } catch (t: Throwable) {
            -1
        }
        val list: List<SubscriptionInfo> = try {
            sm.activeSubscriptionInfoList ?: emptyList()
        } catch (t: Throwable) {
            return emptyList()
        }
        return list.map { info ->
            SimInfo(
                slotIndex = info.simSlotIndex,
                subId = info.subscriptionId,
                carrier = try {
                    info.carrierName?.toString().orEmpty()
                } catch (t: Throwable) {
                    ""
                },
                displayName = try {
                    info.displayName?.toString().orEmpty()
                } catch (t: Throwable) {
                    ""
                },
                isDefaultData = info.subscriptionId == defaultSub,
            )
        }.sortedBy { it.slotIndex }
    }
}
