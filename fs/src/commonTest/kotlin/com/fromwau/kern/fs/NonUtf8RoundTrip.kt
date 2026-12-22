package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Each of [oddNames] through fs's calls in a folder of its own under [dir]: written, listed, looked up, read, moved,
 * walked, linked to, resolved, read through a [Reader] and deleted, its units the same at every step.
 */
internal fun nonUtf8RoundTrip(dir: Path) {
    if (onlyUtf8NamesHere) return println(ONLY_UTF8_NAMES)
    oddNames().forEachIndexed { index, name ->
        val folder = dir / "n$index"
        folder.createDirectories().assertSuccess()
        val file = folder / name

        file.writeText("hello").assertSuccess()
        val listed = folder.list().assertSuccess()
        assertEquals(listOf(file), listed)
        assertContentEquals(name.encodedBytes(), listed.single().nameOrNull()?.encodedBytes())
        assertEquals(FileType.Regular, file.info().assertSuccess().type)
        assertEquals(Ok("hello"), file.readText())

        val movedName = name + ".moved"
        val moved = folder / movedName
        assertEquals(Ok(Unit), file.moveTo(moved))
        assertEquals(Ok(listOf(moved)), folder.list())

        val walked = folder.walkTopDown()
            .assertSuccess()
            .map { it.assertSuccess() }
            .toList()
        assertTrue(walked.any { it is WalkEntry.File && it.path == moved })
        assertEquals(emptyList(), walked.filter { it is WalkEntry.Skipped && it.why == WalkSkip.Gone })

        val named = folder / "in" / name / name
        named.folderOrDot().createDirectories().assertSuccess()
        named.writeText("deep").assertSuccess()
        for (symlinks in Symlinks.entries) {
            val below = (folder / "in").walkTopDown(symlinks).assertSuccess().map { it.assertSuccess().path }.toList()
            assertEquals(listOf(named.folderOrDot(), named), below, "$symlinks")
        }
        assertEquals(Ok(Unit), (folder / "in").deleteRecursively())

        val link = folder / "link"
        assertEquals(Ok(Unit), link.createSymlink(Path(movedName)))
        assertEquals(Ok(Path(movedName)), link.readSymlink())
        assertEquals(movedName, link.realPath().assertSuccess().nameOrNull())

        val reader = folder.reader().assertSuccess()
        val names = reader.list().assertSuccess()
        assertTrue(movedName in names)
        assertEquals(Ok("hello"), reader.readText(movedName))

        assertEquals(Ok(Unit), folder.deleteRecursively())
        folder.info().assertError<FileError.NotFound>()
    }
}
