package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

// The renames run against stand-ins for Node's rename and the POSIX one, so the order of steps is pinned off Windows.
class NodeRenamesTest {
    private val from = Path("new")
    private val onto = Path("current")
    private val renames = mutableListOf<String>()

    @Test
    fun `a rename Node makes is the only step`() {
        moveReplacing(from, onto, posixRename = { _, _ -> error("not asked") }, rename = renaming())

        assertEquals(listOf("new>current"), renames)
    }

    @Test
    fun `without node ffi the refusal stands`() {
        val refused = assertFailsWith<OsCallFailure> {
            moveReplacing(from, onto, posixRename = null, rename = renaming(refuse = setOf(0)))
        }

        assertEquals(SystemCause.Denied, refused.ioCause)
    }

    @Test
    fun `a refusal other than denied is not tried again`() {
        val busy = OsCallFailure(SystemCause.Busy, from, "rename EBUSY")
        val thrown = assertFailsWith<OsCallFailure> {
            moveReplacing(from, onto, posixRename = { _, _ -> error("not asked") }, rename = { _, _ -> throw busy })
        }

        assertSame(busy, thrown)
    }

    @Test
    fun `a refused rename is made again with POSIX semantics`() {
        val posix = mutableListOf<String>()

        moveReplacing(
            from,
            onto,
            posixRename = { a, b -> 0.also { posix += "$a>$b" } },
            rename = renaming(refuse = setOf(0)),
        )

        assertEquals(listOf("new>current"), posix)
    }

    @Test
    fun `a POSIX rename onto a folder that holds entries answers that`() {
        val failure = assertFailsWith<OsCallFailure> {
            moveReplacing(
                from,
                onto,
                posixRename = { _, _ -> ERROR_DIR_NOT_EMPTY },
                rename = renaming(refuse = setOf(0)),
            )
        }

        assertEquals("new: windows error 145", failure.message)
    }

    @Test
    fun `a refusal onto anything but a link stands`() {
        val refused = assertFailsWith<OsCallFailure> {
            moveReplacing(
                from,
                onto,
                posixRename = { _, _ -> 5 },
                rename = renaming(refuse = setOf(0)),
                isLink = { false },
            )
        }

        assertEquals("new: rename EPERM", refused.message)
        assertEquals(listOf("new>current"), renames)
    }

    @Test
    fun `a link refused twice is moved aside, replaced, and the moved link removed`() {
        moveReplacing(
            from,
            onto,
            posixRename = { _, _ -> 5 },
            rename = renaming(refuse = setOf(0)),
            isLink = { true },
        )

        assertEquals(3, renames.size)
        val aside = renames[1].substringAfter('>')
        assertEquals("current>$aside", renames[1])
        assertTrue(aside.startsWith(".current.") && aside.endsWith(STAGED_LINK_SUFFIX), aside)
        assertEquals("new>current", renames[2])
    }

    @Test
    fun `a link that cannot be moved aside keeps the first refusal`() {
        val refused = assertFailsWith<OsCallFailure> {
            moveReplacing(
                from,
                onto,
                posixRename = { _, _ -> 5 },
                rename = renaming(refuse = setOf(0, 1)),
                isLink = { true },
            )
        }

        assertEquals("new: rename EPERM", refused.message)
        assertEquals(2, renames.size)
    }

    @Test
    fun `a rename that still fails puts the link back and answers why it failed`() {
        val failure = assertFailsWith<OsCallFailure> {
            moveReplacing(
                from,
                onto,
                posixRename = { _, _ -> 5 },
                rename = renaming(refuse = setOf(0, 2)),
                isLink = { true },
            )
        }

        val aside = renames[1].substringAfter('>')
        assertEquals(listOf("new>current", "current>$aside", "new>current", "$aside>current"), renames)
        assertEquals("new: rename EPERM", failure.message)
    }

    @Test
    fun `a link that cannot be put back is LinkNotPutBack holding the failed rename`() {
        val failure = assertFailsWith<LinkNotPutBack> {
            moveReplacing(
                from,
                onto,
                posixRename = { _, _ -> 5 },
                rename = renaming(refuse = setOf(0, 2, 3)),
                isLink = { true },
            )
        }

        val notPutBack = failure.failure
        assertTrue(notPutBack.message.orEmpty().endsWith("rename EPERM"), notPutBack.message)
        assertEquals(1, notPutBack.suppressedExceptions.size)
    }

    /** Logs each rename as `from>to` and refuses those whose turn is in [refuse] as libuv refuses MoveFileExW. */
    private fun renaming(refuse: Set<Int> = emptySet()): (Path, Path) -> Unit = { a, b ->
        val turn = renames.size
        renames += "${a.nameOrEmpty()}>${b.nameOrEmpty()}"
        if (turn in refuse) throw OsCallFailure(SystemCause.Denied, a, "rename EPERM")
    }
}
