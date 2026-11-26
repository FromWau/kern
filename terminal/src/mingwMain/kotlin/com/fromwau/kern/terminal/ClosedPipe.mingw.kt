@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.terminal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.pointed
import kotlinx.cinterop.value
import platform.posix.EINVAL
import platform.posix.EPIPE
import platform.posix.__doserrno
import platform.windows.ERROR_NO_DATA

// Windows fails a write to a pipe whose reader is gone with ERROR_NO_DATA, which the C runtime has no errno for and
// reports as EINVAL; only ERROR_BROKEN_PIPE becomes EPIPE. The Windows error tells the two EINVALs apart. Only the
// runtime's argument checks give EINVAL without setting it, which writes to stdout and stderr never fail.
internal actual fun isClosedPipe(errno: Int): Boolean =
    errno == EPIPE || errno == EINVAL && __doserrno()?.pointed?.value?.toInt() == ERROR_NO_DATA
