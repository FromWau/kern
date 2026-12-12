@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs

/**
 * The C library's calls that Node's `fs` lacks, reached through `node:ffi` on first use. Throws
 * [NativeUnavailableFailure] for [NativeUnavailable.NodeWithoutFfi] where this Node has no `node:ffi`, and for
 * [NativeUnavailable.FfiDenied] where its permission model refuses it.
 */
internal val nodeLibc: NodeLibc by lazy {
    val ffi = builtinModuleOrNull("node:ffi") ?: throw NativeUnavailableFailure(NativeUnavailable.NodeWithoutFfi)
    val libc = when (hostOs) {
        HostOs.MacOs -> openLibc(ffi, library = "libSystem.B.dylib", errnoCall = "__error")
        else -> openLibc(ffi, library = "libc.so.6", errnoCall = "__errno_location")
    }
    libc ?: throw NativeUnavailableFailure(NativeUnavailable.FfiDenied)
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
}

/** The `lockf` commands kern gives, the same numbers in every C library. */
internal enum class Lockf(val command: Int) {
    /** Releases the lock. */
    Unlock(0),

    /** Takes the lock, or fails at once with `EACCES` or `EAGAIN` while another process holds it. */
    TestAndLock(2),
}

// Null where `--permission` without `--allow-ffi` refuses dlopen. The length is a BigInt, which C's off_t takes.
private fun openLibc(
    ffi: JsAny,
    library: String,
    errnoCall: String,
): NodeLibc? = js(
    """(() => {
        const calls = { lockf: { arguments: ['int32', 'int32', 'int64'], return: 'int32' } };
        calls[errnoCall] = { arguments: [], return: 'pointer' };
        let c;
        try {
            c = ffi.dlopen(library, calls).functions;
        } catch (e) {
            if (e.code === 'ERR_ACCESS_DENIED') return null;
            throw e;
        }
        return {
            lockf: (fd, command) => c.lockf(fd, command, BigInt(0)),
            errno: () => ffi.getInt32(c[errnoCall](), 0),
        };
    })()""",
)
