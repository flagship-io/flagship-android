package com.abtasty.flagship.model

import com.abtasty.flagship.utils.FlagStatus
import com.abtasty.flagship.visitor.VisitorDelegate

/**
 * Class representing a Flagship flag.
 */
class Flag(
    val visitor: VisitorDelegate,
    val key: String) {

    @PublishedApi
    internal var valueConsumedTimestamp : Long = -1L
    @PublishedApi
    internal var defaultValue: Any? = null

    /**
     * Return the status for this Flag.
     */
    val status : FlagStatus
        get() {
            return when (true) {
                !exists() -> FlagStatus.NOT_FOUND
                else -> visitor.flagStatus
            }
        }
    /**
     * Check if this flag exists in Flagship SDK.
     */
    fun exists(): Boolean {
        return metadata().exists()
    }

    /**
     * Return Flag status.
     */
    fun status(): FlagStatus {
        return status
    }


    /**
     * Return the flag value, or [defaultValue] when missing or type-mismatched.
     *
     * AB Tasty / single-value Wingify: `value("default")`, `value(false)`.
     * Defer exposure without reading a Wingify variable: `value("default", visitorExposed = false)`.
     *
     * @param defaultValue Fallback when the flag does not exist or types do not match.
     * @param visitorExposed When true, records exposure for reporting (default true).
     */
    inline fun <reified T: Any?> value(
        defaultValue: T?,
        visitorExposed: Boolean = true
    ): T? = readValue(defaultValue, visitorExposed, "")

    /**
     * Wingify variable lookup — iOS `value(Value:defaultValue:)` / Node: `value("cta", "Buy now")`.
     * On AB Tasty flags the [variableKey] is ignored (primary campaign value only).
     *
     * Wingify boolean variable: `value("whole", false)`.
     *
     * `value("text", false)` is ambiguous in Kotlin (default vs variable key); always name
     * [visitorExposed] when the second argument is exposure control, e.g. `value("text", visitorExposed = false)`.
     */
    inline fun <reified T : Any?> value(
        variableKey: String,
        defaultValue: T?,
        visitorExposed: Boolean = true
    ): T? = readValue(defaultValue, visitorExposed, variableKey)

    @PublishedApi
    internal inline fun <reified T : Any?> readValue(
        defaultValue: T?,
        visitorExposed: Boolean,
        variableKey: String
    ): T? {
        this.defaultValue = defaultValue
        this.valueConsumedTimestamp = System.currentTimeMillis()
        val value = visitor.getStrategy().getVisitorFlagValue(
            key,
            defaultValue,
            valueConsumedTimestamp,
            visitorExposed,
            variableKey
        )
        return value as T?
    }

    /**
     * Return the campaign information metadata or an Empty flag metadata object if the flag doesn't exist.
     *
     */
    fun metadata(): FlagMetadata {
        return visitor.getStrategy().getVisitorFlagMetadata(key)
            ?: FlagMetadata.EmptyFlagMetadata()
    }

    /**
     * Tells Flagship the user have been exposed and have seen this flag. This will increment the visits for the current variation
     * on your campaign reporting.
     */
    fun visitorExposed() {
        visitor.getStrategy().sendVisitorExposition(key, defaultValue, valueConsumedTimestamp)
    }

    override fun toString(): String {
        return "Flag(key='$key', defaultValue=$defaultValue, metadata=${metadata()})"
    }
}