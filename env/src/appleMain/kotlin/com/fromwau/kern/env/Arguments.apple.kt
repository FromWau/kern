package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import platform.Foundation.NSProcessInfo

// Apple has no /proc, and only macOS's bindings expose `_NSGetArgv`; Foundation holds the words the process was
// started with, its own path first, decoded.
internal actual fun argumentsHere(): Result<List<OsString>, ArgumentsError> =
    Ok(NSProcessInfo.processInfo.arguments.drop(1).map { OsString(it.toString()) })
