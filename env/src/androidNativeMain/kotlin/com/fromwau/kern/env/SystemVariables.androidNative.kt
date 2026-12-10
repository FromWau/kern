@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.environ
import platform.posix.getenv

internal actual fun variableHere(name: String): String? = getenv(name)?.toKString()

internal actual fun variablesHere(): Map<String, String> = variablesOf(environ)
