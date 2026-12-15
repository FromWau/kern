package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result

// Java hands the arguments to main alone; ProcessHandle's are the whole java command line, the VM's own flags too.
internal actual fun argumentsHere(): Result<List<OsString>, ArgumentsError> = Err(ArgumentsError.Unsupported)
