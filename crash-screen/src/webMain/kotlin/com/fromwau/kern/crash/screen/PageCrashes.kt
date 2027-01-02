@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import kotlin.coroutines.cancellation.CancellationException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.time.Instant

/** Saves a crash that [page], an `EventTarget`, tells of and then calls [reload], unless that could loop. */
internal class PageCrashes(
    private val page: JsAny,
    private val reload: () -> Unit,
) {
    private var installed: Installation? = null

    fun install(
        app: CrashApp,
        store: WebReportStore,
    ) {
        val isListening = installed != null
        installed = Installation(app, store)
        if (isListening) return
        listen(page, event = "error", field = "error") { onUncaught(it, isRejection = false) }
        listen(page, event = "unhandledrejection", field = "reason") { onUncaught(it, isRejection = true) }
    }

    private fun onUncaught(
        value: JsAny,
        isRejection: Boolean,
    ) {
        (val app, val store) = installed ?: return
        val thrown = value.kotlinThrowableOrNull()
        if (thrown == null && !isError(value)) return
        if (isRejection && (thrown is CancellationException || isAbortError(value))) return
        // A report whose drawing throws would otherwise stop every start.
        if (Installed.isShowingReport) {
            store.clear()
            return
        }
        // What follows a crash is often only its consequence, so the first report stays.
        if (store.load() != null) return
        val crash = if (thrown != null) {
            app.recordCrash(store, thrown)
        } else {
            app.recordCrash(store, type = { typeOf(value) }) { app.reportOfError(value, crashedAt = it) }
        }
        if (crash.isSaved && store.claimReload()) reload()
    }

    private data class Installation(val app: CrashApp, val store: WebReportStore)
}

/**
 * The Kotlin exception behind this value that JavaScript caught, or null where it is none of Kotlin's. The JavaScript
 * side alone would not do: it may be no `Error`, have a shortened name, and lacks the causes in its `stack`.
 */
internal expect fun JsAny.kotlinThrowableOrNull(): Throwable?

private fun CrashApp.reportOfError(
    error: JsAny,
    crashedAt: Instant?,
): CrashReport = reportOf(
    type = typeOf(error),
    message = textOrNull(error, "message"),
    where = null,
    crashedAt = crashedAt,
    trace = traceOf(error),
)

private fun typeOf(error: JsAny): String = textOrNull(error, "name")?.removePrefix("kotlin.") ?: "Error"

private fun traceOf(error: JsAny): String {
    val trace = textOrNull(error, "stack") ?: describe(error)
    val causes = generateSequence(causeOrNull(error)) { causeOrNull(it) }
        .take(MAX_CAUSES)
        .map { "Caused by: ${describedStackOf(it)}" }
    return (sequenceOf(trace) + causes).joinToString("\n") { it.trimEnd() }
}

// Chromium's stack starts with the error's name and message, Firefox's and WebKit's hold the frames alone.
private fun describedStackOf(error: JsAny): String {
    val description = describe(error)
    val stack = textOrNull(error, "stack").orEmpty()
    return if (stack.startsWith(description)) stack else "$description\n$stack"
}

/** An error may be its own cause. */
private const val MAX_CAUSES = 20

private fun listen(
    page: JsAny,
    event: String,
    field: String,
    onValue: (JsAny) -> Unit,
): Unit = js("page.addEventListener(event, e => { if (e[field] != null) onValue(e[field]) })")

private fun isError(value: JsAny): Boolean = js("value instanceof Error")

private fun isAbortError(value: JsAny): Boolean =
    js("typeof DOMException === 'function' && value instanceof DOMException && value.name === 'AbortError'")

/** The [field] of [error] as text; null where it is missing, empty or throws. */
private fun textOrNull(
    error: JsAny,
    field: String,
): String? = js(
    """(() => {
        try {
            const value = error[field];
            return value == null || value === '' ? null : String(value);
        } catch (e) {
            return null;
        }
    })()""",
)

private fun causeOrNull(error: JsAny): JsAny? =
    js("(() => { try { return error.cause instanceof Error ? error.cause : null } catch (e) { return null } })()")

private fun describe(error: JsAny): String =
    js("(() => { try { return String(error) } catch (e) { return 'Error' } })()")
