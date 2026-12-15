@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.readBytes
import platform.posix.getenv
import platform.posix.strlen

/** The variables of a C `environ` list, as their bytes. */
internal fun variablesOf(entries: CPointer<CPointerVar<ByteVar>>?): Map<OsString, OsString> {
    val variables = LinkedHashMap<OsString, OsString>()
    if (entries == null) return variables
    var index = 0
    while (true) {
        val entry = entries[index++] ?: return variables
        variables.putEntry(entry.readBytes(strlen(entry).convert()))
    }
}

/** The bytes `getenv` holds for [name], or null when it is not set. */
internal fun getenvBytes(name: String): OsString? =
    getenv(name)?.let { OsString.fromSystemBytes(it.readBytes(strlen(it).convert())) }
