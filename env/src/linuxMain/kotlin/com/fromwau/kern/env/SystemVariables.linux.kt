@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.__environ
import platform.posix.getenv

public actual object SystemVariables : Variables {
    // getenv matches a name up to its "=", so "A=B" would read A's value if it starts with "B=".
    actual override fun get(name: String): String? = if (isVariableName(name)) getenv(name)?.toKString() else null

    actual override fun all(): Map<String, String> = variablesOf(__environ)
}
