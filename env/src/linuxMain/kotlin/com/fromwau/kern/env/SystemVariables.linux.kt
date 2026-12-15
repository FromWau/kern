@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.__environ

internal actual fun variableHere(name: String): OsString? = getenvBytes(name)

internal actual fun variablesHere(): Map<OsString, OsString> = variablesOf(__environ)
