@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

private const val KEY = "kern.crash-screen.report"

/**
 * Keeps the report in the page's `localStorage`, which every page of its origin shares. Where the browser has none,
 * refuses it, as it may in a private window, or has no room left in it, nothing is kept.
 */
internal object LocalStorageStore : ReportStore {
    override fun save(report: CrashReport): Boolean = setItem(KEY, report.toSavedText())

    override fun load(): CrashReport? {
        val text = itemOrNull(KEY) ?: return null
        val report = savedReportOrNull(text)
        if (report == null) clear()
        return report
    }

    override fun clear() = removeItem(KEY)
}

// The catch is JavaScript's, as reading the localStorage property itself may throw.
private fun setItem(
    key: String,
    text: String,
): Boolean = js(
    "(() => { try { globalThis.localStorage.setItem(key, text); return true } catch (e) { return false } })()",
)

private fun itemOrNull(key: String): String? =
    js("(() => { try { return globalThis.localStorage.getItem(key) || null } catch (e) { return null } })()")

private fun removeItem(key: String): Unit =
    js("(() => { try { globalThis.localStorage.removeItem(key) } catch (e) { } })()")
