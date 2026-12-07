package com.fromwau.kern.permissions

import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidNamesTest {
    @Test
    fun `the camera is one name on every Android`() {
        assertEquals(listOf("android.permission.CAMERA"), Permission.Camera.androidNames(26))
        assertEquals(listOf("android.permission.CAMERA"), Permission.Camera.androidNames(37))
    }

    @Test
    fun `the network is INTERNET on every Android`() {
        assertEquals(listOf("android.permission.INTERNET"), Permission.Network.androidNames(26))
        assertEquals(listOf("android.permission.INTERNET"), Permission.Network.androidNames(37))
    }

    @Test
    fun `sensors are the GrapheneOS OTHER_SENSORS on every Android`() {
        assertEquals(listOf("android.permission.OTHER_SENSORS"), Permission.Sensors.androidNames(26))
        assertEquals(listOf("android.permission.OTHER_SENSORS"), Permission.Sensors.androidNames(37))
    }

    @Test
    fun `notifications need no name below Android 13`() {
        assertEquals(emptyList(), Permission.Notifications.androidNames(32))
        assertEquals(listOf("android.permission.POST_NOTIFICATIONS"), Permission.Notifications.androidNames(33))
    }

    @Test
    fun `photos and videos read external storage below Android 13`() {
        assertEquals(listOf("android.permission.READ_EXTERNAL_STORAGE"), Permission.PhotosAndVideos.androidNames(32))
    }

    @Test
    fun `photos and videos are two media names on Android 13`() {
        assertEquals(
            listOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO"),
            Permission.PhotosAndVideos.androidNames(33),
        )
    }

    @Test
    fun `photos and videos add the user selection from Android 14`() {
        assertEquals(
            listOf(
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VIDEO",
                "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            ),
            Permission.PhotosAndVideos.androidNames(34),
        )
    }

    @Test
    fun `body sensors are BODY_SENSORS below Android 16 and the heart rate from it`() {
        assertEquals(listOf("android.permission.BODY_SENSORS"), Permission.BodySensors.androidNames(35))
        assertEquals(listOf("android.permission.health.READ_HEART_RATE"), Permission.BodySensors.androidNames(36))
    }

    @Test
    fun `activity recognition needs no name below Android 10`() {
        assertEquals(emptyList(), Permission.ActivityRecognition.androidNames(28))
        assertEquals(listOf("android.permission.ACTIVITY_RECOGNITION"), Permission.ActivityRecognition.androidNames(29))
    }
}
