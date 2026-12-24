package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cutToPrint
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.path.toEscapedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.io.IOException

class FileErrorTest {
    private val path = Path("/a/b.toml")
    private val elsewhere = Path("/a/.b.toml.tmp")
    private val one = IOException("one")
    private val another = IOException("another")

    @Test
    fun `Inaccessible compares its path and cause and not its exception`() {
        assertEqualIgnoringException(
            FileError.Inaccessible(path, SystemCause.Denied, one),
            FileError.Inaccessible(path, SystemCause.Denied, another),
        )
        assertNotEquals(
            FileError.Inaccessible(path, SystemCause.Denied, one),
            FileError.Inaccessible(path, SystemCause.Other, one),
        )
    }

    @Test
    fun `WriteFailed compares its path and cause and not its exception`() {
        assertEqualIgnoringException(
            FileError.WriteFailed(path, SystemCause.Denied, one),
            FileError.WriteFailed(path, SystemCause.Denied, null),
        )
        assertNotEquals(
            FileError.WriteFailed(path, SystemCause.Denied, one),
            FileError.WriteFailed(path, SystemCause.NoSpace, one),
        )
        assertEqualIgnoringException(
            FileError.WriteFailed(path, SystemCause.Denied, one, at = FailedAt.Temp(elsewhere)),
            FileError.WriteFailed(path, SystemCause.Denied, another, at = FailedAt.Temp(elsewhere)),
        )
        assertNotEquals(
            FileError.WriteFailed(path, SystemCause.Denied, one),
            FileError.WriteFailed(path, SystemCause.Denied, one, at = FailedAt.Temp(elsewhere)),
        )
        assertNotEquals(
            FileError.WriteFailed(path, SystemCause.Denied, one, at = FailedAt.Temp(elsewhere)),
            FileError.WriteFailed(path, SystemCause.Denied, one, at = FailedAt.Backup(elsewhere)),
        )
    }

    @Test
    fun `LockFailed compares its path and cause and not its exception`() {
        assertEqualIgnoringException(
            FileError.LockFailed(path, SystemCause.Denied, one),
            FileError.LockFailed(path, SystemCause.Denied, another),
        )
        assertNotEquals(
            FileError.LockFailed(path, SystemCause.Denied, one),
            FileError.LockFailed(path, SystemCause.Other, one),
        )
    }

    @Test
    fun `RestoreFailed compares its backup too and not its exception`() {
        val backup = Path("/a/.b.toml.bak")
        assertEqualIgnoringException(
            FileError.RestoreFailed(path, SystemCause.Denied, one, backup),
            FileError.RestoreFailed(path, SystemCause.Denied, another, backup),
        )
        assertNotEquals(
            FileError.RestoreFailed(path, SystemCause.Denied, one, backup),
            FileError.RestoreFailed(path, SystemCause.Other, one, backup),
        )
        assertNotEquals(
            FileError.RestoreFailed(path, SystemCause.Denied, one, backup),
            FileError.RestoreFailed(path, SystemCause.Denied, one, backup = null),
        )
        assertNotEquals(
            FileError.RestoreFailed(path, SystemCause.Denied, one, backup),
            FileError.RestoreFailed(path, SystemCause.Denied, one, backup, at = FailedAt.Temp(elsewhere)),
        )
    }

    @Test
    fun `an error still shows its exception when printed`() {
        assertEquals(
            "WriteFailed(path=${path.toEscapedString()}, cause=Denied, exception=$one, at=null)",
            FileError.WriteFailed(path, SystemCause.Denied, one).toString(),
        )
    }

    @Test
    fun `an InvalidName prints a NUL in its path as backslash zero and keeps the path itself`() {
        val nul = Path("/a/b${Char(0)}c.toml")
        val error = FileError.InvalidName(nul, NameProblem.Nul)

        assertEquals("InvalidName(path=/a/b\\0c.toml, reason=Nul)", error.toString())
        assertEquals("/a/b${Char(0)}c.toml", error.path.toString())
    }

    @Test
    fun `a Refused prints its path and why and the permissions it saw`() {
        val mode = Permissions(0b111_111_111)
        val info = FileInfo(FileType.Directory, 60, Instant.fromEpochSeconds(0), null, mode, true, 1)

        assertEquals(
            "Refused(${path.toEscapedString()}: OthersMayWrite, rwxrwxrwx)",
            FileError.Refused(path, info, RefusedBecause.OthersMayWrite, path).toString(),
        )
    }

    @Test
    fun `a Refused with no permissions to show prints its path and why`() {
        val info = FileInfo(FileType.Regular, 1, Instant.fromEpochSeconds(0), null, null, false, 1)

        assertEquals(
            "Refused(${path.toEscapedString()}: OtherOwner)",
            FileError.Refused(path, info, RefusedBecause.OtherOwner, path).toString(),
        )
    }

    @Test
    fun `a Refused for a place other than the path asked prints both`() {
        val mode = Permissions(0b111_111_101)
        val info = FileInfo(FileType.Directory, 60, Instant.fromEpochSeconds(0), null, mode, true, 1)
        val asked = path / "app.toml"

        assertEquals(
            "Refused(${path.toEscapedString()} for ${asked.toEscapedString()}: OthersMayWrite, rwxrwxr-x)",
            FileError.Refused(path, info, RefusedBecause.OthersMayWrite, asked).toString(),
        )
    }

    @Test
    fun `a BadName prints a name over 64 characters cut with its length in bytes and keeps the name itself`() {
        val long = "a".repeat(300)
        val problem = RelativePathProblem.BadName(0, OsString(long), NameProblem.TooLong)

        assertEquals("BadName(index=0, name=${"a".repeat(64)}... (300 bytes), problem=TooLong)", problem.toString())
        assertEquals(OsString(long), problem.name)
    }

    @Test
    fun `a BadName prints a name whose escaped form is 64 characters whole with its backslash doubled`() {
        val name = "a".repeat(62) + "\\"

        assertEquals(
            "BadName(index=1, name=${"a".repeat(62)}\\\\, problem=Separator)",
            RelativePathProblem.BadName(1, OsString(name), NameProblem.Separator).toString(),
        )
    }

    @Test
    fun `an InvalidRelativePath prints an entry whole and cuts only each name over 64 characters`() {
        val long = "é".repeat(150)
        val folder = Path("/a")
        val error = FileError.InvalidRelativePath(folder, OsString(long), assertNotNull(long.relativePathProblem()))

        val cut = "${"é".repeat(64)}... (300 bytes)"
        assertEquals(
            "InvalidRelativePath(folder=$folder, entry=$cut, problem=BadName(index=0, name=$cut, problem=TooLong))",
            error.toString(),
        )
        assertEquals(OsString(long), error.entry)
    }

    @Test
    fun `two InvalidRelativePath entries that differ past 64 characters print apart`() {
        val deep = "x/".repeat(40)
        val folder = Path("/a")
        fun printed(entry: String) =
            FileError.InvalidRelativePath(folder, OsString(entry), assertNotNull(entry.relativePathProblem())).toString()

        val one = printed("$deep../a")
        val other = printed("$deep../b")

        assertNotEquals(one, other)
        assertTrue("entry=${deep}../a," in one)
    }

    @Test
    fun `a path printed for Windows cuts each name between slashes and backslashes`() {
        val long = "a".repeat(100)
        val cut = "${"a".repeat(64)}... (100 bytes)"
        val separator = hostFlavour.separator

        val printed = Path("C:\\$long/$long\\b.txt", Flavour.Windows).namesCutToPrint()

        assertEquals("C:\\$cut$separator$cut${separator}b.txt", printed)
    }

    @Test
    fun `a path printed for Windows escapes what is not text in its root and keeps its separators`() {
        // Built from its code: Kotlin/JS writes a literal lone surrogate into its output as `?`.
        val share = "${Char(0xD800)}x"

        val printed = Path("\\\\server\\$share\\a", Flavour.Windows).namesCutToPrint()

        assertEquals("\\\\server\\${OsString(share).cutToPrint()}\\a", printed)
    }

    @Test
    fun `a path printed for a POSIX host keeps a backslash inside the name it belongs to`() {
        val long = "a".repeat(100)

        val cut = "${"a".repeat(64)}... (201 bytes)"
        assertEquals("/x${hostFlavour.separator}$cut", Path("/x/$long\\$long", Flavour.Posix).namesCutToPrint())
    }

    @Test
    fun `a NameTooLong prints each name over 64 characters in its path cut with its length in bytes`() {
        val long = "a".repeat(230)
        val error = FileError.NameTooLong(Path("/a", long, "b.txt"), LongName.Path, 230)

        val cut = "${"a".repeat(64)}... (230 bytes)"
        assertEquals("NameTooLong(path=${Path("/a", cut, "b.txt")}, name=Path, bytes=230)", error.toString())
        assertEquals(OsString(long), error.path.parentOrNull()?.nameOrNull())
    }

    @Test
    fun `a failed OS call prints as its path and words alone`() {
        val failure = OsCallFailure(SystemCause.Denied, path, "Permission denied")

        assertEquals("$path: Permission denied", failure.toString())
    }

    @Test
    fun `a failed OS call names its path escaped`() {
        // A Windows host holds no such name, so there is nothing to print.
        val odd = Path(OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())) ?: return)

        assertEquals("caf\\xE9: Permission denied", OsCallFailure(SystemCause.Denied, odd, "Permission denied").message)
    }

    @Test
    fun `an error prints the path of its failed OS call once`() {
        val odd = Path(OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())) ?: return)
        val failure = OsCallFailure(SystemCause.Denied, odd, "Permission denied")

        assertEquals(
            "Inaccessible(path=caf\\xE9, cause=Denied, exception=Permission denied)",
            FileError.Inaccessible(odd, SystemCause.Denied, failure).toString(),
        )
        assertEquals(
            "WriteFailed(path=$path, cause=Denied, exception=Permission denied, at=Temp(path=caf\\xE9))",
            FileError.WriteFailed(path, SystemCause.Denied, failure, FailedAt.Temp(odd)).toString(),
        )
    }

    @Test
    fun `an error prints the path of a failed OS call it does not name otherwise`() {
        val failure = OsCallFailure(SystemCause.Denied, elsewhere, "Permission denied")

        assertEquals(
            "WriteFailed(path=$path, cause=Denied, exception=$elsewhere: Permission denied, at=null)",
            FileError.WriteFailed(path, SystemCause.Denied, failure).toString(),
        )
    }

    @Test
    fun `a whole-file read fails as a lookup or as NotRegularFile TooLarge or Refused`() {
        val info = FileInfo(FileType.Regular, 1, Instant.fromEpochSeconds(0), null, null, false, 1)
        val errors = listOf(
            FileError.NotRegularFile(path, FileType.Directory),
            FileError.TooLarge(path, limitBytes = 1, atLeastBytes = 2),
            FileError.Refused(path, info, RefusedBecause.OtherOwner, path),
        )

        assertEquals(LOOKUPS + listOf("NotRegularFile", "TooLarge", "Refused"), (lookups + errors).map { it.case() })
    }

    @Test
    fun `a whole-file write fails as a lookup or as one of the failures only a write has`() {
        val errors = listOf(
            FileError.NotRegularFile(path, FileType.Directory),
            FileError.NotADirectory(path, FileType.Regular),
            FileError.AtomicRefused(path, AtomicRefusal.Symlink),
            FileError.PendingBackup(path, Leftover.Backup(path, elsewhere, null, null)),
            FileError.ChangedSince(path),
            FileError.WriteFailed(path, SystemCause.NoSpace, null),
            FileError.RestoreFailed(path, SystemCause.NoSpace, null, backup = elsewhere),
        )
        val writes = listOf(
            "NotRegularFile",
            "NotADirectory",
            "AtomicRefused",
            "PendingBackup",
            "ChangedSince",
            "WriteFailed",
            "RestoreFailed",
        )

        assertEquals(LOOKUPS + writes, (lookups + errors).map { it.case() })
    }

    private val lookups: List<FileError.LookupError> = listOf(
        FileError.NotFound(path),
        FileError.Inaccessible(path, SystemCause.Denied, null),
        FileError.NameTooLong(path, LongName.Path, 256),
        FileError.InvalidName(path, NameProblem.Nul),
        FileError.Unsupported(path, NativeUnavailable.NativeAccessDenied),
        FileError.UnlistableName(path),
    )

    // No else in either: a case added to a set fails to compile here, so it is added on purpose.
    private fun FileError.ReadFileError.case(): String = when (this) {
        is FileError.NotFound -> "NotFound"
        is FileError.Inaccessible -> "Inaccessible"
        is FileError.Unsupported -> "Unsupported"
        is FileError.UnlistableName -> "UnlistableName"
        is FileError.NameTooLong -> "NameTooLong"
        is FileError.InvalidName -> "InvalidName"
        is FileError.NotRegularFile -> "NotRegularFile"
        is FileError.TooLarge -> "TooLarge"
        is FileError.Refused -> "Refused"
    }

    private fun FileError.WriteFileError.case(): String = when (this) {
        is FileError.NotFound -> "NotFound"
        is FileError.Inaccessible -> "Inaccessible"
        is FileError.Unsupported -> "Unsupported"
        is FileError.UnlistableName -> "UnlistableName"
        is FileError.NameTooLong -> "NameTooLong"
        is FileError.InvalidName -> "InvalidName"
        is FileError.NotRegularFile -> "NotRegularFile"
        is FileError.NotADirectory -> "NotADirectory"
        is FileError.AtomicRefused -> "AtomicRefused"
        is FileError.PendingBackup -> "PendingBackup"
        is FileError.ChangedSince -> "ChangedSince"
        is FileError.WriteFailed -> "WriteFailed"
        is FileError.RestoreFailed -> "RestoreFailed"
    }

    private fun assertEqualIgnoringException(
        first: FileError,
        second: FileError,
    ) {
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
    }

    private companion object {
        val LOOKUPS = listOf("NotFound", "Inaccessible", "NameTooLong", "InvalidName", "Unsupported", "UnlistableName")
    }
}
