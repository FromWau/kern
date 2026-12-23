package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

/** Whether names differing in case are one file in [folder]. */
internal fun ignoresCaseIn(folder: Path): Boolean {
    (folder / "Probe").writeRaw("probe")
    return (folder / "probe").exists().also { deleteLink(folder / "Probe")?.let { e -> throw e } }
}

/**
 * [system], with a name looked up in a folder it holds open taken in any case, as macOS takes it. With
 * [tellsListedNames] it says that a real path has each name as it is listed, as macOS does and Linux does not.
 */
internal class IgnoringCase(
    private val system: WalkLookups,
    override val tellsListedNames: Boolean,
) : WalkLookups by system {
    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = system.openFolder(path, followLast, toList)?.let(::Folder)

    private class Folder(private val folder: OpenFolder) : OpenFolder by folder {
        /** The name there is for [name], or [name] itself where there is none. */
        private fun listed(name: OsString): OsString {
            // Most names are there as they are, and listing the folder for each makes a test slow.
            if (isThere(name)) return name
            val text = name.toString()
            val names = try {
                folder.open(Path("."), followLast = true, toList = true).use { it.list() }
            } catch (_: Exception) {
                return name
            }
            return names.firstOrNull { it.toString().equals(text, true) } ?: name
        }

        private fun isThere(name: OsString): Boolean = try {
            folder.statusOrNull(name) != null
        } catch (_: Exception) {
            false
        }

        override fun statusOf(name: OsString): EntryStatus = folder.statusOf(listed(name))

        override fun infoThrough(name: OsString): FileInfo = folder.infoThrough(listed(name))

        override fun readLink(name: OsString): OsString = folder.readLink(listed(name))

        override fun open(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder {
            val name = path.steps().singleOrNull()?.takeIf { !path.isAbsolute && !it.isDotName() }
            return Folder(folder.open(if (name == null) path else Path(listed(name)), followLast, toList))
        }

        override fun openFile(
            name: OsString,
            followLast: Boolean,
            about: Path,
        ): FileSource = folder.openFile(listed(name), followLast, about)
    }
}
