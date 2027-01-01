@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js

/** The [reports] of a page that is loaded again after a crash, at most once until the user dismissed the report. */
internal class WebReportStore(
    private val reports: ReportStore,
    private val reloaded: ReloadMark,
) : ReportStore by reports {
    /** Whether the page may be loaded again now. True once, until [clear]. */
    fun claimReload(): Boolean = reloaded.set()

    override fun clear() {
        reports.clear()
        reloaded.remove()
    }
}

/**
 * Says that the page was loaded again after a crash of the app [id]. Kept apart from the report, in the tab's
 * `sessionStorage`: an app that empties `localStorage` in its setup and then crashes would otherwise reload forever.
 */
internal class ReloadMark(id: AppId) {
    private val key = "kern.crash-screen.reloaded.${id.qualifier}.${id.organization}.${id.application}"

    /** False where the mark stands already, and where the browser does not keep it. */
    fun set(): Boolean = setMark(key)

    fun remove() = removeMark(key)
}

// The catch is JavaScript's, as reading the sessionStorage property itself may throw.
private fun setMark(key: String): Boolean = js(
    """(() => {
        try {
            const storage = globalThis.sessionStorage;
            if (storage.getItem(key) !== null) return false;
            storage.setItem(key, 'true');
            return true;
        } catch (e) {
            return false;
        }
    })()""",
)

private fun removeMark(key: String): Unit =
    js("(() => { try { globalThis.sessionStorage.removeItem(key) } catch (e) { } })()")
