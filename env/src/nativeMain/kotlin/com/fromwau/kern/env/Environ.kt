@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.readBytes

/** The variables of a C `environ` list. */
internal fun variablesOf(entries: CPointer<CPointerVar<ByteVar>>?): Map<String, String> {
    val variables = LinkedHashMap<String, String>()
    if (entries == null) return variables
    var index = 0
    while (true) {
        val entry = entries[index++] ?: return variables
        var length = 0
        while (entry[length] != 0.toByte()) length++
        variables.putEntry(entry.readBytes(length))
    }
}
