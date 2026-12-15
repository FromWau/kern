package com.fromwau.kern.dirs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toJavaPathOrNull
import com.fromwau.kern.result.Result
import java.io.IOException
import java.nio.file.Files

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
            env = SystemVariables::getOs,
            userHome = platformAccountHome(),
            layout = layout,
            strict = strict,
        )
}

// A folder that cannot be read, a path the JDK refuses, and a system without the unix attribute view have none.
internal actual fun folderStatusOrNull(path: Path): FolderStatus? = try {
    val folder = path.toJavaPathOrNull() ?: return null
    val status = Files.readAttributes(folder, "unix:isDirectory,uid,mode")
    FolderStatus(
        isDirectory = status["isDirectory"] as Boolean,
        ownerId = (status["uid"] as Int).toUInt().toLong(),
        mode = status["mode"] as Int,
    )
} catch (_: IOException) {
    null
} catch (_: UnsupportedOperationException) {
    null
} catch (_: IllegalArgumentException) {
    null
} catch (_: SecurityException) {
    null
}
