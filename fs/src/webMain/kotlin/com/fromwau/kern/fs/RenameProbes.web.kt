@file:OptIn(ExperimentalWasmJsInterop::class, InternalKernApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.NodeBuffer
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toByteArray
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.text.InternalKernApi

// Only Linux on x64 or arm64 with node:ffi reaches the attributes, and Windows with node:ffi the DACL, as Windows
// native copies it. Elsewhere none is copied or seen, as on macOS.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean {
    nodeWindowsHere()?.let { windows ->
        return windows.copyDacl(windowsNameOf(from, windows), windowsNameOf(to, windows))
    }
    val calls = attributeCalls ?: return true
    return copyAttributes(XattrStore(calls, from.toNodeBuffer()), XattrStore(calls, to.toNodeBuffer()))
}

// Node makes up no owner on Windows, so there it is asked of the file's security descriptor, as Windows native asks it.
internal actual fun fileIdentity(path: Path): FileIdentity? {
    val identity = identityFromInfo(path, ::carriesAttributes) ?: return null
    val windows = nodeWindowsHere() ?: return identity
    val owned = when (windows.ownedByMe(windowsNameOf(path, windows))) {
        1 -> true
        0 -> false
        else -> null
    }
    return identity.copy(ownedByCurrentUser = owned)
}

private fun carriesAttributes(path: Path): Boolean =
    attributeCalls?.let { XattrStore(it, path.toNodeBuffer()).carriesAttributes() } ?: false

private val attributeCalls: AttributeCalls? get() = nodeAttributeCalls()

/** The attribute calls where this host takes them, and null without loading `node:ffi` anywhere else. */
internal fun nodeAttributeCalls(
    os: HostOs = hostOs,
    arch: String = nodeProcessArch(),
    libc: () -> NodeLibc? = { nodeLibcOrNull },
): AttributeCalls? = if (os == HostOs.Linux && arch in WIDE_CPUS) libc()?.attributes else null

/** The attributes of the file at [path], through [calls]. */
private class XattrStore(
    private val calls: AttributeCalls,
    private val path: NodeBuffer,
) : AttributeStore {
    override fun names(): List<OsString>? {
        val read = calls.list(path)
        val names = read.bytes ?: return if (Errno.hereOrNull(read.errno) == Errno.ENOTSUP) emptyList() else null
        return names.toByteArray().attributeNames()
    }

    override fun value(name: OsString): ByteArray? =
        calls.get(path, name.encodedBytes().toNodeBuffer()).bytes?.toByteArray()

    override fun set(
        name: OsString,
        value: ByteArray,
    ): Boolean = calls.set(path, name.encodedBytes().toNodeBuffer(), value.toNodeBuffer()) == 0

    override fun remove(name: OsString): Boolean = calls.remove(path, name.encodedBytes().toNodeBuffer()) == 0
}

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean {
    val key = fileKeyOrNull(first) ?: return false
    return key == fileKeyOrNull(second)
}

internal actual fun syncDirectory(directory: Path): Exception? {
    // Windows opens no folder to sync, and has no folder sync to offer.
    if (hostOs == HostOs.Windows) return null
    val fd = try {
        nodeCall(directory) { nodeFs.openSync(directory.toNodeBuffer(), nodeFs.constants.O_RDONLY, 0) }
    } catch (e: Exception) {
        return e
    }
    val failure = failureOrNull { nodeCall(directory) { nodeFs.fsyncSync(fd) } }
    closeQuietly(fd)
    return failure
}

internal actual val renameReplacesAtomically: Boolean = true
