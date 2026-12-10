package com.fromwau.kern.dirs

import com.fromwau.kern.result.Result
import kotlinx.io.files.Path
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSSearchPathDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUserDomainMask

public actual class BaseDirsFactory {
    // No system lists: iOS has no folder shared between apps.
    public actual fun create(): Result<BaseDirs, DirsError> = appleBaseDir(
        home = Path(NSHomeDirectory()),
        support = userDirectory(NSApplicationSupportDirectory),
        caches = userDirectory(NSCachesDirectory),
        temp = Path(NSTemporaryDirectory()),
        systemSupport = emptyList(),
    )
}

private fun userDirectory(directory: NSSearchPathDirectory): Path? {
    val path = NSSearchPathForDirectoriesInDomains(directory, NSUserDomainMask, true).firstOrNull() as? String
    return path?.let { Path(it) }
}
