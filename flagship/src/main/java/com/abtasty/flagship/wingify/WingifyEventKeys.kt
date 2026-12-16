package com.abtasty.flagship.wingify

import com.wingify.Wingify
import com.wingify.models.Settings
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Cached Wingify metric identifiers used to route [com.abtasty.flagship.hits.Hit] traffic.
 * Mirrors [com.abtasty.flagship.visitor.VisitorDelegate.wingifyFeatureKeys] for conversions:
 * if [isWingifyEvent] is true → Wingify `trackEvent`; otherwise → AB Tasty batch.
 */
object WingifyEventKeys {

    private const val KEY_FEATURES = "features"
    private const val KEY_HOLDOUTS = "holdouts"
    private const val KEY_METRICS = "metrics"
    private const val KEY_IDENTIFIER = "identifier"
    private const val EMPTY = ""

    private val keys: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap())

    fun isWingifyEvent(eventName: String): Boolean {
        if (eventName.isEmpty()) return false
        return keys.contains(eventName)
    }

    fun snapshot(): Set<String> = keys.toSet()

    fun clear() {
        keys.clear()
    }

    /**
     * Replaces the cached metric set. Used after settings load and in tests.
     */
    fun replaceAll(eventNames: Collection<String>) {
        keys.clear()
        eventNames.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { keys.add(it) }
    }

    /**
     * Refreshes metric ownership from the client's current settings.
     *
     * The parsed native [Settings] model is not publicly reachable (`getProcessedSettings` is
     * mangled by R8 and Gson is a runtime-only dependency), so the payload the SDK holds is read
     * through [com.wingify.WingifyClient.getSettings] -- the same JSON the SDK parsed. Field names
     * must therefore match the SDK's `@SerializedName` annotations.
     */
    fun refreshFromClient(client: Wingify) {
        val raw = client.settings ?: return
        try {
            replaceAll(extractFromSettingsJson(raw))
        } catch (_: Exception) {
            // keep previous keys
        }
    }

    /**
     * Reads metric identifiers from an already-parsed native [Settings] model.
     * Preferred wherever the model is available (tests, future SDK APIs).
     */
    fun extractFromSettings(settings: Settings): Set<String> {
        val result = LinkedHashSet<String>()
        settings.features.orEmpty().forEach { feature ->
            feature.metrics.orEmpty().forEach { metric ->
                metric.identifier?.trim()?.takeIf { it.isNotEmpty() }?.let { result.add(it) }
            }
        }
        settings.holdoutGroups.orEmpty().forEach { holdout ->
            holdout.metrics.orEmpty().forEach { metric ->
                metric.identifier.trim().takeIf { it.isNotEmpty() }?.let { result.add(it) }
            }
        }
        return result
    }

    /**
     * Parses the settings payload for `features[].metrics[].identifier` and
     * `holdouts[].metrics[].identifier`, the same places [extractFromSettings] reads.
     */
    fun extractFromSettingsJson(raw: String): Set<String> {
        val result = LinkedHashSet<String>()
        val root = JSONObject(raw)
        collectMetricIdentifiers(root.optJSONArray(KEY_FEATURES), result)
        collectMetricIdentifiers(root.optJSONArray(KEY_HOLDOUTS), result)
        return result
    }

    private fun collectMetricIdentifiers(items: org.json.JSONArray?, into: MutableSet<String>) {
        if (items == null) return
        for (i in 0 until items.length()) {
            val metrics = items.optJSONObject(i)?.optJSONArray(KEY_METRICS) ?: continue
            for (j in 0 until metrics.length()) {
                val identifier = metrics.optJSONObject(j)?.optString(KEY_IDENTIFIER, EMPTY)?.trim()
                if (!identifier.isNullOrEmpty()) into.add(identifier)
            }
        }
    }
}
