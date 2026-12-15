package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Result

internal actual fun argumentsHere(): Result<List<OsString>, ArgumentsError> = procCmdlineArguments()
