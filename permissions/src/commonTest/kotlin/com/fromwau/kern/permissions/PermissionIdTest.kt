package com.fromwau.kern.permissions

import kotlin.test.Test
import kotlin.test.assertEquals

class PermissionIdTest {
    @Test
    fun `kern's permissions have their own ids`() {
        assertEquals(
            listOf(
                "camera",
                "network",
                "notifications",
                "photos-and-videos",
                "sensors",
                "body-sensors",
                "activity-recognition",
            ),
            listOf(
                Permission.Camera,
                Permission.Network,
                Permission.Notifications,
                Permission.PhotosAndVideos,
                Permission.Sensors,
                Permission.BodySensors,
                Permission.ActivityRecognition,
            ).map { it.id },
        )
    }
}
