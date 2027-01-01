package com.fromwau.kern.crash.screen

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** The app whose crashes are caught and where their reports go, from the newest [CrashScreens.install]. */
@OptIn(ExperimentalAtomicApi::class)
internal object Installed {
    private class Installation(val app: CrashApp, val store: ReportStore)

    private val newest = AtomicReference<Installation?>(null)
    private val isReportShown = AtomicBoolean(false)

    val app: CrashApp? get() = newest.load()?.app
    val store: ReportStore? get() = newest.load()?.store

    /** Whether [CrashGate] shows a saved report right now, so that a crash of it opens no second screen. */
    var isShowingReport: Boolean
        get() = isReportShown.load()
        set(value) = isReportShown.store(value)

    fun set(
        app: CrashApp,
        store: ReportStore,
    ) = newest.store(Installation(app, store))
}
