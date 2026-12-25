package com.fromwau.kern.terminal

import android.system.Os
import java.io.FileDescriptor

// None is a terminal in an app process; one started through adb shell or a terminal app may have them.
internal actual fun platformIo(): PlatformIo = jvmPlatformIo(
    isTty = { Os.isatty(FileDescriptor.out) },
    inIsTty = { Os.isatty(FileDescriptor.`in`) },
    errIsTty = { Os.isatty(FileDescriptor.err) },
)
