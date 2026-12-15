package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MakeFolderTest {
    private val dir = newTempDir()
    private val links = TestLinks()

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    @Test
    fun `makeFolder answers true for a folder it made and false for one already there`() {
        val folder = dir / "made"

        assertTrue(makeFolder(folder, FOLDER_MODE))
        assertFalse(makeFolder(folder, FOLDER_MODE))
    }

    @Test
    fun `makeFolder answers false for a link to a folder already there`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val link = links.make(dir / "link", dir)

        assertFalse(makeFolder(link, FOLDER_MODE))
    }

    @Test
    fun `makeFolder throws for a file already there`() {
        val file = (dir / "file").writeRaw("x")

        assertFailsWith<Exception> { makeFolder(file, FOLDER_MODE) }
    }

    @Test
    fun `makeFolder throws where the parent is missing`() {
        assertFailsWith<Exception> { makeFolder(dir / "missing" / "made", FOLDER_MODE) }
    }

    @Test
    fun `a level makes a folder once and throws for a file in the way`() {
        (dir / "file").writeRaw("x")
        openLevel(dir).use { level ->
            assertTrue(level.makeFolder(OsString("made"), FOLDER_MODE))
            assertFalse(level.makeFolder(OsString("made"), FOLDER_MODE))
            assertFailsWith<Exception> { level.makeFolder(OsString("file"), FOLDER_MODE) }
        }
    }

    @Test
    fun `a refusal says something has the name only when its cause is AlreadyExists`() {
        val path = dir / "made"

        assertTrue(FolderMade.Refused(OsCallFailure(SystemCause.AlreadyExists, path, "taken")).alreadyExists)
        assertFalse(FolderMade.Refused(OsCallFailure(SystemCause.Denied, path, "denied")).alreadyExists)
    }
}
