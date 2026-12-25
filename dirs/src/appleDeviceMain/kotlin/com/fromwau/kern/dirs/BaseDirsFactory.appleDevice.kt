@file:OptIn(UnsafeNumber::class)

package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import kotlin.experimental.ExperimentalNativeApi
import kotlinx.cinterop.UnsafeNumber
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSTemporaryDirectory

public actual class BaseDirsFactory {
    // No system lists: iOS, tvOS and watchOS have no folder shared between apps.
    public actual fun create(): Result<BaseDirs, DirsError> {
        val caches = userDirectory(NSCachesDirectory)
        return appleBaseDir(
            home = Path(NSHomeDirectory()),
            support = supportFolder(caches),
            caches = caches,
            temp = Path(NSTemporaryDirectory()),
            systemSupport = emptyList(),
        )
    }
}

/**
 * Application Support, but on tvOS a folder of that name in [caches]: an Apple TV lets an app write files only there,
 * which the simulator does not enforce. Its own folder, so that emptying the cache keeps the config.
 */
@OptIn(ExperimentalNativeApi::class)
private fun supportFolder(caches: Path?): Path? = when (Platform.osFamily) {
    OsFamily.TVOS -> caches?.let { Path(it, "Application Support") }
    else -> userDirectory(NSApplicationSupportDirectory)
}
