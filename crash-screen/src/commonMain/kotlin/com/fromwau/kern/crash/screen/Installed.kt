package com.fromwau.kern.crash.screen

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** The app whose crashes are caught and where their reports go, from the newest [CrashScreens.install]. */
@OptIn(ExperimentalAtomicApi::class)
internal object Installed {
    private class Installation(val app: CrashApp, val store: ReportStore)

    private val newest = AtomicReference<Installation?>(null)
    private val openGates = AtomicInt(0)

    val app: CrashApp? get() = newest.load()?.app
    val store: ReportStore? get() = newest.load()?.store

    /** Whether a [CrashGate] shows a saved report right now, so that a crash of it opens no second screen. */
    val isShowingReport: Boolean get() = openGates.load() > 0

    /** Counts one more gate that shows a report: each activity or window of an app may hold one. */
    fun gateOpened() {
        val _ = openGates.addAndFetch(1)
    }

    /** Takes back one [gateOpened]. */
    fun gateClosed() {
        val _ = openGates.addAndFetch(-1)
    }

    fun set(
        app: CrashApp,
        store: ReportStore,
    ) = newest.store(Installation(app, store))
}
