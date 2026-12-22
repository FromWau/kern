package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.fold
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A link resolved from the real path of its folder lands where [realPath] says it does, with the info [info] gives
 * through the link, for each shape of target below; where it cannot tell, it answers null and [realPath] is asked
 * instead.
 */
class LinkResolvedFromTest {
    private val dir = newTempDir()
    private val links = TestLinks()
    private val themes = dir / "icons" / "hicolor"
    private val apps = themes / "48x48" / "apps"
    private val places = themes / "48x48" / "places"
    private val real = (apps / "app.png").also { createDirectoriesRaw(apps) }.writeRaw("png")

    init {
        createDirectoriesRaw(places)
        createDirectoriesRaw(dir / "other")
        (dir / "other" / "file.txt").writeRaw("x")
    }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** What [resolvedFrom] answers for [link], given its folder's real path. */
    private fun resolved(link: Path): Resolved? =
        resolvedFrom(RealFolder(checkNotNull(link.parentOrNull()).realPath().assertSuccess()), link)

    private fun assertAsRealPath(link: Path) {
        val resolved = resolved(link)
        val about = "for $link -> ${link.readSymlink()}"
        assertEquals(link.realPath().assertSuccess(), resolved?.path, about)
        assertEquals(link.info().assertSuccess(), resolved?.info, about)
    }

    @Test
    fun `a link to a name beside it resolves as realPath resolves it`() {
        assertAsRealPath(links.make(apps / "beside.png", Path("app.png")))
    }

    @Test
    fun `a link up and down the tree resolves as realPath resolves it`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        assertAsRealPath(links.make(places / "up.png", Path("../apps/app.png")))
        assertAsRealPath(links.make(places / "dots.png", Path("./.././apps/./app.png")))
    }

    @Test
    fun `a link to a link resolves as realPath resolves it`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val first = links.make(apps / "first.png", Path("app.png"))
        assertAsRealPath(links.make(places / "second.png", Path("../apps/${first.nameOrEmpty()}")))
    }

    @Test
    fun `a link through a link to a folder resolves as realPath resolves it`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        links.make(themes / "current", Path("48x48"))
        assertAsRealPath(links.make(places / "through.png", Path("../../current/apps/app.png")))
        assertAsRealPath(links.make(places / "back.png", Path("../../current/../48x48/apps/app.png")))
    }

    @Test
    fun `a link to a folder resolves as realPath resolves it`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        assertAsRealPath(links.make(places / "folder", Path("../apps")))
    }

    @Test
    fun `a link to an absolute path resolves as realPath resolves it`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        assertAsRealPath(links.make(places / "absolute.png", real))
    }

    @Test
    fun `a link above the root of the file system stays at the root and is LinkAboveRoot on Windows`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val depth = places.realPath().assertSuccess().components().size
        val high = links.make(places / "high", Path(List(depth + 2) { ".." }.joinToString("/")))
        if (hostOs != HostOs.Windows || underWasi) return assertAsRealPath(high)

        val refused = FileError.Inaccessible(high, SystemCause.LinkAboveRoot, null)
        assertEquals(refused, high.realPath().assertError<FileError.Inaccessible>())
        assertEquals(refused, high.info().assertError<FileError.Inaccessible>())
        assertNull(resolved(high))
    }

    @Test
    fun `a link reached through a folder link pointed elsewhere is read in the folder it was listed in`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val a = dir / "out" / "a"
        val b = dir / "out" / "b"
        createDirectoriesRaw(a)
        createDirectoriesRaw(b)
        (a / "y").writeRaw("listed")
        (a / "z").writeRaw("neither")
        links.make(a / "x", Path("y"))
        links.make(b / "x", Path("z"))
        // The walk held out/a and listed x there; l has since been pointed at out/b.
        val l = links.make(dir / "l", b)

        val resolved = resolvedFrom(RealFolder(a.realPath().assertSuccess()), l / "x")

        assertEquals((a / "y").realPath().assertSuccess(), resolved?.path)
    }

    @Test
    fun `a link whose target ends in a slash resolves to a folder as realPath resolves it`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        assertAsRealPath(links.makeHolding(places / "apps-slash", "../apps/"))
    }

    @Test
    fun `a link to a file whose target ends in a slash answers null as realPath fails for it`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        assertNull(resolved(links.makeHolding(apps / "slash.png", "app.png/")))
        assertNull(resolved(links.makeHolding(places / "absolute-slash.png", "$real/")))
    }

    @Test
    fun `a walk passes over a link to a file whose target ends in a slash as it does a name through a file`() {
        val slash = links.makeHolding(apps / "slash.png", "app.png/")
        val through = links.make(apps / "through.png", Path("app.png/x"))

        val walked = apps.walkTopDown(Symlinks.Anywhere).assertSuccess().toList()

        fun outcome(link: Path): Any = walked
            .single { step -> step.fold({ it.path }, { it.path }) == link }
            .fold({ if (it is WalkEntry.Skipped) it.why else it }, { it })
        assertEquals(WalkSkip.DanglingLink, outcome(through))
        assertEquals(WalkSkip.DanglingLink, outcome(slash))
    }

    @Test
    fun `a dangling link a loop and a name through a file answer null`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        assertNull(resolved(links.make(places / "dangling.png", Path("missing.png"))))
        links.make(places / "ping", Path("pong"))
        assertNull(resolved(links.make(places / "pong", Path("ping"))))
        assertNull(resolved(links.make(places / "through-file", Path("../../../../other/file.txt/x"))))
    }

    @Test
    fun `a link to a path on another drive is read from the root of that drive`() {
        val root = Path("C:\\", Flavour.Windows)

        assertEquals(Path("D:\\", Flavour.Windows), rootAfterLink(root, Path("D:\\x\\y", Flavour.Windows)))
    }

    @Test
    fun `a link starting at a root alone is read from the root of the drive it was reached on`() {
        val root = Path("C:\\", Flavour.Windows)

        assertEquals(root, rootAfterLink(root, Path("\\x\\y", Flavour.Windows)))
    }

    @Test
    fun `a relative link is read from the root it was reached on`() {
        val root = Path("C:\\", Flavour.Windows)

        assertEquals(root, rootAfterLink(root, Path("..\\x", Flavour.Windows)))
    }

    @Test
    fun `a link read from the working directory of a drive is not resolved a name at a time`() {
        assertNull(rootAfterLink(Path("C:\\", Flavour.Windows), Path("D:x", Flavour.Windows)))
    }

    @Test
    fun `the names of a link target are read from its root or else from the folder of the link`() {
        val folder = Path("D:\\r\\s", Flavour.Windows)
        val root = Path("D:\\", Flavour.Windows)
        fun after(target: String): Path? = folderAfterLink(folder, Path(target, Flavour.Windows))

        assertEquals(listOf(root, root), listOf("\\foo", "D:\\foo").map(::after))
        assertEquals(Path("E:\\", Flavour.Windows), after("E:\\foo"))
        assertEquals(folder, after("..\\foo"))
        assertNull(after("C:foo"))
    }

    @Test
    fun `a Windows link target rooted on no drive leads to the drive of its link`() {
        val link = Path("D:\\r\\s\\l", Flavour.Windows)

        assertEquals(Path("D:\\foo", Flavour.Windows), linkedPath(link, Path("\\foo", Flavour.Windows)))
    }

    @Test
    fun `a link target ending in a slash and a dot leads only to a folder`() {
        assertEquals(listOf(CURRENT_DIR), folderOnlyEnd(OsString("app.png/."), Flavour.Posix))
        assertEquals(listOf(CURRENT_DIR), folderOnlyEnd(OsString("app.png\\."), Flavour.Windows))
        assertEquals(emptyList(), folderOnlyEnd(OsString("app.png."), Flavour.Posix))
        assertNull(resolved(links.makeHolding(apps / "dotAtFile", "app.png/.")))
    }

    @Test
    fun `a Windows link target ending in a backslash leads only to a folder`() {
        assertEquals(listOf(CURRENT_DIR), folderOnlyEnd(OsString("app.png\\"), Flavour.Windows))
    }

    @Test
    fun `a POSIX link target ending in a backslash is a name`() {
        assertEquals(emptyList(), folderOnlyEnd(OsString("app.png\\"), Flavour.Posix))
    }
}
