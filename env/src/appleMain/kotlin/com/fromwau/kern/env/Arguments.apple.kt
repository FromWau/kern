package com.fromwau.kern.env

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import platform.Foundation.NSProcessInfo

// Apple has no /proc; Foundation holds the words the process was started with, its own path first.
internal actual fun argumentsHere(): Result<List<String>, ArgumentsError> =
    Ok(NSProcessInfo.processInfo.arguments.drop(1).map { it.toString() })
