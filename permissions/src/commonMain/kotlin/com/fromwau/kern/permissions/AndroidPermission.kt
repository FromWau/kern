package com.fromwau.kern.permissions

/** The Android permissions kern's own [Permission]s stand for, by their manifest names. */
internal enum class AndroidPermission(val manifestName: String) {
    ACTIVITY_RECOGNITION("android.permission.ACTIVITY_RECOGNITION"),
    BODY_SENSORS("android.permission.BODY_SENSORS"),
    CAMERA("android.permission.CAMERA"),
    INTERNET("android.permission.INTERNET"),
    // GrapheneOS's own; stock Android does not define it.
    OTHER_SENSORS("android.permission.OTHER_SENSORS"),
    POST_NOTIFICATIONS("android.permission.POST_NOTIFICATIONS"),
    READ_EXTERNAL_STORAGE("android.permission.READ_EXTERNAL_STORAGE"),
    READ_HEART_RATE("android.permission.health.READ_HEART_RATE"),
    READ_MEDIA_IMAGES("android.permission.READ_MEDIA_IMAGES"),
    READ_MEDIA_VIDEO("android.permission.READ_MEDIA_VIDEO"),
    READ_MEDIA_VISUAL_USER_SELECTED("android.permission.READ_MEDIA_VISUAL_USER_SELECTED"),
}

internal fun names(vararg permissions: AndroidPermission): List<String> = permissions.map { it.manifestName }
