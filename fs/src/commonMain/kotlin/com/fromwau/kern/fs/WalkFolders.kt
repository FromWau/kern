package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry

/**
 * A folder a walk holds open. Each name is one entry in this very folder, wherever the folder is by now and whatever is
 * at the path it was opened by. Every call throws what the platform said.
 */
internal interface OpenFolder : AutoCloseable {
    /** What this folder is. */
    fun status(): EntryStatus

    /** The names in this folder, `.` and `..` left out, for one opened to be listed. */
    fun list(): List<OsString>

    /** What is at [name] itself, a link there described as the link. */
    fun statusOf(name: OsString): EntryStatus

    /** What [name] leads to, every link followed. */
    fun infoThrough(name: OsString): FileInfo

    /** What the symlink at [name] holds, as written. */
    fun readLink(name: OsString): OsString

    /**
     * The file [name] opened for reading as [openFileSource] opens one, a link there followed only with [followLast].
     * [about] is the path a failure names. This folder has to stay open for as long as the file.
     */
    fun openFile(
        name: OsString,
        followLast: Boolean,
        about: Path,
    ): FileSource

    /** The folder at [path], read from this one, as [openFolder] opens one. */
    fun open(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder

    /** Where the system says this folder is now, or null where it does not, as for a path past its limit. */
    fun placeOrNull(): Path?
}

/**
 * What an entry is, [info], and what tells it from any other, [key], from one lookup. Some file systems give a folder a
 * new number each time the kernel looks it up afresh, so two keys compare only while both folders are held open.
 */
internal class EntryStatus(
    val info: FileInfo,
    val key: FileKey,
)

/**
 * The folder at [path] held open, a link at its last name followed only with [followLast]; null where this platform
 * holds none. One not opened [toList] needs no read permission where the platform has such an open.
 */
internal expect fun openFolder(
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder?

/**
 * How to hold folders open where [openFolder] holds none, though the platform can at a cost, for what it refuses as too
 * long by its path; null where there is no such way.
 */
internal expect fun foldersPastLimitOrNull(): FolderOpener?

/** What a walk says that holds folders and is then given none, which no platform does. */
internal const val NONE_HELD = "a walk that holds folders was given none"

/** The limit on a path handed to the system, its NUL counted, in bytes, where a walk holds folders. */
internal val PATH_MAX_BYTES: Int = if (hostOs is HostOs.Apple) 1024 else 4096

/**
 * An [OpenFolder] open as [fd] whose names are looked up through its link in `/proc/self/fd`, which the kernel resolves
 * to the open folder itself: for a platform with no call that takes a name in an open folder.
 */
internal abstract class ProcFolder(fd: Int) : OpenFolder {
    private val base = Path("/proc/self/fd/$fd")

    /** What is at [path] itself, a link there described as the link. */
    protected abstract fun ownStatusAt(path: Path): EntryStatus

    override fun list(): List<OsString> = fileCalls.list(base).mapNotNull { it.nameOrNull() }

    override fun statusOf(name: OsString): EntryStatus = ownStatusAt(base.entry(name))

    override fun infoThrough(name: OsString): FileInfo = fileInfoAt(base.entry(name))

    override fun readLink(name: OsString): OsString = readLinkTarget(base.entry(name))

    override fun open(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder = openFolder(base / path, followLast, toList) ?: error(NONE_HELD)

    override fun openFile(
        name: OsString,
        followLast: Boolean,
        about: Path,
    ): FileSource = openFileSource(base.entry(name), followLinks = followLast)

    override fun placeOrNull(): Path? = try {
        Path(readLinkTarget(base)).takeIf { it.isAbsolute }
    } catch (_: Exception) {
        null
    }
}

/** Whether [ProcFolder] has its `/proc` here, which a container or a chroot may not mount. */
internal val procFoldersHere: Boolean by lazy { typeOrNull(Path("/proc/self/fd"), followLinks = true) != null }
