@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val KEY = "kern.crash-screen.report/com/fromwau/echo"

class LocalStorageStoreBrowserTest {
    private val store = LocalStorageStore(AppId("com", "fromwau", "echo"))
    private val otherStore = LocalStorageStore(AppId("com", "fromwau", "enigma"))

    @AfterTest
    fun cleanUp() {
        store.clear()
        otherStore.clear()
    }

    @Test
    fun `two apps of one origin each keep their own report`() {
        assertTrue(store.save(someReport(message = "of echo")))
        assertNull(otherStore.load())
        assertTrue(otherStore.save(someReport(message = "of enigma")))

        store.clear()

        assertNull(store.load())
        assertEquals("of enigma", otherStore.load()?.message)
    }

    @Test
    fun `a saved report loads as it was`() {
        assertTrue(store.save(someReport()))

        assertEquals(someReport(), store.load())
        assertEquals(someReport().toSavedText(), getItem(KEY))
    }

    @Test
    fun `the newest report wins`() {
        assertTrue(store.save(someReport(message = "first")))
        assertTrue(store.save(someReport(message = "second")))

        assertEquals("second", store.load()?.message)
    }

    @Test
    fun `a report with a huge message and log fits`() {
        val huge = "x".repeat(2_000_000)
        val app = someApp(recentLogOf(listOf(huge)))
        val report = app.reportOf(type = "Error", message = huge, where = null, trace = huge)

        assertTrue(store.save(report))
        assertEquals(report, store.load())
    }

    @Test
    fun `a broken item loads as null and is deleted`() {
        setItem(KEY, "{")

        assertNull(store.load())
        assertNull(getItem(KEY))
    }

    @Test
    fun `clear leaves nothing`() {
        assertTrue(store.save(someReport()))

        store.clear()

        assertNull(store.load())
        assertNull(getItem(KEY))
    }

    @Test
    fun `a page that may not use localStorage saves and loads nothing`() =
        withStorage("localStorage", ::refuseStorage) { assertNothingIsKept() }

    @Test
    fun `a page without localStorage saves and loads nothing`() =
        withStorage("localStorage", ::hideStorage) { assertNothingIsKept() }

    @Test
    fun `save is false where localStorage is full`() =
        withStorage("localStorage", ::fillStorage) { assertFalse(store.save(someReport())) }

    private fun assertNothingIsKept() {
        assertFalse(store.save(someReport()))
        assertNull(store.load())
        store.clear()
    }
}

private fun getItem(key: String): String? = js("globalThis.localStorage.getItem(key)")

private fun setItem(
    key: String,
    text: String,
): Unit = js("globalThis.localStorage.setItem(key, text)")
