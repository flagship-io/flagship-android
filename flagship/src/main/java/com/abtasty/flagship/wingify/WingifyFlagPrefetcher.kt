package com.abtasty.flagship.wingify

import com.abtasty.flagship.model._Flag
import com.abtasty.flagship.utils.FlagshipLogManager
import com.abtasty.flagship.utils.LogManager
import com.abtasty.flagship.visitor.VisitorDelegate

data class WingifyPrefetchResult(
    /** All feature keys from Wingify settings (including disabled). */
    val featureKeys: Set<String>,
    /** Only enabled features mapped to [_Flag]. */
    val flags: Map<String, _Flag>,
    /** Live exposure handles keyed by feature (enabled + disabled). */
    val exposureHandles: Map<String, WingifyExposureHandle>
)

/**
 * Evaluates all Wingify feature keys without enqueueing impressions (`fetchFlags`),
 * and maps enabled results to [_Flag].
 */
object WingifyFlagPrefetcher {

    private const val READY_TIMEOUT_MS = 15_000L

    suspend fun evaluateAllFeatures(visitor: VisitorDelegate): WingifyPrefetchResult {
        val ready = WingifyInitCoordinator.waitUntilReady(READY_TIMEOUT_MS)
        if (!ready) {
            return WingifyPrefetchResult(emptySet(), emptyMap(), emptyMap())
        }

        val client = WingifyInitCoordinator.client()
            ?: return WingifyPrefetchResult(emptySet(), emptyMap(), emptyMap())

        return try {
            // Refresh metric ownership whenever settings-backed evaluation runs.
            WingifyEventKeys.refreshFromClient(client)
            val context = WingifyContextMapper.makeContext(visitor)
            val collection = client.fetchFlags(null, context)
            val featureKeys = collection.keys()
            val flags = LinkedHashMap<String, _Flag>()
            val exposureHandles = LinkedHashMap<String, WingifyExposureHandle>()
            val iterator = collection.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                exposureHandles[entry.key] = WingifyExposureHandle.from(entry.value)
                WingifyFlagAdapter.map(entry.key, entry.value)?.let { flags[entry.key] = it }
            }
            WingifyPrefetchResult(featureKeys, flags, exposureHandles)
        } catch (e: Exception) {
            FlagshipLogManager.log(
                FlagshipLogManager.Tag.FLAGS_FETCH,
                LogManager.Level.ERROR,
                "Wingify fetchFlags failed: ${e.message}"
            )
            WingifyPrefetchResult(emptySet(), emptyMap(), emptyMap())
        }
    }
}
