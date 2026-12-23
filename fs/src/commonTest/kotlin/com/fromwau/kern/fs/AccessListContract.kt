package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test

private const val DEFAULT_LIST_ATTRIBUTE = "system.posix_acl_default"

/** A file made in place of one with an access control list, the lists set and read by the system. */
abstract class AccessListContract {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    /** Sets the attribute [name] of [path], answering whether the file system takes it. */
    protected abstract fun setAttribute(
        path: Path,
        name: String,
        value: ByteArray,
    ): Boolean

    /** The mode a new file gets that follows one of [mode], after [prepare] changed that one or the folder. */
    private fun assertFollowed(
        mode: Int,
        expected: Int,
        prepare: (old: Path) -> Boolean,
    ) {
        val old = (dir / "old").writeRaw("before")
        old.chmod(mode).assertSuccess()
        if (!prepare(old)) return println("skipped: $dir takes no access control list")
        val kept = old.openAppend().assertSuccess()

        (dir / "new").openAppendPrivately().assertSuccess().use { it.giveAccess(checkNotNull(kept.access())) }

        kept.close()
        (dir / "new").assertPermissions(expected)
    }

    @Test
    fun `the group gets no right that only the users named in the list had`() = assertFollowed(
        mode = 0b110_000_000,
        expected = 0b110_000_000,
    ) { old -> setAttribute(old, ACCESS_LIST_ATTRIBUTE, accessListBytes(group = 0, user = 0b100, mask = 0b100)) }

    @Test
    fun `everyone else gets no right that a user named in the list did not have`() = assertFollowed(
        mode = 0b110_100_100,
        expected = 0b110_000_000,
    ) { old ->
        setAttribute(old, ACCESS_LIST_ATTRIBUTE, accessListBytes(0b100, user = 0, mask = 0b100, others = 0b100))
    }

    @Test
    fun `a list both files have from their folder lets the same users in`() = assertFollowed(
        mode = 0b110_100_000,
        expected = 0b110_100_000,
    ) { old ->
        val list = accessListBytes(group = 0, user = 0b100, mask = 0b100)
        setAttribute(dir, DEFAULT_LIST_ATTRIBUTE, list) && setAttribute(old, ACCESS_LIST_ATTRIBUTE, list)
    }

    @Test
    fun `a list the folder got since lets no one in whom the old file kept out`() = assertFollowed(
        mode = 0b110_100_000,
        expected = 0b110_000_000,
    ) { setAttribute(dir, DEFAULT_LIST_ATTRIBUTE, accessListBytes(group = 0b100, user = 0b100, mask = 0b100)) }
}

/** A list as Linux keeps it: the owner may read and write, and the user 65534 is named. */
internal fun accessListBytes(
    group: Int,
    user: Int,
    mask: Int,
    others: Int = 0,
): ByteArray = byteArrayOf(
    2, 0, 0, 0,
    1, 0, 6, 0, -1, -1, -1, -1,
    2, 0, user.toByte(), 0, -2, -1, 0, 0,
    4, 0, group.toByte(), 0, -1, -1, -1, -1,
    16, 0, mask.toByte(), 0, -1, -1, -1, -1,
    32, 0, others.toByte(), 0, -1, -1, -1, -1,
)
