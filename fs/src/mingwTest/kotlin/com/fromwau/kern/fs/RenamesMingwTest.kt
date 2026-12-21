package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toEscapedString
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.ERROR_ALREADY_EXISTS
import platform.windows.ERROR_SHARING_VIOLATION
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class RenamesMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a folder moved onto a folder that holds entries is refused as not empty`() {
        val from = Path(dir, "from").also(::createDirectoriesRaw)
        val onto = Path(dir, "onto").also(::createDirectoriesRaw)
        Path(onto, "a.txt").writeRaw("a")

        val failure = moveReplacing(from, onto)

        assertEquals("${from.toEscapedString()}: windows error 145", failure?.message)
        assertTrue(Path(onto, "a.txt").exists())
    }

    @Test
    fun `a junction removed for a move that then fails is made again as a junction`() {
        val from = Path(dir, "from").also(::createDirectoriesRaw)
        val onto = makeJunction(Path(dir, "onto"), Path(dir, "folder").also(::createDirectoriesRaw))
        val held = readLink(onto)

        val failure = moveReplacing(from, onto, refusedTwice())

        assertEquals("${from.toEscapedString()}: windows error $SHARING_VIOLATION", failure?.message)
        assertTrue(isJunctionData(reparseDataOf(onto)))
        assertEquals(held, readLink(onto))
    }

    @Test
    fun `a symlink to a folder removed for a move that then fails is made again as one`() {
        createDirectoriesRaw(Path(dir, "folder"))
        val from = Path(dir, "from").also(::createDirectoriesRaw)
        val onto = Path(dir, "onto").symlinkHolding("folder\\")
        val held = readLink(onto)

        val failure = moveReplacing(from, onto, refusedTwice())

        assertEquals("${from.toEscapedString()}: windows error $SHARING_VIOLATION", failure?.message)
        assertFalse(isJunctionData(reparseDataOf(onto)))
        assertTrue(isFolderLink(onto))
        assertEquals(held, readLink(onto))
    }

    @Test
    fun `a link to a folder that cannot be made again is LinkNotPutBack holding the failed move`() {
        val from = Path(dir, "from").also(::createDirectoriesRaw)
        val onto = makeJunction(Path(dir, "onto"), Path(dir, "folder").also(::createDirectoriesRaw))

        val failure = moveReplacing(from, onto, refusedTwice { onto.writeRaw("in the link's place") })

        val notPutBack = assertIs<LinkNotPutBack>(failure)
        assertEquals("${onto.toEscapedString()}: windows error $ALREADY_EXISTS", notPutBack.failure.message)
        val moveFailures = notPutBack.failure.suppressedExceptions.map { it.message }
        assertEquals(listOf("${from.toEscapedString()}: windows error $SHARING_VIOLATION"), moveFailures)
    }

    @Test
    fun `a move onto a link to a folder of another kind is refused as the rename was and leaves the link`() {
        val from = Path(dir, "from").also(::createDirectoriesRaw)
        val onto = Path(dir, "onto").also(::createDirectoriesRaw)
        setReparsePoint(onto, wslSymlinkData())
        check(isFolderLink(onto))

        val failure = moveReplacing(from, onto, refusedTwice())

        assertEquals("${from.toEscapedString()}: windows error $ACCESS_DENIED", failure?.message)
        assertTrue(isFolderLink(onto))
        assertContentEquals(wslSymlinkData(), reparseDataOf(onto))
    }

    /** The REPARSE_DATA_BUFFER of a WSL symlink, a name surrogate that is neither a symlink nor a junction. */
    private fun wslSymlinkData(): ByteArray {
        val tag = LX_SYMLINK_TAG.toInt()
        val target = "folder".encodeToByteArray()
        val header = listOf(tag, tag shr 8, tag shr 16, tag shr 24, 4 + target.size, 0, 0, 0)
        return (header + listOf(2, 0, 0, 0)).map { it.toByte() }.toByteArray() + target
    }

    /** A rename refused as access denied, as onto a link to a folder, then as a sharing violation after [before]. */
    private fun refusedTwice(before: () -> Unit = {}): (Path, Path) -> UInt? {
        var calls = 0
        return { _, _ ->
            if (calls++ == 0) {
                ERROR_ACCESS_DENIED.convert()
            } else {
                before()
                SHARING_VIOLATION
            }
        }
    }

    private companion object {
        val SHARING_VIOLATION: UInt = ERROR_SHARING_VIOLATION.convert()
        val ALREADY_EXISTS: UInt = ERROR_ALREADY_EXISTS.convert()
        val ACCESS_DENIED: UInt = ERROR_ACCESS_DENIED.convert()
        const val LX_SYMLINK_TAG = 0xA000_001Du
    }
}
