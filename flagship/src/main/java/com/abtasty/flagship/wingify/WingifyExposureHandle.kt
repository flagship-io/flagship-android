package com.abtasty.flagship.wingify

import com.abtasty.flagship.visitor.VisitorDelegate
import com.wingify.models.user.GetFlag

/**
 * Deferred Wingify exposure handle retained after [com.wingify.WingifyClient.fetchFlags].
 * Tests may inject fakes; production wraps [GetFlag.exposeResult].
 */
fun interface WingifyExposureHandle {
    fun exposeResult(): Boolean

    companion object {
        fun from(getFlag: GetFlag): WingifyExposureHandle =
            WingifyExposureHandle { getFlag.exposeResult() }
    }
}

/**
 * Sends one deferred exposure.
 *
 * Falls back to `WingifyClient.exposeResult(featureKey, context)` when no live handle is retained
 * (process death): the SDK rebuilds the decision from local storage.
 */
internal fun exposeWingifyFlag(visitor: VisitorDelegate, featureKey: String): Boolean {
    val handle = visitor.wingifyGetFlags[featureKey]
    return try {
        if (handle != null) {
            handle.exposeResult()
        } else {
            val client = WingifyInitCoordinator.client() ?: return false
            client.exposeResult(featureKey, WingifyContextMapper.makeContext(visitor))
        }
    } catch (e: Exception) {
        false
    }
}
