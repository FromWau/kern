package com.fromwau.kern.dirs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.result.Result
import kotlinx.io.files.Path
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSLocalDomainMask
import platform.Foundation.NSSearchPathDirectory
import platform.Foundation.NSSearchPathDomainMask
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUserDomainMask

/**
 * @param layout whether the roots follow the macOS convention or the XDG one many command-line tools use.
 * @param strict whether a blank variable is [DirsError.Blank], one holding a NUL [DirsError.HoldsNul], and one set to
 *   something other than an absolute path [DirsError.NotAbsolute], rather than listed in [BaseDirs.ignored]; only
 *   [DirLayout.Xdg] reads any.
 */
public actual class BaseDirsFactory(
    private val layout: DirLayout = DirLayout.Native,
    private val strict: Boolean = false,
) {
    public actual fun create(): Result<BaseDirs, DirsError> = when (layout) {
        DirLayout.Native -> appleBaseDir(
            home = Path(NSHomeDirectory()),
            support = userDirectory(NSApplicationSupportDirectory),
            caches = userDirectory(NSCachesDirectory),
            temp = Path(NSTemporaryDirectory()),
            systemSupport = listOfNotNull(searchPath(NSApplicationSupportDirectory, NSLocalDomainMask)),
        )
        // Foundation's temp folder rather than $TMPDIR.
        DirLayout.Xdg -> macosXdgBaseDir(SystemVariables::get, ::NSHomeDirectory, strict) { Path(NSTemporaryDirectory()) }
    }
}

private fun userDirectory(directory: NSSearchPathDirectory): Path? = searchPath(directory, NSUserDomainMask)

private fun searchPath(
    directory: NSSearchPathDirectory,
    domain: NSSearchPathDomainMask,
): Path? {
    val path = NSSearchPathForDirectoriesInDomains(directory, domain, true).firstOrNull() as? String
    return path?.let { Path(it) }
}
