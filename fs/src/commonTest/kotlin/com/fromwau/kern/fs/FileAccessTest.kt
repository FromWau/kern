package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Files made in place of another one, and who may reach them. */
class FileAccessTest {
    private val dir = newTempDir()
    private val file = dir / "app.log"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    /** Opens the name with [openAppendPrivately], by its path and below a shared writer. */
    private fun eachWay(test: (open: (String) -> Result<AppendFile, FileError>) -> Unit) {
        test { (dir / it).openAppendPrivately() }
        dir.writer().assertSuccess().use { writer -> test(writer::openAppendPrivately) }
    }

    @Test
    fun `openAppendPrivately makes a file 600 and leaves one already there its mode`() = eachWay { open ->
        val old = (dir / "old").writeRaw("before ")
        val mode = old.permissions().assertSuccess()

        for (name in listOf("old", "new")) {
            open(name).assertSuccess().use { it.append("line".encodeToByteArray()).assertSuccess() }
        }

        assertEquals(mode, old.permissions().assertSuccess())
        assertEquals("before line", old.readRaw())
        (dir / "new").assertPermissions(OWNER_READ_WRITE)
        (dir / "new").delete().assertSuccess()
    }

    @Test
    fun `below a writer openAppendPrivately puts a new file of 600 for a link`() {
        val victim = (dir / "victim").writeRaw("kept")
        // WASI makes no link to an absolute target.
        file.createSymlink(Path("victim")).assertSuccess()

        dir.writer().assertSuccess().use { it.openAppendPrivately("app.log").assertSuccess().close() }

        file.assertPermissions(OWNER_READ_WRITE)
        assertEquals("kept", victim.readRaw())
    }

    @Test
    fun `a new file is given the access of one that is moved or deleted by now`() = eachWay { open ->
        for (isDeleted in listOf(false, true)) {
            val old = (dir / "old").writeRaw("before")
            val kept = old.openAppend().assertSuccess()
            if (chmodHere) old.chmod(0b110_100_000).assertSuccess()
            val gone = if (isDeleted) old.delete() else old.moveTo(dir / "taken")
            if (heldFilesStayPut) gone.assertHeldFileRefused() else gone.assertSuccess()

            val access = kept.access()
            assertEquals(readsAccess, access != null)
            open("new").assertSuccess().use { made ->
                if (access != null) made.giveAccess(access)
                (dir / "new").assertPermissions(if (readsAccess) 0b110_100_000 else OWNER_READ_WRITE)
            }

            kept.close()
            assertEquals(null, kept.access())
            (dir / "new").delete().assertSuccess()
        }
    }

    @Test
    fun `access goes to the open file and not through a link put at its path`() = eachWay { open ->
        val victim = (dir / "victim").writeRaw("theirs")
        if (chmodHere) victim.chmod(OWNER_READ_WRITE).assertSuccess()
        val made = open("new").assertSuccess()
        val moved = (dir / "new").moveTo(dir / "moved")
        if (heldFilesStayPut) {
            moved.assertHeldFileRefused()
        } else {
            moved.assertSuccess()
            // WASI makes no link to an absolute target.
            (dir / "new").createSymlink(Path("victim")).assertSuccess()
        }

        made.giveAccess(FileAccess(Permissions(0b110_100_100), made.access()?.group))

        victim.assertPermissions(OWNER_READ_WRITE)
        if (!heldFilesStayPut) (dir / "moved").assertPermissions(if (readsAccess) 0b110_100_100 else OWNER_READ_WRITE)
        made.close()
        (dir / "new").delete().assertSuccess()
    }

    /** A file of group 1 with the access control list [list], which can be given only the group [mayHave]. */
    private class Fake(
        private val mayHave: Int?,
        private val list: AccessList? = null,
    ) : AccessedFile {
        var group = 1
        var bits = OWNER_READ_WRITE

        override fun readAccess() = FileAccess(Permissions(bits), group, list)

        override fun changeGroup(group: Int): Boolean = (group == mayHave).also { if (it) this.group = group }

        override fun changePermissions(bits: Int) {
            this.bits = bits
        }
    }

    @Test
    fun `without the group of the old file no one gets a right that group or everyone else did not have`() {
        val narrowed = mapOf(
            0b110_100_000 to 0b110_000_000,
            0b110_110_100 to 0b110_100_100,
            0b110_000_100 to 0b110_000_000,
            0b110_100_100 to 0b110_100_100,
        )
        for ((val old = key, val expected = value) in narrowed) {
            for (group in listOf(null, 2)) {
                val refused = Fake(mayHave = null).apply { takeAccess(FileAccess(Permissions(old), group)) }
                assertEquals(Permissions(expected), Permissions(refused.bits), "${Permissions(old)} of $group")
            }
            for (group in listOf(1, 2)) {
                val taken = Fake(mayHave = 2).apply { takeAccess(FileAccess(Permissions(old), group)) }
                assertEquals(Permissions(old) to group, Permissions(taken.bits) to taken.group)
            }
        }
    }

    @Test
    fun `a list that cannot be read or made out lets only the owner in`() {
        val bytes = accessListBytes(group = 0b100, user = 0b100, mask = 0b100)
        for (unknown in listOf(byteArrayOf(), bytes.copyOf(bytes.size - 1), bytes.copyOf().also { it[0] = 3 })) {
            val access = FileAccess(Permissions(0b110_100_100), group = 1, accessListOf(unknown))
            val taken = Fake(mayHave = null).apply { takeAccess(access) }

            assertEquals(Permissions(OWNER_READ_WRITE), Permissions(taken.bits))
        }
    }

    @Test
    fun `a user the old list kept out does not get in through a group named in the list of the folder`() {
        val staff = AccessList.Named(isGroup = true, id = 7)
        val bob = AccessList.Named(isGroup = false, id = 8)
        val old = AccessList(group = 0, named = mapOf(staff to 0b100, bob to 0))
        val taken = Fake(mayHave = null, AccessList(group = 0, named = mapOf(staff to 0b100)))

        taken.takeAccess(FileAccess(Permissions(0b110_100_000), group = 1, old))

        assertEquals(Permissions(OWNER_READ_WRITE), Permissions(taken.bits))
    }

    @Test
    fun `a list gives its own group what the mask lets it`() {
        val access = FileAccess(
            Permissions(0b110_100_000),
            group = 1,
            accessListOf(accessListBytes(group = 0b110, user = 0b111, mask = 0b100)),
        )
        val taken = Fake(mayHave = null).apply { takeAccess(access) }

        assertEquals(Permissions(0b110_100_000), Permissions(taken.bits))
    }

    @Test
    fun `setuid setgid and sticky are left out and the owner may always write`() {
        val taken = Fake(mayHave = null).apply { takeAccess(FileAccess(Permissions(0b111_100_100_000), 1)) }

        assertEquals(Permissions(0b110_100_000), Permissions(taken.bits))
    }
}
