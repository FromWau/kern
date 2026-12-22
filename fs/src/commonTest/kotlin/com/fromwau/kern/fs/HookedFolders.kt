package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import kotlin.test.assertTrue

/** A call on a folder a walk holds, or the [Open] of one. */
internal enum class HeldCall { Open, Status, List, StatusOf, ReadLink, OpenFile, Place }

/**
 * The file system's own lookups, each folder held open where this platform can, with [before] and [after] run around
 * every call on one: of a folder by the path it was opened by, of an entry by that path joined with its name.
 */
internal class HookedFolders(
    private val before: (HeldCall, Path) -> Unit = { _, _ -> },
    private val after: (HeldCall, Path) -> Unit = { _, _ -> },
    private val system: WalkLookups = SystemLookups,
    private val place: (Path?) -> Path? = { it },
) : WalkLookups by system {
    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = hooked(HeldCall.Open, path) { system.openFolder(path, followLast, toList) }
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

        override fun openFile(
            name: OsString,
            followLast: Boolean,
            about: Path,
        ): FileSource = hooked(HeldCall.OpenFile, path.entry(name)) { folder.openFile(name, followLast, about) }

        override fun placeOrNull(): Path? = place(hooked(HeldCall.Place, path) { folder.placeOrNull() })
    }
}

/** Whether a call on a held folder is about [path], given or as [system] places it: macOS tells two paths for one. */
internal fun heldAt(
    path: Path,
    system: WalkLookups = SystemLookups,
): (Path) -> Boolean {
    val above = system.openFolder(path.folderOrDot(), followLast = true, toList = false)?.use { it.placeOrNull() }
    val names = setOfNotNull(path, above?.entry(path.nameOrEmpty()))
    return { it in names }
}

/**
 * What [walk] answers with lookups that make [change] once, before the first [call] at a path [isAt] takes. It fails
 * when no such call came, since the walk then shows nothing.
 */
internal fun <T> changing(
    call: HeldCall,
    isAt: (Path) -> Boolean,
    change: () -> Unit,
    system: WalkLookups = SystemLookups,
    walk: (WalkLookups) -> T,
): T {
    var changed = false
    val before = { made: HeldCall, at: Path ->
        if (made == call && !changed && isAt(at)) {
            changed = true
            change()
        }
    }
    return walk(HookedFolders(before, system = system)).also { assertTrue(changed, "no $call the change waits for") }
}

/** The systems a test of held folders runs on: this one, and one as [TwoNames] where this one tells one path. */
internal val heldSystems: List<WalkLookups> =
    if (SystemLookups.secondRoot == null) listOf(SystemLookups, TwoNames) else listOf(SystemLookups)

/** The file system's lookups as macOS answers them, which tells an open folder's place below a second root. */
internal object TwoNames : WalkLookups by SystemLookups {
    override val secondRoot: Path = Path("/second")

    private fun Path.plain(): Path =
        if (startsWith(secondRoot)) steps().drop(1).fold(Path("/")) { path, name -> path.entry(name) } else this

    override fun isLink(path: Path): Boolean = SystemLookups.isLink(path.plain())

    override fun info(path: Path) = SystemLookups.info(path.plain())

    override fun ownInfo(path: Path) = SystemLookups.ownInfo(path.plain())

    override fun ownKeyOrNull(path: Path): FileKey? = SystemLookups.ownKeyOrNull(path.plain())

    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = named(path) { SystemLookups.openFolder(path.plain(), followLast, toList) }?.let(::Placed)

    /** What [look] answers, its failure naming the [path] it was asked by, as the system's own does. */
    private fun <T> named(
        path: Path,
        look: () -> T,
    ): T = try {
        look()
    } catch (e: OsCallFailure) {
        throw OsCallFailure(e.ioCause, path, e.words, e.errno, e)
    }

    private class Placed(private val folder: OpenFolder) : OpenFolder by folder {
        override fun open(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder {
            // Only the root of the system holds the second one.
            val at = if (path == Path("second") && folder.placeOrNull() == Path("/")) Path("/") else path.plain()
            return Placed(folder.open(at, followLast, toList))
        }

        override fun placeOrNull(): Path? =
            folder.placeOrNull()?.steps()?.fold(secondRoot) { path, name -> path.entry(name) }
    }
}

/** The file system's own lookups, but none that holds a folder, as on a platform that cannot. */
internal open class ByPath : WalkLookups by SystemLookups {
    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = null
}

/** The place of a held folder, but none for [top] and all below it, as past the system's limit on a path. */
internal fun noPlaceBelow(
    top: Path,
    system: WalkLookups = SystemLookups,
): (Path?) -> Path? {
    // Asked as a walk asks, since macOS names a held folder by another path than its real one.
    val real = checkNotNull(system.openFolder(top, followLast = true, toList = false)?.use { it.placeOrNull() })
    return { place -> place?.takeUnless { it.startsWith(real) } }
}

/**
 * The file system's lookups as sshfs and some overlays answer them: a folder keeps its number while one opened on it is
 * held, and has a new one at every lookup otherwise.
 */
internal class UnstableNumbers(private val place: (Path?) -> Path? = { it }) : WalkLookups by SystemLookups {
    private class Numbered(var holds: Int, var number: Long)

    private val numbered = mutableMapOf<FileKey, Numbered>()
    private var last = 0L

    private fun FileKey.now(): FileKey {
        val entry = numbered.getOrPut(this) { Numbered(0, 0) }
        if (entry.holds == 0) entry.number = ++last
        return FileKey(device, entry.number)
    }

    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = SystemLookups.openFolder(path, followLast, toList)?.let(::Held)

    private inner class Held(private val folder: OpenFolder) : OpenFolder by folder {
        private val key = folder.status().key.also { val _ = it.now() }

        init {
            numbered.getValue(key).holds++
        }

        override fun status(): EntryStatus = folder.status().let { EntryStatus(it.info, it.key.now()) }

        override fun statusOf(name: OsString): EntryStatus =
            folder.statusOf(name).let { EntryStatus(it.info, it.key.now()) }

        override fun open(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder = Held(folder.open(path, followLast, toList))

        override fun placeOrNull(): Path? = place(folder.placeOrNull())

        override fun close() {
            numbered.getValue(key).holds--
            folder.close()
        }
    }
}
