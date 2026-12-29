package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toEscapedString
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration

/**
 * Each [Reader] and [Writer] call that takes a name as a String has a twin taking an [OsString]. For a name that is
 * text, the String twin answers as the OsString twin does: each is called in a folder of its own, both set up alike,
 * and their answers, their roots left out, compared.
 */
@OptIn(InternalKernApi::class)
class TextNameTwinsTest {
    private val byText = Sandbox()
    private val byUnits = Sandbox()

    @AfterTest
    fun cleanUp() {
        byText.close()
        byUnits.close()
    }

    private fun twins(
        names: List<String> = NAMES,
        text: Writer.(String) -> Any?,
        units: Writer.(OsString) -> Any?,
    ) {
        for (name in names) {
            val answered = byText.shown(byText.writer.text(name))
            assertEquals(answered, byUnits.shown(byUnits.writer.units(OsString(name))), "for $name")
        }
    }

    @Test
    fun `the reads answer alike`() {
        twins(text = { readText(it) }, units = { readText(it) })
        twins(text = { readBytes(it) }, units = { readBytes(it) })
        twins(text = { readPrefix(it, maxBytes = 1) }, units = { readPrefix(it, maxBytes = 1) })
        twins(text = { openRead(it) }, units = { openRead(it) })
        twins(text = { readSymlink(it) }, units = { readSymlink(it) })
        twins(text = { list(it) }, units = { list(it) })
        twins(text = { info(it) }, units = { info(it) })
        twins(text = { info(it, followLinks = false) }, units = { info(it, followLinks = false) })
        twins(text = { realName(it) }, units = { realName(it) })
    }

    // Several tests, as together the writes can take longer on Windows than Mocha gives one.
    @Test
    fun `the writes of text and bytes answer alike`() {
        twins(text = { writeText(it, "t") }, units = { writeText(it, "t") })
        twins(text = { writeBytes(it, byteArrayOf(1)) }, units = { writeBytes(it, byteArrayOf(1)) })
        twins(
            text = { writeBytesWith(it, byteArrayOf(1), Permissions(OWNER_READ_WRITE)) },
            units = { writeBytesWith(it, byteArrayOf(1), Permissions(OWNER_READ_WRITE)) },
        )
    }

    @Test
    fun `the copies and appends answer alike`() {
        twins(text = { copyFrom(byText.source, it) }, units = { copyFrom(byUnits.source, it) })
        twins(text = { openAppend(it) }, units = { openAppend(it) })
    }

    @Test
    fun `the new folders and their writers answer alike`() {
        twins(text = { createDirectories(it) }, units = { createDirectories(it) })
        twins(text = { writer(it) }, units = { writer(it) })
        twins(text = { privateWriter(it) }, units = { privateWriter(it) })
    }

    @Test
    fun `the locks answer alike`() {
        twins(text = { tryLock(it) }, units = { tryLock(it) })
        twins(text = { withLock(it, Duration.ZERO) { "held" } }, units = { withLock(it, Duration.ZERO) { "held" } })
    }

    @Test
    fun `the removals and moves answer alike`() {
        twins(text = { delete(it) }, units = { delete(it) })
        twins(text = { deleteRecursively(it) }, units = { deleteRecursively(it) })
        twins(text = { move(it, "moved") }, units = { move(it, OsString("moved")) })
        twins(text = { move("a.txt", it) }, units = { move(OsString("a.txt"), it) })
    }

    @Test
    fun `the link switches answer alike`() {
        twins(text = { switchSymlink(it, Path("a.txt")) }, units = { switchSymlink(it, Path("a.txt")) })
    }
}

// A file, a folder holding one, nothing, a name that leaves the root, and an empty name.
private val NAMES = listOf("a.txt", "sub", "sub/b.txt", "missing", "missing/c", "../out", "")

/** A folder holding `a.txt`, `sub/b.txt` and a file outside it to copy from, with a writer at its `root`. */
private class Sandbox : AutoCloseable {
    private val dir = newTempDir()
    val source: Path = (dir / "source.txt").writeRaw("s")
    private val root = dir / "root"
    val writer: Writer = root.writer().assertSuccess()

    init {
        writer.writeText("a.txt", "a").assertSuccess()
        writer.writeText("sub/b.txt", "b").assertSuccess()
    }

    /** [answer] with what differs between two sandboxes taken out: this root, the times a write leaves. */
    fun shown(answer: Any?): String = when (answer) {
        is Result.Success<*> -> "Ok(${shownValue(answer.value)})"
        is Result.Error<*> -> "Err(${answer.error})"
        else -> shownValue(answer)
    }.replace(writer.root.toEscapedString(), "<root>").replace(dir.toEscapedString(), "<dir>")

    private fun shownValue(value: Any?): String = when (value) {
        is ByteArray -> value.decodeToString()
        is Path -> value.toEscapedString()
        is Written -> value.way.toString()
        is FileInfo -> "${value.type} ${value.size}"
        is Writer -> value.use { it.toString() }
        // An open file, append or lock prints no more than its class.
        is AutoCloseable -> value.use { it::class.simpleName.toString() }
        else -> value.toString()
    }

    override fun close() {
        writer.close()
        dir.deleteTree()
    }
}
