@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.dirs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.isNode
import com.fromwau.kern.path.NodeBuffer
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.result.Result

/**
 * Node's roots by the rules of the system it runs on, as the JVM's: Linux's XDG layout, macOS's own or Windows'. A
 * browser page has no environment and no home, so it answers [DirsError.UnableToResolve] for [DirKind.Home].
 *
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

internal actual fun currentPlatformFactory(strict: Boolean): BaseDirsFactory = BaseDirsFactory(strict = strict)

// The home Node's os module names, from the account database on POSIX and the profile folder on Windows.
internal actual fun platformAccountHome(): Path? = if (isNode()) nodeHomedir()?.let(::Path)?.asRoot() else null

internal actual fun folderStatusOrNull(path: Path): FolderStatus? {
    if (!isNode()) return null
    // "<0 or 1 for a folder> <owner's uid> <mode>", or null when the path cannot be read.
    val fields = nodeStatus(path.toNodeBuffer())?.split(' ') ?: return null
    return FolderStatus(isDirectory = fields[0] == "1", ownerId = fields[1].toLong(), mode = fields[2].toInt())
}

// A Node before 20.16 has no getBuiltinModule; its CommonJS require finds the same modules.
private fun nodeHomedir(): String? = js(
    "(() => { try { const os = typeof process.getBuiltinModule === 'function' ? " +
        "process.getBuiltinModule('os') : require('os'); return os.homedir() } catch (e) { return null } })()",
)

private fun nodeStatus(path: NodeBuffer): String? = js(
    "(() => { try { const fs = typeof process.getBuiltinModule === 'function' ? " +
        "process.getBuiltinModule('fs') : require('fs'); const s = fs.statSync(path); " +
        "return (s.isDirectory() ? '1' : '0') + ' ' + s.uid + ' ' + s.mode } catch (e) { return null } })()",
)
