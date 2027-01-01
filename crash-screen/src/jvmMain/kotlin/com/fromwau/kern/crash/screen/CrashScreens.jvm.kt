package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.BaseDirsFactory
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError

public actual class CrashScreens {
    public actual val isCrashProcess: Boolean get() = false

    public actual fun install(app: CrashApp): EmptyResult<CrashScreenError> {
        awaitReplacedProcess(System.getenv(REPLACES_VARIABLE))
        return BaseDirsFactory().create()
            .mapError { CrashScreenError.NoFolder(it) }
            .flatMap { app.stateFolder(it) }
            .map { folder ->
                Installed.set(app, FileReportStore(folder))
                CrashHandler.putInFront()
            }
    }
}
