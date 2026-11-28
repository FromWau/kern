package com.fromwau.kern.permissions

/**
 * How much of [permission] the app holds on Android version [sdk], given which manifest names it [holds]: all of it
 * when it holds every name, and for photos and videos part of it when it holds any.
 */
internal fun grantOf(
    permission: Permission,
    sdk: Int,
    holds: (String) -> Boolean,
): Granted? {
    val names = permission.androidNames(sdk)
    if (permission != Permission.PhotosAndVideos) return if (names.all(holds)) Granted.Fully else null
    // The user's selection is held beside full access too, so only images and videos decide on all of it.
    val fullAccess = names - AndroidPermission.READ_MEDIA_VISUAL_USER_SELECTED.manifestName
    return when {
        fullAccess.all(holds) -> Granted.Fully
        names.any(holds) -> Granted.Partly
        else -> null
    }
}
