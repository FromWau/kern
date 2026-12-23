package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.map
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What a walk leaves out where names differing in case are one and the system names a folder by the spelling it was
 * last looked up by, whatever spelling the root, a link or `exclude` has. The walk holds its folders open or, unless it
 * [holds] them, goes by paths.
 */
abstract class WalkLastLookupTest(private val holds: Boolean) {
    private val dir = newTempDir()
    private val above = dir / "p"
    private val root = above / "Root"
    private val links = TestLinks()

    init {
        for (file in FILES) {
            createDirectoriesRaw((above / Path(file)).folderOrDot())
            (above / Path(file)).writeRaw(file)
        }
    }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    private fun system(
        unlistable: Set<Path> = emptySet(),
        aliases: Map<String, String> = emptyMap(),
        hidden: Set<String> = emptySet(),
        hasKeys: Boolean = true,
        heeding: Set<Path> = emptySet(),
        numberedAs: ((String) -> String)? = null,
    ): WalkLookups = NamedByLastLookup(dir, holds, unlistable, aliases, hidden, hasKeys, numberedAs, heeding)

    private val canHold = foldersHeldOpen || !holds

    /** The files a walk of [from] reads, by what each holds, which is its path below [above] as it is listed. */
    private fun read(
        system: WalkLookups,
        symlinks: Symlinks,
        exclude: Set<Path>,
        from: Path = root,
    ): Result<Set<String>, FileError> = from.walkTopDownWith(system, symlinks, exclude).map { steps ->
        steps.mapNotNull { it.assertSuccess() as? WalkEntry.File }.map { it.readText().assertSuccess() }.toSet()
    }

    private fun assertReads(
        expected: Set<String>,
        exclude: Set<Path>,
        system: WalkLookups = system(),
    ) {
        for (symlinks in Symlinks.entries) {
            assertEquals(Ok(expected), read(system, symlinks, exclude), "$symlinks without $exclude")
        }
    }

    private fun below(folder: String): Set<String> = FILES.filter { it.startsWith(folder) }.toSet()

    private val hasKeys = SystemLookups.keyOrNull(dir) != null

    @Test
    fun `an entry is left out by any spelling of the way to it without a link`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        val left = below("Root/") - "Root/in/Cafe"
        for (path in listOf("Root/IN/Cafe", "ROOT/in/Cafe", "ROOT/IN/cAFE")) {
            assertReads(left, setOf(above / Path(path)))
        }
        for (path in listOf("ROOT/in", "Root/IN")) {
            assertReads(below("Root/") - below("Root/in/"), setOf(above / Path(path)))
        }
    }

    @Test
    fun `two spellings of one folder in exclude are one where it may not be listed`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!hasKeys) return println(NO_KEYS)
        links.make(root / "k", Path("..", "bESIDE", "in", "cafe"))
        val excludes = listOf(
            listOf("Beside/in/Open", "BESIDE"),
            listOf("BESIDE/in/OPEN", "Beside/IN"),
            listOf("../P/Beside", "Beside/in/Open"),
        )
        for (exclude in excludes) for (order in listOf(exclude, exclude.reversed())) {
            val paths = order.map { above / Path(it) }.toSet()
            for (unlistable in listOf(emptySet(), setOf(above))) assertReads(below("Root/"), paths, system(unlistable))
        }
    }

    @Test
    fun `a link is left out by its own place in another spelling where links are not followed`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        links.make(root / "in" / "Link", Path("Open"))
        for (symlinks in listOf(Symlinks.AsLinks, Symlinks.NoLinks)) {
            val steps = root.walkTopDownWith(system(), symlinks, setOf(above / "ROOT" / "IN" / "lINK")).assertSuccess()
                .map { it.assertSuccess() }.filter { it.relative == Path("in", "Link") }.toList()

            val skipped = WalkEntry.Skipped(root / "in" / "Link", Path("in", "Link"), WalkSkip.Excluded)
            assertEquals<List<WalkEntry>>(listOf(skipped), steps, "$symlinks")
        }
    }

    @Test
    fun `a short name that its folder does not list leaves out what it is for or fails`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        val short = mapOf("LONGNA~1" to "Long name", "PLAIN" to "Long name")
        val left = below("Root/") - below("Root/Long name/")
        for (path in listOf("Root/LONGNA~1", "ROOT/longna~1")) {
            val exclude = setOf(above / Path(path))
            if (hasKeys) assertReads(left, exclude, system(aliases = short))
            val keyless = system(aliases = short, hasKeys = false)
            val failed = read(keyless, Symlinks.Inside, exclude).assertError<FileError.Inaccessible>()
            assertEquals(exclude.single(), failed.path)
        }
        if (!hasKeys) return println(NO_KEYS)
        assertReads(left, setOf(root / "plain"), system(aliases = short))
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        links.make(root / "toShort", Path("longna~1/F"))
        links.make(root / "toPlain", Path("PLAIN/F"))
        // A folder that heeds case may take a short name too.
        for (heeding in listOf(emptySet(), setOf(root))) {
            val lookups = system(aliases = short + ("longna~1" to "Long name"), heeding = heeding)
            assertReads(left, setOf(root / "Long name"), lookups)
        }
    }

    @Test
    fun `a short name in a folder that heeds case leaves out what it is for or fails`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        val short = mapOf("LONGNA~1" to "Long name", "ROOT~1" to "Root")
        val left = below("Root/") - below("Root/Long name/")
        val exclude = setOf(root / "LONGNA~1")
        val heeding = setOf(above, root)
        if (anyLinkTargetHere) {
            links.make(root / "toShort", Path("LONGNA~1/F"))
            links.make(root / "toLong", Path("Long name/F"))
        }
        val keyless = system(aliases = short, hasKeys = false, heeding = heeding)
        val failed = read(keyless, Symlinks.Inside, exclude).assertError<FileError.Inaccessible>()
        assertEquals(exclude.single(), failed.path)
        if (anyLinkTargetHere) {
            val steps = root.walkTopDownWith(keyless, exclude = setOf(root / "Long name")).assertSuccess().toList()
            assertEquals(1, steps.count { it is Result.Error }, "the link by the short name")
        }
        if (!hasKeys) return println(NO_KEYS)
        val lookups = system(aliases = short, heeding = heeding)
        assertReads(left, exclude, lookups)
        assertReads(below("Root/"), setOf(root / "NONE~1"), lookups)
        for ((val from = first, val path = second) in listOf("ROOT~1" to "Root", "Root" to "ROOT~1")) {
            for (name in listOf("LONGNA~1", "Long name")) {
                val read = read(lookups, Symlinks.Inside, setOf(above / path / name), from = above / from)
                assertEquals(Ok(left), read, "$from without $path/$name")
            }
        }
    }

    @Test
    fun `where only ASCII case keeps a key another name for what is excluded fails in a folder that is not listed`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!hasKeys) return println(NO_KEYS)
        val names = mapOf(
            "Übungsblatt" to "ÜBUNGS~1",
            "Café bar one" to "CAFÉBA~1",
            "Übungsblatt.text" to "ÜBUNGS~1.TEX",
            "Übung" to "ÜBUNG.",
            "Ähre" to "Ähre. ",
        )
        for ((val name = key, val other = value) in names) {
            createDirectoriesRaw(above / name)
            (above / name / "F").writeRaw(name)
            for ((val from = first, val excluded = second) in listOf(name to other, other to name)) {
                val lookups = system(setOf(above), mapOf(other to name), numberedAs = { it.asciiLowercase() })
                val exclude = above / excluded / "F"
                val failed = read(lookups, Symlinks.Inside, setOf(exclude), from = above / from)
                assertEquals(exclude, failed.assertError<FileError.Inaccessible>().path, "$from without $exclude")
            }
        }
    }

    @Test
    fun `a root that is not listed as spelled reads nothing excluded where each spelling has a key`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!hasKeys) return println(NO_KEYS)
        val folder = above / "übung"
        createDirectoriesRaw(folder)
        val file = (folder / "F").writeRaw("übung/F")
        val short = "ÜBUN~1"

        fun system() = system(aliases = mapOf(short to "übung"), numberedAs = { it })
        fun without(
            exclude: Path,
            from: String,
        ) = read(system(), Symlinks.Inside, setOf(exclude), from = above / from)

        // The size and the times tell a name in another case, and nothing a short one.
        assertEquals(Ok(emptySet()), without(file, from = "ÜBUNG"))
        assertEquals(Ok(emptySet()), without(above / "ÜBUNG" / "F", from = "übung"))
        assertEquals(file, without(file, from = short).assertError<FileError.Inaccessible>().path)
        val byShort = above / short / "F"
        assertEquals(byShort, without(byShort, from = "übung").assertError<FileError.Inaccessible>().path)
        for (from in listOf("ÜBUNG", "übung")) {
            assertEquals(Ok(setOf("übung/F")), without(above / "Beside" / "in", from), "nothing excluded is $from")
        }

        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        links.make(folder / "toF", Path("..", "übung", "F"))
        for (from in listOf("ÜBUNG", short)) {
            val steps = (above / from).walkTopDownWith(system(), Symlinks.Anywhere, setOf(above / from / "F"))
            val read = steps.assertSuccess().mapNotNull { (it as? Result.Success)?.value as? WalkEntry.File }
            assertEquals(emptyList(), read.map { it.relative }.toList(), "a link beside $from")
        }
    }

    @Test
    fun `a link by a short name whose key no listed name has fails where its folder heeds case`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!hasKeys) return println(NO_KEYS)
        val beside = above / "Beside"
        createDirectoriesRaw(beside / "Übungsblatt")
        (beside / "Übungsblatt" / "F").writeRaw("secret")
        (beside / "Notes~").writeRaw("notes")
        links.make(root / "toShort", Path("..", "Beside", "BUNGSB~1", "F"))
        links.make(root / "toNotes", Path("..", "Beside", "Notes~"))
        for (unlistable in listOf(emptySet(), setOf(beside))) {
            val short = mapOf("BUNGSB~1" to "Übungsblatt")
            val lookups = system(unlistable, short, heeding = setOf(beside), numberedAs = { it })
            val steps = root.walkTopDownWith(lookups, Symlinks.Anywhere, setOf(beside / "Übungsblatt")).assertSuccess()
                .toList()
            val read = steps.mapNotNull { (it as? Result.Success)?.value as? WalkEntry.File }.map { it.relative }
            assertEquals(listOf(Path("toNotes")), read.filter { "$it".startsWith("to") }, "unlistable: $unlistable")
            assertEquals(1, steps.count { it is Result.Error }, "the link by the short name")
        }
    }

    /** [system], with [file] written anew before each lookup of it by its own name. */
    private fun writtenAtEachLookup(
        file: Path,
        system: WalkLookups,
    ): WalkLookups {
        var writes = 0
        fun writeAt(path: Path) {
            if (path.nameOrEmpty() == file.nameOrEmpty()) file.writeRaw("x".repeat(++writes))
        }
        if (holds) return HookedFolders({ call, path -> if (call == HeldCall.StatusOf) writeAt(path) }, system = system)
        return object : WalkLookups by system {
            override fun ownInfo(path: Path): Result<FileInfo, FileError.LookupError> {
                writeAt(path)
                return system.ownInfo(path)
            }
        }
    }

    @Test
    fun `a link by a short name with a key of its own fails where the excluded file is written as it is looked up`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!hasKeys) return println(NO_KEYS)
        val beside = above / "Beside"
        val file = (beside / "Übungsblatt").writeRaw("x")
        links.make(root / "toShort", Path("..", "Beside", "BUNGSB~1"))
        for (unlistable in listOf(emptySet(), setOf(beside))) {
            val short = mapOf("BUNGSB~1" to "Übungsblatt")
            val system = system(unlistable, short, heeding = setOf(beside), numberedAs = { it })
            val steps = root.walkTopDownWith(writtenAtEachLookup(file, system), Symlinks.Anywhere, setOf(file))
                .assertSuccess().toList()
            val failed = steps.mapNotNull { (it as? Result.Error)?.error?.relative }
            assertEquals(listOf(Path("toShort")), failed, "unlistable: $unlistable")
        }
    }

    @Test
    fun `a hidden folder with a tilde in its name is left out or read as itself`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!hasKeys) return println(NO_KEYS)
        // The one folder in its folder, so nothing beside it can have its times by chance.
        val share = above / "Share"
        val snapshots = share / "~snapshot"
        createDirectoriesRaw(snapshots)
        (snapshots / "old").writeRaw("old")
        for (name in listOf("open", "Übung", "Notes~")) (share / name).writeRaw(name)
        links.make(share / "toOld", Path("~snapshot", "old"))
        links.make(share / "toOpen", Path("open"))
        links.make(share / "toNotes", Path("Notes~"))
        val all = setOf("open", "Übung", "Notes~", "old")
        for (heeding in listOf(emptySet(), setOf(share))) for (numberedAs in listOf(null, { name: String -> name })) {
            fun without(vararg exclude: Path) = read(
                system(hidden = setOf("~snapshot"), heeding = heeding, numberedAs = numberedAs),
                Symlinks.Inside,
                exclude.toSet(),
                from = share,
            )
            val how = "heeding: $heeding, a key by spelling: ${numberedAs != null}"
            assertEquals(Ok(all - "old"), without(snapshots), how)
            assertEquals(Ok(all - "Übung"), without(share / "Übung"), how)
            assertEquals(Ok(all - "Notes~"), without(share / "Notes~"), how)
            assertEquals(Ok(all - "Übung" - "old"), without(share / "Übung", snapshots / "old"), how)
        }
    }

    @Test
    fun `a hidden folder with a tilde in its name is not read by another spelling with a key of its own`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!hasKeys) return println(NO_KEYS)
        val share = above / "Share"
        createDirectoriesRaw(share / "~snapshot")
        (share / "~snapshot" / "old").writeRaw("old")
        links.make(share / "toOld", Path("~SNAPSHOT", "old"))
        val lookups = system(hidden = setOf("~snapshot"), numberedAs = { it })
        val steps = share.walkTopDownWith(lookups, exclude = setOf(share / "~snapshot")).assertSuccess().toList()
        assertEquals(emptyList(), steps.mapNotNull { (it as? Result.Success)?.value as? WalkEntry.File })
        assertEquals(1, steps.count { it is Result.Error }, "the link by another spelling")
    }

    @Test
    fun `a listed name with a tilde is left out as itself where its folder heeds case`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        // Windows itself gives `Long name` the short name `LONGNA~1`.
        val listed = (root / "Longna~9").writeRaw("Root/Longna~9")
        val all = below("Root/") + "Root/Longna~9"
        for (keyed in listOf(hasKeys, false)) {
            val lookups = system(hasKeys = keyed, heeding = setOf(root))
            assertReads(all - "Root/Longna~9", setOf(listed), lookups)
        }
        if (!hasKeys) return println(NO_KEYS)
        val lookups = system(aliases = mapOf("LONGNA~9" to "Long name"), heeding = setOf(root))
        assertReads(all - below("Root/Long name/"), setOf(root / "LONGNA~9"), lookups)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        links.make(root / "toShort", Path("LONGNA~9/F"))
        val linked = system(aliases = mapOf("LONGNA~9" to "Long name"), heeding = setOf(root))
        assertReads(all - below("Root/Long name/"), setOf(root / "Long name"), linked)
    }

    @Test
    fun `a link by a short name of an excluded hard link reads nothing or fails`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!hasKeys) return println(NO_KEYS)
        val file = root / "Long name" / "F"
        if (!(root / "in" / "G").hardLinkedTo(file)) return println("skipped: no hard links here")
        links.make(root / "toPlain", Path("Long name", "PLAIN"))
        val lookups = system(aliases = mapOf("PLAIN" to "F"))
        val files = root.walkTopDownWith(lookups, exclude = setOf(file)).assertSuccess()
            .mapNotNull { it.assertSuccess() as? WalkEntry.File }.map { it.relative }.toSet()
        assertEquals(setOf(Path("in", "G")), files.filter { it in setOf(Path("in", "G"), Path("toPlain")) }.toSet())

        // Now either of the two may be meant.
        if (!(root / "Long name" / "H").hardLinkedTo(file)) return println("skipped: no hard links here")
        val both = system(aliases = mapOf("PLAIN" to "F"))
        val steps = root.walkTopDownWith(both, exclude = setOf(file)).assertSuccess().toList()
        assertEquals(1, steps.count { it is Result.Error })
    }

    @Test
    fun `a hidden folder is left out by any spelling and an unlisted name without one is none`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        links.make(root / "toHidden", Path("Long name", "F"))
        val left = below("Root/") - below("Root/Long name/")
        val lookups = system(hidden = setOf("Long name"))
        for (name in listOf("Long name", "LONG name")) if (hasKeys) assertReads(left, setOf(root / name), lookups)
        assertReads(below("Root/"), setOf(root / "Long name" / "none", root / "none", above / "NONE" / "f"))
    }

    @Test
    fun `without keys a name in another case is taken only for a file that reads the same`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        val left = below("Root/") - "Root/in/Zoë"
        val lookups = system(hasKeys = false)
        assertReads(left, setOf(root / "in" / "ZOË"), lookups)
        // Without a letter in ASCII nothing shows that the folder ignores case.
        val failed = read(lookups, Symlinks.Inside, setOf(root / "in" / "É")).assertError<FileError.Inaccessible>()
        assertEquals(root / "in" / "É", failed.path)
    }

    @Test
    fun `whether case counts is told of each folder by itself`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        val rootHeeds = system(heeding = setOf(root))
        assertReads(below("Root/") - "Root/more/Cafe", setOf(above / "ROOT" / "more" / "cAFE"), rootHeeds)
        assertReads(below("Root/"), setOf(above / "ROOT" / "MORE" / "Cafe"), rootHeeds)

        if (ignoresCaseIn(dir)) return println("skipped: names differing in case are one file here")
        (root / "in" / "cafe").writeRaw("Root/in/cafe")
        val all = below("Root/") + "Root/in/cafe"
        val inHeeds = system(heeding = setOf(root / "in"))
        assertReads(all - "Root/in/cafe", setOf(above / "ROOT" / "IN" / "cafe"), inHeeds)
        assertReads(all - "Root/in/Cafe", setOf(above / "ROOT" / "IN" / "Cafe"), inHeeds)
        assertReads(all, setOf(above / "ROOT" / "IN" / "CAFE"), inHeeds)
    }

    @Test
    fun `a listed name in another case is not taken for a hidden one where its folder heeds case`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (ignoresCaseIn(dir)) return println("skipped: names differing in case are one file here")
        val twin = (root / "in" / "ZOË").writeRaw("Root/in/ZOË")
        for (keyed in listOf(true, false)) {
            val lookups = system(hidden = setOf("ZOË"), hasKeys = keyed, heeding = setOf(root / "in"))
            val failed = read(lookups, Symlinks.Inside, setOf(twin)).assertError<FileError.Inaccessible>()
            assertEquals(twin, failed.path)
        }
    }

    @Test
    fun `a link that spells a hard link of no excluded file in another way is read`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!hasKeys) return println(NO_KEYS)
        val beside = above / "Beside"
        (beside / "Secret").writeRaw("secret")
        val file = (beside / "Café").writeRaw("cafe")
        if (!(beside / "Second").hardLinkedTo(file)) return println("skipped: no hard links here")
        // The accent apart, so more than case differs and only the key, which two listed names have, can tell.
        val apart = "Cafe\u0301"
        links.make(root / "toCafe", Path("..", "Beside", apart))

        val read = read(system(aliases = mapOf(apart to "Café")), Symlinks.Anywhere, setOf(beside / "Secret"))
        assertEquals(Ok(below("Root/") + "cafe"), read)
    }

    @Test
    fun `a link to a listed name is read beside an excluded one that reads alike where files have no key`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val beside = above / "Beside"
        val excluded = (beside / "Ü1").writeRaw("secret")
        (beside / "Ö1").writeRaw("open")
        links.make(root / "toOpen", Path("..", "Beside", "Ö1"))

        val read = read(system(hasKeys = false), Symlinks.Anywhere, setOf(excluded))
        assertEquals(Ok(below("Root/") + "open"), read)
    }

    @Test
    fun `an excluded file that goes while it is resolved fails nothing`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        val kept = (root / "Secret").writeRaw("secret")
        val gone = (root / "Über").writeRaw("gone")

        fun removeOnceSeen(path: Path) {
            if (path.nameOrEmpty() == gone.nameOrEmpty() && gone.exists()) gone.delete().assertSuccess()
        }
        val lookups = HookedFolders(
            after = { call, path -> if (call == HeldCall.StatusOf) removeOnceSeen(path) },
            system = system(),
        )
        val removing = object : WalkLookups by lookups {
            override fun realPath(path: Path) = lookups.realPath(path).also { removeOnceSeen(path) }
        }
        assertEquals(Ok(below("Root/")), read(removing, Symlinks.Inside, setOf(kept, gone)))
        assertEquals(false, gone.exists(), "it went before the walk")
    }

    @Test
    fun `two hard links stay two names in a folder that may not be listed`() {
        if (!canHold) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!hasKeys) return println(NO_KEYS)
        val beside = above / "Beside"
        val one = (beside / "one").writeRaw("x")
        val two = beside / "two"
        if (!two.hardLinkedTo(one)) return println("skipped: no hard links here")
        for (name in listOf("one", "two")) links.make(root / "to $name", Path("..", "Beside", name))

        fun linksWithout(exclude: Set<Path>): List<String> {
            val steps = root.walkTopDownWith(system(setOf(beside)), Symlinks.Anywhere, exclude).assertSuccess()
            return steps.map { it.assertSuccess() }.filter { "${it.relative}".startsWith("to ") }
                .map { "${it.relative} ${(it as? WalkEntry.Skipped)?.why ?: "read"}" }.toList()
        }
        assertEquals(listOf("to one ${WalkSkip.Excluded}", "to two read"), linksWithout(setOf(one)))
        val both = listOf("to one ${WalkSkip.Excluded}", "to two ${WalkSkip.Excluded}")
        assertEquals(both, linksWithout(setOf(one, two)))
    }

    @Test
    fun `links followed inside read nothing excluded by any spelling`() =
        assertReadsWhatIsLeft(1, listOf(Symlinks.Inside), mayListAbove = true)

    @Test
    fun `links followed inside read nothing excluded by any spelling below an unlistable folder`() =
        assertReadsWhatIsLeft(2, listOf(Symlinks.Inside), mayListAbove = false)

    @Test
    fun `links followed anywhere read nothing excluded by any spelling`() =
        assertReadsWhatIsLeft(3, listOf(Symlinks.Anywhere), mayListAbove = true)

    @Test
    fun `links followed anywhere read nothing excluded by any spelling below an unlistable folder`() =
        assertReadsWhatIsLeft(4, listOf(Symlinks.Anywhere), mayListAbove = false)

    @Test
    fun `a walk that follows no link reads nothing excluded by any spelling`() =
        assertReadsWhatIsLeft(5, listOf(Symlinks.AsLinks, Symlinks.NoLinks), mayListAbove = true)

    @Test
    fun `a walk that follows no link reads nothing excluded by any spelling below an unlistable folder`() =
        assertReadsWhatIsLeft(6, listOf(Symlinks.AsLinks, Symlinks.NoLinks), mayListAbove = false)

    /** That walks of a tree whose links, root and excluded paths [seed] spells read each file that is not excluded. */
    private fun assertReadsWhatIsLeft(
        seed: Int,
        modes: List<Symlinks>,
        mayListAbove: Boolean,
    ) {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!hasKeys) return println(NO_KEYS)
        if (!canHold) return println(NO_FOLDER_HELD)
        val random = Random(seed)

        fun respelled(path: String): Path {
            val names = path.split("/").map { name -> SHORT_NAMES[name]?.takeIf { random.nextInt(3) == 0 } ?: name }
            val spelled = names.joinToString("/")
                .map { if (random.nextBoolean()) it.lowercaseChar() else it.uppercaseChar() }
            return Path(spelled.joinToString(""))
        }
        val targets = FILES + FOLDERS
        val linked = List(LINKS) { targets.random(random) }
        for ((val at = index, val target = value) in linked.withIndex()) {
            val way = if (random.nextBoolean()) Path("..") else above
            links.make(root / "l$at", way / respelled(target))
        }
        val unlistable = if (mayListAbove) emptySet() else setOf(above)
        val aliases = SHORT_NAMES.entries.associate { it.value to it.key }
        repeat(WALKS) {
            val excluded = List(random.nextInt(1, 4)) { targets.random(random) }
            val exclude = excluded.map { above / respelled(it) }.toSet()
            val from = above / respelled("Root")
            val symlinks = modes.random(random)
            val reached = if (symlinks == Symlinks.Anywhere) linked + "Root" else listOf("Root")
            val expected = FILES.filter { it.isIn(reached) && !it.isIn(excluded) }.toSet()

            val what = "seed $seed, walk $it: $symlinks of $from without $exclude, unlistable: $unlistable"
            assertEquals(Ok(expected), read(system(unlistable, aliases), symlinks, exclude, from), what)
        }
    }

    private fun String.isIn(places: List<String>): Boolean = places.any { this == it || startsWith("$it/") }

    private companion object {
        const val LINKS = 10
        const val WALKS = 6
        const val NO_KEYS = "skipped: files have no key here"
        val FILES = listOf(
            "Root/in/Cafe", "Root/in/Open", "Root/in/Zoë", "Root/in/é", "Root/more/Cafe", "Root/Long name/F",
            "Beside/in/Cafe", "Beside/in/Open", "Beside/more/Zoë",
        )
        val FOLDERS = listOf("Root/in", "Root/more", "Root/Long name", "Beside", "Beside/in", "Beside/more")

        /** What some file systems make of a name for programs that take none so long, not listed, by that name. */
        val SHORT_NAMES = mapOf("Root" to "ROOTX", "Beside" to "123", "Long name" to "LONGNAME", "more" to "MO~1")
    }
}

class WalkLastLookupHeldTest : WalkLastLookupTest(holds = true)

class WalkLastLookupByPathTest : WalkLastLookupTest(holds = false)
