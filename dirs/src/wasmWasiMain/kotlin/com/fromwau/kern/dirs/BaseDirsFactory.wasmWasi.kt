package com.fromwau.kern.dirs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result

/**
 * WASI's roots by Linux's XDG rules, from the variables its host passes in. WASI keeps no account database and no
 * owner or mode bits, so `HOME` alone names the home and `XDG_RUNTIME_DIR` is never a private folder.
 *
 * @param strict whether a blank variable is [DirsError.Blank], one holding a NUL [DirsError.HoldsNul], one set to
 *   something other than an absolute path [DirsError.NotAbsolute], and an `XDG_RUNTIME_DIR` set at all
 *   [DirsError.NotPrivate], rather than listed in [BaseDirs.ignored].
 */
public actual class BaseDirsFactory(private val strict: Boolean = false) {
    public actual fun create(): Result<BaseDirs, DirsError> =
        linuxBaseDir(SystemVariables::getOs, ::platformAccountHome, strict)
}

internal actual fun currentPlatformFactory(strict: Boolean): BaseDirsFactory = BaseDirsFactory(strict = strict)

internal actual fun platformAccountHome(): Path? = null

internal actual fun folderStatusOrNull(path: Path): FolderStatus? = null
