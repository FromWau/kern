@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.nodeModuleOrNull
import com.fromwau.kern.path.NodeBuffer
import kotlinx.io.IOException

/**
 * The C library's calls that Node's `fs` lacks, reached through `node:ffi` on first use. Throws
 * [NativeUnavailableFailure] for [NativeUnavailable.NodeWithoutFfi] where this Node has no `node:ffi`, and for
 * [NativeUnavailable.FfiDenied] where its permission model refuses it; an [IOException] where no C library would load.
 */
internal val nodeLibc: NodeLibc
    get() = libcOutcome.callsOrThrow("the system's C library")

/** Why this Node takes no lock through `node:ffi`, or null where it does or where no system library would load. */
internal val ffiLockUnavailable: NativeUnavailable?
    get() = if (hostOs == HostOs.Windows) {
        (windowsOutcome as? FfiOutcome.Unavailable)?.why
    } else {
        when (val outcome = libcOutcome) {
            is FfiOutcome.Unavailable -> outcome.why
            is FfiOutcome.Loaded -> if (outcome.calls.lock == null) NativeUnavailable.UnsupportedCpu else null
            FfiOutcome.NotLoaded -> null
        }
    }

/** The CPUs `process.arch` names where kern's `node:ffi` calls are laid out. */
internal val WIDE_CPUS: Set<String> = setOf("x64", "arm64")

internal fun nodeProcessArch(): String = js("process.arch")

/** The C library's calls where there are any to make, and null where [nodeLibc] throws. */
internal val nodeLibcOrNull: NodeLibc? get() = (libcOutcome as? FfiOutcome.Loaded)?.calls

/**
 * The Windows calls Node lacks, reached through `node:ffi` on first use on a Windows host. Throws as [nodeLibc] does,
 * with [NativeUnavailable.UnsupportedCpu] on a CPU other than x64 and arm64.
 */
internal val nodeWindows: WindowsCalls
    get() = windowsOutcome.callsOrThrow("kernel32, ntdll and advapi32")

/** The Windows calls where there are any to make, and null where [nodeWindows] throws. */
internal val nodeWindowsOrNull: WindowsCalls? get() = (windowsOutcome as? FfiOutcome.Loaded)?.calls

/** What loading system calls through `node:ffi` came to. */
private sealed interface FfiOutcome<out T : JsAny> {
    class Loaded<T : JsAny>(val calls: T) : FfiOutcome<T>

    class Unavailable(val why: NativeUnavailable) : FfiOutcome<Nothing>

    data object NotLoaded : FfiOutcome<Nothing>
}

private fun <T : JsAny> FfiOutcome<T>.callsOrThrow(libraries: String): T = when (this) {
    is FfiOutcome.Loaded -> calls
    is FfiOutcome.Unavailable -> throw NativeUnavailableFailure(why)
    FfiOutcome.NotLoaded -> throw IOException("node:ffi could not load $libraries")
}

/** What [open] made of `node:ffi`, or why there was none to give it. */
private fun <T : JsAny> ffiOutcome(open: (ffi: JsAny) -> FfiOpening): FfiOutcome<T> {
    val ffi = nodeModuleOrNull("node:ffi") ?: return FfiOutcome.Unavailable(NativeUnavailable.NodeWithoutFfi)
    val opening = open(ffi)
    val calls = opening.calls
    return when {
        calls != null -> FfiOutcome.Loaded(calls.unsafeCast<T>())
        opening.denied -> FfiOutcome.Unavailable(NativeUnavailable.FfiDenied)
        else -> FfiOutcome.NotLoaded
    }
}

private val libcOutcome: FfiOutcome<NodeLibc> by lazy {
    val wide = nodeProcessArch() in WIDE_CPUS
    val exact = wide && (hostOs == HostOs.Linux || hostOs == HostOs.Apple.MacOs)
    ffiOutcome { ffi -> openLibc(ffi, wide, exact, hostOs == HostOs.Linux, hostOs == HostOs.Apple.MacOs) }
}

// Every struct openWindows lays out is that of a 64-bit Windows.
private val windowsOutcome: FfiOutcome<WindowsCalls> by lazy {
    if (nodeProcessArch() in WIDE_CPUS) {
        ffiOutcome(::openWindows)
    } else {
        FfiOutcome.Unavailable(NativeUnavailable.UnsupportedCpu)
    }
}

/** macOS's calls on folders held open, asked for on a macOS host alone; null where there are none to make. */
internal val nodeMacFoldersOrNull: MacFolderCalls? get() = (macFoldersOutcome as? FfiOutcome.Loaded)?.calls

// Apart from openLibc's calls, so a symbol missing here takes no lock away.
private val macFoldersOutcome: FfiOutcome<MacFolderCalls> by lazy {
    val arch = nodeProcessArch()
    if (arch in WIDE_CPUS) {
        ffiOutcome { ffi -> openMacFolders(ffi, arch) }
    } else {
        FfiOutcome.Unavailable(NativeUnavailable.UnsupportedCpu)
    }
}

/** What opening system libraries came to: their [calls], or [denied] where the permission model refused `dlopen`. */
internal external interface FfiOpening : JsAny {
    val calls: JsAny?
    val denied: Boolean
}

/** The C library's calls kern makes through `node:ffi`. */
internal external interface NodeLibc : JsAny {
    /** The lock call, or null where this CPU has none, as on any but x64 and arm64. */
    val lock: LockCalls?

    /** The rename that refuses a taken target, or null where kern knows none, as on a CPU but x64 and arm64. */
    val renames: RenameCalls?

    /** The exact time calls, or null where this host and CPU have none, as on Windows. */
    val times: TimeCalls?

    /** The extended attribute calls, or null on any host but Linux on x64 or arm64. */
    val attributes: AttributeCalls?
}

/** The OS lock kern takes on a whole file; answers 0 or the errno. */
internal external interface LockCalls : JsAny {
    /**
     * Takes the lock on the file open as [fd] without waiting. On Linux it is `fcntl(F_OFD_SETLK)`, a lock of the open
     * file description that two descriptors of one process contend for. Elsewhere it is `lockf(F_TLOCK)`, which the
     * whole process holds. Both are fcntl locks, which `lockf` and `fcntl` in other processes contend with too.
     */
    fun tryLock(fd: Int): Int

    /**
     * The process that holds the lock on the file open as [fd]: 0 for none by now, -1 for one that belongs to an open
     * file, and 0 everywhere but on Linux, since macOS passes a variadic pointer as `node:ffi` cannot on arm64.
     */
    fun holder(fd: Int): Int
}

/** `renameat2` with `RENAME_NOREPLACE` on Linux and `renamex_np` with `RENAME_EXCL` on macOS. */
internal external interface RenameCalls : JsAny {
    /** Renames [from] to [to] in one step that refuses anything at [to]: 0 or the errno. */
    fun renameNoReplace(
        from: NodeBuffer,
        to: NodeBuffer,
    ): Int
}

/** `futimens` and `utimensat` of a time, leaving the access time as it is; each answers 0 or the errno. */
internal external interface TimeCalls : JsAny {
    fun futimens(
        fd: Int,
        seconds: Double,
        nanos: Int,
    ): Int

    fun utimensat(
        path: NodeBuffer,
        seconds: Double,
        nanos: Int,
    ): Int
}

/**
 * `listxattr`, `getxattr`, `setxattr` and `removexattr` of the file at a path, a link there followed; each answers 0
 * or the errno, a read its bytes too.
 */
internal external interface AttributeCalls : JsAny {
    /** The attribute names, each ended by a NUL. */
    fun list(path: NodeBuffer): AttributeRead

    fun get(
        path: NodeBuffer,
        name: NodeBuffer,
    ): AttributeRead

    fun set(
        path: NodeBuffer,
        name: NodeBuffer,
        value: NodeBuffer,
    ): Int

    fun remove(
        path: NodeBuffer,
        name: NodeBuffer,
    ): Int
}

/** The [bytes] a call read, or null with its [errno]. */
internal external interface AttributeRead : JsAny {
    val errno: Int
    val bytes: NodeBuffer?
}

// The process's own symbols come last: Node links the C library, glibc or musl, so they hold these calls on a Linux
// that names its library otherwise. Only 64-bit CPUs get calls: there off_t, lockf's length, and size_t, an xattr
// size, are BigInts, a timespec is two 64-bit numbers, and struct flock is 32 bytes with l_type at 0, l_whence at 2 and
// l_pid at 24. renameat2 goes through syscall, since musl does not wrap it.
// fcntl is variadic, and on x64 and arm64 Linux a variadic pointer passes as a fixed one does. macOS's xattr calls take
// two arguments more, and kern copies no attribute there, as its native build does not.
private fun openLibc(
    ffi: JsAny,
    wide: Boolean,
    exact: Boolean,
    linux: Boolean,
    mac: Boolean,
): FfiOpening = js(
    """(() => {
        const errnoCall = mac ? '__error' : '__errno_location';
        const calls = {
            lockf: { arguments: ['int32', 'int32', 'int64'], return: 'int32' },
            fcntl: { arguments: ['int32', 'int32', 'buffer'], return: 'int32' },
            futimens: { arguments: ['int32', 'buffer'], return: 'int32' },
            utimensat: { arguments: ['int32', 'buffer', 'buffer', 'int32'], return: 'int32' },
        };
        calls[errnoCall] = { arguments: [], return: 'pointer' };
        if (!mac) {
            calls.listxattr = { arguments: ['buffer', 'buffer', 'int64'], return: 'int64' };
            calls.getxattr = { arguments: ['buffer', 'buffer', 'buffer', 'int64'], return: 'int64' };
            calls.setxattr = { arguments: ['buffer', 'buffer', 'buffer', 'int64', 'int32'], return: 'int32' };
            calls.removexattr = { arguments: ['buffer', 'buffer'], return: 'int32' };
            calls.syscall = {
                arguments: ['int64', 'int64', 'buffer', 'int64', 'buffer', 'int64'],
                return: 'int64',
            };
        } else {
            calls.renamex_np = { arguments: ['buffer', 'buffer', 'uint32'], return: 'int32' };
        }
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
        // A path or an attribute name crosses as its own bytes, which C reads up to a NUL.
        const cPath = (path) => Buffer.concat([path, Buffer.alloc(1)]);
        const errno = () => ffi.getInt32(c[errnoCall](), 0);
        // errno must be read by the very next ffi call: JS work between replaced it 30 times in 300,000 on Node 26.15.
        const failed = (result) => result === 0 ? 0 : errno();
        const F_OFD_GETLK = 36, F_OFD_SETLK = 37, F_WRLCK = 1, F_UNLCK = 2, F_TLOCK = 2;
        const RENAME_NOREPLACE = 1, RENAME_EXCL = 4;
        const renameat2 = process.arch === 'arm64' ? 276 : 316;
        const wholeFile = () => {
            const flock = Buffer.alloc(32);
            flock.writeInt16LE(F_WRLCK, 0);
            return flock;
        };
        const tryLock = linux
            ? (fd) => failed(c.fcntl(fd, F_OFD_SETLK, wholeFile()))
            : (fd) => failed(c.lockf(fd, F_TLOCK, BigInt(0)));
        const holder = (fd) => {
            if (!linux) return 0;
            const asked = wholeFile();
            if (c.fcntl(fd, F_OFD_GETLK, asked) !== 0 || asked.readInt16LE(0) === F_UNLCK) return 0;
            return asked.readInt32LE(24);
        };
        const renameNoReplace = linux
            ? (from, to) => failed(Number(c.syscall(BigInt(renameat2), BigInt(here), cPath(from), BigInt(here),
                cPath(to), BigInt(RENAME_NOREPLACE))))
            : (from, to) => failed(c.renamex_np(cPath(from), cPath(to), RENAME_EXCL));
        // A null buffer of size 0 asks for the size a read needs.
        const read = (call) => {
            const size = call(null, BigInt(0));
            if (size < 0) return { errno: errno(), bytes: null };
            if (size === BigInt(0)) return { errno: 0, bytes: Buffer.alloc(0) };
            const bytes = Buffer.alloc(Number(size));
            const got = call(bytes, size);
            if (got < 0) return { errno: errno(), bytes: null };
            return { errno: 0, bytes: bytes.subarray(0, Number(got)) };
        };
        return {
            denied: false,
            calls: {
                lock: wide ? { tryLock, holder } : null,
                renames: exact ? { renameNoReplace } : null,
                times: !exact ? null : {
                    futimens: (fd, seconds, nanos) => failed(c.futimens(fd, times(seconds, nanos))),
                    utimensat: (path, seconds, nanos) =>
                        failed(c.utimensat(here, cPath(path), times(seconds, nanos), 0)),
                },
                attributes: !(wide && linux) ? null : {
                    list: (path) => read((buffer, size) => c.listxattr(cPath(path), buffer, size)),
                    get: (path, name) => read((buffer, size) => c.getxattr(cPath(path), cPath(name), buffer, size)),
                    set: (path, name, value) =>
                        failed(c.setxattr(cPath(path), cPath(name), value, BigInt(value.length), 0)),
                    remove: (path, name) => failed(c.removexattr(cPath(path), cPath(name))),
                },
            },
        };
    })()""",
)
