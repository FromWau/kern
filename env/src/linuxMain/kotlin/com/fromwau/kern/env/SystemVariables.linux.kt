@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.__environ
import platform.posix.getenv

internal actual fun variableHere(name: String): String? = getenv(name)?.toKString()

internal actual fun variablesHere(): Map<String, String> = variablesOf(__environ)
