package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

/** What [Places] answers when folders move between two of its calls, on a tree held in memory. */
class WalkPlacesTest {
    private class Folder(val number: Long) {
        val entries = mutableMapOf<String, Folder>()
        var above: Folder = this

        @IgnorableReturnValue
        fun with(
            name: String,
            folder: Folder,
        ): Folder = apply {
            entries[name] = folder
            folder.above = this
        }
    }

    private val top = Folder(1)

    /** The paths that lead to a folder other than by its names from [top], as a link the caller gave does. */
    private val aliases = mutableMapOf<Path, Folder>()

    /** What the system says each folder's place is; none for a folder not in it. */
    private val told = mutableMapOf(top to Path("/"))
    private var beforeOpen: (Path) -> Unit = {}
    private var afterList: (Folder) -> Unit = {}

    private val opener: FolderOpener = { path, _, _ ->
        beforeOpen(path)
        Held(aliases[path] ?: path.from(top))
    }

    private fun Path.from(start: Folder): Folder = steps().fold(start) { folder, name ->
        when (val text = name.toString()) {
            ".." -> folder.above
            else -> folder.entries[text] ?: throw OsCallFailure(SystemCause.NotFound, this, "nothing there")
        }
    }

    private inner class Held(private val folder: Folder) : OpenFolder {
        override fun status(): EntryStatus = folder.asStatus()

        override fun list(): List<OsString> =
            folder.entries.keys.map(::OsString).also { afterList(folder) }

        override fun statusOf(name: OsString): EntryStatus = Path("$name").from(folder).asStatus()

        override fun open(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder = Held(path.from(folder))

        override fun placeOrNull(): Path? = told[folder]

        override fun infoThrough(name: OsString): FileInfo = error("no link here")

        override fun readLink(name: OsString): OsString = error("no link here")

        override fun openFile(
            name: OsString,
            followLast: Boolean,
            about: Path,
        ): FileSource = error("no file here")

        override fun close() = Unit

        private fun Folder.asStatus() = EntryStatus(
            FileInfo(FileType.Directory, 0, Instant.DISTANT_PAST, null, null, null, null),
            FileKey(device = 1, inode = number),
        )
    }

    /** The [Places] of a root given as `/given` that says it is at `/app`, where this process finds another folder. */
    private fun placesBelow(root: Folder): Places {
        top.with("app", Folder(90).with("sub", Folder(91)))
        aliases[Path("/given")] = root
        told[root] = Path("/app")
        return opener.placesFor(Path("/given"), Held(root), Path("/app"))
    }

    @Test
    fun `a folder that says it is below an unreachable root but is not what is there has moved`() {
        val places = placesBelow(Folder(10).with("sub", Folder(11)))
        val hosts = top.entries.getValue("app").entries.getValue("sub")
        told[hosts] = Path("/app/sub")

        assertFailsWith<FolderMoved> { places.of(Held(hosts)) }
    }

    @Test
    fun `what is below an unreachable root is opened by the spelling the walk has for the root`() {
        val places = placesBelow(Folder(10).with("sub", Folder(11))).withRootAt(Path("/APP"))

        for (place in listOf("/APP/sub", "/app/sub")) {
            assertEquals(11, places.open(Path(place), toList = true).status().key.inode, place)
        }
    }

    @Test
    fun `an unreachable root given by a link that leads to another folder by now is not opened`() {
        val places = placesBelow(Folder(10).with("sub", Folder(11)))
        assertEquals(11, places.open(Path("/app/sub"), toList = true).status().key.inode)

        val other = Folder(20).with("sub", Folder(21))
        told[other] = Path("/other")
        aliases[Path("/given")] = other

        assertFailsWith<FolderMoved> { places.open(Path("/app/sub"), toList = true) }
    }

    @Test
    fun `a folder moved while the names above it are read has no place`() {
        val deep = Folder(12)
        val middle = Folder(11).with("deep", deep)
        top.with("a", middle)
        afterList = { listed ->
            if (listed === middle) {
                top.with("a", Folder(30).with("deep", Folder(31)))
                top.with("b", middle)
                told[middle] = Path("/a")
            }
        }

        assertFailsWith<FolderMoved> { Places(opener).of(Held(deep)) }
    }

    @Test
    fun `a root is not taken for unreachable when no more folders can be opened`() {
        val root = Folder(10)
        top.with("app", root)
        beforeOpen = { path -> throw OsCallFailure(SystemCause.TooManyOpenFiles, path, "too many open files") }

        val failure = assertFailsWith<OsCallFailure> { opener.placesFor(Path("/given"), Held(root), Path("/app")) }

        assertEquals(SystemCause.TooManyOpenFiles, failure.ioCause)
    }
}
