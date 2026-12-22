package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which links into a folder that cannot be listed a walk follows, by what is there as a name in another case. */
class WalkUnlistedNamesTest {
    private val dir = newTempDir()
    private val folder = dir / "big"
    private val links = TestLinks()

    init {
        createDirectoriesRaw(folder)
        for ((val at = index, val name = value) in NAMES.withIndex()) (folder / name).writeRaw("x".repeat(at + 1))
        for (name in NAMES + "secret") {
            links.make(dir / "to $name", Path("big") / name)
        }
    }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** The files that links lead to in a walk without [excluded] on [system], held and by path. */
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
        val steps = dir.walkTopDownWith(lookups, exclude = setOf(folder / excluded)).assertSuccess()
        val files = steps.mapNotNull { (it as? Result.Success)?.value as? WalkEntry.File }
        val read = files.map { it.relative.toString().removePrefix("to ") }.toSet()
        // Where `Secret` is not excluded only a held walk follows a link this system made up to it.
        return if (excluded == "Secret") read else read - "secret"
    }

    @Test
    fun `where a name in another case is not there every other name is read`() =
        assertRead(NAMES - "Secret", "Secret", MadeUp(inOtherCase = { null }))

    @Test
    fun `where a name in another case has the same key one with its own key is read if real paths are listed`() {
        assertRead(NAMES - "Secret", "Secret", MadeUp(inOtherCase = { it }, tellsListedNames = true))
        assertRead(NAMES - "Café", "Café", MadeUp(inOtherCase = { it }, tellsListedNames = true))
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
        assertRead(setOf("open", "Café", "Secret"), "日本", MadeUp(inOtherCase = { it }, tellsListedNames = true))

    @Test
    fun `a name with a key of its own that looks like the excluded file is not read`() =
        assertHeldRead(
            NAMES - "Secret" - "Café",
            "Secret",
            MadeUp(inOtherCase = { it }, tellsListedNames = true, twin = "Café"),
        )

    @Test
    fun `a name with its accent composed otherwise that looks like the excluded file is not read`() {
        val decomposed = "Cafe\u0301"
        if ((folder / decomposed).exists()) return println("skipped: an accent is one name in both forms here")
        (folder / decomposed).writeRaw("x")
        links.make(dir / "to $decomposed", Path("big") / decomposed)
        for ((val excluded = first, val other = second) in listOf("Café" to decomposed, decomposed to "Café")) {
            val names = NAMES + decomposed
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
     * What a file system made up over [folder] says of a name in it: what is there has the key [keyOf] makes of its
     * own, and in another ASCII case the one [inOtherCase] makes of that, or is not there for null. [twin] looks like
     * [twinOf].
     */
    private inner class MadeUp(
        private val inOtherCase: (FileKey) -> FileKey?,
        private val keyOf: (FileKey) -> FileKey = { it },
        val tellsListedNames: Boolean = false,
        private val names: Set<String> = NAMES,
        private val twin: String? = null,
        private val twinOf: String = "Secret",
    ) {
        private val real = folder.realPath().assertSuccess()

        fun isFolder(path: Path): Boolean = path == folder || path == real

        fun statusOf(name: OsString): EntryStatus? {
            val listed = names.firstOrNull { it.asciiLowercase() == name.toString().asciiLowercase() } ?: return null
            val path = real / listed
            val info = SystemLookups.ownInfo(if (listed == twin) real / twinOf else path)
            val key = keyOf(SystemLookups.ownKeyOrNull(path) ?: return null)
            val told = if (name.toString() == listed) key else inOtherCase(key)
            return told?.let { EntryStatus(info.assertSuccess(), it) }
        }
    }

    private inner class MadeUpByPath(private val system: MadeUp) : ByPath() {
        override val tellsListedNames: Boolean get() = system.tellsListedNames

        override fun list(path: Path): Result<List<Path>, FileError> =
            if (system.isFolder(path)) Err(denied(path)) else SystemLookups.list(path)

        private fun statusIn(path: Path): EntryStatus? = system.statusOf(path.nameOrEmpty())

        override fun ownInfo(path: Path): Result<FileInfo, FileError.LookupError> = when {
            !system.isFolder(path.folderOrDot()) -> SystemLookups.ownInfo(path)
            else -> try {
                statusIn(path)?.let { Ok(it.info) } ?: Err(FileError.NotFound(path))
            } catch (e: OsCallFailure) {
                Err(FileError.Inaccessible(path, e.ioCause, e))
            }
        }

        override fun ownKeyOrNull(path: Path): FileKey? =
            if (system.isFolder(path.folderOrDot())) statusIn(path)?.key else SystemLookups.ownKeyOrNull(path)
    }

    private inner class MadeUpHeld(private val system: MadeUp) : WalkLookups by SystemLookups {
        override val tellsListedNames: Boolean get() = system.tellsListedNames

        override fun openFolder(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder? = SystemLookups.openFolder(path, followLast, toList)?.let(::Held)

        private inner class Held(private val opened: OpenFolder) : OpenFolder by opened {
            private val isFolder = opened.status().key == SystemLookups.ownKeyOrNull(folder)

            override fun list(): List<OsString> =
                if (isFolder) throw OsCallFailure(SystemCause.Denied, folder, "denied") else opened.list()

            override fun statusOf(name: OsString): EntryStatus {
                if (!isFolder) return opened.statusOf(name)
                return system.statusOf(name) ?: throw OsCallFailure(SystemCause.NotFound, folder.entry(name), "none")
            }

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

        /** Added to a file's number for the one it has in another case. */
        const val ANOTHER = 1L shl 40
    }
}

private fun String.asciiLowercase(): String = map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("")
