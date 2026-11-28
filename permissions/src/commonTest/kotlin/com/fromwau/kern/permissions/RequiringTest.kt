package com.fromwau.kern.permissions

import com.fromwau.kern.permissions.test.FakePermissions
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RequiringTest {
    @Test
    fun `granted permissions run the work without asking`() = runTest {
        val permissions = FakePermissions(granted = mapOf(Permission.Camera to Granted.Fully))

        assertEquals("photo", permissions.requiring(Permission.Camera) { "photo" }.assertSuccess())
        assertEquals(emptyList(), permissions.requested)
    }

    @Test
    fun `a permission granted in part runs the work`() = runTest {
        val permissions = FakePermissions(granted = mapOf(Permission.PhotosAndVideos to Granted.Partly))

        assertEquals("photos", permissions.requiring(Permission.PhotosAndVideos) { "photos" }.assertSuccess())
        assertEquals(emptyList(), permissions.requested)
    }

    @Test
    fun `a missing permission is asked for before the work`() = runTest {
        val permissions = FakePermissions(answers = mapOf(Permission.Camera to listOf(Ok(Granted.Fully))))

        assertEquals("photo", permissions.requiring(Permission.Camera) { "photo" }.assertSuccess())
        assertEquals(listOf(Permission.Camera), permissions.requested)
    }

    @Test
    fun `a permission not granted skips the work and names why for each`() = runTest {
        val permissions = FakePermissions(
            granted = mapOf(Permission.Network to Granted.Fully),
            answers = mapOf(
                Permission.Camera to listOf(Err(NotGranted.Denied)),
                Permission.Sensors to listOf(Err(NotGranted.OnlyInSettings)),
            ),
        )
        var ran = false

        val error = permissions.requiring(Permission.Network, Permission.Camera, Permission.Sensors) { ran = true }
            .assertError { true }

        assertFalse(ran)
        assertEquals(setOf(Permission.Network, Permission.Camera, Permission.Sensors), error.required)
        assertEquals(
            mapOf(
                Permission.Camera to NotGranted.Denied,
                Permission.Sensors to NotGranted.OnlyInSettings,
            ),
            error.notGranted,
        )
    }

    @Test
    fun `every missing permission is asked for even after one is not granted`() = runTest {
        val permissions = FakePermissions(
            answers = mapOf(
                Permission.Camera to listOf(Err(NotGranted.Denied)),
                Permission.Sensors to listOf(Ok(Granted.Fully)),
            ),
        )

        val _ = permissions.requiring(Permission.Camera, Permission.Sensors) { }

        assertEquals(listOf(Permission.Camera, Permission.Sensors), permissions.requested)
    }

    @Test
    fun `the work may suspend and its own result stays its own`() = runTest {
        val permissions = FakePermissions(granted = mapOf(Permission.Network to Granted.Fully))

        val feeds = permissions.requiring(Permission.Network) {
            yield()
            Err(FeedError.Offline)
        }

        feeds.assertSuccess().assertError { it == FeedError.Offline }
    }

    private enum class FeedError : ResultError {
        Offline,
    }
}
