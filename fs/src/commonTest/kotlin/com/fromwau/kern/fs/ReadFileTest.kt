package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlinx.io.Buffer
import kotlinx.io.IOException

class ReadFileTest {
    private val dir = newTempDir()
    private val file = dir / "notes.txt"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    private fun ReadFile.readString(bytes: Int): String {
        val into = ByteArray(bytes)
        val count = read(into).assertSuccess()
        return into.decodeToString(0, count)
    }

    @Test
    fun `lines leave out LF and CRLF and the last line needs neither`() {
        file.writeRaw("one\r\ntwo\nlone\rcr\n\nlast")

        val lines = file.openRead().assertSuccess().use { it.lines().toList() }

        assertEquals(listOf(Ok("one"), Ok("two"), Ok("lone\rcr"), Ok(""), Ok("last")), lines)
    }

    @Test
    fun `read and lines draw on one buffer so nothing is lost between them`() {
        file.writeRaw("header\nbody bytes\nnext\nrest")

        file.openRead().assertSuccess().use { opened ->
            assertEquals(Ok("header"), opened.lines().first())
            assertEquals("body", opened.readString(4))
            assertEquals(listOf(Ok(" bytes"), Ok("next")), opened.lines().take(2).toList())
            assertEquals("rest", opened.readString(64))
            assertEquals(Ok(0), opened.read(ByteArray(8)))
            assertEquals(emptyList(), opened.lines().toList())
        }
    }

    @Test
    fun `read answers 0 at the end of an empty file`() {
        file.writeRaw("")

        file.openRead().assertSuccess().use { opened ->
            assertEquals(Ok(0), opened.read(ByteArray(8)))
        }
    }

    @Test
    fun `a line past maxLineBytes is TooLarge naming the file and the last item`() {
        file.writeRaw("ok\ntoo long\nafter\n")

        val lines = file.openRead().assertSuccess().use { it.lines(maxLineBytes = 5).toList() }

        assertEquals(listOf(Ok("ok"), Err(FileError.TooLarge(file, limitBytes = 5, atLeastBytes = 8))), lines)
    }

    @Test
    fun `a file larger than one chunk reads whole`() {
        val line = "x".repeat(100_000)
        file.writeRaw("$line\n$line")

        val lines = file.openRead().assertSuccess().use { it.lines().toList() }

        assertEquals(listOf(Ok(line), Ok(line)), lines)
    }

    @Test
    fun `every call after close is Closed and a second close does nothing`() {
        file.writeRaw("a\nb\n")
        val opened = file.openRead().assertSuccess()
        val lines = opened.lines().iterator()
        assertEquals(Ok("a"), lines.next())

        opened.close()
        opened.close()

        assertEquals(Err(FileError.Closed(file)), opened.read(ByteArray(4)))
        assertEquals(listOf(Err(FileError.Closed(file))), opened.lines().toList())
        assertEquals(Err(FileError.Closed(file)), lines.next())
        assertEquals(false, lines.hasNext())
    }

    @Test
    fun `records leave out the separator and the last record needs none`() {
        file.writeRaw("a\u0000\u0000b c\u0000last")

        val records = file.openRead().assertSuccess().use { it.records(separator = 0).toList() }

        assertEquals(listOf(Ok(OsString("a")), Ok(OsString("")), Ok(OsString("b c")), Ok(OsString("last"))), records)
    }

    @Test
    fun `an empty file has no record and a lone separator is one empty record`() {
        file.writeRaw("")
        assertEquals(emptyList(), file.openRead().assertSuccess().use { it.records(separator = 0).toList() })

        file.writeRaw("\u0000")
        val records = file.openRead().assertSuccess().use { it.records(separator = 0).toList() }
        assertEquals(listOf(Ok(OsString(""))), records)
    }

    @Test
    fun `a record that is not UTF-8 comes with its exact bytes`() {
        val name = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A, 0x0D)
        file.writeBytes(name + byteArrayOf(0) + "next".encodeToByteArray()).assertSuccess()

        val records = file.openRead().assertSuccess().use { opened ->
            opened.records(separator = 0).map { it.assertSuccess().encodedBytes().toList() }.toList()
        }

        assertEquals(listOf(name.toList(), "next".encodeToByteArray().toList()), records)
    }

    @Test
    fun `a record past maxRecordBytes is TooLarge naming the file and the last item`() {
        file.writeRaw("ok\u0000too long\u0000after\u0000")

        val records = file.openRead().assertSuccess().use { it.records(separator = 0, maxRecordBytes = 5).toList() }

        assertEquals(
            listOf(Ok(OsString("ok")), Err(FileError.TooLarge(file, limitBytes = 5, atLeastBytes = 8))),
            records,
        )
    }

    @Test
    fun `records lines and read draw on one buffer`() {
        file.writeRaw("header\nname\u0000more\u0000rest")

        file.openRead().assertSuccess().use { opened ->
            assertEquals(Ok("header"), opened.lines().first())
            assertEquals(Ok(OsString("name")), opened.records(separator = 0).first())
            assertEquals("more", opened.readString(4))
            assertEquals(listOf(Ok(OsString("")), Ok(OsString("rest"))), opened.records(separator = 0).toList())
        }
    }

    @Test
    fun `records after close are Closed and a read failure is Inaccessible`() {
        file.writeRaw("a\u0000b")
        val opened = file.openRead().assertSuccess()
        opened.close()

        assertEquals(listOf(Err(FileError.Closed(file))), opened.records(separator = 0).toList())
        assertEquals(
            listOf(Err(FileError.Inaccessible(file, SystemCause.Other, null))),
            SourceReadFile(file, FailingSource()).records(separator = 0).toList(),
        )
    }

    private fun keptRecords(contents: ByteArray): List<List<Byte>> {
        file.writeBytes(contents).assertSuccess()
        return file.openRead().assertSuccess().use { opened ->
            opened.recordsWithSeparator(separator = 0).map { it.assertSuccess().encodedBytes().toList() }.toList()
        }
    }

    private fun bytesOf(vararg records: String) = records.map { it.encodeToByteArray().toList() }

    @Test
    fun `records with their separator end with it and a last record without one comes without one`() {
        assertEquals(bytesOf("a\u0000", "b"), keptRecords("a\u0000b".encodeToByteArray()))
        assertEquals(bytesOf("a\u0000", "b\u0000"), keptRecords("a\u0000b\u0000".encodeToByteArray()))
    }

    @Test
    fun `with their separator an empty file has no record and two separators are two records`() {
        assertEquals(emptyList(), keptRecords(ByteArray(0)))
        assertEquals(bytesOf("\u0000", "\u0000"), keptRecords(ByteArray(2)))
    }

    @Test
    fun `a record with its separator that is not UTF-8 comes with its exact bytes`() {
        val name = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A, 0x0D, 0)

        assertEquals(listOf(name.toList(), bytesOf("next").single()), keptRecords(name + "next".encodeToByteArray()))
    }

    @Test
    fun `a record with its separator past maxRecordBytes not counting the separator is TooLarge and the last item`() {
        file.writeRaw("abcde\u0000too long\u0000after\u0000")

        val records = file.openRead().assertSuccess().use { opened ->
            opened.recordsWithSeparator(separator = 0, maxRecordBytes = 5).toList()
        }

        assertEquals(
            listOf(Ok(OsString("abcde\u0000")), Err(FileError.TooLarge(file, limitBytes = 5, atLeastBytes = 8))),
            records,
        )
    }

    @Test
    fun `records with their separator after close are Closed and a read failure is Inaccessible`() {
        file.writeRaw("a\u0000b")
        val opened = file.openRead().assertSuccess()
        opened.close()

        assertEquals(listOf(Err(FileError.Closed(file))), opened.recordsWithSeparator(separator = 0).toList())
        assertEquals(
            listOf(Err(FileError.Inaccessible(file, SystemCause.Other, null))),
            SourceReadFile(file, FailingSource()).recordsWithSeparator(separator = 0).toList(),
        )
    }

    @Test
    fun `the handle names the path it was opened at`() {
        file.writeRaw("x")

        assertEquals(file, file.openRead().assertSuccess().use { it.path })
    }

    @Test
    fun `opening a missing file or a folder answers what readBytes answers`() {
        val missing = dir / "missing.txt"

        assertEquals(Err(FileError.NotFound(missing)), missing.openRead())
        assertEquals(missing.readBytes().assertError<FileError>(), missing.openRead().assertError<FileError>())
        assertEquals(Err(FileError.NotRegularFile(dir, FileType.Directory)), dir.openRead())
    }

    @Test
    fun `accept is asked about the opened file and false is Refused with nothing read`() {
        file.writeRaw("secret")
        var asked: FileInfo? = null

        val refused = file.openRead(accept = {
            asked = it
            false
        })

        assertEquals(RefusedBecause.Accept, refused.assertError<FileError.Refused>().why)
        assertEquals(6, asked?.size)
        assertEquals(Ok("secret"), file.openRead(accept = { true }).assertSuccess().use { it.lines().first() })
    }

    @Test
    fun `a failure mid-read is Inaccessible naming the file and ends the lines`() {
        val failing = SourceReadFile(file, FailingSource())

        assertEquals(Err(FileError.Inaccessible(file, SystemCause.Other, null)), failing.read(ByteArray(4)))
        assertEquals(listOf(Err(FileError.Inaccessible(file, SystemCause.Other, null))), failing.lines().toList())
    }

    @Test
    fun `a writer opens a file inside and the handle names it below the root`() {
        val writer = dir.writer().assertSuccess()
        writer.writeText("sub/f.txt", "one\ntwo").assertSuccess()

        writer.openRead("sub/f.txt").assertSuccess().use { opened ->
            assertEquals(writer.root / "sub" / "f.txt", opened.path)
            assertEquals(listOf(Ok("one"), Ok("two")), opened.lines().toList())
        }
        writer.close()
    }

    @Test
    fun `a reader opens a file as its writer does`() {
        file.writeRaw("a\nb")
        val reader = dir.reader().assertSuccess()

        val lines = reader.openRead("notes.txt").assertSuccess().use { it.lines().toList() }

        assertEquals(listOf(Ok("a"), Ok("b")), lines)
        assertEquals(Err(FileError.NotFound(reader.root / "gone")), reader.openRead("gone"))
        reader.close()
    }

    @Test
    fun `readPrefix with accept refuses as readBytes does and reads nothing`() {
        file.writeRaw("abcdef")

        assertEquals(RefusedBecause.Accept, file.readPrefix(3, accept = { false }).assertError<FileError.Refused>().why)
        assertContentEquals("abc".encodeToByteArray(), file.readPrefix(3, accept = { true }).assertSuccess())
    }

    @Test
    fun `readPrefix reads past one chunk of a large file`() {
        file.writeRaw("y".repeat(200_000))

        assertEquals(150_000, file.readPrefix(150_000).assertSuccess().size)
    }

    @Test
    fun `a source that hands over more than one segment at once loses none of it`() {
        val content = ByteArray(40_000) { (it % 251).toByte() }
        val whole = SourceReadFile(file, WholeSource(content))

        val read = mutableListOf<Byte>()
        val into = ByteArray(64 * 1024)
        while (true) {
            val count = whole.read(into).assertSuccess()
            if (count == 0) break
            read += into.take(count)
        }

        assertContentEquals(content, read.toByteArray())
    }

    /** A source that hands over as much of [content] as it is asked for in one read, many segments of a buffer. */
    private class WholeSource(private val content: ByteArray) : FileSource {
        private var at = 0

        override fun readAtMostTo(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            if (at == content.size) return -1
            val end = minOf(content.size.toLong(), at + byteCount).toInt()
            sink.write(content, at, end)
            return (end - at).toLong().also { at = end }
        }

        override fun info(): FileInfo = throw IOException("not asked")

        override fun close() = Unit
    }

    /** A source that fails each read as a disk that went away would. */
    private class FailingSource : FileSource {
        override fun readAtMostTo(
            sink: Buffer,
            byteCount: Long,
        ): Long = throw IOException("gone")

        override fun info(): FileInfo = throw IOException("gone")

        override fun close() = Unit
    }
}
