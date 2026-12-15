package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSTemporaryDirectory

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
