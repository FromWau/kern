package com.fromwau.kern.permissions

import kotlin.test.Test
import kotlin.test.assertEquals

class RequiringErrorTest {
    private fun errorOf(vararg notGranted: Pair<Permission, NotGranted>) =
        RequiringError(notGranted.map { it.first }.toSet(), notGranted.toMap())

    @Test
    fun `OnlyInSettings decides over Denied`() {
        val error = errorOf(Permission.Camera to NotGranted.Denied, Permission.Sensors to NotGranted.OnlyInSettings)

        assertEquals(NotGranted.OnlyInSettings, error.deciding)
    }

    @Test
    fun `OnlyInSettings decides over NoActivity`() {
        val error = errorOf(
            Permission.Camera to NotGranted.NoActivity,
            Permission.Sensors to NotGranted.OnlyInSettings,
        )

        assertEquals(NotGranted.OnlyInSettings, error.deciding)
    }

    @Test
    fun `NoActivity decides over Denied`() {
        val error = errorOf(Permission.Camera to NotGranted.Denied, Permission.Sensors to NotGranted.NoActivity)

        assertEquals(NotGranted.NoActivity, error.deciding)
    }

    @Test
    fun `a single reason decides alone`() {
        assertEquals(NotGranted.Denied, errorOf(Permission.Camera to NotGranted.Denied).deciding)
    }
}
