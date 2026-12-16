package com.abtasty.flagship.wingify

import com.abtasty.flagship.hits.Event
import com.abtasty.flagship.hits.Hit
import com.abtasty.flagship.hits.Transaction
import com.abtasty.flagship.utils.FlagshipConstants
import com.abtasty.flagship.utils.FlagshipLogManager
import com.abtasty.flagship.utils.LogManager
import com.abtasty.flagship.visitor.VisitorDelegate
import com.wingify.models.user.WingifyUserContext

/**
 * Routes Flagship hits to Wingify [com.wingify.WingifyClient.trackEvent] when the event
 * is a configured Wingify metric. PAGE / SCREEN / ITEM and non-metric EVENTs return false
 * so [com.abtasty.flagship.visitor.DefaultStrategy] keeps the AB Tasty path.
 */
object WingifyHitMapper {

    private const val EMPTY = ""
    private const val EVENT_NAME_TRANSACTION = "transaction"

    private const val PROP_CATEGORY = "category"
    private const val PROP_LABEL = "label"
    private const val PROP_VALUE = "value"
    private const val PROP_TRANSACTION_ID = "transactionId"
    private const val PROP_AFFILIATION = "affiliation"
    private const val PROP_REVENUE = "revenue"
    private const val PROP_SHIPPING = "shipping"
    private const val PROP_TAX = "tax"
    private const val PROP_CURRENCY = "currency"
    private const val PROP_PAYMENT_METHOD = "paymentMethod"
    private const val PROP_SHIPPING_METHOD = "shippingMethod"
    private const val PROP_ITEM_COUNT = "itemCount"
    private const val PROP_COUPON = "coupon"

    /**
     * Optional test double for [com.wingify.WingifyClient.trackEvent].
     * Production leaves this null and uses [WingifyInitCoordinator.client].
     */
    @Volatile
    internal var trackEventOverride: ((
        eventName: String,
        context: WingifyUserContext,
        eventProperties: Map<String, Any>
    ) -> Map<String, Boolean>)? = null

    /**
     * @return true when the hit is owned by Wingify (AB Tasty must be skipped), false otherwise.
     */
    fun trackIfWingifyEvent(visitor: VisitorDelegate, hit: Hit<*>): Boolean {
        val eventName = resolveEventName(hit) ?: return false
        if (!WingifyEventKeys.isWingifyEvent(eventName)) return false

        val context = WingifyContextMapper.makeContext(visitor)
        val properties = mapEventProperties(hit)
        val override = trackEventOverride
        if (override != null) {
            try {
                override(eventName, context, properties)
            } catch (e: Exception) {
                FlagshipLogManager.log(
                    FlagshipLogManager.Tag.TRACKING,
                    LogManager.Level.ERROR,
                    "Wingify trackEvent override failed for `$eventName`: ${e.message}"
                )
            }
            return true
        }

        val client = WingifyInitCoordinator.client()
        if (client == null) {
            FlagshipLogManager.log(
                FlagshipLogManager.Tag.TRACKING,
                LogManager.Level.WARNING,
                "Wingify owns event `$eventName` but client is unavailable; skipping AB Tasty."
            )
            return true
        }

        try {
            client.trackEvent(eventName, context, properties)
            FlagshipLogManager.log(
                FlagshipLogManager.Tag.TRACKING,
                LogManager.Level.INFO,
                "Wingify trackEvent sent for `$eventName`."
            )
        } catch (e: Exception) {
            FlagshipLogManager.log(
                FlagshipLogManager.Tag.TRACKING,
                LogManager.Level.ERROR,
                "Wingify trackEvent failed for `$eventName`: ${e.message}"
            )
        }
        // Owned by Wingify → never fall through to AB Tasty (exclusive routing).
        return true
    }

    internal fun resolveEventName(hit: Hit<*>): String? {
        return when (hit) {
            is Event -> hit.data.optString(FlagshipConstants.HitKeyMap.EVENT_ACTION, EMPTY)
                .takeIf { it.isNotEmpty() }
            is Transaction -> EVENT_NAME_TRANSACTION
            else -> null
        }
    }

    internal fun mapEventProperties(hit: Hit<*>): Map<String, Any> {
        return when (hit) {
            is Event -> buildMap {
                hit.data.optString(FlagshipConstants.HitKeyMap.EVENT_CATEGORY, EMPTY)
                    .takeIf { it.isNotEmpty() }
                    ?.let { put(PROP_CATEGORY, it) }
                hit.data.optString(FlagshipConstants.HitKeyMap.EVENT_LABEL, EMPTY)
                    .takeIf { it.isNotEmpty() }
                    ?.let { put(PROP_LABEL, it) }
                if (hit.data.has(FlagshipConstants.HitKeyMap.EVENT_VALUE)) {
                    put(PROP_VALUE, hit.data.optInt(FlagshipConstants.HitKeyMap.EVENT_VALUE))
                }
            }
            is Transaction -> buildMap {
                putOptionalString(hit, FlagshipConstants.HitKeyMap.TRANSACTION_ID, PROP_TRANSACTION_ID)
                putOptionalString(hit, FlagshipConstants.HitKeyMap.TRANSACTION_AFFILIATION, PROP_AFFILIATION)
                putOptionalNumber(hit, FlagshipConstants.HitKeyMap.TRANSACTION_REVENUE, PROP_REVENUE)
                putOptionalNumber(hit, FlagshipConstants.HitKeyMap.TRANSACTION_SHIPPING, PROP_SHIPPING)
                putOptionalNumber(hit, FlagshipConstants.HitKeyMap.TRANSACTION_TAX, PROP_TAX)
                putOptionalString(hit, FlagshipConstants.HitKeyMap.TRANSACTION_CURRENCY, PROP_CURRENCY)
                putOptionalString(hit, FlagshipConstants.HitKeyMap.TRANSACTION_PAYMENT_METHOD, PROP_PAYMENT_METHOD)
                putOptionalString(hit, FlagshipConstants.HitKeyMap.TRANSACTION_SHIPPING_METHOD, PROP_SHIPPING_METHOD)
                if (hit.data.has(FlagshipConstants.HitKeyMap.TRANSACTION_ITEM_COUNT)) {
                    put(PROP_ITEM_COUNT, hit.data.optInt(FlagshipConstants.HitKeyMap.TRANSACTION_ITEM_COUNT))
                }
                putOptionalString(hit, FlagshipConstants.HitKeyMap.TRANSACTION_COUPON, PROP_COUPON)
            }
            else -> emptyMap()
        }
    }

    private fun MutableMap<String, Any>.putOptionalString(hit: Hit<*>, key: String, prop: String) {
        hit.data.optString(key, EMPTY).takeIf { it.isNotEmpty() }?.let { put(prop, it) }
    }

    private fun MutableMap<String, Any>.putOptionalNumber(hit: Hit<*>, key: String, prop: String) {
        if (!hit.data.has(key)) return
        put(prop, hit.data.optDouble(key))
    }
}
