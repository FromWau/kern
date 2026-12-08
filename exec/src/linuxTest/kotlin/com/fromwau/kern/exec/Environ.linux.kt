@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.forkprobe.kern_probe_swap_environ
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.set

actual fun <T> withEnviron(
    change: (List<ByteArray>) -> List<ByteArray>,
    block: (List<ByteArray>) -> T,
): T = memScoped {
    val entries = change(inheritedEnvironment())
    val array = allocArray<CPointerVar<ByteVar>>(entries.size + 1)
    entries.forEachIndexed { index, entry ->
        val text = allocArray<ByteVar>(entry.size + 1)
        entry.forEachIndexed { at, byte -> text[at] = byte }
        text[entry.size] = 0
        array[index] = text
    }
    array[entries.size] = null
    val previous = kern_probe_swap_environ(array)
    try {
        block(entries)
    } finally {
        kern_probe_swap_environ(previous)
    }
}

