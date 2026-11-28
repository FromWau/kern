package com.fromwau.kern.permissions.test

import com.fromwau.kern.permissions.Granted
import com.fromwau.kern.permissions.NotGranted
import com.fromwau.kern.permissions.Permission
import com.fromwau.kern.permissions.SettingsError
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class FakePermissionsTest {
    @Test
    fun `a fake holds exactly the grants it was given`() {
        val permissions = FakePermissions(granted = mapOf(Permission.Camera to Granted.Fully))

        assertEquals(Granted.Fully, permissions.granted(Permission.Camera))
        assertNull(permissions.granted(Permission.Network))
    }

    @Test
    fun `a request answers as scripted and is recorded`() = runTest {
        val permissions = FakePermissions(
            answers = mapOf(Permission.Camera to listOf(Err(NotGranted.OnlyInSettings))),
        )

        permissions.request(Permission.Camera).assertError { it == NotGranted.OnlyInSettings }
        assertEquals(listOf(Permission.Camera), permissions.requested)
    }

    @Test
    fun `a granted answer holds the grant from then on`() = runTest {
        val permissions = FakePermissions(answers = mapOf(Permission.PhotosAndVideos to listOf(Ok(Granted.Partly))))

        assertEquals(Granted.Partly, permissions.request(Permission.PhotosAndVideos).assertSuccess())
        assertEquals(Granted.Partly, permissions.granted(Permission.PhotosAndVideos))
    }

    @Test
    fun `a denied answer then a granted one grants on the retry`() = runTest {
        val permissions = FakePermissions(
            answers = mapOf(Permission.Camera to listOf(Err(NotGranted.Denied), Ok(Granted.Fully))),
        )

        permissions.request(Permission.Camera).assertError { it == NotGranted.Denied }
        assertNull(permissions.granted(Permission.Camera))
        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertEquals(Granted.Fully, permissions.granted(Permission.Camera))
    }

    @Test
    fun `the last scripted answer repeats`() = runTest {
        val permissions = FakePermissions(
            answers = mapOf(Permission.Camera to listOf(Err(NotGranted.Denied), Err(NotGranted.OnlyInSettings))),
        )

        permissions.request(Permission.Camera).assertError { it == NotGranted.Denied }
        permissions.request(Permission.Camera).assertError { it == NotGranted.OnlyInSettings }
        permissions.request(Permission.Camera).assertError { it == NotGranted.OnlyInSettings }
        permissions.request(Permission.Camera).assertError { it == NotGranted.OnlyInSettings }
    }

    @Test
    fun `an empty answer list answers like an unscripted permission`() = runTest {
        val permissions = FakePermissions(
            granted = mapOf(Permission.PhotosAndVideos to Granted.Partly),
            answers = mapOf(Permission.Camera to emptyList(), Permission.PhotosAndVideos to emptyList()),
        )

        permissions.request(Permission.Camera).assertError { it == NotGranted.Denied }
        assertEquals(Granted.Partly, permissions.request(Permission.PhotosAndVideos).assertSuccess())
    }

    @Test
    fun `an unscripted request answers the grant held`() = runTest {
        val permissions = FakePermissions(granted = mapOf(Permission.Camera to Granted.Fully))

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
    }

    @Test
    fun `a permission held in full answers granted whatever answer is scripted`() = runTest {
        val permissions = FakePermissions(
            granted = mapOf(Permission.Camera to Granted.Fully),
            answers = mapOf(Permission.Camera to listOf(Err(NotGranted.Denied))),
        )

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertEquals(listOf(Permission.Camera), permissions.requested)
    }

    @Test
    fun `a request of a permission held in full takes no scripted answer`() = runTest {
        val permissions = FakePermissions(
            granted = mapOf(Permission.Camera to Granted.Fully),
            answers = mapOf(Permission.Camera to listOf(Err(NotGranted.Denied), Err(NotGranted.OnlyInSettings))),
        )

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        permissions.revoke(Permission.Camera)

        permissions.request(Permission.Camera).assertError { it == NotGranted.Denied }
    }

    @Test
    fun `an unscripted request of a permission not held is denied`() = runTest {
        FakePermissions().request(Permission.Camera).assertError { it == NotGranted.Denied }
    }

    @Test
    fun `grant holds a permission in full by default`() {
        val permissions = FakePermissions()

        permissions.grant(Permission.Camera)

        assertEquals(Granted.Fully, permissions.granted(Permission.Camera))
    }

    @Test
    fun `grant replaces the grant held`() {
        val permissions = FakePermissions(granted = mapOf(Permission.PhotosAndVideos to Granted.Fully))

        permissions.grant(Permission.PhotosAndVideos, Granted.Partly)

        assertEquals(Granted.Partly, permissions.granted(Permission.PhotosAndVideos))
    }

    @Test
    fun `a request after a grant answers the grant`() = runTest {
        val permissions = FakePermissions()
        permissions.request(Permission.Camera).assertError { it == NotGranted.Denied }

        permissions.grant(Permission.Camera)

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
    }

    @Test
    fun `revoke takes a grant away`() {
        val permissions = FakePermissions(granted = mapOf(Permission.Camera to Granted.Fully))

        permissions.revoke(Permission.Camera)

        assertNull(permissions.granted(Permission.Camera))
    }

    @Test
    fun `a request after a revoke answers as if never granted`() = runTest {
        val permissions = FakePermissions(granted = mapOf(Permission.Camera to Granted.Fully))

        permissions.revoke(Permission.Camera)

        permissions.request(Permission.Camera).assertError { it == NotGranted.Denied }
    }

    @Test
    fun `revoking a permission not held changes nothing`() {
        val permissions = FakePermissions(granted = mapOf(Permission.Camera to Granted.Fully))

        permissions.revoke(Permission.Network)

        assertEquals(Granted.Fully, permissions.granted(Permission.Camera))
        assertNull(permissions.granted(Permission.Network))
    }

    @Test
    fun `every request is recorded in order`() = runTest {
        val permissions = FakePermissions(granted = mapOf(Permission.Camera to Granted.Fully))

        val _ = permissions.request(Permission.Network)
        val _ = permissions.request(Permission.Camera)
        val _ = permissions.request(Permission.Network)

        assertEquals(listOf(Permission.Network, Permission.Camera, Permission.Network), permissions.requested)
    }

    @Test
    fun `settings open and are counted`() {
        val permissions = FakePermissions()

        permissions.openSettings().assertSuccess()
        permissions.openSettings().assertSuccess()

        assertEquals(2, permissions.settingsRequested)
    }

    @Test
    fun `settings calls are counted when opening them fails`() {
        val permissions = FakePermissions(settings = Err(SettingsError.NoSettingsPage))

        permissions.openSettings().assertError { it == SettingsError.NoSettingsPage }

        assertEquals(1, permissions.settingsRequested)
    }

    @Test
    fun `grants starts with the grant held`() = runTest {
        val permissions = FakePermissions(granted = mapOf(Permission.PhotosAndVideos to Granted.Partly))

        assertEquals(Granted.Partly, permissions.grants(Permission.PhotosAndVideos).first())
        assertNull(permissions.grants(Permission.Camera).first())
    }

    @Test
    fun `grants follows grant revoke and granted answers`() = runTest {
        val permissions = FakePermissions(
            answers = mapOf(Permission.Camera to listOf(Err(NotGranted.Denied), Ok(Granted.Partly))),
        )
        val seen = mutableListOf<Granted?>()
        val collecting = launch { permissions.grants(Permission.Camera).toList(seen) }
        runCurrent()

        permissions.grant(Permission.Camera)
        runCurrent()
        permissions.revoke(Permission.Camera)
        runCurrent()
        permissions.request(Permission.Camera).assertError { it == NotGranted.Denied }
        runCurrent()
        permissions.request(Permission.Camera).assertSuccess()
        runCurrent()
        collecting.cancel()

        assertEquals(listOf(null, Granted.Fully, null, Granted.Partly), seen)
    }

    @Test
    fun `grants stays quiet while another permission changes`() = runTest {
        val permissions = FakePermissions()
        val seen = mutableListOf<Granted?>()
        val collecting = launch { permissions.grants(Permission.Camera).toList(seen) }
        runCurrent()

        permissions.grant(Permission.Network)
        runCurrent()
        permissions.grant(Permission.Camera)
        runCurrent()
        permissions.grant(Permission.Camera)
        runCurrent()
        collecting.cancel()

        assertEquals(listOf(null, Granted.Fully), seen)
    }
}
