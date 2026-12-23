package com.abtasty.flagship.wingify

import com.abtasty.flagship.visitor.VisitorDelegate
import com.wingify.models.user.WingifyUserContext

/**
 * Maps Flagship visitor identity/context into a Wingify user context.
 * Shared context → `customVariables`; [VisitorDelegate.wingifyOptions] overlay Wingify-only fields.
 *
 * When [WingifyVisitorOptions.shouldUseDeviceIdAsUserId] is true, Wingify [id] is left unset so the
 * native SDK resolves ANDROID_ID via [UserIdUtil] (requires init [WingifyInitOptions.context]).
 * [VisitorDelegate.visitorId] is unchanged and still used for AB Tasty.
 */
object WingifyContextMapper {

    fun makeContext(from: VisitorDelegate): WingifyUserContext {
        val options = from.wingifyOptions
        val useDeviceIdAsUserId = options?.shouldUseDeviceIdAsUserId == true
        return WingifyUserContext().apply {
            id = if (useDeviceIdAsUserId) null else from.visitorId
            shouldUseDeviceIdAsUserId = useDeviceIdAsUserId
            customVariables = HashMap(from.getContext())
            postSegmentationVariables = options?.postSegmentationVariables
            bucketingSeed = options?.bucketingSeed
        }
    }
}