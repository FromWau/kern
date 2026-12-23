package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map

/**
 * The file system's lookups by path, with a name below [top] taken in any case. A real path has each name as it is
 * listed with [tellsListedNames], as on Windows and macOS, or else as it was asked for, as on Linux and under WASI.
 */
internal class FoldedByPath(
    private val top: Path,
    override val tellsListedNames: Boolean,
) : ByPath() {
    private val realTop = top.realPath().assertSuccess()
    private val listedAt = mutableMapOf<Path, Path>()

    /** The names of [path] below [top], or null where it is not there. */
    private fun below(path: Path): List<OsString>? = listOf(top, realTop).firstOrNull { path.startsWith(it) }
        ?.let { path.steps().drop(it.steps().size) }

    /** [path] with each name as it is listed, or as it is where none is, and each link on the way there followed. */
    private fun listed(path: Path): Path = listedAt.getOrPut(path) {
        below(path)?.fold(realTop) { folder, name ->
            val there = listedEnd(folder)
            val names = SystemLookups.list(there).getOrNull().orEmpty().map { it.nameOrEmpty() }
            there.entry(names.firstOrNull { it.toString().equals(name.toString(), ignoreCase = true) } ?: name)
        } ?: path
    }

    /** Where the link at [path] leads as it spells it, or [path] itself for no link. */
    private fun followed(path: Path): Path {
        val at = listed(path)
        if (SystemLookups.isLink(at) != Ok(true)) return path
        val target = SystemLookups.linkTarget(at)
        val from = if (target.isAbsolute) target.root() else at.folderOrDot()
        return target.steps().fold(from) { to, name ->
            if (name == OsString("..")) to.folderOrDot() else to.entry(name)
        }
    }

    /** What [path] leads to with each name as it is listed. */
    private fun listedEnd(path: Path): Path = listed(followed(path))

    override fun isLink(path: Path) = SystemLookups.isLink(listed(path))

    override fun info(path: Path) = SystemLookups.info(listedEnd(path))

    override fun ownInfo(path: Path) = SystemLookups.ownInfo(listed(path))

    override fun ownKey(path: Path) = SystemLookups.ownKey(listed(path))

    override fun linkTarget(path: Path): Path = SystemLookups.linkTarget(listed(path))

    override fun realPath(path: Path): Result<Path, FileError.LookupError> {
        val led = followed(path)
        return SystemLookups.realPath(listed(led)).map { real ->
            if (tellsListedNames) real else below(led)?.fold(realTop) { at, name -> at.entry(name) } ?: real
        }
    }

    override fun realOrNull(path: Path): Path? = realPath(path).getOrNull()

    // Spelled as the link spells it, whatever a real path tells.
    override fun resolvedFrom(
        folder: RealFolder,
        link: Path,
    ): Resolved? {
        val led = followed(link)
        return info(led).getOrNull()?.let { Resolved(led, it) }
    }

    override fun list(path: Path): Result<List<Path>, FileError> =
        SystemLookups.list(listedEnd(path)).map { entries -> entries.map { path.entry(it.nameOrEmpty()) } }

    override fun openFile(
        path: Path,
        followLinks: Boolean,
    ): FileSource = SystemLookups.openFile(listed(if (followLinks) followed(path) else path), followLinks)
}
