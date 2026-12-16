package com.abtasty.flagship

import com.abtasty.flagship.main.Flagship
import com.abtasty.flagship.main.FlagshipConfig
import com.abtasty.flagship.model.CampaignMetadata
import com.abtasty.flagship.model.FlagMetadata
import com.abtasty.flagship.model.VariationGroupMetadata
import com.abtasty.flagship.model.VariationMetadata
import com.abtasty.flagship.model._Flag
import com.abtasty.flagship.utils.FlagStatus
import com.abtasty.flagship.utils.FlagshipConstants
import com.abtasty.flagship.utils.LogManager
import com.abtasty.flagship.wingify.WingifyContextMapper
import com.abtasty.flagship.wingify.WingifyExposureHandle
import com.abtasty.flagship.wingify.WingifyInitCoordinator
import com.abtasty.flagship.wingify.WingifyVisitorOptions
import com.wingify.models.user.WingifyInitOptions
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert
import org.junit.Test

class FlagshipTestsWingify : AFlagshipTest() {

    private fun wingifyMetadata(featureKey: String): FlagMetadata {
        return FlagMetadata(
            VariationMetadata(
                "0",
                "0",
                false,
                100,
                VariationGroupMetadata(
                    featureKey,
                    featureKey,
                    CampaignMetadata(featureKey, featureKey, "wingify", featureKey)
                )
            )
        )
    }

    private fun abtastyMetadata(key: String): FlagMetadata {
        return FlagMetadata(
            VariationMetadata(
                "var_$key",
                "var_name",
                false,
                100,
                VariationGroupMetadata(
                    "vg_$key",
                    "vg_name",
                    CampaignMetadata("camp_$key", "camp_name", "ab", "slug_$key")
                )
            )
        )
    }

    private fun startSdk() {
        runBlocking {
            Flagship.start(
                getApplication(),
                _ENV_ID_,
                _API_KEY_,
                FlagshipConfig.DecisionApi().build()
            ).await()
        }
        Assert.assertEquals(Flagship.FlagshipStatus.INITIALIZED, Flagship.getStatus())
    }

    private fun interceptDefaults() {
        FlagshipTestsHelper.interceptor()
            .intercept(CAMPAIGNS_URL.format(_ENV_ID_), FlagshipTestsHelper.response("{\"campaigns\":[]}", 200))
            .intercept(ARIANE_URL, FlagshipTestsHelper.response("", 200))
            .intercept(ACTIVATION_URL, FlagshipTestsHelper.response("", 200))
            .intercept(
                ACCOUNT_SETTINGS.format(_ENV_ID_),
                FlagshipTestsHelper.responseFromAssets(getApplication(), "account_settings_full.json", 200)
            )
    }

    @Test
    fun test_wingify_priority_over_abtasty() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_priority", true).build()

        visitor.delegate.flags["price"] = _Flag("price", "abtasty-value", abtastyMetadata("price"))
        visitor.delegate.wingifyFeatureKeys.add("price")
        visitor.delegate.wingifyFlags["price"] = _Flag(
            "price",
            "wingify-value",
            wingifyMetadata("price"),
            mapOf("price" to "wingify-value")
        )
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val flag = visitor.getFlag("price")
        assertEquals("wingify-value", flag.value("default", visitorExposed = false))
        assertEquals("wingify", flag.metadata().campaignType)
        assertTrue(flag.exists())
        assertEquals(FlagStatus.FETCHED, flag.status)
    }

    @Test
    fun test_disabled_wingify_key_no_abtasty_fallback() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_disabled", true).build()

        visitor.delegate.flags["price"] = _Flag("price", "abtasty-value", abtastyMetadata("price"))
        // Known to Wingify but disabled (not present in wingifyFlags)
        visitor.delegate.wingifyFeatureKeys.add("price")
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val flag = visitor.getFlag("price")
        assertEquals("fallback", flag.value("fallback", visitorExposed = false))
        assertFalse(flag.exists())
        assertEquals(FlagStatus.NOT_FOUND, flag.status)
    }

    @Test
    fun test_abtasty_two_arg_value_ignores_variable_key() {
        interceptDefaults()
        startSdk()
        val visitor = Flagship.newVisitor("ab_two_arg", true).build()

        visitor.delegate.flags["color"] = _Flag("color", "red", abtastyMetadata("color"))
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val flag = visitor.getFlag("color")
        assertEquals("red", flag.value("ignored_var", "blue", visitorExposed = false))
        assertEquals("ab", flag.metadata().campaignType)
    }

    @Test
    fun test_wingify_variable_key_lookup() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_vars", true).build()

        visitor.delegate.wingifyFeatureKeys.add("checkout")
        visitor.delegate.wingifyFlags["checkout"] = _Flag(
            "checkout",
            "primary",
            wingifyMetadata("checkout"),
            mapOf(
                "checkout" to "primary",
                "cta" to "Buy now",
                "discount" to 15
            )
        )
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val flag = visitor.getFlag("checkout")
        // Multi-var without variableKey → default (no silent first-variable pick)
        assertEquals("default", flag.value("default", visitorExposed = false))
        assertEquals("Buy now", flag.value("cta", "default-cta", visitorExposed = false))
        assertEquals(15, flag.value("discount", 0, visitorExposed = false))
        assertEquals("missing-default", flag.value("missing", "missing-default", visitorExposed = false))
        // Type mismatch returns default
        assertEquals(0, flag.value("cta", 0, visitorExposed = false))
        // Numeric bridging: Gson delivers Long, callers pass Int/Double
        assertEquals(15, flag.value("discount", 0, visitorExposed = false))
        visitor.delegate.wingifyFlags["checkout"] = _Flag(
            "checkout", 15L, wingifyMetadata("checkout"), mapOf("checkout" to 15L, "discount" to 15L)
        )
        assertEquals(15, flag.value("discount", 0, visitorExposed = false))
        assertEquals(15.0, flag.value("discount", 0.0, visitorExposed = false))
    }

    @Test
    fun test_wingify_unknown_variable_key_logs_like_ios() {
        interceptDefaults()
        val logMessages = mutableListOf<String>()
        runBlocking {
            Flagship.start(
                getApplication(),
                _ENV_ID_,
                _API_KEY_,
                FlagshipConfig.DecisionApi()
                    .withLogManager(object : LogManager() {
                        override fun onLog(level: Level, tag: String, message: String) {
                            logMessages.add(message)
                        }
                    })
                    .build()
            ).await()
        }
        val visitor = Flagship.newVisitor("wingify_unknown_var", true).build()
        visitor.delegate.wingifyFeatureKeys.add("checkout")
        visitor.delegate.wingifyFlags["checkout"] = _Flag(
            "checkout",
            "primary",
            wingifyMetadata("checkout"),
            mapOf("cta" to "Buy now", "discount" to 15)
        )
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val expectedPrefix = FlagshipConstants.Errors.FLAG_WINGIFY_VARIABLE_VALUE_NOT_FOUND.format(
            "wingify_unknown_var",
            "checkout",
            "shiro",
            "default String"
        )
        assertEquals("default String", visitor.getFlag("checkout")
            .value("shiro", "default String", visitorExposed = false))
        assertTrue(logMessages.any { it == expectedPrefix })
    }

    @Test
    fun test_numeric_cast_never_truncates() {
        interceptDefaults()
        startSdk()
        val visitor = Flagship.newVisitor("wingify_numeric", true).build()

        visitor.delegate.wingifyFeatureKeys.add("pricing")
        visitor.delegate.wingifyFlags["pricing"] = _Flag(
            "pricing",
            99.5,
            wingifyMetadata("pricing"),
            mapOf("pricing" to 99.5, "whole" to 15L, "big" to Long.MAX_VALUE)
        )
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)
        val flag = visitor.getFlag("pricing")

        // Fractional value read as Int must not truncate to 99: iOS `as? Int` yields nil → default.
        assertEquals(0, flag.value("pricing", 0, visitorExposed = false))
        // Exact conversions still work.
        assertEquals(15, flag.value("whole", 0, visitorExposed = false))
        assertEquals(15.0, flag.value("whole", 0.0, visitorExposed = false))
        assertEquals(99.5, flag.value("pricing", 0.0, visitorExposed = false))
        assertEquals(99.5f, flag.value("pricing", 0f, visitorExposed = false))
        // Overflow read as Int must not wrap.
        assertEquals(-1, flag.value("big", -1, visitorExposed = false))
        // Non-numeric defaults never accept numbers (iOS: 15 as? Bool/String == nil).
        assertEquals(false, flag.value("whole", false, visitorExposed = false))
        assertEquals("d", flag.value("whole", "d", visitorExposed = false))
    }

    @Test
    fun test_json_string_variable_parsed_during_cast() {
        interceptDefaults()
        startSdk()
        val visitor = Flagship.newVisitor("wingify_jsonstr", true).build()

        // Dashboard JSON variables can arrive as text; iOS parses them inside castFlagValue.
        visitor.delegate.wingifyFeatureKeys.add("jsontest")
        visitor.delegate.wingifyFlags["jsontest"] = _Flag(
            "jsontest",
            "{\"age\":10,\"name\":\"parvesh\"}",
            wingifyMetadata("jsontest"),
            mapOf("jsontest" to "{\"age\":10,\"name\":\"parvesh\"}")
        )
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val result = visitor.getFlag("jsontest")
            .value("jsontest", mapOf("name" to "default"), visitorExposed = false)
        assertEquals("parvesh", (result as Map<*, *>)["name"])
        assertEquals(10, result["age"])
    }

    @Test
    fun test_wingify_variable_key_falls_back_to_primary_value() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_fallback", true).build()

        visitor.delegate.wingifyFeatureKeys.add("checkout")
        // Primary value is the first variable; caller passes the feature key as the variable key
        visitor.delegate.wingifyFlags["checkout"] = _Flag(
            "checkout", "Buy now", wingifyMetadata("checkout"), mapOf("cta" to "Buy now", "discount" to 15)
        )
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val flag = visitor.getFlag("checkout")
        assertEquals("Buy now", flag.value("checkout", "fallback", visitorExposed = false))
        // Single-variable feature: any variable key resolves to the primary value
        visitor.delegate.wingifyFlags["single"] = _Flag(
            "single", "on", wingifyMetadata("single"), mapOf("single" to "on")
        )
        visitor.delegate.wingifyFeatureKeys.add("single")
        assertEquals("on", visitor.getFlag("single").value("whatever", "off", visitorExposed = false))
        // Blank variable key is treated as omitted, not as a lookup
        assertEquals("fallback", flag.value("  ", "fallback", visitorExposed = false))
    }

    @Test
    fun test_wingify_json_variable_matches_map_default() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_json", true).build()
        val jsonValue: Map<String, Any> = linkedMapOf("age" to 10, "name" to "parvesh")

        visitor.delegate.wingifyFeatureKeys.add("jsontest")
        visitor.delegate.wingifyFlags["jsontest"] = _Flag(
            "jsontest", jsonValue, wingifyMetadata("jsontest"), mapOf("jsontest" to jsonValue)
        )
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val flag = visitor.getFlag("jsontest")
        val result = flag.value("jsontest", mapOf("name" to "default"), visitorExposed = false)
        assertEquals(jsonValue, result)
        assertEquals(10, (result as Map<*, *>)["age"])
    }

    @Test
    fun test_disabled_wingify_flag_still_exposes() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_disabled_expose", true).build()
        val exposed = java.util.concurrent.atomic.AtomicInteger(0)

        visitor.delegate.wingifyFeatureKeys.add("holdoutFeature")
        visitor.delegate.wingifyFlags["holdoutFeature"] = _Flag(
            "holdoutFeature", null, FlagMetadata.EmptyFlagMetadata()
        )
        visitor.delegate.wingifyGetFlags["holdoutFeature"] = WingifyExposureHandle {
            exposed.incrementAndGet(); true
        }
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val flag = visitor.getFlag("holdoutFeature")
        assertEquals("fallback", flag.value("fallback", visitorExposed = true))
        assertEquals(1, exposed.get())
        // Still reported as absent for value consumers
        assertFalse(flag.exists())
        assertEquals(FlagStatus.NOT_FOUND, flag.status)
    }

    @Test
    fun test_visitorExposed_without_prior_value_for_wingify() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_expose_no_value", true).build()
        val exposed = java.util.concurrent.atomic.AtomicInteger(0)

        visitor.delegate.wingifyFeatureKeys.add("feature_c")
        visitor.delegate.wingifyFlags["feature_c"] = _Flag(
            "feature_c", true, wingifyMetadata("feature_c"), mapOf("feature_c" to true)
        )
        visitor.delegate.wingifyGetFlags["feature_c"] = WingifyExposureHandle {
            exposed.incrementAndGet(); true
        }
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        visitor.getFlag("feature_c").visitorExposed()
        assertEquals(1, exposed.get())
    }

    @Test
    fun test_json_variable_matches_map_default() {
        // ABTasty parses JSON flag values as org.json objects; callers pass Kotlin maps.
        val parsed = JSONObject("{\"age\":10,\"name\":\"parvesh\"}")

        interceptDefaults()
        startSdk()
        val visitor = Flagship.newVisitor("abtasty_json", true).build()
        visitor.delegate.flags["jsontest"] = _Flag("jsontest", parsed, abtastyMetadata("jsontest"))
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val value = visitor.getFlag("jsontest")
            .value(mapOf("name" to "default"), false) as Map<*, *>
        assertEquals(10, value["age"])
        assertEquals("parvesh", value["name"])

        val array = JSONArray("[1,2,3]")
        visitor.delegate.flags["jsonArray"] = _Flag("jsonArray", array, abtastyMetadata("jsonArray"))
        assertEquals(listOf(1, 2, 3), visitor.getFlag("jsonArray").value(emptyList<Int>(), false))
    }

    @Test
    fun test_wingify_multi_var_exposes_default() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_multi_expose", true).build()
        val exposeCount = java.util.concurrent.atomic.AtomicInteger(0)

        visitor.delegate.wingifyFeatureKeys.add("checkout")
        visitor.delegate.wingifyFlags["checkout"] = _Flag(
            "checkout",
            "primary",
            wingifyMetadata("checkout"),
            mapOf("cta" to "Buy", "discount" to 15)
        )
        visitor.delegate.wingifyGetFlags["checkout"] = WingifyExposureHandle {
            exposeCount.incrementAndGet()
            true
        }
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        assertEquals("fallback", visitor.getFlag("checkout").value("fallback", visitorExposed = true))
        // The default value is what the user saw, so the Wingify impression is still sent (iOS parity)
        assertEquals(1, exposeCount.get())
    }

    @Test
    fun test_activate_skipped_for_wingify_keys() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_activate", true).build()
        val exposeCount = java.util.concurrent.atomic.AtomicInteger(0)

        visitor.delegate.wingifyFeatureKeys.add("feature_a")
        visitor.delegate.wingifyFlags["feature_a"] = _Flag(
            "feature_a",
            true,
            wingifyMetadata("feature_a"),
            mapOf("feature_a" to true)
        )
        visitor.delegate.wingifyGetFlags["feature_a"] = WingifyExposureHandle {
            exposeCount.incrementAndGet()
            true
        }
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val before = FlagshipTestsHelper.interceptor().calls[ACTIVATION_URL]?.size ?: 0
        val flag = visitor.getFlag("feature_a")
        assertEquals(true, flag.value(false, true))
        assertEquals(1, exposeCount.get())
        flag.visitorExposed()
        assertEquals(2, exposeCount.get())
        val after = FlagshipTestsHelper.interceptor().calls[ACTIVATION_URL]?.size ?: 0
        assertEquals(before, after)
    }

    @Test
    fun test_wingify_value_false_then_visitorExposed() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_deferred_expose", true).build()
        val exposeCount = java.util.concurrent.atomic.AtomicInteger(0)

        visitor.delegate.wingifyFeatureKeys.add("feature_b")
        visitor.delegate.wingifyFlags["feature_b"] = _Flag(
            "feature_b",
            "on",
            wingifyMetadata("feature_b"),
            mapOf("feature_b" to "on")
        )
        visitor.delegate.wingifyGetFlags["feature_b"] = WingifyExposureHandle {
            exposeCount.incrementAndGet()
            true
        }
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val flag = visitor.getFlag("feature_b")
        assertEquals("on", flag.value("x", visitorExposed = false))
        assertEquals(0, exposeCount.get())
        flag.visitorExposed()
        assertEquals(1, exposeCount.get())
    }

    @Test
    fun test_exposeAll_calls_exposeResult_for_all_wingify_keys() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_expose_all", true).build()
        val exposedKeys = mutableListOf<String>()

        visitor.delegate.flags["ab_only"] = _Flag("ab_only", "a", abtastyMetadata("ab_only"))
        visitor.delegate.wingifyFeatureKeys.addAll(listOf("w1", "w2", "w_disabled"))
        visitor.delegate.wingifyFlags["w1"] = _Flag("w1", true, wingifyMetadata("w1"), mapOf("w1" to true))
        visitor.delegate.wingifyFlags["w2"] = _Flag("w2", "x", wingifyMetadata("w2"), mapOf("w2" to "x"))
        visitor.delegate.wingifyGetFlags["w1"] = WingifyExposureHandle {
            exposedKeys.add("w1")
            true
        }
        visitor.delegate.wingifyGetFlags["w2"] = WingifyExposureHandle {
            exposedKeys.add("w2")
            true
        }
        visitor.delegate.wingifyGetFlags["w_disabled"] = WingifyExposureHandle {
            exposedKeys.add("w_disabled")
            true
        }
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        // No prior value() on Wingify keys — exposeAll still exposes them
        visitor.getFlags().exposeAll()

        assertTrue(exposedKeys.containsAll(listOf("w1", "w2", "w_disabled")))
        assertEquals(3, exposedKeys.size)
    }

    @Test
    fun test_prefetch_noop_when_wingify_not_configured() {
        interceptDefaults()

        assertFalse(WingifyInitCoordinator.isConfigured)

        startSdk()
        val visitor = Flagship.newVisitor("wingify_noop", true).build()

        // Pre-seed then ensure fetch clears when Wingify is not configured
        visitor.delegate.wingifyFeatureKeys.add("stale")
        visitor.delegate.wingifyFlags["stale"] = _Flag("stale", 1, wingifyMetadata("stale"))
        visitor.delegate.wingifyGetFlags["stale"] = WingifyExposureHandle { false }

        runBlocking {
            visitor.fetchFlags().await()
        }

        assertTrue(visitor.delegate.wingifyFeatureKeys.isEmpty())
        assertTrue(visitor.delegate.wingifyFlags.isEmpty())
        assertTrue(visitor.delegate.wingifyGetFlags.isEmpty())
        assertFalse(visitor.getFlag("stale").exists())
    }

    @Test
    fun test_getFlags_merges_wingify_keys() {
        interceptDefaults()

        startSdk()
        val visitor = Flagship.newVisitor("wingify_collection", true).build()

        visitor.delegate.flags["ab_only"] = _Flag("ab_only", "a", abtastyMetadata("ab_only"))
        visitor.delegate.flags["shared"] = _Flag("shared", "from-ab", abtastyMetadata("shared"))
        visitor.delegate.wingifyFeatureKeys.addAll(listOf("shared", "wingify_disabled", "wingify_on"))
        visitor.delegate.wingifyFlags["shared"] = _Flag("shared", "from-wingify", wingifyMetadata("shared"))
        visitor.delegate.wingifyFlags["wingify_on"] = _Flag("wingify_on", true, wingifyMetadata("wingify_on"))
        visitor.delegate.updateFlagsStatus(FlagStatus.FETCHED, null)

        val collection = visitor.getFlags()
        assertTrue(collection.keys().contains("ab_only"))
        assertTrue(collection.keys().contains("shared"))
        assertTrue(collection.keys().contains("wingify_on"))
        assertTrue(collection.keys().contains("wingify_disabled"))
        assertEquals("from-wingify", collection["shared"].value("x", visitorExposed = false))
        assertFalse(collection["wingify_disabled"].exists())
        assertEquals(FlagStatus.NOT_FOUND, collection["wingify_disabled"].status)
    }

    @Test
    fun test_wingify_logger_maps_flagship_levels() {
        assertEquals("ERROR", WingifyInitCoordinator.mapFlagshipLevelToWingify(LogManager.Level.NONE))
        assertEquals("ERROR", WingifyInitCoordinator.mapFlagshipLevelToWingify(LogManager.Level.ERROR))
        assertEquals("WARN", WingifyInitCoordinator.mapFlagshipLevelToWingify(LogManager.Level.WARNING))
        assertEquals("DEBUG", WingifyInitCoordinator.mapFlagshipLevelToWingify(LogManager.Level.DEBUG))
        assertEquals("INFO", WingifyInitCoordinator.mapFlagshipLevelToWingify(LogManager.Level.INFO))
        assertEquals("TRACE", WingifyInitCoordinator.mapFlagshipLevelToWingify(LogManager.Level.ALL))
    }

    @Test
    fun test_wingify_logger_defaults_when_level_missing() {
        startSdk()
        val options = WingifyInitOptions()
        assertFalse(options.logger.containsKey("level"))
        WingifyInitCoordinator.ensureLoggerConfigured(options)
        assertEquals("TRACE", options.logger["level"]) // Flagship default logLevel is ALL
        assertFalse(options.logger.containsKey("prefix"))

        // Configured prefix/transports are preserved; level always follows Flagship
        options.logger = mutableMapOf("prefix" to "Custom", "level" to "ERROR")
        WingifyInitCoordinator.ensureLoggerConfigured(options)
        assertEquals("TRACE", options.logger["level"])
        assertEquals("Custom", options.logger["prefix"])
    }

    @Test
    fun test_event_keys_extract_from_settings_features_and_holdouts() {
        val settings = com.wingify.models.Settings().apply {
            features = listOf(
                com.wingify.models.Feature().apply {
                    key = "f1"
                    metrics = listOf(
                        com.wingify.models.Metric().apply { identifier = "e1" },
                        com.wingify.models.Metric().apply { identifier = "purchase" }
                    )
                }
            )
            holdoutGroups = listOf(
                com.wingify.models.HoldoutGroup().apply {
                    metrics = listOf(
                        com.wingify.models.HoldoutGroup.Metrics().apply { identifier = "gtm.e1" }
                    )
                }
            )
        }

        val keys = com.abtasty.flagship.wingify.WingifyEventKeys.extractFromSettings(settings)
        assertTrue(keys.containsAll(listOf("e1", "purchase", "gtm.e1")))
        assertEquals(3, keys.size)

        val fromJson = com.abtasty.flagship.wingify.WingifyEventKeys.extractFromSettingsJson(
            """
            {
              "features":[{"metrics":[{"identifier":"e1"},{"identifier":"purchase"}]}],
              "holdouts":[{"metrics":[{"identifier":"gtm.e1"}]}]
            }
            """.trimIndent()
        )
        assertTrue(fromJson.containsAll(listOf("e1", "purchase", "gtm.e1")))
    }

    @Test
    fun test_sendHit_wingify_owned_event_routes_to_trackEvent() {
        interceptDefaults()
        startSdk()

        val tracked = mutableListOf<Triple<String, String?, Map<String, Any>>>()
        com.abtasty.flagship.wingify.WingifyEventKeys.replaceAll(listOf("e1"))
        com.abtasty.flagship.wingify.WingifyHitMapper.trackEventOverride = { name, ctx, props ->
            tracked.add(Triple(name, ctx.id, props))
            mapOf(name to true)
        }

        try {
            val visitor = Flagship.newVisitor("wingify_hit_event", true)
                .context(hashMapOf("plan" to "pro"))
                .build()

            visitor.sendHit(
                com.abtasty.flagship.hits.Event(
                    com.abtasty.flagship.hits.Event.EventCategory.ACTION_TRACKING,
                    "e1"
                ).withEventLabel("checkout").withEventValue(2)
            )

            assertEquals(1, tracked.size)
            assertEquals("e1", tracked[0].first)
            assertEquals("wingify_hit_event", tracked[0].second)
            assertEquals("Action Tracking", tracked[0].third["category"])
            assertEquals("checkout", tracked[0].third["label"])
            assertEquals(2, tracked[0].third["value"])
        } finally {
            com.abtasty.flagship.wingify.WingifyHitMapper.trackEventOverride = null
            com.abtasty.flagship.wingify.WingifyEventKeys.clear()
        }
    }

    @Test
    fun test_sendHit_non_wingify_event_stays_on_abtasty() {
        interceptDefaults()
        startSdk()

        val tracked = java.util.concurrent.atomic.AtomicInteger(0)
        com.abtasty.flagship.wingify.WingifyEventKeys.replaceAll(listOf("e1"))
        com.abtasty.flagship.wingify.WingifyHitMapper.trackEventOverride = { _, _, _ ->
            tracked.incrementAndGet()
            emptyMap()
        }

        try {
            val visitor = Flagship.newVisitor("wingify_hit_ab_only", true).build()
            visitor.sendHit(
                com.abtasty.flagship.hits.Event(
                    com.abtasty.flagship.hits.Event.EventCategory.USER_ENGAGEMENT,
                    "ab_only_event"
                )
            )
            assertEquals(0, tracked.get())
        } finally {
            com.abtasty.flagship.wingify.WingifyHitMapper.trackEventOverride = null
            com.abtasty.flagship.wingify.WingifyEventKeys.clear()
        }
    }

    @Test
    fun test_sendHit_screen_never_routes_to_wingify() {
        interceptDefaults()
        startSdk()

        val tracked = java.util.concurrent.atomic.AtomicInteger(0)
        // Even if a metric named like a screen existed, Screen hits are not mapped.
        com.abtasty.flagship.wingify.WingifyEventKeys.replaceAll(listOf("Home"))
        com.abtasty.flagship.wingify.WingifyHitMapper.trackEventOverride = { _, _, _ ->
            tracked.incrementAndGet()
            emptyMap()
        }

        try {
            val visitor = Flagship.newVisitor("wingify_hit_screen", true).build()
            visitor.sendHit(com.abtasty.flagship.hits.Screen("Home"))
            assertEquals(0, tracked.get())
        } finally {
            com.abtasty.flagship.wingify.WingifyHitMapper.trackEventOverride = null
            com.abtasty.flagship.wingify.WingifyEventKeys.clear()
        }
    }

    @Test
    fun test_sendHit_transaction_routes_when_transaction_metric_configured() {
        interceptDefaults()
        startSdk()

        val tracked = mutableListOf<Pair<String, Map<String, Any>>>()
        com.abtasty.flagship.wingify.WingifyEventKeys.replaceAll(listOf("transaction"))
        com.abtasty.flagship.wingify.WingifyHitMapper.trackEventOverride = { name, _, props ->
            tracked.add(name to props)
            mapOf(name to true)
        }

        try {
            val visitor = Flagship.newVisitor("wingify_hit_txn", true).build()
            visitor.sendHit(
                com.abtasty.flagship.hits.Transaction("tid-1", "checkout")
                    .withTotalRevenue(42f)
                    .withCurrency("USD")
            )

            assertEquals(1, tracked.size)
            assertEquals("transaction", tracked[0].first)
            assertEquals("tid-1", tracked[0].second["transactionId"])
            assertEquals("checkout", tracked[0].second["affiliation"])
            assertEquals("USD", tracked[0].second["currency"])
            assertEquals(42.0, tracked[0].second["revenue"])
        } finally {
            com.abtasty.flagship.wingify.WingifyHitMapper.trackEventOverride = null
            com.abtasty.flagship.wingify.WingifyEventKeys.clear()
        }
    }

    @Test
    fun test_wingify_context_mapper_applies_options() {
        interceptDefaults()
        startSdk()

        val visitor = Flagship.newVisitor("ctx_user", true)
            .context(hashMapOf("plan" to "pro", "userAgent" to "ua"))
            .wingifyOptions(
                WingifyVisitorOptions(
                    shouldUseDeviceIdAsUserId = true,
                    bucketingSeed = "seed-1",
                    postSegmentationVariables = listOf("plan"),
                )
            )
            .build()

        val ctx = WingifyContextMapper.makeContext(visitor.delegate)
        Assert.assertNull(ctx.id)
        assertEquals("pro", ctx.customVariables["plan"])
        assertEquals("ua", ctx.customVariables["userAgent"])
        assertEquals("seed-1", ctx.bucketingSeed)
        assertEquals(listOf("plan"), ctx.postSegmentationVariables)
        assertTrue(ctx.shouldUseDeviceIdAsUserId)
    }

    @Test
    fun test_wingify_context_mapper_without_options() {
        interceptDefaults()
        startSdk()

        val visitor = Flagship.newVisitor("ctx_user2", true)
            .context(hashMapOf("plan" to "pro"))
            .build()

        val ctx = WingifyContextMapper.makeContext(visitor.delegate)
        assertEquals("ctx_user2", ctx.id)
        assertEquals("pro", ctx.customVariables["plan"])
        Assert.assertNull(ctx.bucketingSeed)
        assertFalse(ctx.shouldUseDeviceIdAsUserId)
    }
}
