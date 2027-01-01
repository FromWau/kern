@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.logger

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ptr
import platform.darwin.__dso_handle
import platform.darwin._os_log_internal
import platform.darwin.os_log_t
import platform.darwin.os_log_type_t

/**
 * Stands in for the C of a build on a Mac, so that a build elsewhere still compiles this module for Apple. The saved
 * unified log cannot read back what it writes (see oslog.def), the live one can.
 */
internal fun writePublic(log: os_log_t, type: os_log_type_t, text: String) {
    _os_log_internal(__dso_handle.ptr, log, type, "%{public}s", text)
}
