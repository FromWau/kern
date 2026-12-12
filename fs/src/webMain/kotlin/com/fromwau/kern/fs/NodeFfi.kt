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

/** Why this Node takes no lock through `node:ffi`, or null where it does or where no C library would load. */
internal val ffiLockUnavailable: NativeUnavailable?
    get() = when (val outcome = libcOutcome) {
        is LibcOutcome.Unavailable -> outcome.why
        is LibcOutcome.Loaded -> if (outcome.libc.lock == null) NativeUnavailable.UnsupportedCpu else null
        LibcOutcome.NotLoaded -> null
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
    val calls = opening.calls
    when {
        calls != null -> LibcOutcome.Loaded(calls)
        opening.denied -> LibcOutcome.Unavailable(NativeUnavailable.FfiDenied)
        else -> LibcOutcome.NotLoaded
    }
}

/** What opening the C library came to: its [calls], or [denied] where the permission model refused `dlopen`. */
private external interface LibcOpening : JsAny {
    val calls: NodeLibc?
    val denied: Boolean
}

/** The C library's calls kern makes through `node:ffi`. */
internal external interface NodeLibc : JsAny {
    /** The lock call, or null where this CPU has none, as on any but x64 and arm64. */
    val lock: LockCalls?

    /** The exact time calls, or null where this host and CPU have none, as on Windows. */
    val times: TimeCalls?
}

/** The OS lock kern takes on a whole file; answers 0 or the errno. */
internal external interface LockCalls : JsAny {
    /**
     * Takes the lock on the file open as [fd] without waiting. On Linux it is `fcntl(F_OFD_SETLK)`, a lock of the open
     * file description that two descriptors of one process contend for. Elsewhere it is `lockf(F_TLOCK)`, which the
     * whole process holds. Both are fcntl locks, which `lockf` and `fcntl` in other processes contend with too.
     */
    fun tryLock(fd: Int): Int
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

// The process's own symbols come last: Node links the C library, glibc or musl, so they hold these calls on a Linux
// that names its library otherwise. Only 64-bit CPUs get calls: there off_t, lockf's length, is a BigInt, a timespec
// is two 64-bit numbers, and struct flock is 32 bytes with l_type at 0 and l_whence at 2. fcntl is variadic, and on
// x64 and arm64 Linux a variadic pointer passes as a fixed one does.
private fun openLibc(ffi: JsAny): LibcOpening = js(
    """(() => {
        const mac = process.platform === 'darwin';
        const errnoCall = mac ? '__error' : '__errno_location';
        const calls = {
            lockf: { arguments: ['int32', 'int32', 'int64'], return: 'int32' },
            fcntl: { arguments: ['int32', 'int32', 'buffer'], return: 'int32' },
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
        const wide = ['x64', 'arm64'].includes(process.arch);
        const exact = wide && ['linux', 'darwin'].includes(process.platform);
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
        // errno must be read by the very next ffi call: JS work between replaced it 30 times in 300,000 on Node 26.15.
        const failed = (result) => result === 0 ? 0 : errno();
        const F_OFD_SETLK = 37, F_WRLCK = 1, F_TLOCK = 2;
        const wholeFile = () => {
            const flock = Buffer.alloc(32);
            flock.writeInt16LE(F_WRLCK, 0);
            return flock;
        };
        const tryLock = process.platform === 'linux'
            ? (fd) => failed(c.fcntl(fd, F_OFD_SETLK, wholeFile()))
            : (fd) => failed(c.lockf(fd, F_TLOCK, BigInt(0)));
        return {
            denied: false,
            calls: {
                lock: wide ? { tryLock } : null,
                times: !exact ? null : {
                    futimens: (fd, seconds, nanos) => failed(c.futimens(fd, times(seconds, nanos))),
                    utimensat: (path, seconds, nanos) => failed(c.utimensat(here, path, times(seconds, nanos), 0)),
                },
            },
        };
    })()""",
)
