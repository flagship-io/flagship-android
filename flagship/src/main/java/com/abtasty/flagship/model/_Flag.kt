package com.abtasty.flagship.model

/**
 * Class representing an internal Flagship flag.
 *
 * @param wingifyVariables Wingify variables keyed by variable name (empty for ABTasty flags).
 */
open class _Flag(
    open val key: String,
    open val value: Any?,
    open val metadata: FlagMetadata,
    open val wingifyVariables: Map<String, Any> = emptyMap()
)