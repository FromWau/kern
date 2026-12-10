package com.fromwau.kern.terminal

// Console.isTerminal() does not resolve on Android, so console presence is the only probe available:
// null whenever either standard stream is redirected, and in an app process.
internal actual fun platformIo(): PlatformIo = jvmPlatformIo(isTty = { System.console() != null })
