@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.test.support

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import platform.linux.RLIMIT_FSIZE
import platform.linux.getrlimit
import platform.linux.rlimit
import platform.linux.setrlimit
import platform.posix.SIGXFSZ
import platform.posix.signal

/**
 * Runs [block] with every write past [bytes] into one file failing with EFBIG, as a full disk fails it. Inline, so a
 * test may suspend inside [block].
 */
public inline fun <T> withFileSizeLimit(
    bytes: Long,
    block: () -> T,
): T = withSizeLimit(bytes, staticCFunction<Int, Unit> { }, block)

/**
 * Runs [block] with the file size limit at [bytes] and [onCrossed] handling SIGXFSZ, putting both back afterwards.
 * Without a handler, crossing the limit ends the process with SIGXFSZ instead of failing the write.
 */
public inline fun <T> withSizeLimit(
    bytes: Long,
    onCrossed: CPointer<CFunction<(Int) -> Unit>>,
    block: () -> T,
): T {
    val previousHandler = signal(SIGXFSZ, onCrossed)
    return memScoped {
        val previous = alloc<rlimit>()
        check(getrlimit(RLIMIT_FSIZE, previous.ptr) == 0)
        val limited = alloc<rlimit>()
        limited.rlim_cur = bytes.convert()
        limited.rlim_max = previous.rlim_max
        check(setrlimit(RLIMIT_FSIZE, limited.ptr) == 0)
        try {
            block()
        } finally {
            setrlimit(RLIMIT_FSIZE, previous.ptr)
            signal(SIGXFSZ, previousHandler)
        }
    }
}
