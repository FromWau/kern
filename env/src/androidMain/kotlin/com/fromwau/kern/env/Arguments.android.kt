package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result

// An app is started by the system, not with arguments.
internal actual fun argumentsHere(): Result<List<OsString>, ArgumentsError> = Err(ArgumentsError.Unsupported)
