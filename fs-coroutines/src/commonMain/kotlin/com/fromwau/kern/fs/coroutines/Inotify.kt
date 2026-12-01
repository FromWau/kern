package com.fromwau.kern.fs.coroutines

/**
 * The inotify event bits a Linux watcher asks for or reads, by their values in Linux's `<sys/inotify.h>`, the same on
 * every architecture: one table for the native watcher and the JVM's FFM one, so the two cannot react differently.
 */
internal enum class InotifyEvent(val bit: Int) {
    MODIFY(0x2),
    ATTRIB(0x4),
    CLOSE_WRITE(0x8),
    MOVED_FROM(0x40),
    MOVED_TO(0x80),
    CREATE(0x100),
    DELETE(0x200),
    DELETE_SELF(0x400),
    MOVE_SELF(0x800),
    UNMOUNT(0x2000),
    Q_OVERFLOW(0x4000),
    IGNORED(0x8000),
    MASK_ADD(0x20000000),
    ;

    /** Whether [mask] holds this event's bit. */
    fun isIn(mask: Int): Boolean = mask and bit != 0
}

private fun maskOf(vararg events: InotifyEvent): Int = events.fold(0) { mask, event -> mask or event.bit }

/** What a watch on one of the folders asks for: its entries' changes, and the folder itself going away. */
internal val FOLDER_WATCH_MASK: Int = maskOf(
    InotifyEvent.CREATE,
    InotifyEvent.DELETE,
    InotifyEvent.MODIFY,
    InotifyEvent.ATTRIB,
    InotifyEvent.MOVED_FROM,
    InotifyEvent.MOVED_TO,
    InotifyEvent.CLOSE_WRITE,
    InotifyEvent.DELETE_SELF,
    InotifyEvent.MOVE_SELF,
)

/**
 * What a watch on a folder above a watched one asks for: its entries appearing, going or being swapped, and itself
 * going or moving, so a folder or link on the way that moves is told, and a write there is not.
 */
internal val ABOVE_WATCH_MASK: Int = maskOf(
    InotifyEvent.CREATE,
    InotifyEvent.DELETE,
    InotifyEvent.MOVED_FROM,
    InotifyEvent.MOVED_TO,
    InotifyEvent.DELETE_SELF,
    InotifyEvent.MOVE_SELF,
)

/**
 * What a watch on a watched file itself asks for, so a write through a hard link in a folder not watched is seen, and
 * so are the entries of a watched path that is a folder; MASK_ADD keeps a folder's mask when the file is that folder.
 */
internal val FILE_WATCH_MASK: Int = maskOf(
    InotifyEvent.MODIFY,
    InotifyEvent.ATTRIB,
    InotifyEvent.CLOSE_WRITE,
    InotifyEvent.CREATE,
    InotifyEvent.DELETE,
    InotifyEvent.MOVED_FROM,
    InotifyEvent.MOVED_TO,
    InotifyEvent.MASK_ADD,
)

/** What the kernel tells every watch, whatever events it asked for. */
internal val ALWAYS_TOLD: Int = maskOf(InotifyEvent.IGNORED, InotifyEvent.Q_OVERFLOW, InotifyEvent.UNMOUNT)

private val FOLDER_GONE =
    maskOf(InotifyEvent.DELETE_SELF, InotifyEvent.MOVE_SELF, InotifyEvent.IGNORED, InotifyEvent.UNMOUNT)

/**
 * What one inotify event with [mask] means, or null when it is about nothing watched. [onFolderWatch] is whether its
 * watch is one of the folders' rather than a file's, [hasName] whether it carries an entry name, and [nameWatched]
 * whether that name is a watched file's.
 */
internal fun wakeFor(
    mask: Int,
    onFolderWatch: Boolean,
    hasName: Boolean,
    nameWatched: () -> Boolean,
): Wake? = when {
    InotifyEvent.Q_OVERFLOW.isIn(mask) -> Wake.Overflow
    // The file's own watch ends when its last name goes, which its folder tells by name.
    !onFolderWatch -> if (InotifyEvent.IGNORED.isIn(mask)) null else Wake.Changed
    mask and FOLDER_GONE != 0 -> Wake.FolderGone
    // An event with no name is about a folder itself, such as its permissions, which a lookup of the file goes through.
    !hasName -> Wake.Look
    nameWatched() -> Wake.Changed
    else -> null
}

/** The one wake a batch of events gives: the most that any of [wakes] asks, or null when none says anything. */
internal fun strongest(wakes: Set<Wake>): Wake? =
    listOf(Wake.FolderGone, Wake.Overflow, Wake.Changed, Wake.Look).firstOrNull { it in wakes }
