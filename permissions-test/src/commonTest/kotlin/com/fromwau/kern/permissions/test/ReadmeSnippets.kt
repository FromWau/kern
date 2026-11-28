package com.fromwau.kern.permissions.test

import com.fromwau.kern.permissions.NotGranted
import com.fromwau.kern.permissions.Permission
import com.fromwau.kern.permissions.Permissions
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

// The README's quick start, run so it keeps matching the API.
class ReadmeSnippets {
    private enum class CameraScreen {
        Preview,
        AskAgain,
        OfferSettings,
    }

    private suspend fun openCamera(permissions: Permissions): CameraScreen =
        when (val answer = permissions.request(Permission.Camera)) {
            is Result.Success -> CameraScreen.Preview
            is Result.Error -> when (answer.error) {
                NotGranted.OnlyInSettings -> CameraScreen.OfferSettings
                NotGranted.Denied, NotGranted.NoActivity -> CameraScreen.AskAgain
            }
        }

    @Test
    fun `the camera screen follows what the user granted`() = runTest {
        val permissions = FakePermissions(
            answers = mapOf(Permission.Camera to listOf(Err(NotGranted.Denied), Err(NotGranted.OnlyInSettings))),
        )

        assertEquals(CameraScreen.AskAgain, openCamera(permissions))
        assertEquals(CameraScreen.OfferSettings, openCamera(permissions))
        assertEquals(listOf(Permission.Camera, Permission.Camera), permissions.requested)

        permissions.grant(Permission.Camera)
        assertEquals(CameraScreen.Preview, openCamera(permissions))
    }
}
