package com.fromwau.kern.env

import com.fromwau.kern.result.Result

internal actual fun argumentsHere(): Result<List<String>, ArgumentsError> = procCmdlineArguments()
