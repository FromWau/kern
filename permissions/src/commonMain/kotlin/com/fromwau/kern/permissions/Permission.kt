package com.fromwau.kern.permissions

/**
 * Something the user grants your app at run time, such as the camera.
 *
 * kern ships the permissions below. Define your own in common code by giving it an id and naming the Android
 * permissions it stands for:
 *
 * ```kotlin
 * data object Contacts : Permission {
 *     override val id = "com.example.contacts"
 *     override fun androidNames(sdk: Int): List<String> = listOf("android.permission.READ_CONTACTS")
 * }
 * ```
 */
public interface Permission {
    /**
     * A name for this permission that never changes, as the desktop's record of the user's answers stores it. Keep
     * it once your app shipped: a new id is a permission the user was never asked for. kern's own are short words,
     * such as `camera`, so give yours a prefix of your own, such as your package name.
     */
    public val id: String

    /**
     * The Android permissions this one stands for on Android version [sdk], each as its manifest name. Empty where
     * Android grants it without asking.
     *
     * It is granted in full when the app holds every one of them. Only [PhotosAndVideos] knows a partial grant: a
     * permission of your own is held in full or not at all.
     *
     * Declare each name in your app's manifest: Android does not grant one it does not declare, and shows no dialog
     * for it.
     *
     * @param sdk the Android API level, such as 34 for Android 14: the lower of the phone's version and your app's
     *   `targetSdk`, except for [Notifications], which follows the phone's version.
     */
    public fun androidNames(sdk: Int): List<String>

    /** The camera: `CAMERA`. */
    public data object Camera : Permission {
        override val id: String = "camera"

        override fun androidNames(sdk: Int): List<String> = names(AndroidPermission.CAMERA)
    }

    /**
     * The network: `INTERNET`. On Android it reads granted on every phone, without asking: GrapheneOS too, even with
     * its Network toggle off for your app, so a switched-off network shows as your network call's own error. On the
     * desktops it is asked through your app's prompt, like every other permission.
     */
    public data object Network : Permission {
        override val id: String = "network"

        override fun androidNames(sdk: Int): List<String> = names(AndroidPermission.INTERNET)
    }

    /** Posting notifications: `POST_NOTIFICATIONS` from Android 13, and granted without asking below it. */
    public data object Notifications : Permission {
        override val id: String = "notifications"

        override fun androidNames(sdk: Int): List<String> =
            if (sdk >= 33) names(AndroidPermission.POST_NOTIFICATIONS) else emptyList()
    }

    /**
     * Other apps' photos and videos: `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO` from Android 13, with
     * `READ_MEDIA_VISUAL_USER_SELECTED` from Android 14, and `READ_EXTERNAL_STORAGE` below 13.
     *
     * From Android 14 the user may allow only the photos they select: the grant is then [Granted.Partly].
     */
    public data object PhotosAndVideos : Permission {
        override val id: String = "photos-and-videos"

        override fun androidNames(sdk: Int): List<String> = when {
            sdk >= 34 -> names(
                AndroidPermission.READ_MEDIA_IMAGES,
                AndroidPermission.READ_MEDIA_VIDEO,
                AndroidPermission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            sdk >= 33 -> names(AndroidPermission.READ_MEDIA_IMAGES, AndroidPermission.READ_MEDIA_VIDEO)
            else -> names(AndroidPermission.READ_EXTERNAL_STORAGE)
        }
    }

    /**
     * The motion and environment sensors: GrapheneOS's `android.permission.OTHER_SENSORS`. Stock Android has no such
     * permission and grants them to every app, so it answers granted there.
     */
    public data object Sensors : Permission {
        override val id: String = "sensors"

        override fun androidNames(sdk: Int): List<String> = names(AndroidPermission.OTHER_SENSORS)
    }

    /** The heart rate sensor: `health.READ_HEART_RATE` from Android 16, `BODY_SENSORS` below it. */
    public data object BodySensors : Permission {
        override val id: String = "body-sensors"

        override fun androidNames(sdk: Int): List<String> =
            names(if (sdk >= 36) AndroidPermission.READ_HEART_RATE else AndroidPermission.BODY_SENSORS)
    }

    /** Telling walking, running or driving apart: `ACTIVITY_RECOGNITION` from Android 10, granted below it. */
    public data object ActivityRecognition : Permission {
        override val id: String = "activity-recognition"

        override fun androidNames(sdk: Int): List<String> =
            if (sdk >= 29) names(AndroidPermission.ACTIVITY_RECOGNITION) else emptyList()
    }
}
