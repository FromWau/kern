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
 * [CrashGate] shows the report before the app. A promise that was cancelled is no crash.
 *
 * The page is loaded again once until the user dismissed the report, and not at all where the browser refuses to keep
 * the report. Without a page, as on Node.js and in a worker, [install] answers [CrashScreenError.Unsupported].
 */
public actual class CrashScreens {
    public actual val isCrashProcess: Boolean = false

    /**
     * Installs the crash screen for [app], in place of the one before. An app that clears the browser's storage when it
     * starts can lose a report that was not shown yet.
     */
    public actual fun install(app: CrashApp): EmptyResult<CrashScreenError> {
        val crashes = windowCrashes ?: return Err(CrashScreenError.Unsupported)
        val store = WebReportStore(LocalStorageStore(app.id), ReloadMark(app.id))
        Installed.set(app, store)
        crashes.install(app, store)
        return Ok(Unit)
    }
}

// One for the page, as its listeners outlive any CrashScreens.
private val windowCrashes: PageCrashes? by lazy {
    browserWindowOrNull()?.let { window -> PageCrashes(window, ::reloadSoon) }
}

// On Node.js a test or a library may define a `window` that is no page.
private fun browserWindowOrNull(): JsAny? = if (isNode()) null else windowOrNull()

private fun windowOrNull(): JsAny? = js("typeof window === 'undefined' ? null : window")

// In a task of its own, so a crash reporter that listens after this one can still start to send.
private fun reloadSoon(): Unit = js("setTimeout(() => window.location.reload(), 0)")
