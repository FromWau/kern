package com.fromwau.kern.permissions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GrantRulesTest {
    private fun holding(vararg names: String): (String) -> Boolean = { it in names }

    @Test
    fun `a permission Android grants without asking is granted fully`() {
        assertEquals(Granted.Fully, grantOf(Permission.Notifications, 32, holding()))
    }

    @Test
    fun `a permission is granted fully when its name is held`() {
        assertEquals(Granted.Fully, grantOf(Permission.Camera, 37, holding("android.permission.CAMERA")))
    }

    @Test
    fun `a permission whose name is not held is not granted`() {
        assertNull(grantOf(Permission.Camera, 37, holding()))
    }

    @Test
    fun `photos and videos are granted fully with images and videos`() {
        val held = holding("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO")

        assertEquals(Granted.Fully, grantOf(Permission.PhotosAndVideos, 34, held))
    }

    @Test
    fun `photos and videos are granted in part with only the selection of the user`() {
        val held = holding("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")

        assertEquals(Granted.Partly, grantOf(Permission.PhotosAndVideos, 34, held))
    }

    @Test
    fun `photos and videos are granted in part with only one of the two kinds`() {
        val held = holding("android.permission.READ_MEDIA_IMAGES")

        assertEquals(Granted.Partly, grantOf(Permission.PhotosAndVideos, 33, held))
    }

    @Test
    fun `photos and videos are not granted with nothing held`() {
        assertNull(grantOf(Permission.PhotosAndVideos, 34, holding()))
    }

    @Test
    fun `photos and videos below Android 13 are granted fully by external storage`() {
        val held = holding("android.permission.READ_EXTERNAL_STORAGE")

        assertEquals(Granted.Fully, grantOf(Permission.PhotosAndVideos, 32, held))
    }
}
