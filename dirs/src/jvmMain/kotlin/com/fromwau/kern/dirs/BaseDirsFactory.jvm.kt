package com.fromwau.kern.dirs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.result.Result
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission
import kotlinx.io.files.Path

/**
 * @param layout which convention macOS uses; Linux and Windows have one each and ignore it.
 * @param strict whether a blank variable is [DirsError.Blank], one holding a NUL [DirsError.HoldsNul], one set to
 *   something other than an absolute path [DirsError.NotAbsolute], and an `XDG_RUNTIME_DIR` that names no private
 *   folder [DirsError.NotPrivate], rather than listed in [BaseDirs.ignored].
 */
public actual class BaseDirsFactory(
    private val layout: DirLayout = DirLayout.Native,
    private val strict: Boolean = false,
) {
    public actual fun create(): Result<BaseDirs, DirsError> =
        baseDirFor(
            os = hostOs,
            env = SystemVariables::get,
            userHome = platformAccountHome(),
            layout = layout,
            strict = strict,
        )
}

/**
 * Whether [path] is a folder this process's user owns with access mode 0700, read through any link.
 * The owner's user id is compared with this process's effective one. A folder that cannot be read, a path the JDK
 * refuses, and a system without the unix attribute view or an effective user id to compare with count as not private.
 */
internal actual fun isPrivateFolder(path: Path): Boolean = try {
    val folder = Paths.get(path.toString())
    val attributes = Files.readAttributes(folder, PosixFileAttributes::class.java)
    attributes.isDirectory &&
        (Files.getAttribute(folder, "unix:uid") as Int).toUInt().toLong() == effectiveUserId &&
        attributes.permissions() == OWNER_PERMISSIONS
} catch (_: IOException) {
    false
} catch (_: UnsupportedOperationException) {
    false
} catch (_: IllegalArgumentException) {
    false
} catch (_: SecurityException) {
    false
}

/** Mode 0700: everything for the owner and nothing for anyone else. */
private val OWNER_PERMISSIONS = setOf(
    PosixFilePermission.OWNER_READ,
    PosixFilePermission.OWNER_WRITE,
    PosixFilePermission.OWNER_EXECUTE,
)
