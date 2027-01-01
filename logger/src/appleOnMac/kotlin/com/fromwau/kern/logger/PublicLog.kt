@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.logger.oslog.kern_os_log_public
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.objcPtr
import platform.darwin.os_log_t
import platform.darwin.os_log_type_t

/** Writes [text] to [log], readable in a release build too. */
internal fun writePublic(log: os_log_t, type: os_log_type_t, text: String) {
    kern_os_log_public(interpretCPointer<COpaque>(log.objcPtr()), type, text)
}
