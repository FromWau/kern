package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map

/** The lookup of a real path, however it is asked for: where one fails, so does the other. */
internal const val REAL_PATH = "realPath"

/** The files and folders among [steps] that are not passed over. */
internal fun entered(steps: List<Result<WalkEntry, WalkFailure>>): Set<Path> =
    steps.mapNotNull { it.getOrNull() }
        .filter { it is WalkEntry.File || it is WalkEntry.Folder }
        .map { it.relative }
        .toSet()

/**
 * [system], but its lookup number [failing], counted from 0, fails for [cause], and with [again] each later one that
 * asks the same. With [only] no lookup of another kind counts.
 */
internal class Failing(
    private val system: WalkLookups,
    private val failing: Int,
    private val again: Boolean,
    private val cause: SystemCause,
    private val only: String? = null,
) : WalkLookups by system {
    /** How many lookups were made. */
    var made = 0
        private set

    /** The lookup that was refused. */
    var failed: String? = null
        private set

    private val held = HookedFolders(before = { call, path -> count("$call", path) }, system = system)

    private fun count(
        call: String,
        path: Path,
    ) {
        if (only != null && call != only) return
        val isFirst = made++ == failing
        if (!isFirst && (!again || failed == null)) return
        val lookup = "$call $path"
        if (!isFirst && lookup != failed) return
        failed = lookup
        throw OsCallFailure(cause, path, "failed")
    }

    private fun <T> look(
        call: String,
        path: Path,
        answer: () -> Result<T, FileError.LookupError>,
    ): Result<T, FileError.LookupError> = try {
        count(call, path)
        answer()
    } catch (e: OsCallFailure) {
        Err(inaccessible(path, e))
    }

    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = held.openFolder(path, followLast, toList)

    override fun isLink(path: Path) = look("isLink", path) { system.isLink(path) }

    override fun info(path: Path) = look("info", path) { system.info(path) }

    override fun ownInfo(path: Path) = look("ownInfo", path) { system.ownInfo(path) }

    override fun ownKey(path: Path) = look("ownKey", path) { system.ownKey(path) }

    override fun realPath(path: Path) = look(REAL_PATH, path) { system.realPath(path) }

    override fun realOrNull(path: Path): Path? =
        look(REAL_PATH, path) { Ok(system.realOrNull(path)) }.getOrElse { null }

    override fun resolvedFrom(
        folder: RealFolder,
        link: Path,
    ): Resolved? = look("resolvedFrom", link) { Ok(system.resolvedFrom(folder, link)) }.getOrElse { null }

    override fun list(path: Path): Result<List<Path>, FileError> =
        look("list", path) { Ok(system.list(path)) }.getOrElse { return Err(it) }

    override fun openFile(
        path: Path,
        followLinks: Boolean,
    ): FileSource {
        count("openFile", path)
        return system.openFile(path, followLinks)
    }
}
