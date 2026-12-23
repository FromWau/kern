@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.test.support

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.linux.RLIMIT_NOFILE
import platform.linux.getrlimit
import platform.linux.rlimit
import platform.linux.setrlimit

/** Runs [block] with this process allowed [descriptors] open files, putting its own limit back afterwards. */
public inline fun <T> withDescriptorLimit(
    descriptors: Long,
    block: () -> T,
): T = memScoped {
    val previous = alloc<rlimit>()
    check(getrlimit(RLIMIT_NOFILE, previous.ptr) == 0)
    val limited = alloc<rlimit>()
    limited.rlim_cur = descriptors.convert()
    limited.rlim_max = previous.rlim_max
    check(setrlimit(RLIMIT_NOFILE, limited.ptr) == 0)
    try {
        block()
    } finally {
        setrlimit(RLIMIT_NOFILE, previous.ptr)
    }
}
