package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

/**
 * The folder a write's file sits in, where [WritePlan] makes its temp and backups beside it, each named within it.
 * [PathFolder] reaches it by its path, as every `Path` call does. A [Writer] on Linux, macOS and iOS holds it open
 * instead, so a folder swapped for a link mid-write is never written through. Every call throws what the platform said.
 */
internal interface WriteFolder {
    /** The path [name] in this folder has, which errors and leftovers name. */
    fun pathOf(name: OsString): Path

    /** [openFileSource] of [name]. */
    fun openSource(
        name: OsString,
        streams: Boolean = false,
    ): FileSource

    /** [openFileSink] of [name]. */
    fun openSink(
        name: OsString,
        append: Boolean,
        permissions: Int? = null,
        newMode: Int = NEW_FILE_MODE,
    ): FileSink

    /** [checkWritable] of [name]. */
    fun checkWritable(name: OsString)

    /** [createHeldFile] of [name], which [HeldFile.moveTo] renames within this folder. */
    fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int = NEW_FILE_MODE,
    ): HeldFile

    /** [permissionBits] of [name]. */
    fun permissionBits(name: OsString): Int?

    /** [copyGroup] from [from] to [to]. */
    fun copyGroup(
        from: OsString,
        to: OsString,
    ): Boolean

    /** [copyFile] from [from] to a new [to], made `600` with [ownerOnly] rather than carrying [from]'s permissions. */
    fun backUp(
        from: OsString,
        to: OsString,
        ownerOnly: Boolean,
    ): HeldFile

    /** Renames [from] to [to] in one step, replacing what is at [to]. */
    fun rename(
        from: OsString,
        to: OsString,
    )

    /** Removes the file [name]; one already gone is no failure. */
    fun delete(name: OsString)

    /** Whether nothing is at [name], as against a lookup that could not say which. */
    fun isGone(name: OsString): Boolean

    /** The names in this folder. */
    fun list(): List<OsString>

    /** [syncDirectory] of this folder. */
    fun sync(): Exception?
}

/** Removes [name] when it is there, and passes over a failure, for a copy whose removal changes no outcome. */
internal fun WriteFolder.deleteQuietly(name: OsString) {
    val _ = deletedQuietly(name)
}

/** [deleteQuietly], answering whether [name] was deleted. */
internal fun WriteFolder.deletedQuietly(name: OsString): Boolean = try {
    delete(name)
    true
} catch (_: Exception) {
    // A leftover copy changes nothing about the outcome already decided.
    false
}

/** [copyFile] within this folder, from [from] to a new [to]. */
internal fun WriteFolder.copyFile(
    from: OsString,
    to: OsString,
    ownerOnly: Boolean,
): HeldFile = createHeldFile(to, ownerOnlyFileMode(ownerOnly)).filledFrom(
    permissions = { if (ownerOnly) null else permissionBits(from) },
    open = { failingAt(FailedAt.LinkTarget(pathOf(from))) { openSource(from) } },
)

/**
 * A [WriteFolder] reached by its path, [folder], or the working directory when that is null. [keepGroup] stands in for
 * [copyGroup] and [backUpFile], when set, for [copyFile], so a test can make them fail. With [followLinks] false, a
 * link at a name it opens is refused where the platform can, rather than followed.
 */
internal class PathFolder(
    private val folder: Path?,
    private val keepGroup: (from: Path, to: Path) -> Boolean = ::copyGroup,
    private val backUpFile: ((from: Path, to: Path, ownerOnly: Boolean) -> HeldFile)? = null,
    private val followLinks: Boolean = true,
) : WriteFolder {
    override fun pathOf(name: OsString): Path = folder?.let { it / name } ?: Path(name)

    override fun openSource(
        name: OsString,
        streams: Boolean,
    ): FileSource = openFileSource(pathOf(name), followLinks, streams)

    override fun openSink(
        name: OsString,
        append: Boolean,
        permissions: Int?,
        newMode: Int,
    ): FileSink = openFileSink(pathOf(name), append, permissions, followLinks, newMode)

    override fun checkWritable(name: OsString) {
        checkWritable(pathOf(name))
    }

    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile = createHeldFile(pathOf(name), permissions, newMode)

    override fun permissionBits(name: OsString): Int? = permissionBits(pathOf(name))

    override fun copyGroup(
        from: OsString,
        to: OsString,
    ): Boolean = keepGroup(pathOf(from), pathOf(to))

    override fun backUp(
        from: OsString,
        to: OsString,
        ownerOnly: Boolean,
    ): HeldFile = backUpFile?.invoke(pathOf(from), pathOf(to), ownerOnly) ?: copyFile(from, to, ownerOnly)

    override fun rename(
        from: OsString,
        to: OsString,
    ) = renameOver(pathOf(from), pathOf(to))

    override fun delete(name: OsString) = fileCalls.delete(pathOf(name), mustExist = false)

    override fun isGone(name: OsString): Boolean = pathOf(name).isGone()

    override fun list(): List<OsString> = fileCalls.list(folder ?: Path(".")).mapNotNull { it.nameOrNull() }

    override fun sync(): Exception? = syncDirectory(folder ?: Path("."))
}

/** Renames [from] to [to] in one step, replacing a file at [to], throwing what the platform said. */
internal expect fun renameOver(
    from: Path,
    to: Path,
)
