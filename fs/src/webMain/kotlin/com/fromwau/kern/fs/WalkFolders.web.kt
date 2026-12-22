package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer

internal actual fun openWalkFolder(real: Path): WalkHold = WalkHold.ByPath

// Node opens no name in an open folder, but Linux leads /proc/self/fd to one, past any limit on a path.
internal actual fun openLookupFolder(path: Path): LookupFolder? {
    if (hostOs != HostOs.Linux) return null
    val constants = nodeFs.constants
    val flags = constants.O_RDONLY or O_PATH or (constants.O_DIRECTORY ?: 0) or (constants.O_NOFOLLOW ?: 0)
    val fd = nodeCall(path) { nodeFs.openSync(path.toNodeBuffer(), flags, 0) }
    return PathLookupFolder(Path("/proc/self/fd/$fd")) { nodeFs.closeSync(fd) }
}

/** Linux's `O_PATH`, which Node's constants leave out: holds a folder that may be searched but not listed. */
private const val O_PATH = 0x200000
