package com.fromwau.kern.env

import com.fromwau.kern.host.isNode
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

internal actual fun argumentsHere(): Result<List<OsString>, ArgumentsError> {
    if (!isNode()) return Err(ArgumentsError.Unsupported)
    val words = nodeArguments()
    // Node decodes each word as UTF-8 and holds no bytes to read them again.
    return Ok(if (words.isEmpty()) emptyList() else words.substring(1).split(SEPARATOR).map(::OsString))
}

/** Begins each word in [nodeArguments]'s answer: no argument holds a NUL, as a C string cannot. */
private const val SEPARATOR = "\u0000"

// Each word after Node's path and the script's, every one led by a NUL, so no words is the empty string.
private fun nodeArguments(): String = js("process.argv.slice(2).map(word => '\\0' + word).join('')")
