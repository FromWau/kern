@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.promise
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlin.js.js
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The events go to a target of the test's own: on the real window the test runner takes each for a failed test.
class WebCrashBrowserTest {
    private val page = newEventTarget()
    private val saved = PageStore()
    private val store = WebReportStore(saved, ReloadMark(echo))
    private var reloads = 0
    private val crashes = PageCrashes(page) { reloads++ }

    @AfterTest
    fun cleanUp() = ReloadMark(echo).remove()

    @Test
    fun `an error event is saved with type message and trace and loads the page again`() {
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, newError("IllegalStateException", "no track selected"))

        val report = saved.reports.single()
        assertEquals("echo", report.app)
        assertEquals("IllegalStateException", report.type)
        assertEquals("no track selected", report.message)
        assertNull(report.where)
        assertContains(report.trace, "at the test")
        assertEquals(1, reloads)
    }

    @Test
    fun `an unhandled rejection is saved with type message and trace and loads the page again`() {
        crashes.install(app("echo"), store)

        val _ = dispatchRejection(page, newError("IllegalStateException", "no track selected"))

        val report = saved.reports.single()
        assertEquals("IllegalStateException", report.type)
        assertEquals("no track selected", report.message)
        assertContains(report.trace, "at the test")
        assertEquals(1, reloads)
    }

    @Test
    fun `the kotlin package is taken off the type`() {
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, newError("kotlin.IllegalStateException", "no track selected"))

        assertEquals("IllegalStateException", saved.reports.single().type)
    }

    @Test
    fun `an error with an empty message has none`() {
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, newError("TypeError", ""))

        assertNull(saved.reports.single().message)
    }

    @Test
    fun `an error whose fields throw is still saved`() {
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, newErrorThatThrows())

        val report = saved.reports.single()
        assertNotNull(report.crashedAt)
        assertEquals(CrashReport("echo", "Error", null, null, report.crashedAt, "Error", emptyList()), report)
        assertEquals(1, reloads)
    }

    @Test
    fun `an error without a stack has its text as the trace`() {
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, withStack(newError("TypeError", "no track"), ""))

        assertEquals("TypeError: no track", saved.reports.single().trace)
    }

    @Test
    fun `the causes of a JavaScript error are in the trace`() {
        crashes.install(app("echo"), store)
        val error = newError("TypeError", "no track")

        val _ = dispatchError(page, withCause(error, newError("RangeError", "disk gone")))

        assertEquals(
            "TypeError: no track at the test\nCaused by: RangeError: disk gone at the test",
            saved.reports.single().trace,
        )
    }

    @Test
    fun `an error that is its own cause is still saved`() {
        crashes.install(app("echo"), store)
        val error = newError("TypeError", "no track")

        val _ = dispatchError(page, withCause(error, error))

        assertEquals("no track", saved.reports.single().message)
    }

    @Test
    fun `a thrown Kotlin exception is saved with its class message and causes`() {
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, thrownBy { throw NoTrackException("no track", IllegalStateException("disk gone")) })

        val report = saved.reports.single()
        assertEquals("NoTrackException", report.type)
        assertEquals("no track", report.message)
        assertContains(report.trace, "Caused by")
        assertContains(report.trace, "disk gone")
        assertEquals(1, reloads)
    }

    // A production build of Kotlin/JS shortens the class names an exception takes its name from.
    @Test
    fun `a Kotlin exception with a shortened name is saved with its class`() {
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, withName(thrownBy { throw NoTrackException("no track", null) }, "t"))

        assertEquals("NoTrackException", saved.reports.single().type)
    }

    @Test
    fun `a Kotlin exception without a message has none`() {
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, thrownBy { throw NoTrackException(null, null) })

        assertNull(saved.reports.single().message)
    }

    @Test
    fun `a failed promise of a coroutine is saved`() = runTest {
        crashes.install(app("echo"), store)

        dispatchPromiseOf(page) { throw NoTrackException("no track", null) }

        val report = saved.reports.single()
        assertEquals("NoTrackException", report.type)
        assertEquals("no track", report.message)
        assertEquals(1, reloads)
    }

    @Test
    fun `a cancelled promise of a coroutine is no crash`() = runTest {
        crashes.install(app("echo"), store)

        dispatchPromiseOf(page) { throw CancellationException("the scope ended") }

        assertEquals(emptyList(), saved.reports)
        assertEquals(0, reloads)
    }

    @Test
    fun `an aborted request is no crash and another DOM error is one`() {
        crashes.install(app("echo"), store)

        val _ = dispatchRejection(page, newDomError("AbortError"))
        assertEquals(emptyList(), saved.reports)
        assertEquals(0, reloads)

        val _ = dispatchRejection(page, newDomError("NotAllowedError"))
        assertEquals("NotAllowedError", saved.reports.single().type)
        assertEquals(1, reloads)
    }

    @Test
    fun `an event without an error object is no crash`() {
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, null)
        val _ = dispatchRejection(page, null)
        val _ = dispatchRejection(page, textValue("offline"))

        assertEquals(emptyList(), saved.reports)
        assertEquals(0, reloads)
    }

    @Test
    fun `a waiting report stays and the page is not loaded again`() {
        val waiting = CrashReport("echo", "Error", "the first", null, CRASHED_AT, "", emptyList())
        assertTrue(store.save(waiting))
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, newError("Error", "the second"))

        assertEquals(listOf(waiting), saved.reports)
        assertEquals(0, reloads)
    }

    @Test
    fun `a crash while a report is shown clears it and does not load the page again`() {
        assertTrue(store.save(CrashReport("echo", "Error", "the shown one", null, CRASHED_AT, "", emptyList())))
        crashes.install(app("echo"), store)

        Installed.gateOpened()
        try {
            val _ = dispatchError(page, newError("Error", "in the crash screen"))
        } finally {
            Installed.gateClosed()
        }

        assertNull(store.load())
        assertEquals(1, saved.reports.size)
        assertEquals(0, reloads)
    }

    @Test
    fun `an error that comes as both events gives one report`() {
        crashes.install(app("echo"), store)
        val error = newError("Error", "once")

        val _ = dispatchError(page, error)
        val _ = dispatchRejection(page, error)

        assertEquals(1, saved.reports.size)
        assertEquals(1, reloads)
    }

    @Test
    fun `a crash after the report was dismissed is saved again`() {
        crashes.install(app("echo"), store)
        val _ = dispatchError(page, newError("Error", "the first"))
        store.clear()

        val _ = dispatchError(page, newError("Error", "the second"))

        assertEquals("the second", saved.reports.last().message)
        assertEquals(2, reloads)
    }

    @Test
    fun `a page that cannot save is not loaded again`() {
        saved.isRefusing = true
        crashes.install(app("echo"), store)

        val _ = dispatchError(page, newError("Error", "no room"))

        assertEquals(0, reloads)
    }

    @Test
    fun `a page whose setup clears the report and crashes again is loaded again once`() {
        repeat(3) {
            val loadedPage = newEventTarget()
            PageCrashes(loadedPage) { reloads++ }.install(app("echo"), WebReportStore(saved, ReloadMark(echo)))
            saved.clear()
            val _ = dispatchError(loadedPage, newError("Error", "in the setup"))
        }

        assertEquals(3, saved.reports.size)
        assertEquals(1, reloads)
    }

    @Test
    fun `a page that may not use sessionStorage saves the report and is not loaded again`() {
        crashes.install(app("echo"), store)
        withStorage("sessionStorage", ::refuseStorage) {
            val _ = dispatchError(page, newError("Error", "no mark"))
        }

        assertEquals("no mark", saved.reports.single().message)
        assertEquals(0, reloads)
    }

    @Test
    fun `each app has a mark of its own`() {
        val enigma = ReloadMark(AppId("com", "fromwau", "enigma"))
        try {
            assertTrue(ReloadMark(echo).set())
            assertFalse(ReloadMark(echo).set())
            assertTrue(enigma.set())
        } finally {
            enigma.remove()
        }
    }

    @Test
    fun `apps whose ids read the same once joined have marks of their own`() {
        val marks = listOf(
            AppId("com", "foo.bar", "app"),
            AppId("com.foo", "bar", "app"),
            AppId("com", "foo/bar", "app"),
            AppId("com/foo", "bar", "app"),
        ).map(::ReloadMark)
        try {
            assertEquals(listOf(true, true, true, true), marks.map { it.set() })
        } finally {
            marks.forEach { it.remove() }
        }
    }

    @Test
    fun `a second install replaces the first and listens once`() {
        val listened = countListeners(page)
        crashes.install(app("echo"), store)
        crashes.install(app("enigma"), store)

        val _ = dispatchError(page, newError("Error", "once"))

        assertEquals("enigma", saved.reports.single().app)
        assertEquals(2, listenerCount(listened))
    }

    @Test
    fun `other listeners still run and the browser still prints the error`() {
        var heard = 0
        listenTo(page) { heard++ }
        crashes.install(app("echo"), store)
        listenTo(page) { heard++ }

        assertTrue(dispatchError(page, newError("Error", "heard")), "the event was cancelled")
        assertTrue(dispatchRejection(page, newError("Error", "heard")), "the event was cancelled")

        assertEquals(4, heard)
    }
}

private val echo = AppId("com", "fromwau", "echo")

private class NoTrackException(
    message: String?,
    cause: Throwable?,
) : Exception(message, cause)

private fun app(name: String): CrashApp = CrashApp(AppId("com", "fromwau", name), ownPackage = "com.fromwau.$name")

private class PageStore : ReportStore {
    val reports = mutableListOf<CrashReport>()
    var isRefusing = false
    private var waiting: CrashReport? = null

    override fun save(report: CrashReport): Boolean {
        if (isRefusing) return false
        reports += report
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

private fun withStack(
    error: JsAny,
    stack: String,
): JsAny = js("Object.defineProperty(error, 'stack', { value: stack })")

private fun withName(
    error: JsAny,
    name: String,
): JsAny = js("Object.defineProperty(error, 'name', { value: name })")

private fun withCause(
    error: JsAny,
    cause: JsAny,
): JsAny = js("Object.defineProperty(error, 'cause', { value: cause })")

private fun newDomError(name: String): JsAny = js("new DOMException('refused', name)")

/** What JavaScript catches of a throw in [block]. */
private fun thrownBy(block: () -> Unit): JsAny = js(
    "(() => { try { block() } catch (e) { return e } throw new Error('nothing was thrown') })()",
)

/** Sends [page] what the promise of a coroutine running [block] is rejected with, as the browser does. */
private suspend fun dispatchPromiseOf(
    page: JsAny,
    block: () -> Unit,
) {
    val isSent = CompletableDeferred<Unit>()
    val promise = CoroutineScope(SupervisorJob()).promise<JsAny?> {
        block()
        null
    }
    onRejected(promise) { reason ->
        val _ = dispatchRejection(page, reason)
        val _ = isSent.complete(Unit)
    }
    isSent.await()
}

private fun onRejected(
    promise: Promise<JsAny?>,
    onReason: (JsAny) -> Unit,
): Unit = js("promise.then(null, reason => onReason(reason))")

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
