@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import kotlinx.io.IOException

/**
 * The C library's calls that Node's `fs` lacks, reached through `node:ffi` on first use. Throws
 * [NativeUnavailableFailure] for [NativeUnavailable.NodeWithoutFfi] where this Node has no `node:ffi`, and for
 * [NativeUnavailable.FfiDenied] where its permission model refuses it; an [IOException] where no C library would load.
 */
internal val nodeLibc: NodeLibc
    get() = when (val outcome = libcOutcome) {
        is LibcOutcome.Loaded -> outcome.libc
        is LibcOutcome.Unavailable -> throw NativeUnavailableFailure(outcome.why)
        LibcOutcome.NotLoaded -> throw IOException("node:ffi could not load the system's C library")
    }

/** The C library's calls where there are any to make, and null where [nodeLibc] throws. */
internal val nodeLibcOrNull: NodeLibc? get() = (libcOutcome as? LibcOutcome.Loaded)?.libc

private sealed interface LibcOutcome {
    class Loaded(val libc: NodeLibc) : LibcOutcome

    class Unavailable(val why: NativeUnavailable) : LibcOutcome

    data object NotLoaded : LibcOutcome
}

private val libcOutcome: LibcOutcome by lazy {
    val ffi = builtinModuleOrNull("node:ffi") ?: return@lazy LibcOutcome.Unavailable(NativeUnavailable.NodeWithoutFfi)
    val opening = openLibc(ffi)
    when {
        opening.calls != null -> LibcOutcome.Loaded(opening.calls!!)
        opening.denied -> LibcOutcome.Unavailable(NativeUnavailable.FfiDenied)
        else -> LibcOutcome.NotLoaded
    }
}

/** What opening the C library came to: its [calls], or [denied] where the permission model refused `dlopen`. */
private external interface LibcOpening : JsAny {
    val calls: NodeLibc?
    val denied: Boolean
}

/** The C library's calls kern makes through `node:ffi`, each answering as C does, -1 with [errno] set on failure. */
internal external interface NodeLibc : JsAny {
    /** `lockf(fd, command, 0)`: the whole file from its start, as every kern lock takes it; [command] a [Lockf]. */
    fun lockf(
        fd: Int,
        command: Int,
    ): Int

    /** The calling thread's `errno`, read right after the call that set it. */
    fun errno(): Int

    /** The exact time calls, or null where this host and CPU have none, as on Windows. */
    val times: TimeCalls?
}

/** `futimens` and `utimensat` of a time, leaving the access time as it is; each answers 0 or the errno. */
internal external interface TimeCalls : JsAny {
    fun futimens(
        fd: Int,
        seconds: Double,
        nanos: Int,
    ): Int

    fun utimensat(
        path: String,
        seconds: Double,
        nanos: Int,
    ): Int
}

/** The `lockf` commands kern gives, the same numbers in every C library. */
internal enum class Lockf(val command: Int) {
    /** Releases the lock. */
    Unlock(0),

    /** Takes the lock, or fails at once with `EACCES` or `EAGAIN` while another process holds it. */
    TestAndLock(2),
}

// The process's own symbols come last: Node links the C library, glibc or musl, so they hold these calls on a Linux
// that names its library otherwise. The lockf length is a BigInt, which C's off_t takes. A timespec is two 64-bit
// numbers on 64-bit Linux and macOS, which is all the time calls support.
private fun openLibc(ffi: JsAny): LibcOpening = js(
    """(() => {
        const mac = process.platform === 'darwin';
        const errnoCall = mac ? '__error' : '__errno_location';
        const calls = {
            lockf: { arguments: ['int32', 'int32', 'int64'], return: 'int32' },
            futimens: { arguments: ['int32', 'buffer'], return: 'int32' },
            utimensat: { arguments: ['int32', 'string', 'buffer', 'int32'], return: 'int32' },
        };
        calls[errnoCall] = { arguments: [], return: 'pointer' };
        let c = null;
        for (const library of [mac ? 'libSystem.B.dylib' : 'libc.so.6', null]) {
            try {
                c = ffi.dlopen(library, calls).functions;
                break;
            } catch (e) {
                if (e.code === 'ERR_ACCESS_DENIED') return { calls: null, denied: true };
            }
        }
        if (!c) return { calls: null, denied: false };
        const exact = ['linux', 'darwin'].includes(process.platform) && ['x64', 'arm64'].includes(process.arch);
        const omit = mac ? -2 : (1 << 30) - 2;
        const here = mac ? -2 : -100;
        const times = (seconds, nanos) => {
            const b = Buffer.alloc(32);
            b.writeBigInt64LE(BigInt(0), 0);
            b.writeBigInt64LE(BigInt(omit), 8);
            b.writeBigInt64LE(BigInt(seconds), 16);
            b.writeBigInt64LE(BigInt(nanos), 24);
            return b;
        };
        const errno = () => ffi.getInt32(c[errnoCall](), 0);
        const failed = (result) => result === 0 ? 0 : errno();
        return {
            denied: false,
            calls: {
                lockf: (fd, command) => c.lockf(fd, command, BigInt(0)),
                errno,
                times: !exact ? null : {
                    futimens: (fd, seconds, nanos) => failed(c.futimens(fd, times(seconds, nanos))),
                    utimensat: (path, seconds, nanos) => failed(c.utimensat(here, path, times(seconds, nanos), 0)),
                },
            },
        };
    })()""",
)
