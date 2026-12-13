package com.fromwau.kern.process

import com.fromwau.kern.terminal.defaultTerminal

/** Exits with 3 from a `suspend fun main` that calls a suspend function, which runs its whole body in a coroutine. */
public suspend fun main() {
    val code = withoutSuspending(3)
    val terminal = defaultTerminal()
    terminal.out("exiting\n")
    terminal.afterWrites { exit(code) }
    terminal.out("after exit\n")
}

private suspend fun withoutSuspending(code: Int): Int = code
