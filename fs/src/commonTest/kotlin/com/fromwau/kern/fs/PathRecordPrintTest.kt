package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toEscapedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Instant

class PathRecordPrintTest {
    // A lone surrogate is no text, so toString() shows U+FFFD for it; the look-alike is that text itself.
    private val odd = Path("/srv/app" + Char(0xD800))
    private val lookAlike = Path(odd.toString())
    private val shown = odd.toEscapedString()
    private val relative = Path("app" + Char(0xD800))
    private val shownRelative = relative.toEscapedString()
    private val at = Instant.fromEpochMilliseconds(0)

    @Test
    fun `a WalkFailure prints its paths escaped`() = assertEquals(
        "WalkFailure(path=$shown, relative=$shownRelative, error=${FileError.NotFound(odd)})",
        WalkFailure(odd, relative, FileError.NotFound(odd)).toString(),
    )

    @Test
    fun `a ScanFailure prints its path escaped`() = assertEquals(
        "ScanFailure(path=$shown, error=${FileError.NotFound(odd)})",
        ScanFailure(odd, FileError.NotFound(odd)).toString(),
    )

    @Test
    fun `a StaleFailure prints its folder escaped`() = assertEquals(
        "StaleFailure(folder=$shown, error=${FileError.NotFound(odd)})",
        StaleFailure(odd, FileError.NotFound(odd)).toString(),
    )

    @Test
    fun `a walked file prints its paths escaped`() = assertEquals(
        "File(path=$shown, relative=$shownRelative, size=1, modifiedAt=$at, viaLink=false)",
        WalkEntry.File(odd, relative, 1, at, viaLink = false).toString(),
    )

    @Test
    fun `a walked folder prints its paths escaped`() = assertEquals(
        "Folder(path=$shown, relative=$shownRelative)",
        WalkEntry.Folder(odd, relative).toString(),
    )

    @Test
    fun `a walked link prints its paths and target escaped`() = assertEquals(
        "Link(path=$shown, relative=$shownRelative, target=$shownRelative)",
        WalkEntry.Link(odd, relative, relative).toString(),
    )

    @Test
    fun `a skipped entry prints its paths escaped`() = assertEquals(
        "Skipped(path=$shown, relative=$shownRelative, why=AlreadyEntered(firstRelative=$shownRelative))",
        WalkEntry.Skipped(odd, relative, WalkSkip.AlreadyEntered(relative)).toString(),
    )

    @Test
    fun `an entry already entered at the root prints null`() = assertEquals(
        "AlreadyEntered(firstRelative=null)",
        WalkSkip.AlreadyEntered(null).toString(),
    )

    @Test
    fun `a removal prints its path and place escaped`() = assertEquals(
        "Removal(path=$shownRelative, why=AtPassedOver(skip=LeadsOutside, place=$shownRelative))",
        Removal(relative, RemovalReason.AtPassedOver(WalkSkip.LeadsOutside, relative)).toString(),
    )

    @Test
    fun `a mirrored file prints both paths escaped`() = assertEquals(
        "Mirrored(relative=$shownRelative, output=$shownRelative)",
        Mirrored(relative, relative).toString(),
    )

    @Test
    fun `a leftover scan prints the links it passed over escaped`() = assertEquals(
        "LeftoverScan(found=[], throughLinks=[], failed=[], passedOver=[$shown, a])",
        LeftoverScan(emptyList(), emptyList(), emptyList(), listOf(odd, Path("a"))).toString(),
    )

    @Test
    fun `stale runs print their folders escaped`() = assertEquals(
        "StaleRuns(stale=[$shown], failed=[])",
        StaleRuns(listOf(odd), emptyList()).toString(),
    )

    @Test
    fun `stale runs print the folders of their failures escaped`() = assertEquals(
        "StaleRuns(stale=[a], failed=[StaleFailure(folder=$shown, error=${FileError.NotFound(odd)})])",
        StaleRuns(listOf(Path("a")), listOf(StaleFailure(odd, FileError.NotFound(odd)))).toString(),
    )

    @Test
    fun `a byte outside UTF-8 prints as its hex`() {
        // A Windows host holds no such name, so there is nothing to print.
        val name = OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())) ?: return
        assertEquals("Folder(path=caf\\xE9, relative=a)", WalkEntry.Folder(Path(name), Path("a")).toString())
    }

    @Test
    fun `a stale cleanup prints its folders escaped`() = assertEquals(
        "StaleCleanup(cleared=[$shown], failed=[])",
        StaleCleanup(listOf(odd), emptyList()).toString(),
    )

    @Test
    fun `two paths that differ print apart in a record`() {
        assertEquals(lookAlike.toString(), odd.toString())
        records(odd)
            .zip(records(lookAlike))
            .forEach { (val one = first, val other = second) -> assertNotEquals(one, other) }
    }

    private fun records(path: Path): List<String> = listOf(
        WalkFailure(path, Path("a"), FileError.NotFound(Path("a"))).toString(),
        ScanFailure(path, FileError.NotFound(Path("a"))).toString(),
        StaleFailure(path, FileError.NotFound(Path("a"))).toString(),
        WalkEntry.File(path, Path("a"), 1, at, viaLink = false).toString(),
        WalkEntry.Folder(path, Path("a")).toString(),
        WalkEntry.Link(Path("a"), Path("a"), path).toString(),
        WalkEntry.Skipped(path, Path("a"), WalkSkip.Gone).toString(),
        WalkSkip.AlreadyEntered(path).toString(),
        Removal(path, RemovalReason.Stale).toString(),
        RemovalReason.AtPassedOver(WalkSkip.Link, path).toString(),
        Mirrored(Path("a"), path).toString(),
        LeftoverScan(emptyList(), emptyList(), emptyList(), listOf(path)).toString(),
        StaleRuns(listOf(path), emptyList()).toString(),
        StaleCleanup(listOf(path), emptyList()).toString(),
    )
}
