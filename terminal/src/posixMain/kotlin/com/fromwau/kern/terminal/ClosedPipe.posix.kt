package com.fromwau.kern.terminal

import platform.posix.EPIPE

internal actual fun isClosedPipe(errno: Int): Boolean = errno == EPIPE
