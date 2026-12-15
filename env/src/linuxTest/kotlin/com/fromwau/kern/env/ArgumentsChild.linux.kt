@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.getOrElse
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.fputs
import platform.posix.stdout
import kotlin.system.exitProcess

/**
 * The child [ArgumentsLinuxTest] starts: prints, in hex, each argument as [argumentsOs] reads it on one line, then the
 * value of `KERN_ENV_RAW` as [SystemVariables] holds it on the next, then why [arguments] has no text, or `text`.
 */
fun argumentsChildMain() {
    val words = argumentsOs().getOrElse { exitProcess(2) }
    fputs(words.joinToString(" ") { it.hex() } + "\n", stdout)
    fputs((SystemVariables.getOs("KERN_ENV_RAW")?.hex() ?: "unset") + "\n", stdout)
    fputs((arguments().errorOrNull()?.toString() ?: "text") + "\n", stdout)
}

private fun OsString.hex(): String =
    encodedBytes().joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
