package com.abtasty.flagship.wingify

import com.abtasty.flagship.model.CampaignMetadata
import com.abtasty.flagship.model.FlagMetadata
import com.abtasty.flagship.model.VariationGroupMetadata
import com.abtasty.flagship.model.VariationMetadata
import com.abtasty.flagship.model._Flag
import com.wingify.models.user.GetFlag

/**
 * Maps a Wingify [GetFlag] result into an internal [_Flag].
 */
object WingifyFlagAdapter {

    fun map(featureKey: String, getFlag: GetFlag): _Flag? {
        // Disabled / holdout features keep a null-valued stub so `value()` still calls
        // exposeResult and the deferred impression is not lost. Empty metadata keeps
        // `exists()` / `status()` reporting NOT_FOUND.
        if (!getFlag.isEnabled()) return _Flag(featureKey, null, FlagMetadata.EmptyFlagMetadata())

        val variables = getFlag.getVariables()
        val variablesMap = LinkedHashMap<String, Any>()
        for (variable in variables) {
            val variableKey = variable["key"] as? String ?: continue
            if (variableKey.isEmpty()) continue
            val variableValue = variable["value"] ?: continue
            variablesMap[variableKey] = variableValue
        }

        val value: Any = when {
            variablesMap.containsKey(featureKey) -> variablesMap[featureKey]!!
            variables.isNotEmpty() -> {
                val firstValue = variables.first()["value"]
                if (firstValue != null) firstValue
                else return null
            }
            else -> {
                val missing = Any()
                val fallback = getFlag.getVariable(featureKey, missing)
                if (fallback === missing) return null
                variablesMap[featureKey] = fallback
                fallback
            }
        }

        // Always expose the primary value under the feature key so
        // `value(featureKey, default)` resolves the primary value when the key matches the feature.
        if (variablesMap[featureKey] == null) {
            variablesMap[featureKey] = value
        }

        val metadata = FlagMetadata(
            VariationMetadata(
                "0",
                "0",
                false,
                100,
                VariationGroupMetadata(
                    featureKey,
                    featureKey,
                    CampaignMetadata(
                        featureKey,
                        featureKey,
                        "wingify",
                        featureKey
                    )
                )
            )
        )

        return _Flag(featureKey, value, metadata, variablesMap)
    }
}
