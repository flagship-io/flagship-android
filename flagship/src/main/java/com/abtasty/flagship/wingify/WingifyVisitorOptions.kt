package com.abtasty.flagship.wingify

/**
 * Wingify-only visitor fields. Shared Flagship context is dumped into `customVariables`.
 *
 * Set [shouldUseDeviceIdAsUserId] to true to bucket Wingify on ANDROID_ID. Flagship [com.abtasty.flagship.visitor.Visitor]
 * `visitorId` is still used for AB Tasty; Wingify [com.wingify.models.user.WingifyUserContext.id] is omitted
 * so the native SDK applies its documented fallback (null id + flag + init `context`).
 */
data class WingifyVisitorOptions(
    val shouldUseDeviceIdAsUserId: Boolean = false,
    val bucketingSeed: String? = null,
    val postSegmentationVariables: List<String>? = null,
)
