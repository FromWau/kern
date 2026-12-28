package com.fromwau.kern.logger

internal actual inline val Throwable.isNoRoom: Boolean
    get() = this is VirtualMachineError
