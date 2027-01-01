package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.DirsError
import com.fromwau.kern.result.ResultError

/** Why a crash screen could not be installed. Nothing is installed then. */
public sealed interface CrashScreenError : ResultError {
    /**
     * There is no folder to save a report in, for the reason [cause] gives, such as an app id that names no folder or
     * an account without a home.
     */
    public data class NoFolder(val cause: DirsError) : CrashScreenError

    /** There is no page or window here to show a report in, as in a web worker. */
    public data object Unsupported : CrashScreenError
}
