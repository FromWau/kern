@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.forkprobe.kern_probe_swap_environ
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped

actual fun <T> withEnviron(
    change: (List<ByteArray>) -> List<ByteArray>,
    block: (List<ByteArray>) -> T,
): T = memScoped {
    val entries = change(inheritedEnvironment())
    val previous = kern_probe_swap_environ(cStrings(entries))
    try {
        block(entries)
    } finally {
        kern_probe_swap_environ(previous)
    }
}
