package com.fromwau.kern.socket

import com.fromwau.kern.host.Errno
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map
import com.fromwau.kern.test.support.linuxNumber
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/**
 * Sends a byte with a pipe end over a pair, takes every descriptor this process may still open, and reads the byte:
 * the line says what that read and the next one, after the descriptors were given back, answered. Run in a process
 * with a low descriptor limit, which fills quickly.
 */
internal suspend fun droppedDescriptorsReport(): String {
    (val client = one, val peer = other) = UnixSocket.pair().assertSuccess()
    (val readEnd, val writeEnd) = pipe()
    // A JVM reads each class from a file when first used, which it cannot at the limit: these use them all first.
    client.write(byteArrayOf(0), listOf(writeEnd)).assertSuccess()
    peer.readExactly(1).assertSuccess()
    peer.takeReceivedFds(1).forEach(OwnedFd::close)
    val _ = peer.readExactly(-1)
    val _ = SocketCall.Duplicate.failed(Errno.EMFILE.linuxNumber)
    val _ = SocketError.DescriptorsDropped.toString()

    client.write(byteArrayOf(7), listOf(writeEnd)).assertSuccess()
    val held = mutableListOf<OwnedFd>()
    while (true) held += readEnd.dup().getOrElse { break }
    val first = peer.readExactly(1)
    held.forEach(OwnedFd::close)
    val second = withTimeoutOrNull(5.seconds) { peer.readExactly(1).map { it.toList() } } ?: "nothing within 5 s"
    return "dropped: $first, then $second, with ${peer.takeReceivedFds(1).size} descriptors"
}

/** What [droppedDescriptorsReport] answers where the system drops the descriptor. */
internal const val DROPPED_REPORT: String =
    "dropped: Error(error=DescriptorsDropped), then Success(value=[7]), with 0 descriptors"
