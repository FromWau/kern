package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The file system's lookups, but the system follows no link, as Windows follows no link made to a file once its target
 * is a folder; kern still resolves a link name by name.
 */
private object NoLinkFollowedLookups : WalkLookups by SystemLookups {
    private fun refusesAt(path: Path): Boolean = path.ancestors().any(::isSymlink)

    private fun refused(path: Path) = Err(FileError.Inaccessible(path, SystemCause.Denied, null))

    override fun info(path: Path): Result<FileInfo, FileError.LookupError> =
        if (refusesAt(path)) refused(path) else SystemLookups.info(path)

    override fun realOrNull(path: Path): Path? = if (refusesAt(path)) null else SystemLookups.realOrNull(path)

    override fun realPath(path: Path): Result<Path, FileError.LookupError> =
        if (refusesAt(path)) refused(path) else SystemLookups.realPath(path)
}

class WalkFollowedByNameTest {
    private val dir = newTempDir()
    private val links = TestLinks()

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    private fun walked(lookups: WalkLookups): List<String> =
        dir.walkTopDownWith(lookups, Symlinks.Inside).assertSuccess().map { step ->
            when (step) {
                is Result.Success -> "${step.value.relative} ${step.value::class.simpleName}"
                is Result.Error -> "${step.error.relative} failed ${step.error.error}"
            }
        }.sorted().toList()

    @Test
    fun `under Inside a link to a folder the system will not follow is walked as one it follows`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        createDirectoriesRaw(dir / "assets" / "logo.png")
        (dir / "assets" / "logo.png" / "x.png").writeRaw("x")
        createDirectoriesRaw(dir / "blog")
        links.make(dir / "blog" / "logo-link.png", Path("../assets/logo.png"))

        assertEquals(walked(SystemLookups), walked(NoLinkFollowedLookups))
    }
}
