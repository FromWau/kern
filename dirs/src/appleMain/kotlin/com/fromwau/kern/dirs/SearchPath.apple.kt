@file:OptIn(UnsafeNumber::class)

package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path
import kotlinx.cinterop.UnsafeNumber
import platform.Foundation.NSSearchPathDirectory
import platform.Foundation.NSSearchPathDomainMask
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

/** The user's own [directory], as Foundation names it, or null when it names none. */
internal fun userDirectory(directory: NSSearchPathDirectory): Path? = searchPath(directory, NSUserDomainMask)

/** The first [directory] Foundation names in [domain], or null when it names none. */
internal fun searchPath(
    directory: NSSearchPathDirectory,
    domain: NSSearchPathDomainMask,
): Path? {
    val path = NSSearchPathForDirectoriesInDomains(directory, domain, true).firstOrNull() as? String
    return path?.let { Path(it) }
}
