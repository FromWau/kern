@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId

/**
 * Keeps the report in the page's `localStorage`, which every page of its origin shares, so under a key of the app [id].
 * Where the browser has none, refuses it, as it may in a private window, or has no room left in it, nothing is kept.
 */
internal class LocalStorageStore(id: AppId) : ReportStore {
    private val key = storageKey("report", id)

    override fun save(report: CrashReport): Boolean = setItem(key, report.toSavedText())

    override fun load(): CrashReport? {
        val text = itemOrNull(key) ?: return null
        val report = savedReportOrNull(text)
        if (report == null) clear()
        return report
    }

    override fun clear() = removeItem(key)
}

/** The key [what] is kept under for the app [id] in the browser's storage, which all apps of an origin share. */
internal fun storageKey(
    what: String,
    id: AppId,
): String = listOf(id.qualifier, id.organization, id.application)
    .joinToString(separator = "/", prefix = "kern.crash-screen.$what/") { part ->
        // A slash within a part would read as the end of it.
        part.replace("%", "%25").replace("/", "%2F")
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
