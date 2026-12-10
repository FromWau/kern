package com.fromwau.kern.exec

internal actual fun unsupportedHere(): ExecError.Unsupported? = unableToStart?.let(ExecError.Unsupported::Platform)

internal actual fun systemChildStarter(): ChildStarter = FfmStarter
