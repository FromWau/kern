package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * Which links into a folder that cannot be listed a walk follows, by what is there as a name in another case. What the
 * folder holds and where the links lead is made up in [MadeUp], so no disk decides which names are one: on disk there
 * are only the folders, a file and links to it, each named the same way in any case.
 */
class WalkUnlistedNamesTest {
    private val dir = newTempDir()
    private val folder = dir / "big"
    private val links = TestLinks()

    /** The name each link leads to in [folder], by the link's own. */
    private val targets = ALL_NAMES.withIndex().associate { (val at = index, val name = value) -> "to$at" to name }

    init {
        createDirectoriesRaw(folder)
        (folder / "file").writeRaw("x")
        for (link in targets.keys) links.make(dir / link, Path("big", "file"))
    }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** That these are the names links lead to a file by in a walk without [excluded] on [system], held and by path. */
    private fun assertRead(
        expected: Set<String>,
        excluded: String,
        system: MadeUp,
    ) {
        assertEquals(expected, readBy(MadeUpByPath(system), excluded), "without $excluded by path")
        assertHeldRead(expected, excluded, system)
    }

    private fun assertHeldRead(
        expected: Set<String>,
        excluded: String,
        system: MadeUp,
    ) {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        assertEquals(expected, readBy(MadeUpHeld(system), excluded), "without $excluded held")
    }

    private fun readBy(
        lookups: WalkLookups,
        excluded: String,
    ): Set<String> {
        val files = dir.walkTopDownWith(lookups, exclude = setOf(folder / excluded)).assertSuccess()
            .mapNotNull { (it as? Result.Success)?.value as? WalkEntry.File }
        return files.map { targets.getValue(it.relative.toString()) }.toSet()
    }

    @Test
    fun `where a name in another case is not there every other name is read`() =
        assertRead(NAMES - "Secret", "Secret", MadeUp(inOtherCase = { null }))

    @Test
    fun `where a name in another case has the same key one with its own key is read if real paths are listed`() {
        assertRead(NAMES - "Secret", "Secret", MadeUp(inOtherCase = { it }, tellsListedNames = true))
        assertRead(NAMES - "Café" + "secret", "Café", MadeUp(inOtherCase = { it }, tellsListedNames = true))
    }

    @Test
    fun `where a name in another case has the same key a name beyond ASCII is not read if real paths are as asked`() =
        assertRead(setOf("open"), "Secret", MadeUp(inOtherCase = { it }))

    @Test
    fun `where a name in another case has another key a name beyond ASCII is not read`() =
        assertRead(setOf("open"), "Secret", MadeUp(inOtherCase = { FileKey(it.device, it.inode + ANOTHER) }))

    @Test
    fun `where a name in another case cannot be looked up a name beyond ASCII is not read`() {
        val failing = MadeUp(inOtherCase = { throw OsCallFailure(SystemCause.InputOutput, folder, "a failed read") })

        assertRead(setOf("open"), "Secret", failing)
    }

    @Test
    fun `where no file has a key a name beyond ASCII is not read`() =
        assertRead(setOf("open"), "Secret", MadeUp(inOtherCase = { it }, keyOf = { FileKey(it.device, 0) }))

    @Test
    fun `where the excluded name has no ASCII letter only a name with one is read`() =
        assertRead(NAMES - "日本" + "secret", "日本", MadeUp(inOtherCase = { it }, tellsListedNames = true))

    @Test
    fun `a name with a key of its own that looks like the excluded file is read only if it cannot be its name`() {
        fun looksLikeSecret(twin: String) = MadeUp(inOtherCase = { it }, tellsListedNames = true, twin = twin)
        assertHeldRead(NAMES - "Secret" - "日本", "Secret", looksLikeSecret("日本"))
        assertHeldRead(NAMES - "Secret", "Secret", looksLikeSecret("Café"))
    }

    @Test
    fun `a name with its accent composed otherwise that looks like the excluded file is not read`() {
        val names = NAMES + DECOMPOSED
        for ((val excluded = first, val other = second) in listOf("Café" to DECOMPOSED, DECOMPOSED to "Café")) {
            val alike = MadeUp(inOtherCase = { null }, names = names, twin = other, twinOf = excluded)

            assertRead(names - excluded - other, excluded, alike)
            assertRead(names - excluded, excluded, MadeUp(inOtherCase = { null }, names = names))
            val alikeInAscii = MadeUp(inOtherCase = { null }, names = names, twin = "Secret", twinOf = excluded)
            assertRead(names - excluded, excluded, alikeInAscii)
        }
    }

    @Test
    fun `a name without an accent that looks like the excluded file is read where case is heeded`() =
        assertRead(NAMES - "Secret", "Secret", MadeUp(inOtherCase = { null }, twin = "Café"))

    /**
     * What a file system made up over [folder] says of a name in it: each of [names] is a file of its own with the key
     * [keyOf] makes of its number, and in another ASCII case it has the one [inOtherCase] makes of that, or is not
     * there for null. [twin] looks like [twinOf], and no other two files look alike.
     */
    private inner class MadeUp(
        private val inOtherCase: (FileKey) -> FileKey?,
        private val keyOf: (FileKey) -> FileKey = { it },
        val tellsListedNames: Boolean = false,
        private val names: Set<String> = NAMES,
        private val twin: String? = null,
        private val twinOf: String = "Secret",
    ) {
        private val realDir = dir.realPath().assertSuccess()
        val real = folder.realPath().assertSuccess()

        fun isFolder(path: Path): Boolean = path == folder || path == real

        fun holds(path: Path): Boolean = isFolder(path.folderOrDot())

        /** The name in [folder] that the link at [path] leads to, or null where [path] is none of the links. */
        fun targetOrNull(path: Path): OsString? {
            val above = path.folderOrDot()
            return if (above == dir || above == realDir) targetOrNull(path.nameOrEmpty()) else null
        }

        fun targetOrNull(link: OsString): OsString? = targets[link.toString()]?.let { Path(it).nameOrEmpty() }

        /** The name listed for what is there as [name] in some ASCII case. */
        private fun listed(name: OsString): String? =
            names.firstOrNull { it.asciiLowercase() == name.toString().asciiLowercase() }

        fun statusOf(name: OsString): EntryStatus? {
            val listed = listed(name) ?: return null
            val key = keyOf(FileKey(device = 1, inode = names.indexOf(listed) + 1L))
            val told = if (name.toString() == listed) key else inOtherCase(key)
            val looks = names.indexOf(if (listed == twin) twinOf else listed) + 1L
            val time = Instant.fromEpochSeconds(looks)
            val info = FileInfo(FileType.Regular, size = looks, time, time, null, ownedByMe = true, links = 1)
            return told?.let { EntryStatus(info, it) }
        }

        fun statusOrThrow(name: OsString): EntryStatus =
            statusOf(name) ?: throw OsCallFailure(SystemCause.NotFound, folder.entry(name), "none")

        /** What is there as [name], a failure naming [path]. */
        fun infoOf(
            name: OsString,
            path: Path,
        ): Result<FileInfo, FileError.LookupError> = try {
            Ok(statusOrThrow(name).info)
        } catch (e: OsCallFailure) {
            Err(if (e.ioCause == SystemCause.NotFound) FileError.NotFound(path) else inaccessible(path, e))
        }

        /** The real path of what is there as [name], a failure naming [path]. */
        fun realPathOf(
            name: OsString,
            path: Path,
        ): Result<Path, FileError.LookupError> = infoOf(name, path).map {
            if (tellsListedNames) real / checkNotNull(listed(name)) else real.entry(name)
        }
    }

    /** What [system] says by path of [folder], of what is in it and of the links into it, and the disk of the rest. */
    private abstract inner class MadeUpLookups(private val system: MadeUp) : WalkLookups by SystemLookups {
        override val tellsListedNames: Boolean get() = system.tellsListedNames

        private fun nameOrNull(path: Path): OsString? =
            if (system.holds(path)) path.nameOrEmpty() else system.targetOrNull(path)

        override fun isLink(path: Path): Result<Boolean, FileError.LookupError> =
            if (system.holds(path)) Ok(false) else SystemLookups.isLink(path)

        override fun info(path: Path): Result<FileInfo, FileError.LookupError> =
            nameOrNull(path)?.let { system.infoOf(it, path) } ?: SystemLookups.info(path)

        override fun ownInfo(path: Path): Result<FileInfo, FileError.LookupError> =
            if (system.holds(path)) system.infoOf(path.nameOrEmpty(), path) else SystemLookups.ownInfo(path)

        override fun linkTarget(path: Path): Path =
            system.targetOrNull(path)?.let { Path("big").entry(it) } ?: SystemLookups.linkTarget(path)

        override fun realPath(path: Path): Result<Path, FileError.LookupError> =
            nameOrNull(path)?.let { system.realPathOf(it, path) } ?: SystemLookups.realPath(path)

        override fun realOrNull(path: Path): Path? =
            if (nameOrNull(path) == null) SystemLookups.realOrNull(path) else realPath(path).getOrNull()

        // Spelled as the link spells it, whatever a real path tells.
        override fun resolvedFrom(
            folder: RealFolder,
            link: Path,
        ): Resolved? {
            val name = system.targetOrNull(link) ?: return SystemLookups.resolvedFrom(folder, link)
            return system.infoOf(name, link).getOrNull()?.let { Resolved(system.real.entry(name), it) }
        }

        override fun ownKey(path: Path): Result<FileKey?, FileError.LookupError> = when {
            !system.holds(path) -> SystemLookups.ownKey(path)
            else -> try {
                Ok(system.statusOf(path.nameOrEmpty())?.key)
            } catch (e: OsCallFailure) {
                Err(inaccessible(path, e))
            }
        }

        override fun list(path: Path): Result<List<Path>, FileError> =
            if (system.isFolder(path)) Err(denied(path)) else SystemLookups.list(path)
    }

    private inner class MadeUpByPath(system: MadeUp) : MadeUpLookups(system) {
        override fun openFolder(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder? = null
    }

    private inner class MadeUpHeld(private val system: MadeUp) : MadeUpLookups(system) {
        override fun openFolder(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder? {
            // Nothing in it is a folder, which an open refuses as it does a name that is not there.
            if (system.holds(path)) throw OsCallFailure(SystemCause.NotFound, path, "no folder")
            return SystemLookups.openFolder(path, followLast, toList)?.let(::Held)
        }

        private inner class Held(private val opened: OpenFolder) : OpenFolder by opened {
            private val isFolder = opened.status().key == SystemLookups.keyOrNull(folder)
            private val isDir = opened.status().key == SystemLookups.keyOrNull(dir)

            private fun targetOrNull(name: OsString): OsString? = if (isDir) system.targetOrNull(name) else null

            override fun list(): List<OsString> =
                if (isFolder) throw OsCallFailure(SystemCause.Denied, folder, "denied") else opened.list()

            override fun statusOf(name: OsString): EntryStatus =
                if (isFolder) system.statusOrThrow(name) else opened.statusOf(name)

            override fun infoThrough(name: OsString): FileInfo {
                val there = if (isFolder) name else targetOrNull(name)
                return there?.let { system.statusOrThrow(it).info } ?: opened.infoThrough(name)
            }

            override fun readLink(name: OsString): OsString =
                targetOrNull(name)?.let { Path("big").entry(it).toOsString() } ?: opened.readLink(name)

            override fun open(
                path: Path,
                followLast: Boolean,
                toList: Boolean,
            ): OpenFolder = Held(opened.open(path, followLast, toList))
        }
    }

    private fun denied(path: Path) = FileError.Inaccessible(path, SystemCause.Denied, null)

    private companion object {
        val NAMES = setOf("Secret", "open", "Café", "日本")

        /** `Café` with its accent as a character of its own. */
        const val DECOMPOSED = "Cafe\u0301"

        /** Every name a link leads to, whether a made-up system has it or not. */
        val ALL_NAMES = NAMES + "secret" + DECOMPOSED

        /** Added to a file's number for the one it has in another case. */
        const val ANOTHER = 1L shl 40
    }
}

internal fun String.asciiLowercase(): String = map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("")
