@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.text.InternalKernApi

internal actual fun mayExecuteAt(path: Path): Boolean = try {
    nodeFs.accessSync(path.toNodeBuffer(), EXECUTE_ACCESS)
    true
} catch (_: JsException) {
    false
}

internal actual fun permissionBits(path: Path): Int? =
    nodeCall(path) { nodeFs.statSync(path.toNodeBuffer(), bigintStats) }.permissionBits()

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
): Unit = nodeCall(path) { nodeFs.chmodSync(path.toNodeBuffer(), bits) }

internal actual fun restrictToOwner(path: Path) = setFilePermissions(path, OWNER_ONLY_FOLDER)

internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean {
    val source = try {
        nodeCall(from) { nodeFs.statSync(from.toNodeBuffer(), bigintStats) }
    } catch (_: Exception) {
        return false
    }
    return try {
        val group = source.gid.toLongBits().toDouble()
        val copy = nodeCall(to) { nodeFs.statSync(to.toNodeBuffer(), bigintStats) }
        // Asked only when the groups differ: a file system without groups, such as FAT, refuses any chown.
        copy.gid.toLongBits().toDouble() == group || run {
            nodeCall(to) { nodeFs.chgrpSync(to.toNodeBuffer(), group) }
            true
        }
    } catch (_: Exception) {
        false
    }
}

// X_OK of POSIX's access(2), the same number on every host.
private const val EXECUTE_ACCESS = 1
