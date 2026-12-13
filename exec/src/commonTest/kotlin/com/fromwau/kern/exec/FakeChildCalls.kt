package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import com.fromwau.kern.test.support.linuxNumber

/** One call a [FakeChildCalls] took, with its arguments. */
sealed interface FakeCall {
    data class Waitid(val idType: Int, val id: Int, val options: Int) : FakeCall

    data class Kill(val pid: Int, val signal: Int) : FakeCall

    data class Close(val fd: Int) : FakeCall

    data class Wake(val fd: Int) : FakeCall
}

/**
 * [ChildCalls] that record each call in [calls] and answer each `waitid` with the next of [waits], failing it with
 * ECHILD once they run out. The calls only the reader makes are not faked.
 */
internal class FakeChildCalls(vararg waits: Waited) : ChildCalls {
    private val waits = ArrayDeque(waits.toList())
    val calls = mutableListOf<FakeCall>()

    override fun waitid(idType: Int, id: Int, options: Int): Waited {
        calls += FakeCall.Waitid(idType, id, options)
        return waits.removeFirstOrNull() ?: Waited.Failed(Errno.ECHILD.linuxNumber)
    }

    override fun kill(pid: Int, signal: Int): Int {
        calls += FakeCall.Kill(pid, signal)
        return 0
    }

    override fun close(fd: Int) {
        calls += FakeCall.Close(fd)
    }

    override fun wake(fd: Int) {
        calls += FakeCall.Wake(fd)
    }

    override fun poll(fds: IntArray, ready: BooleanArray): Int = error("not faked")

    override fun read(fd: Int, buffer: ByteArray, size: Int): CallAnswer = error("not faked")

    override fun pending(fd: Int): Int = error("not faked")

    override fun takeWake(fd: Int): Unit = error("not faked")
}
