package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError

/** The folder of this app's state under [dirs], where its report is saved. */
internal fun CrashApp.stateFolder(dirs: BaseDirs): Result<Path, CrashScreenError> =
    dirs.forApp(id).map { it.state }.mapError { CrashScreenError.NoFolder(it) }
