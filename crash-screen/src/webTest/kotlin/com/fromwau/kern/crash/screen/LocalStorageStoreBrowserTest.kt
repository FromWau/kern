@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val KEY = "kern.crash-screen.report"

class LocalStorageStoreBrowserTest {
    @AfterTest
    fun cleanUp() = removeItem(KEY)

    @Test
    fun `a saved report loads as it was`() {
        assertTrue(LocalStorageStore.save(someReport()))

        assertEquals(someReport(), LocalStorageStore.load())
        assertEquals(someReport().toSavedText(), getItem(KEY))
    }

    @Test
    fun `the newest report wins`() {
        assertTrue(LocalStorageStore.save(someReport(message = "first")))
        assertTrue(LocalStorageStore.save(someReport(message = "second")))

        assertEquals("second", LocalStorageStore.load()?.message)
    }

    @Test
    fun `a report with a huge message and log fits`() {
        val huge = "x".repeat(6_000_000)

        assertTrue(LocalStorageStore.save(someReport(message = huge, recentLog = List(3) { huge })))
        assertEquals(3, LocalStorageStore.load()?.recentLog?.size)
    }

    @Test
    fun `a broken item loads as null and is deleted`() {
        setItem(KEY, "{")

        assertNull(LocalStorageStore.load())
        assertNull(getItem(KEY))
    }

    @Test
    fun `clear leaves nothing`() {
        assertTrue(LocalStorageStore.save(someReport()))

        LocalStorageStore.clear()

        assertNull(LocalStorageStore.load())
        assertNull(getItem(KEY))
    }

    @Test
    fun `a page that may not use localStorage saves and loads nothing`() =
        withStorage(::refuseStorage) { assertNothingIsKept() }

    @Test
    fun `a page without localStorage saves and loads nothing`() =
        withStorage(::hideStorage) { assertNothingIsKept() }

    @Test
    fun `save is false where localStorage is full`() =
        withStorage(::fillStorage) { assertFalse(LocalStorageStore.save(someReport())) }

    private fun assertNothingIsKept() {
        assertFalse(LocalStorageStore.save(someReport()))
        assertNull(LocalStorageStore.load())
        LocalStorageStore.clear()
    }
}

/** Runs [block] with the page's `localStorage` swapped by [swap], which answers what [restoreStorage] puts back. */
private fun withStorage(
    swap: () -> JsAny?,
    block: () -> Unit,
) {
    val before = swap()
    try {
        block()
    } finally {
        restoreStorage(before)
    }
}

private fun refuseStorage(): JsAny? = js(
    "(() => { const before = Object.getOwnPropertyDescriptor(globalThis, 'localStorage'); " +
        "Object.defineProperty(globalThis, 'localStorage', " +
        "{ configurable: true, get: () => { throw new Error('refused') } }); return before || null })()",
)

private fun hideStorage(): JsAny? = js(
    "(() => { const before = Object.getOwnPropertyDescriptor(globalThis, 'localStorage'); " +
        "Object.defineProperty(globalThis, 'localStorage', " +
        "{ configurable: true, get: () => undefined }); return before || null })()",
)

private fun fillStorage(): JsAny? = js(
    "(() => { const before = Object.getOwnPropertyDescriptor(globalThis, 'localStorage'); " +
        "const full = { setItem: () => { throw new Error('full') } }; " +
        "Object.defineProperty(globalThis, 'localStorage', " +
        "{ configurable: true, get: () => full }); return before || null })()",
)

private fun restoreStorage(before: JsAny?): Unit = js(
    "(() => { if (before) { Object.defineProperty(globalThis, 'localStorage', before) } " +
        "else { delete globalThis.localStorage } })()",
)

private fun getItem(key: String): String? = js("globalThis.localStorage.getItem(key)")

private fun setItem(
    key: String,
    text: String,
): Unit = js("globalThis.localStorage.setItem(key, text)")

private fun removeItem(key: String): Unit = js("globalThis.localStorage.removeItem(key)")
