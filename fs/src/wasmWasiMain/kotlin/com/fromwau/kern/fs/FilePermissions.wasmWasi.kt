package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi

// Preview1 has no execute bit and no call to run a program.
internal actual fun mayExecuteAt(path: Path): Boolean = false

internal actual fun permissionBits(path: Path): Int? = fileInfoAt(path).permissions?.bits

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
): Unit = throw NativeUnavailableFailure(NativeUnavailable.Wasi)

// Preview1 files have no modes, as on Windows.
internal actual fun restrictToOwner(path: Path) = Unit
