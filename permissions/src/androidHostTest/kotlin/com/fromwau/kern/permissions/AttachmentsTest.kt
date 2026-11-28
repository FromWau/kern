package com.fromwau.kern.permissions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttachmentsTest {
    // An Activity's kind is its first word, so "main again" is a successor of "main".
    private val attachments = Attachments<String> { it.substringBefore(" ") }
    private val camera = listOf("android.permission.CAMERA")

    @Test
    fun `the newest started Activity shows the next dialog`() {
        attachments.attach("main")
        attachments.attach("settings")
        attachments.started("main")
        attachments.started("settings")

        assertEquals("settings", attachments.current())
    }

    @Test
    fun `an Activity not yet started shows no dialog`() {
        attachments.attach("main")
        attachments.started("main")
        attachments.attach("settings")

        assertEquals("main", attachments.current())
    }

    @Test
    fun `an Activity stopped shows no dialog until it starts again`() {
        attachments.attach("main")
        attachments.started("main")
        attachments.stopped("main")

        assertNull(attachments.current())
        attachments.started("main")
        assertEquals("main", attachments.current())
    }

    @Test
    fun `a dialog shows at once in a started Activity`() {
        attachments.attach("main")
        attachments.started("main")

        assertEquals(Placement.In("main"), attachments.place(camera))
    }

    @Test
    fun `a dialog shows nowhere with no Activity attached`() {
        assertFalse(attachments.anyAttached())
        assertEquals(Placement.Nowhere, attachments.place(camera))
    }

    @Test
    fun `a dialog with no Activity started waits and shows in the first to start`() {
        attachments.attach("main")
        attachments.attach("settings")

        assertTrue(attachments.anyAttached())
        assertEquals(Placement.Waiting, attachments.place(camera))
        assertEquals(camera, attachments.started("main"))
        assertNull(attachments.started("settings"))
    }

    @Test
    fun `a dialog asked for in the background shows when an Activity starts again`() {
        attachments.attach("main")
        attachments.started("main")
        attachments.stopped("main")

        assertEquals(Placement.Waiting, attachments.place(camera))
        assertEquals(camera, attachments.started("main"))
    }

    @Test
    fun `a waiting dialog is left without an answer when the last Activity is gone for good`() {
        attachments.attach("main")
        assertEquals(Placement.Waiting, attachments.place(camera))

        assertTrue(attachments.destroyed("main", recreated = false))
    }

    @Test
    fun `a waiting dialog waits on while another Activity is attached`() {
        attachments.attach("main")
        attachments.attach("settings")
        assertEquals(Placement.Waiting, attachments.place(camera))

        assertFalse(attachments.destroyed("settings", recreated = false))
        assertEquals(camera, attachments.started("main"))
    }

    @Test
    fun `a waiting dialog waits for the successor of a recreated Activity`() {
        attachments.attach("main")
        assertEquals(Placement.Waiting, attachments.place(camera))

        assertFalse(attachments.destroyed("main", recreated = true))
        attachments.attach("main again")
        assertEquals(camera, attachments.started("main again"))
    }

    @Test
    fun `a dialog shown leaves nothing waiting`() {
        attachments.attach("main")
        attachments.started("main")
        assertEquals(Placement.In("main"), attachments.place(camera))
        attachments.shows("main")
        attachments.stopped("main")

        assertNull(attachments.started("main"))
    }

    @Test
    fun `an Activity destroyed leaves the dialogs to the newest one still alive`() {
        attachments.attach("main")
        attachments.attach("settings")
        attachments.started("main")
        attachments.started("settings")

        assertFalse(attachments.destroyed("settings", recreated = false))
        assertEquals("main", attachments.current())
        assertFalse(attachments.destroyed("main", recreated = false))
        assertNull(attachments.current())
    }

    @Test
    fun `an Activity gone for good while it shows the dialog leaves that dialog without an answer`() {
        attachments.attach("main")
        attachments.shows("main")

        assertTrue(attachments.destroyed("main", recreated = false))
    }

    @Test
    fun `an Activity gone for good after its dialog was answered leaves nothing open`() {
        attachments.attach("main")
        attachments.shows("main")
        attachments.closed()

        assertFalse(attachments.destroyed("main", recreated = false))
    }

    @Test
    fun `an Activity gone for good beside the one showing the dialog leaves the dialog open`() {
        attachments.attach("main")
        attachments.attach("settings")
        attachments.shows("settings")

        assertFalse(attachments.destroyed("main", recreated = false))
    }

    @Test
    fun `a recreated Activity hands its open dialog to its successor of the same kind`() {
        attachments.attach("main")
        attachments.shows("main")

        assertFalse(attachments.destroyed("main", recreated = true))
        attachments.attach("main again")
        attachments.started("main again")
        assertEquals("main again", attachments.current())
        assertTrue(attachments.destroyed("main again", recreated = false))
    }

    @Test
    fun `a recreated Activity hands its open dialog past an Activity of another kind to its successor`() {
        attachments.attach("main")
        attachments.shows("main")

        assertFalse(attachments.destroyed("main", recreated = true))
        attachments.attach("settings")
        attachments.attach("main again")
        assertFalse(attachments.destroyed("settings", recreated = false))
        assertTrue(attachments.destroyed("main again", recreated = false))
    }

    @Test
    fun `an answer belongs to the open dialog only at the Activity showing it`() {
        attachments.attach("main")
        attachments.attach("settings")
        attachments.shows("settings")

        assertFalse(attachments.answered("main"))
        assertTrue(attachments.answered("settings"))
    }

    @Test
    fun `an answer at an Activity showing no dialog belongs to none`() {
        attachments.attach("main")

        assertFalse(attachments.answered("main"))
    }

    @Test
    fun `an answer closes the open dialog so a second answer belongs to none`() {
        attachments.attach("main")
        attachments.shows("main")

        assertTrue(attachments.answered("main"))
        assertFalse(attachments.answered("main"))
    }

    @Test
    fun `the answer of a recreated Activity's dialog belongs to its successor`() {
        attachments.attach("main")
        attachments.shows("main")

        assertFalse(attachments.destroyed("main", recreated = true))
        attachments.attach("main again")
        assertTrue(attachments.answered("main again"))
    }
}
