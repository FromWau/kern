package com.fromwau.kern.socket

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.test.support.linuxNumber

/** A path of 108 bytes, one more than a socket address holds with its NUL. */
internal val TOO_LONG_PATH: Path = Path("/" + "s".repeat(107))

/**
 * Takes every descriptor this process may still open, then connects and listens at [TOO_LONG_PATH]: the line says
 * what each answered. Run in a process with a low descriptor limit, which fills quickly.
 */
internal suspend fun pathTooLongAtLimitReport(): String {
    // A JVM reads each class from a file when first used, which it cannot at the limit: these use them all first.
    val _ = UnixSocket.connect(TOO_LONG_PATH)
    val _ = UnixSocketServer.listen(TOO_LONG_PATH)
    val _ = SocketCall.Duplicate.failed(Errno.EMFILE.linuxNumber)
    (val readEnd, val writeEnd) = pipe()
    val held = mutableListOf<OwnedFd>()
    while (true) held += readEnd.dup().getOrElse { break }
    val connect = UnixSocket.connect(TOO_LONG_PATH)
    val listen = UnixSocketServer.listen(TOO_LONG_PATH)
    held.forEach(OwnedFd::close)
    readEnd.close()
    writeEnd.close()
    return "too long at the limit: $connect, $listen"
}

/** What [pathTooLongAtLimitReport] answers where the path is checked before a socket is opened. */
internal val PATH_TOO_LONG_AT_LIMIT_REPORT: String =
    "too long at the limit: ${Err(SocketError.PathTooLong(TOO_LONG_PATH))}, " +
        "${Err(ListenError.PathTooLong(TOO_LONG_PATH))}"
