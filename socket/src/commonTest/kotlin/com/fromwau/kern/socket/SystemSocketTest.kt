package com.fromwau.kern.socket

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.linuxNumber
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** What [SystemConnection], [SystemListener], [connectTo], [connectedPair] and [listenAt] make of each raw answer. */
class SystemSocketTest {
    private val calls = FakeSocketCalls()
    private val poller = SharedPoller(FakePollerCalls())
    private val opened = mutableListOf<AutoCloseable>()

    @AfterTest
    fun closeAll() {
        opened.forEach { it.close() }
    }

    @Test
    fun `a receive cut short by a signal is made again`() {
        calls.messages.receives += listOf(Answer(-Errno.EINTR.linuxNumber.toLong()), Answer(3))

        assertEquals(Received.Bytes(3), connection().receive(ByteArray(8), mutableListOf()))
        assertEquals(2, calls.messages.lengths.size)
    }

    @Test
    fun `a receive of no bytes is a hang-up`() {
        calls.messages.receives += Answer(0)

        assertEquals(Received.HungUp, connection().receive(ByteArray(8), mutableListOf()))
    }

    @Test
    fun `a receive that fails is judged by its errno`() {
        calls.messages.receives += listOf(
            Answer(-Errno.EAGAIN.linuxNumber.toLong()),
            Answer(-Errno.ECONNRESET.linuxNumber.toLong()),
            Answer(-Errno.ENOBUFS.linuxNumber.toLong()),
        )
        val connection = connection()

        assertEquals(Received.NothingYet, connection.receive(ByteArray(8), mutableListOf()))
        assertEquals(Received.HungUp, connection.receive(ByteArray(8), mutableListOf()))
        assertEquals(
            Received.Failed(SocketCall.Receive.failed(Errno.ENOBUFS.linuxNumber)),
            connection.receive(ByteArray(8), mutableListOf()),
        )
    }

    @Test
    fun `a receive hands out the descriptors that came and says when the system dropped some`() {
        calls.messages.receives += Answer(2, control = Rights.encode(listOf(41, 42)), controlCut = true)
        val fds = mutableListOf<OwnedFd>()

        assertEquals(Received.Bytes(2, descriptorsDropped = true), connection().receive(ByteArray(8), fds))
        // Never closed: these numbers are not this process's descriptors.
        assertEquals(listOf(41, 42), fds.map(OwnedFd::number))
    }

    @Test
    fun `a receive asks for no more than its buffer and RECEIVE_BYTES`() {
        calls.messages.receives += listOf(Answer(1), Answer(1))
        val connection = connection()

        val _ = connection.receive(ByteArray(5), mutableListOf())
        val _ = connection.receive(ByteArray(RECEIVE_BYTES * 2), mutableListOf())

        assertEquals(listOf(5, RECEIVE_BYTES), calls.messages.lengths)
    }

    @Test
    fun `a send cut short by a signal is made again with the descriptors encoded`() {
        calls.messages.sends += listOf(-Errno.EINTR.linuxNumber.toLong(), 4L)
        val bytes = ByteArray(SEND_BYTES * 2)

        val sent = connection().send(bytes, from = 1, fds = listOf(OwnedFd(41)))

        assertEquals(Sent.Bytes(4), sent)
        assertEquals(listOf(SEND_BYTES, SEND_BYTES), calls.messages.sent.map { it.length })
        assertContentEquals(Rights.encode(listOf(41)), calls.messages.sent.last().control)
    }

    @Test
    fun `a send without descriptors carries no control data`() {
        calls.messages.sends += 3L

        assertEquals(Sent.Bytes(3), connection().send(ByteArray(3), from = 0, fds = emptyList()))
        assertNull(calls.messages.sent.single().control)
    }

    @Test
    fun `a send that fails is judged by its errno`() {
        calls.messages.sends += listOf(
            -Errno.EAGAIN.linuxNumber.toLong(),
            -Errno.EPIPE.linuxNumber.toLong(),
            -Errno.ENOBUFS.linuxNumber.toLong(),
        )
        val connection = connection()

        assertEquals(Sent.NothingYet, connection.send(ByteArray(1), 0, emptyList()))
        assertEquals(Sent.Failed(SocketError.Closed), connection.send(ByteArray(1), 0, emptyList()))
        assertEquals(
            Sent.Failed(SocketCall.Send.failed(Errno.ENOBUFS.linuxNumber)),
            connection.send(ByteArray(1), 0, emptyList()),
        )
    }

    @Test
    fun `finishing sending that fails names shutdown and its errno`() {
        calls.shutdownAnswer = -Errno.ENOBUFS.linuxNumber

        assertEquals(Err(SocketCall.Shutdown.failed(Errno.ENOBUFS.linuxNumber)), connection().finishSending())
    }

    @Test
    fun `a connect waits out a full backlog until the listener answers`() = runBlocking<Unit> {
        calls.connects += listOf(-Errno.EAGAIN.linuxNumber, -Errno.EAGAIN.linuxNumber, 0)

        val connection = connectTo(PATH, calls, poller).assertSuccess().also(::keep)

        assertIs<SystemConnection>(connection)
        assertEquals(3, calls.connectAttempts)
        assertEquals(emptyList(), calls.closed)
    }

    @Test
    fun `a connect refused after a full backlog closes its socket`() = runBlocking<Unit> {
        calls.connects += listOf(-Errno.EAGAIN.linuxNumber, -Errno.ECONNREFUSED.linuxNumber)

        assertEquals(Err(SocketError.Refused(PATH)), connectTo(PATH, calls, poller))
        assertEquals(listOf(FakeSocketCalls.SOCKET), calls.closed)
    }

    @Test
    fun `a socket the system will not open fails the connect before any attempt`() = runBlocking<Unit> {
        calls.openAnswer = -Errno.EMFILE.linuxNumber

        assertEquals(Err(SocketCall.Socket.failed(Errno.EMFILE.linuxNumber)), connectTo(PATH, calls, poller))
        assertEquals(0, calls.connectAttempts)
    }

    @Test
    fun `a pair the system will not make names socketpair`() {
        calls.pairAnswer = -Errno.EMFILE.linuxNumber

        assertEquals(Err(SocketCall.SocketPair.failed(Errno.EMFILE.linuxNumber)), connectedPair(calls, poller))
    }

    @Test
    fun `a bind that fails closes the socket and names no listen`() {
        calls.bindAnswer = -Errno.ENOENT.linuxNumber

        assertEquals(Err(ListenError.NotFound(PATH)), listenAt(PATH, calls, poller))
        assertEquals(listOf(FakeSocketCalls.SOCKET), calls.closed)
        assertEquals(0, calls.listenAttempts)
    }

    @Test
    fun `a listen that fails closes the socket and names listen`() {
        calls.listenAnswer = -Errno.ENOBUFS.linuxNumber

        assertEquals(Err(SocketCall.Listen.listenFailed(Errno.ENOBUFS.linuxNumber)), listenAt(PATH, calls, poller))
        assertEquals(listOf(FakeSocketCalls.SOCKET), calls.closed)
    }

    @Test
    fun `an accept cut short by a signal is made again`() = runBlocking<Unit> {
        calls.accepts += listOf(-Errno.EINTR.linuxNumber, CLIENT)
        val listener = listenAt(PATH, calls, poller).assertSuccess().also(::keep)

        assertIs<SystemConnection>(listener.accept().assertSuccess().also(::keep))
        assertEquals(2, calls.acceptAttempts)
    }

    @Test
    fun `an accept that fails otherwise names accept4 and its errno`() = runBlocking<Unit> {
        calls.accepts += -Errno.EMFILE.linuxNumber
        val listener = listenAt(PATH, calls, poller).assertSuccess().also(::keep)

        assertEquals(Err(SocketCall.Accept.failed(Errno.EMFILE.linuxNumber)), listener.accept())
    }

    private fun connection(): Connection = calls.connection(FakeSocketCalls.SOCKET, poller).assertSuccess().also(::keep)

    private fun keep(connection: Connection) {
        opened += AutoCloseable { connection.close() }
    }

    private fun keep(listener: Listener) {
        opened += AutoCloseable { listener.close() }
    }

    private companion object {
        val PATH = Path("/run/fake.sock")
        const val CLIENT = 9
    }
}

/** One scripted `recvmsg`: its [count] or minus the errno, and the [control] data with it. */
private class Answer(val count: Long, val control: ByteArray = ByteArray(0), val controlCut: Boolean = false)

/** Socket calls answering what a test scripts, every descriptor a number no real file has. */
private class FakeSocketCalls : SocketCalls {
    val messages = FakeMessageCalls()
    val connects = ArrayDeque<Int>()
    val accepts = ArrayDeque<Int>()
    val closed = mutableListOf<Int>()
    var openAnswer = SOCKET
    var pairAnswer = 0
    var bindAnswer = 0
    var listenAnswer = 0
    var shutdownAnswer = 0
    var connectAttempts = 0
        private set
    var listenAttempts = 0
        private set
    var acceptAttempts = 0
        private set

    override fun open(): Int = openAnswer

    override fun pair(ends: IntArray): Int {
        if (pairAnswer < 0) return pairAnswer
        ends[0] = SOCKET
        ends[1] = SOCKET + 1
        return 0
    }

    override fun connect(
        fd: Int,
        pathBytes: ByteArray,
    ): Int {
        connectAttempts++
        return connects.removeFirst()
    }

    override fun bind(
        fd: Int,
        pathBytes: ByteArray,
    ): Int = bindAnswer

    override fun listen(fd: Int): Int {
        listenAttempts++
        return listenAnswer
    }

    override fun accept(fd: Int): Int {
        acceptAttempts++
        return accepts.removeFirst()
    }

    override fun shutdownOutput(fd: Int): Int = shutdownAnswer

    override fun duplicate(fd: Int): Int = fd + 1

    override fun close(fd: Int) {
        closed += fd
    }

    override fun messages(): MessageCalls = messages

    companion object {
        const val SOCKET = 7
    }
}

/** What one scripted `sendmsg` was handed. */
private class SentMessage(val length: Int, val control: ByteArray?)

private class FakeMessageCalls : MessageCalls {
    val receives = ArrayDeque<Answer>()
    val sends = ArrayDeque<Long>()
    val lengths = mutableListOf<Int>()
    val sent = mutableListOf<SentMessage>()

    override var controlLength: Int = 0
    override var controlCut: Boolean = false

    override fun receive(
        fd: Int,
        into: ByteArray,
        length: Int,
        control: ByteArray,
    ): Long {
        lengths += length
        val answer = receives.removeFirst()
        if (answer.count >= 0) {
            answer.control.copyInto(control)
            controlLength = answer.control.size
            controlCut = answer.controlCut
        }
        return answer.count
    }

    override fun send(
        fd: Int,
        bytes: ByteArray,
        from: Int,
        length: Int,
        control: ByteArray?,
    ): Long {
        sent += SentMessage(length, control?.copyOf())
        return sends.removeFirst()
    }
}
