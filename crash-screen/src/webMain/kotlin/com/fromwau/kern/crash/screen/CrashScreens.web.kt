@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import com.fromwau.kern.host.isNode
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js

/**
 * Catches what nothing in the page caught, saves it in the page's `localStorage` and loads the page again, where
 * [CrashGate] shows the report before the app.
 *
 * A page that refuses to save, and one whose last report was not dismissed yet, is not loaded again. Without a page, as
 * on Node.js and in a worker, [install] answers [CrashScreenError.Unsupported].
 */
public actual class CrashScreens {
    public actual val isCrashProcess: Boolean = false

    public actual fun install(app: CrashApp): EmptyResult<CrashScreenError> {
        val crashes = windowCrashes ?: return Err(CrashScreenError.Unsupported)
        Installed.set(app, LocalStorageStore)
        crashes.install(app)
        return Ok(Unit)
    }
}

// One for the page, as its listeners outlive any CrashScreens.
private val windowCrashes: PageCrashes? by lazy {
    browserWindowOrNull()?.let { window -> PageCrashes(window, LocalStorageStore, ::reloadSoon) }
}

/** Saves the first crash [page], an `EventTarget`, tells of and then calls [reload]. */
internal class PageCrashes(
    private val page: JsAny,
    private val store: ReportStore,
    private val reload: () -> Unit,
) {
    private var app: CrashApp? = null

    fun install(app: CrashApp) {
        val isListening = this.app != null
        this.app = app
        if (isListening) return
        listenForErrors(page, event = "error", field = "error") { onCrash(it) }
        listenForErrors(page, event = "unhandledrejection", field = "reason") { onCrash(it) }
    }

    private fun onCrash(error: JsAny) {
        val app = app ?: return
        // A second load could loop, and what follows a crash is often only its consequence, so the first report stays.
        if (store.load() != null) return
        val crash = recordCrash(store) {
            app.reportOf(
                type = textOrNull(error, "name")?.removePrefix("kotlin.") ?: "Error",
                message = textOrNull(error, "message"),
                where = null,
                trace = textOrNull(error, "stack").orEmpty(),
            )
        }
        if (crash.isSaved) reload()
    }
}

// On Node.js a test or a library may define a `window` that is no page.
private fun browserWindowOrNull(): JsAny? = if (isNode()) null else windowOrNull()

private fun windowOrNull(): JsAny? = js("typeof window === 'undefined' ? null : window")

// In a task of its own, so a crash reporter that listens after this one can still start to send.
private fun reloadSoon(): Unit = js("setTimeout(() => window.location.reload(), 0)")

private fun listenForErrors(
    page: JsAny,
    event: String,
    field: String,
    onError: (JsAny) -> Unit,
): Unit = js("page.addEventListener(event, e => { if (e[field] instanceof Error) onError(e[field]) })")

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
