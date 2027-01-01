@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The events go to a target of the test's own: on the real window the test runner takes each for a failed test.
class WebCrashBrowserTest {
    private val page = newEventTarget()
    private val store = MemoryStore()
    private var reloads = 0
    private val crashes = PageCrashes(page, store) { reloads++ }

    @Test
    fun `an error event is saved with type message and trace and loads the page again`() {
        crashes.install(app("echo"))

        val _ = dispatchError(page, newError("IllegalStateException", "no track selected"))

        val report = store.saved.single()
        assertEquals("echo", report.app)
        assertEquals("IllegalStateException", report.type)
        assertEquals("no track selected", report.message)
        assertNull(report.where)
        assertContains(report.trace, "at the test")
        assertEquals(1, reloads)
    }

    @Test
    fun `an unhandled rejection is saved with type message and trace and loads the page again`() {
        crashes.install(app("echo"))

        val _ = dispatchRejection(page, newError("IllegalStateException", "no track selected"))

        val report = store.saved.single()
        assertEquals("IllegalStateException", report.type)
        assertEquals("no track selected", report.message)
        assertContains(report.trace, "at the test")
        assertEquals(1, reloads)
    }

    @Test
    fun `the kotlin package is taken off the type`() {
        crashes.install(app("echo"))

        val _ = dispatchError(page, newError("kotlin.IllegalStateException", "no track selected"))

        assertEquals("IllegalStateException", store.saved.single().type)
    }

    @Test
    fun `an error with an empty message has none`() {
        crashes.install(app("echo"))

        val _ = dispatchError(page, newError("TypeError", ""))

        assertNull(store.saved.single().message)
    }

    @Test
    fun `an error whose fields throw is still saved`() {
        crashes.install(app("echo"))

        val _ = dispatchError(page, newErrorThatThrows())

        assertEquals(CrashReport("echo", "Error", null, null, "", emptyList()), store.saved.single())
        assertEquals(1, reloads)
    }

    @Test
    fun `an event without an error object is no crash`() {
        crashes.install(app("echo"))

        val _ = dispatchError(page, null)
        val _ = dispatchRejection(page, null)
        val _ = dispatchRejection(page, textValue("offline"))

        assertEquals(emptyList(), store.saved)
        assertEquals(0, reloads)
    }

    @Test
    fun `a waiting report stays and the page is not loaded again`() {
        val waiting = CrashReport("echo", "Error", "the first", null, "", emptyList())
        assertTrue(store.save(waiting))
        crashes.install(app("echo"))

        val _ = dispatchError(page, newError("Error", "the second"))

        assertEquals(listOf(waiting), store.saved)
        assertEquals(0, reloads)
    }

    @Test
    fun `an error that comes as both events gives one report`() {
        crashes.install(app("echo"))
        val error = newError("Error", "once")

        val _ = dispatchError(page, error)
        val _ = dispatchRejection(page, error)

        assertEquals(1, store.saved.size)
        assertEquals(1, reloads)
    }

    @Test
    fun `a crash after the report was dismissed is saved again`() {
        crashes.install(app("echo"))
        val _ = dispatchError(page, newError("Error", "the first"))
        store.clear()

        val _ = dispatchError(page, newError("Error", "the second"))

        assertEquals("the second", store.saved.last().message)
        assertEquals(2, reloads)
    }

    @Test
    fun `a page that cannot save is not loaded again`() {
        store.isRefusing = true
        crashes.install(app("echo"))

        val _ = dispatchError(page, newError("Error", "no room"))

        assertEquals(0, reloads)
    }

    @Test
    fun `a second install replaces the first and listens once`() {
        val listened = countListeners(page)
        crashes.install(app("echo"))
        crashes.install(app("enigma"))

        val _ = dispatchError(page, newError("Error", "once"))

        assertEquals("enigma", store.saved.single().app)
        assertEquals(2, listenerCount(listened))
    }

    @Test
    fun `other listeners still run and the browser still prints the error`() {
        var heard = 0
        listenTo(page) { heard++ }
        crashes.install(app("echo"))
        listenTo(page) { heard++ }

        assertTrue(dispatchError(page, newError("Error", "heard")), "the event was cancelled")
        assertTrue(dispatchRejection(page, newError("Error", "heard")), "the event was cancelled")

        assertEquals(4, heard)
    }
}

private fun app(name: String): CrashApp = CrashApp(AppId("com", "fromwau", name), ownPackage = "com.fromwau.$name")

private class MemoryStore : ReportStore {
    val saved = mutableListOf<CrashReport>()
    var isRefusing = false
    private var waiting: CrashReport? = null

    override fun save(report: CrashReport): Boolean {
        if (isRefusing) return false
        saved += report
        waiting = report
        return true
    }

    override fun load(): CrashReport? = waiting

    override fun clear() {
        waiting = null
    }
}

private fun newEventTarget(): JsAny = js("new EventTarget()")

private fun newError(
    name: String,
    message: String,
): JsAny = js("Object.assign(new Error(message), { name: name, stack: name + ': ' + message + ' at the test' })")

private fun newErrorThatThrows(): JsAny = js(
    """(() => {
        const refuse = { get: () => { throw new Error('unreadable'); } };
        return Object.defineProperties(new Error(), { name: refuse, message: refuse, stack: refuse });
    })()""",
)

private fun textValue(text: String): JsAny = js("text")

/** Whether the event was left uncancelled, so the browser prints the error. */
private fun dispatchError(
    page: JsAny,
    error: JsAny?,
): Boolean = js("page.dispatchEvent(new ErrorEvent('error', { error: error, cancelable: true }))")

/** Whether the event was left uncancelled, so the browser prints the error. */
private fun dispatchRejection(
    page: JsAny,
    reason: JsAny?,
): Boolean = js(
    "page.dispatchEvent(new PromiseRejectionEvent('unhandledrejection', " +
        "{ promise: Promise.resolve(), reason: reason, cancelable: true }))",
)

private fun listenTo(
    page: JsAny,
    onEvent: () -> Unit,
): Unit = js("['error', 'unhandledrejection'].forEach(type => page.addEventListener(type, () => onEvent()))")

/** Counts the listeners added to [page] from here on, read with [listenerCount]. */
private fun countListeners(page: JsAny): JsAny = js(
    """(() => {
        const counted = { listeners: 0 };
        page.addEventListener = function (type, listener) {
            counted.listeners++;
            EventTarget.prototype.addEventListener.call(page, type, listener);
        };
        return counted;
    })()""",
)

private fun listenerCount(counted: JsAny): Int = js("counted.listeners")
