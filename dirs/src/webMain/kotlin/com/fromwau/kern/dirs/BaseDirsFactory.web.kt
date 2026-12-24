@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.dirs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.nodeModuleOrNull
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
internal actual fun platformAccountHome(): Path? =
    nodeModuleOrNull("os")?.let(::nodeHomedir)?.let(::Path)?.asRoot()

internal actual fun folderStatusOrNull(path: Path): FolderStatus? {
    val fs = nodeModuleOrNull("fs") ?: return null
    // "<0 or 1 for a folder> <owner's uid> <mode>", or null when the path cannot be read.
    val fields = nodeStatus(fs, path.toNodeBuffer())?.split(' ') ?: return null
    return FolderStatus(isDirectory = fields[0] == "1", ownerId = fields[1].toLong(), mode = fields[2].toInt())
}

private fun nodeHomedir(os: JsAny): String? =
    js("(() => { try { return os.homedir() } catch (e) { return null } })()")

private fun nodeStatus(
    fs: JsAny,
    path: NodeBuffer,
): String? = js(
    "(() => { try { const s = fs.statSync(path); " +
        "return (s.isDirectory() ? '1' : '0') + ' ' + s.uid + ' ' + s.mode } catch (e) { return null } })()",
)
