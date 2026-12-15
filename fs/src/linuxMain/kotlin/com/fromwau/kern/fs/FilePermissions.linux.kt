@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import platform.posix.chmod
import platform.posix.fchmod

internal actual fun setPermissionBits(
    path: Path,
    bits: Int,
): Int = memScoped { chmod(cPath(path), bits.convert()) }

internal actual fun setDescriptorPermissionBits(
    descriptor: Int,
    bits: Int,
): Int = retryingInterrupted { fchmod(descriptor, bits.convert()) }
