package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.assertSuccess

/** A call on a folder a walk holds, or the [Open] of one. */
internal enum class HeldCall { Open, Status, List, StatusOf, ReadLink, Place }

/**
 * The file system's own lookups, each folder held open where this platform can, with [before] and [after] run around
 * every call on one: of a folder by the path it was opened by, of an entry by that path joined with its name.
 */
internal class HookedFolders(
    private val before: (HeldCall, Path) -> Unit = { _, _ -> },
    private val after: (HeldCall, Path) -> Unit = { _, _ -> },
    private val place: (Path?) -> Path? = { it },
) : WalkLookups by SystemLookups {
    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = hooked(HeldCall.Open, path) { SystemLookups.openFolder(path, followLast, toList) }
        ?.let { Hooked(it, path) }

    private fun <T> hooked(
        call: HeldCall,
        path: Path,
        run: () -> T,
    ): T {
        before(call, path)
        return run().also { after(call, path) }
    }

    private inner class Hooked(
        private val folder: OpenFolder,
        private val path: Path,
    ) : OpenFolder by folder {
        override fun status(): EntryStatus = hooked(HeldCall.Status, path) { folder.status() }

        override fun list(): List<OsString> = hooked(HeldCall.List, path) { folder.list() }

        override fun statusOf(name: OsString): EntryStatus =
            hooked(HeldCall.StatusOf, path.entry(name)) { folder.statusOf(name) }

        override fun readLink(name: OsString): OsString =
            hooked(HeldCall.ReadLink, path.entry(name)) { folder.readLink(name) }

        override fun open(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder {
            val at = this.path / path
            return Hooked(hooked(HeldCall.Open, at) { folder.open(path, followLast, toList) }, at)
        }

        override fun placeOrNull(): Path? = place(hooked(HeldCall.Place, path) { folder.placeOrNull() })
    }
}

/** The place of a held folder, but none for [top] and all below it, as past the system's limit on a path. */
internal fun noPlaceBelow(top: Path): (Path?) -> Path? {
    val real = SystemLookups.realPath(top).assertSuccess()
    return { place -> place?.takeUnless { it.startsWith(real) } }
}
