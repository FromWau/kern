package com.fromwau.kern.process

import kotlin.system.exitProcess

internal actual fun exitHere(code: Int): Nothing = exitProcess(code)
