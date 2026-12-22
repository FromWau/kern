package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toEscapedString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.io.writeString

/**
 * Links another user left in a folder such as `/tmp`, to have a write land in a file of this user. The owners are made
 * up, so the rule runs on every platform without a second user; the links and the files are real.
 */
class PlantedLinksTest {
    private val dir = newTempDir()
    private val victims = dir / "mine"
    private val links = TestLinks()

    init {
        createDirectoriesRaw(victims)
    }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** Every link is [owner]'s, in a folder of [folderOwner] with [folderMode]; [onRead] runs once one was read. */
    private class MadeUpOwners(
        private val owner: (Path) -> Long = { OTHER },
        private val folderOwner: Long = ROOT,
        private val folderMode: Int = TMP_MODE,
        override val me: Long? = ME,
        private val onRead: (Path) -> Unit = {},
    ) : LinkOwners {
        override fun linkAt(path: Path): OwnedLink? {
            if (!isSymlink(path)) return null
            val folder = EntryOwner(FileType.Directory, FileKey(0, 0), folderOwner, folderMode)
            return OwnedLink(readLinkTarget(path), owner(path), folder).also { onRead(path) }
        }

        override fun ownKeyAt(path: Path): FileKey =
            systemLinkOwners?.ownKeyAt(path) ?: checkNotNull(fileKeyOrNull(path)) { "no key for $path" }
    }

    private fun Path.writeAs(
        owners: LinkOwners,
        mode: WriteMode = WriteMode.Auto,
    ): Result<Written, FileError> = write(mode, owners = owners) { it.writeString("new") }

    @Test
    fun `a write in every mode refuses a planted link and leaves its target as it is`() {
        val victim = (victims / "victim").writeRaw("kept")
        val link = links.make(dir / "app.log", Path("mine/victim"))

        for (mode in listOf(WriteMode.Auto, WriteMode.Atomic, WriteMode.Replace, WriteMode.InPlace)) {
            val refused = link.writeAs(MadeUpOwners(), mode).assertError<FileError.Inaccessible>()
            assertEquals(link, refused.path)
            assertEquals(SystemCause.Denied, refused.cause)
            assertEquals(
                "${link.toEscapedString()}: Permission denied: a link another user left in a shared folder is refused",
                refused.exception?.message,
            )
        }

        assertEquals("kept", victim.readRaw())
        assertEquals(listOf(victim), victims.list().assertSuccess())
        assertEquals(Ok(true), link.isSymlink())
    }

    @Test
    fun `a write through a planted link to nothing makes neither the file nor the folders on the way`() {
        val link = links.make(dir / "app.log", Path("mine/sub/victim"))

        assertEquals(link, link.writeAs(MadeUpOwners()).assertError<FileError.Inaccessible>().path)

        assertEquals(emptyList(), victims.list().assertSuccess())
    }

    @Test
    fun `a planted link removed once it was read is refused all the same`() {
        val victim = (victims / "victim").writeRaw("kept")
        val link = links.make(dir / "app.log", Path("mine/victim"))
        val vanishing = MadeUpOwners(onRead = { deleteLink(it)?.let { failure -> throw failure } })

        val refused = link.writeAs(vanishing).assertError<FileError.Inaccessible>()

        assertEquals(link, refused.path)
        assertEquals("kept", victim.readRaw())
        assertFalse(followedExists(link))
    }

    @Test
    fun `a planted link further down the chain is refused naming the path asked`() {
        val victim = (victims / "victim").writeRaw("kept")
        links.make(dir / "planted", Path("mine/victim"))
        val link = links.make(dir / "app.log", Path("planted"))
        val owners = MadeUpOwners(owner = { if (it.nameOrEmpty() == OsString("planted")) OTHER else ME })

        val refused = link.writeAs(owners).assertError<FileError.Inaccessible>()

        assertEquals(link, refused.path)
        assertEquals("kept", victim.readRaw())
    }

    @Test
    fun `a link of this user or of the owner of the folder is written through`() {
        val target = (victims / "target").writeRaw("old")
        val link = links.make(dir / "app.log", Path("mine/target"))

        for (owner in listOf(ME, ROOT)) {
            target.writeRaw("old")
            link.writeAs(MadeUpOwners(owner = { owner })).assertSuccess()
            assertEquals("new", target.readRaw())
        }
        assertEquals(Ok(true), link.isSymlink())
    }

    @Test
    fun `only a folder both sticky and writable by everyone has its links judged`() {
        fun followed(
            owner: Long,
            folderOwner: Long,
            mode: Int,
            me: Long? = ME,
        ): Boolean = OwnedLink(
            OsString("target"),
            owner,
            EntryOwner(FileType.Directory, FileKey(0, 0), folderOwner, mode),
        ).mayBeFollowedBy(me)

        assertFalse(followed(OTHER, ROOT, TMP_MODE), "another user's in /tmp")
        assertFalse(followed(OTHER, ME, TMP_MODE), "another user's in a shared folder of mine")
        assertFalse(followed(OTHER, OTHER + 1, TMP_MODE, me = ROOT), "another user's, asked by root")
        assertFalse(followed(ME, ROOT, TMP_MODE, me = null), "anyone's, where this user is not known")
        assertEquals(true, followed(ME, ROOT, TMP_MODE), "mine in /tmp")
        assertEquals(true, followed(ROOT, ROOT, TMP_MODE), "root's in /tmp")
        assertEquals(true, followed(OTHER, OTHER, TMP_MODE), "the folder owner's")
        assertEquals(true, followed(OTHER, ROOT, 0b111_111_111), "in a folder without the sticky bit")
        assertEquals(true, followed(OTHER, ROOT, 0b001_111_111_101), "in a sticky folder only the group may write")
        assertEquals(true, followed(OTHER, ME, 0b111_101_101), "in a home folder")
        assertEquals(true, followed(UNMAPPED, UNMAPPED, TMP_MODE), "both ids unknown to a user namespace")
        assertFalse(followed(UNMAPPED, ROOT, TMP_MODE), "an id unknown to a user namespace in /tmp of its root")
    }

    private fun Path.appendAs(
        owners: LinkOwners,
        reopen: Reopen = Reopen.Never,
    ): Result<AppendFile, FileError> = openAppend(reopen, TimeSource.Monotonic, owners = owners)

    private fun Path.lockAs(owners: LinkOwners): Result<FileLock, FileError> =
        acquireLock(Duration.ZERO, osLock = { it.tryOsLock(owners) })

    @Test
    fun `an append refuses a planted link to a file and one to nothing`() {
        val victim = (victims / "victim").writeRaw("kept")
        val file = links.make(dir / "app.log", Path("mine/victim"))
        val nothing = links.make(dir / "new.log", Path("mine/missing"))
        val folder = links.make(dir / "folder", Path("mine"))

        for (link in listOf(file, nothing, folder)) {
            val refused = link.appendAs(MadeUpOwners()).assertError<FileError.Inaccessible>()
            assertEquals(link, refused.path)
            assertEquals(SystemCause.Denied, refused.cause)
        }

        assertEquals("kept", victim.readRaw())
        assertEquals(listOf(victim), victims.list().assertSuccess())
    }

    @Test
    fun `a lock refuses a planted link to a file and one to nothing`() {
        if (lockUnsupportedHere(dir) != null) return println("no lock to take here")
        val victim = (victims / "victim").writeRaw("kept")
        val file = links.make(dir / "app.lock", Path("mine/victim"))
        val nothing = links.make(dir / "new.lock", Path("mine/missing"))
        val folder = links.make(dir / "folder", Path("mine"))

        for (link in listOf(file, nothing)) {
            val refused = link.lockAs(MadeUpOwners()).assertError<FileError.LockFailed>()
            assertEquals(link, refused.path)
            assertEquals(SystemCause.Denied, refused.cause)
        }
        val refused = folder.lockGate(MadeUpOwners()).assertError<FileError.LockFailed>()
        assertEquals(SystemCause.Denied, refused.cause)

        assertEquals(listOf(victim), victims.list().assertSuccess())
    }

    @Test
    fun `an append and a lock go through a link of this user also to a file they make`() {
        val target = (victims / "target").writeRaw("old ")
        val link = links.make(dir / "app.log", Path("mine/target"))
        val dangling = links.make(dir / "new.log", Path("mine/new"))
        val owners = MadeUpOwners(owner = { ME })

        for (path in listOf(link, dangling)) {
            path.appendAs(owners).assertSuccess().use {
                assertEquals(path, it.path)
                it.append("new".encodeToByteArray()).assertSuccess()
                assertEquals(Ok(AppendState.Same), it.state())
            }
            assertEquals(Ok(true), path.isSymlink())
        }
        assertEquals("old new", target.readRaw())
        assertEquals("new", (victims / "new").readRaw())

        if (lockUnsupportedHere(dir) != null) return
        for (name in listOf("target", "made.lock")) {
            val lockLink = links.make(dir / "to-$name", Path("mine/$name"))
            lockLink.lockAs(owners).assertSuccess().use { assertEquals(Ok(Unit), it.check()) }
            assertEquals(true, (victims / name).exists())
        }
    }

    @Test
    fun `an append reopened after a rotation refuses a planted link in the place of the log`() {
        if (heldFilesStayPut) return println("skipped: a log held open is not moved here, as ReopenTest tests")
        val victim = (victims / "victim").writeRaw("kept")
        val log = (dir / "app.log").writeRaw("")
        log.appendAs(MadeUpOwners(), Reopen.WhenMoved()).assertSuccess().use { open ->
            fileCalls.move(log, dir / "app.log.1")
            links.make(log, Path("mine/victim"))

            assertEquals(log, open.append("new".encodeToByteArray()).assertError<FileError.Inaccessible>().path)
            deleteLink(log)?.let { throw it }
            open.append("again".encodeToByteArray()).assertSuccess()
        }

        assertEquals("kept", victim.readRaw())
        assertEquals("again", log.readRaw())
    }

    @Test
    fun `an open for appending or locking follows no link put at its target meanwhile`() {
        if (systemLinkOwners == null) return println("kern leaves following a link to this platform")
        val victim = (victims / "victim").writeRaw("kept")
        val link = links.make(dir / "app.log", Path("mine/victim"))
        val asItWas = WriteTarget(link, followLinks = false)

        val append = openAppendFile(link, asItWas, permissions = null).assertError<FileError.WriteFailed>()
        assertEquals(true, append.exception.isReplacedMeanwhile())
        if (lockUnsupportedHere(dir) == null) {
            val lock = assertIs<OsLock.NotOpened>(tryOsLock(link, asItWas))
            assertEquals(true, lock.failure.isReplacedMeanwhile())
        }
        assertEquals("kept", victim.readRaw())
    }

    /** [owners], but as if there had been no link yet at the first look. */
    private fun noLinkAtFirst(owners: LinkOwners): LinkOwners = object : LinkOwners by owners {
        private var looks = 0

        override fun linkAt(path: Path): OwnedLink? = if (looks++ == 0) null else owners.linkAt(path)
    }

    @Test
    fun `an open that met a link put there meanwhile looks at it again`() {
        val owners = systemLinkOwners ?: return println("kern leaves following a link to this platform")
        val target = (victims / "target").writeRaw("old ")
        val link = links.make(dir / "app.log", Path("mine/target"))

        link.appendAs(noLinkAtFirst(owners)).assertSuccess().use {
            it.append("new".encodeToByteArray()).assertSuccess()
        }
        assertEquals("old new", target.readRaw())
        if (lockUnsupportedHere(dir) == null) link.lockAs(noLinkAtFirst(owners)).assertSuccess().close()
    }

    @Test
    fun `an open that met a planted link put there meanwhile is refused`() {
        if (systemLinkOwners == null) return println("kern leaves following a link to this platform")
        val victim = (victims / "victim").writeRaw("kept")
        val link = links.make(dir / "app.log", Path("mine/victim"))

        assertEquals(
            SystemCause.Denied,
            link.appendAs(noLinkAtFirst(MadeUpOwners())).assertError<FileError.Inaccessible>().cause,
        )
        if (lockUnsupportedHere(dir) == null) {
            val refused = link.lockAs(noLinkAtFirst(MadeUpOwners())).assertError<FileError.LockFailed>()
            assertEquals(SystemCause.Denied, refused.cause)
        }
        assertEquals("kept", victim.readRaw())
    }

    /** [owners], but [switched] runs once, right after the look numbered [atLook] at a link. */
    private fun switchedAfterRead(
        atLook: Int,
        owners: LinkOwners,
        switched: () -> Unit,
    ): LinkOwners = object : LinkOwners by owners {
        private var looks = 0

        override fun linkAt(path: Path): OwnedLink? = owners.linkAt(path).also {
            if (++looks == atLook) switched()
        }
    }

    /** Runs [open] on a link of this user to `old/log`, switched to `new/log` by the look numbered [atLook]. */
    private fun withLinkSwitched(
        atLook: Int = 1,
        hasOldFile: Boolean = true,
        removeOld: (folder: Path) -> Unit = {},
        open: (link: Path, owners: LinkOwners) -> Unit,
    ) {
        val real = systemLinkOwners ?: return println("kern leaves following a link to this platform")
        val old = (dir / "old").also { createDirectoriesRaw(it) }
        val new = (dir / "new").also { createDirectoriesRaw(it) }
        if (hasOldFile) (old / "log").writeRaw("old")
        (new / "log").writeRaw("new ")
        val link = links.make(dir / "app.log", Path("old/log"))
        val owners = switchedAfterRead(atLook, real) {
            deleteLink(link)?.let { throw it }
            links.make(link, Path("new/log"))
            removeOld(old)
        }
        open(link, owners)
        assertEquals("new ", (new / "log").readRaw().take(4))
        old.deleteTree()
        new.deleteTree()
        deleteLink(link)?.let { throw it }
    }

    @Test
    fun `an append and a lock through a link switched meanwhile open where it leads now`() {
        val removals = listOf<(Path) -> Unit>(
            { it.deleteTree() },
            { fileCalls.delete(it / "log", mustExist = true) },
        )
        for (removeOld in removals) {
            withLinkSwitched(removeOld = removeOld) { link, owners ->
                link.appendAs(owners).assertSuccess().use { it.append("line".encodeToByteArray()).assertSuccess() }
                assertEquals("new line", link.readRaw())
                assertFalse(followedExists(dir / "old/log"))
            }
            if (lockUnsupportedHere(dir) != null) continue
            withLinkSwitched(removeOld = removeOld) { link, owners ->
                link.lockAs(owners).assertSuccess().use { assertEquals(Ok(Unit), it.check()) }
                assertFalse(followedExists(dir / "old/log"))
            }
        }
    }

    @Test
    fun `an append and a lock whose folder went with the switch of a link open where it leads now`() {
        val removeOld: (Path) -> Unit = { it.deleteTree() }
        withLinkSwitched(atLook = 2, hasOldFile = false, removeOld) { link, owners ->
            link.appendAs(owners).assertSuccess().close()
        }
        if (lockUnsupportedHere(dir) != null) return
        withLinkSwitched(atLook = 2, hasOldFile = false, removeOld) { link, owners ->
            link.lockAs(owners).assertSuccess().use { assertEquals(Ok(Unit), it.check()) }
        }
    }

    @Test
    fun `an append denied through a link another user replaced meanwhile is refused for the link`() {
        if (systemLinkOwners == null || !chmodHere || effectiveUserId == ROOT) return println("nothing is denied here")
        val link = links.make(dir / "app.log", Path("mine/log"))
        var looks = 0
        // Mine before the open and in the look right before it makes the file.
        val owners = MadeUpOwners(owner = { if (++looks <= 2) ME else OTHER })
        victims.chmod(0b101_000_000).assertSuccess()

        val refused = try {
            link.appendAs(owners).assertError<FileError.Inaccessible>()
        } finally {
            victims.chmod(0b111_000_000).assertSuccess()
        }

        assertEquals(SystemCause.Denied, refused.cause)
        assertEquals(link, refused.path)
    }

    @Test
    fun `an append through a link switched at every look ends in an error`() {
        val owners = systemLinkOwners ?: return println("kern leaves following a link to this platform")
        val link = links.make(dir / "app.log", Path("mine/0"))
        var looks = 0
        val restless = object : LinkOwners by owners {
            override fun linkAt(path: Path): OwnedLink? = owners.linkAt(path)?.let {
                OwnedLink(OsString("mine/${looks++ % 2}"), it.owner, it.folder)
            }
        }
        for (name in listOf("0", "1")) (victims / name).writeRaw("kept")

        val failed = link.appendAs(restless).assertError<FileError.WriteFailed>()

        assertEquals(link, failed.path)
        assertEquals("${link.toEscapedString()}: replaced while it was being opened", failed.exception?.message)
        for (name in listOf("0", "1")) assertEquals("kept", (victims / name).readRaw())
    }

    @Test
    fun `an append never lands in a file where a switched link led before`() {
        // Found there, missing at first, and made by the open itself after the second look at the links.
        for ((val hasOldFile = first, val atLook = second) in listOf(true to 1, false to 1, false to 2)) {
            withLinkSwitched(atLook, hasOldFile) { link, owners ->
                link.appendAs(owners).assertSuccess().use { it.append("line".encodeToByteArray()).assertSuccess() }
                assertEquals("new line", link.readRaw(), "$hasOldFile, $atLook")
            }
        }
    }

    @Test
    fun `a lock through a link to a missing file and one on that file are the same lock`() {
        if (lockUnsupportedHere(dir) != null) return println("no file locks here")
        val file = dir / "run.lock"
        val link = links.make(dir / "link", Path("mine/../run.lock"))

        link.tryLock().assertSuccess().use {
            val _ = file.tryLock().assertError<FileError.LockBusy>()
        }
        file.tryLock().assertSuccess().close()
    }

    @Test
    fun `an append and a lock through a link whose way is too long say so`() {
        if (systemLinkOwners == null) return println("kern leaves following a link to this platform")
        val link = links.make(dir / "app.log", Path("mine/../".repeat(hostPathMaxBytes / 8 - 2) + "target"))

        assertEquals(SystemCause.NameTooLong, link.openAppend().assertError<FileError.WriteFailed>().cause)
        if (lockUnsupportedHere(dir) != null) return
        assertEquals(SystemCause.NameTooLong, link.tryLock().assertError<FileError.LockFailed>().cause)
    }

    @Test
    fun `an append through a link of this user reaches an open file whose name is gone`() =
        withDeletedOpenFile { gone ->
            val link = links.make(dir / "app.log", gone)
            val owners = MadeUpOwners(owner = { ME })

            for (path in listOf(gone, link)) {
                path.appendAs(owners).assertSuccess().use { it.append("+".encodeToByteArray()).assertSuccess() }
            }
            assertEquals("old++", gone.readRaw())
            assertEquals(listOf(link, victims), dir.list().assertSuccess().sortedBy { "$it" })
        }

    @Test
    fun `a writer refuses a planted link as its root and makes nothing behind it`() {
        val link = links.make(dir / "app", Path("mine/data"))
        val withSlash = Path("$link/")

        for (create in listOf(true, false)) {
            for (asked in listOf(link, withSlash)) {
                val refused = asked.newWriter(RootRule.Private, create, owners = MadeUpOwners())
                    .assertError<FileError.Inaccessible>()
                assertEquals(asked, refused.path)
                assertEquals(SystemCause.Denied, refused.cause)
            }
        }
        assertEquals(emptyList(), victims.list().assertSuccess())
    }

    @Test
    fun `a writer takes the folder its links were checked to end at when another is found there by then`() {
        val owners = systemLinkOwners ?: return println("no key of a link itself to tell here")
        val root = (dir / "app").also { createDirectoriesRaw(it) }

        val writer = root.newWriter(
            rootRule = null,
            create = true,
            // As a link another user puts at the root while it is resolved, and takes away again.
            realPathOf = { victims.realPath() },
            owners = owners,
        ).assertSuccess()

        assertEquals(root.realPath(), writer.use { Ok(it.root) })
    }

    @Test
    fun `a leftover found through a planted link is no copy of this user`() {
        links.make(dir / "app.log", Path("mine/victim"))

        val refused = (dir / "app.log").linkedFolder(MadeUpOwners()).assertError<FileError.Inaccessible>()

        assertEquals(dir / "app.log", refused.path)
    }

    /** Runs [block] with the link of `/proc` to a file still open here whose name is gone; not where there is none. */
    private fun withDeletedOpenFile(block: (link: Path) -> Unit) {
        val gone = (dir / "gone.log").realFolderPath()
        gone.openAppend().assertSuccess().use { open ->
            open.append("old".encodeToByteArray()).assertSuccess()
            val descriptors = Path("/proc/self/fd").list().getOrNull()
                ?: return println("no /proc to reach an open file by")
            val descriptor = descriptors.first { it.readSymlink().getOrNull() == gone }
            fileCalls.delete(gone, mustExist = true)
            block(descriptor)
        }
    }

    private fun Path.realFolderPath(): Path = folderOrDot().realPath().assertSuccess() / nameOrEmpty().toString()

    @Test
    fun `a write through a link of this user reaches an open file whose name is gone`() = withDeletedOpenFile { gone ->
        val link = links.make(dir / "app.log", gone)

        link.writeAs(MadeUpOwners(owner = { ME }), WriteMode.InPlace).assertSuccess()

        assertEquals("new", gone.readRaw())
        assertEquals(listOf(link, victims), dir.list().assertSuccess().sortedBy { "$it" })
    }

    @Test
    fun `a write to an open file whose name is gone leaves the file named as its link reads`() =
        withDeletedOpenFile { gone ->
            val other = Path(readLinkTarget(gone)).writeRaw("other")
            val link = links.make(dir / "app.log", gone)

            for (mode in listOf(WriteMode.Auto, WriteMode.InPlace)) {
                link.write(mode) { it.writeString("$mode") }.assertSuccess()
                assertEquals("$mode", gone.readRaw())
                // Nothing can be made in /proc, so there is no room for the backup beside the link itself.
                assertEquals(gone, gone.write(mode) { it.writeString("new") }.assertError<FileError.WriteFailed>().path)
                assertEquals("$mode", gone.readRaw())
            }
            assertEquals("other", other.readRaw())
        }

    @Test
    fun `a link that by now leads elsewhere is not followed after its chain ended outside of proc`() =
        withDeletedOpenFile { gone ->
            // As when another user's link at `missing` was there only while the system was asked to follow it.
            val link = links.make(dir / "app.log", gone)
            val before = object : LinkOwners by MadeUpOwners() {
                override fun linkAt(path: Path): OwnedLink? {
                    val folder = EntryOwner(FileType.Directory, FileKey(0, 0), ROOT, TMP_MODE)
                    return if (path == link) OwnedLink(OsString("missing"), ME, folder) else null
                }
            }

            val target = link.writeTarget(before).assertSuccess()

            assertEquals(dir / "missing", target.path)
            assertFalse(target.followLinks)
        }

    @Test
    fun `a link put at a name while it was resolved does not lend the name its target`() {
        val owners = systemLinkOwners ?: return println("no key of a link itself to tell here")
        val victim = (victims / "victim").writeRaw("kept").realPath().assertSuccess()
        val link = links.make(dir / "app.log", Path("mine/victim"))

        val real = link.realEntryOr(real = victim, owners)

        assertEquals(Ok(real), dir.realPath().map { it / "app.log" })
    }

    @Test
    fun `an in-place write does not follow a link put in the place of its file meanwhile`() {
        if (systemLinkOwners == null) return println("kern leaves following a link to this platform")
        val victim = (victims / "victim").writeRaw("kept")
        val swapping = { from: Path, to: Path, ownerOnly: Boolean ->
            copyFile(from, to, ownerOnly).also {
                fileCalls.delete(from, mustExist = true)
                links.make(from, Path("mine/victim"))
            }
        }
        val mine = (dir / "mine.log").writeRaw("old")
        val theirs = (dir / "theirs.log").writeRaw("old")

        // As a link gone again by the time the write asks whose it was.
        val vanishing = MadeUpOwners(
            owner = { ME },
            onRead = { deleteLink(it)?.let { failure -> throw failure } },
        )
        val vanished = (dir / "vanished.log").writeRaw("old")

        val throughMine = mine.write(WriteMode.InPlace, backUp = swapping) { it.writeString("new") }
        val throughVanished = vanished.write(WriteMode.InPlace, backUp = swapping, owners = vanishing) {
            it.writeString("new")
        }
        val throughTheirs = theirs.write(WriteMode.InPlace, backUp = swapping, owners = MadeUpOwners()) {
            it.writeString("new")
        }

        for (outcome in mapOf(mine to throughMine, vanished to throughVanished)) {
            val path = outcome.key
            val failed = outcome.value.assertError<FileError.WriteFailed>()
            assertEquals(path, failed.path)
            assertEquals(SystemCause.Other, failed.cause)
            assertEquals("${path.toEscapedString()}: replaced while it was being written", failed.exception?.message)
        }
        assertEquals(theirs, throughTheirs.assertError<FileError.Inaccessible>().path)
        assertEquals("kept", victim.readRaw())
    }

    @Test
    fun `a file not put back stays the answer where a planted link is by then`() {
        val link = links.make(dir / "app.log", Path("mine/victim"))
        val notPutBack = FileError.RestoreFailed(link, SystemCause.NoSpace, null, backup = dir / ".app.log.bak")
        val notOpened = FileError.WriteFailed(link, SystemCause.NoSpace, null)

        assertEquals(notPutBack, link.whyNotBegun(notPutBack, MadeUpOwners()))
        assertIs<FileError.Inaccessible>(link.whyNotBegun(notOpened, MadeUpOwners()))
        assertEquals(notOpened, link.whyNotBegun(notOpened, MadeUpOwners(owner = { ME })))
    }

    @Test
    fun `a link of this user in a sticky folder writable by everyone is told as such by the system`() {
        val owners = systemLinkOwners ?: return println("no owners to tell here")
        val shared = (dir / "shared").also { createDirectoriesRaw(it) }
        val _ = shared.chmod(TMP_MODE)
        val target = (dir / "target").writeRaw("old")
        val link = links.make(shared / "app.log", Path("../target"))

        val seen = checkNotNull(owners.linkAt(link))
        assertEquals(OsString("../target"), seen.target)
        assertEquals(owners.me, seen.owner)
        assertEquals(TMP_MODE, seen.folder.mode)
        assertEquals(null, owners.linkAt(target))
        assertEquals(null, owners.linkAt(dir / "missing"))

        link.writeText("new").assertSuccess()
        assertEquals("new", target.readRaw())
    }

    @Test
    fun `a link replaced between the two looks by path is read again`() {
        val first = EntryOwner(FileType.Symlink, FileKey(1, 1), ME, 0)
        val second = EntryOwner(FileType.Symlink, FileKey(1, 2), OTHER, 0)
        val looks = ArrayDeque(listOf(first, second, second, second))
        val folder = EntryOwner(FileType.Directory, FileKey(1, 3), ROOT, TMP_MODE)
        val owners = LinkOwnersByPath({ looks.removeFirst() }, { folder }, { OsString("target") })

        assertEquals(OTHER, checkNotNull(owners.linkAt(dir / "link")).owner)
        assertEquals(emptyList(), looks.toList())
    }

    @Test
    fun `a link replaced at every look by path is a failure`() {
        var inode = 0L
        val folder = EntryOwner(FileType.Directory, FileKey(1, 0), ROOT, TMP_MODE)
        val changing = LinkOwnersByPath(
            own = { EntryOwner(FileType.Symlink, FileKey(1, ++inode), ME, 0) },
            followed = { folder },
            readTarget = { OsString("target") },
        )

        assertFailsWith<OsCallFailure> { changing.linkAt(dir / "link") }
    }

    private companion object {
        const val ROOT = 0L
        const val ME = 1000L
        const val OTHER = 1001L

        /** How Linux names an id a user namespace has no name for. */
        const val UNMAPPED = 65534L
        const val TMP_MODE = 0b001_111_111_111
    }
}
