@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path

/**
 * Runs [call], one Node call on [path], and throws what Node threw as an [OsCallFailure] typed from the error's
 * `code`, such as `ENOENT`, with its errno; anything thrown that is no Node error is thrown as it was.
 */
internal inline fun <T> nodeCall(
    path: Path,
    call: () -> T,
): T = try {
    call()
} catch (e: JsException) {
    throw e.asNodeFailure(path) ?: e
}

/** [OsCallFailure] for the Node error this exception carries, or null when it carries none. */
internal fun JsException.asNodeFailure(path: Path): OsCallFailure? {
    val error = nodeErrorOrNull() ?: return null
    // libuv's errno is the negated C errno on POSIX, and a number of libuv's own on Windows.
    val errno = error.errno?.let { -it }?.takeIf { hostOs != HostOs.Windows }
    return OsCallFailure(error.systemCause(), path, error.words(), errno)
}

// Node's message holds the path decoded as UTF-8, losing each byte that is not, so only the call and code are kept.
private fun NodeError.words(): String = listOfNotNull(syscall, code).joinToString(" ")

/** The cause this error's `code` names, such as `ENOENT`. */
internal fun NodeError.systemCause(): SystemCause =
    if (code == ACCESS_DENIED) SystemCause.Denied else SystemCause.ofErrnoName(code)

// The code Node's permission model gives a call it does not allow, which carries no errno.
private const val ACCESS_DENIED = "ERR_ACCESS_DENIED"

/** The Node error this exception carries, or null when it carries none. */
internal fun JsException.nodeErrorOrNull(): NodeError? = thrownValue?.takeIf(::isNodeError)?.unsafeCast<NodeError>()

// Node's system errors carry a string code; a TypeError for a bad argument carries an ERR_ one, which no errno names.
private fun isNodeError(thrown: JsAny): Boolean = js("thrown instanceof Error && typeof thrown.code === 'string'")

/** The fields of an error Node throws for a failed system call. */
internal external interface NodeError : JsAny {
    val code: String
    val errno: Int?
    val syscall: String?
}
