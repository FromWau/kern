package com.fromwau.kern.exec

internal actual fun unsupportedHere(): ExecError.Unsupported? {
    val why = unableToStart ?: oldLibc(hasMemfdCreate = testHelper.get()?.noMemfd != NoMemfd.Missing)
    return why?.let(ExecError.Unsupported::Platform)
}

internal actual fun systemChildStarter(): ChildStarter = FfmStarter
