@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.withDescriptorLimit
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.EMFILE
import platform.posix.O_CLOEXEC
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.errno

/** What a walk and the lookups that follow links themselves do when this process may open few or no more files. */
class WalkDescriptorsLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        testPathsRefused.store(false)
        dir.deleteTree()
    }

    /** Runs [block] with room for [free] more descriptors and no others. */
    private fun <T> withDescriptorsLeft(
        free: Int,
        block: () -> T,
    ): T {
        val taken = mutableListOf<Int>()
        return withDescriptorLimit(DESCRIPTOR_LIMIT) {
            try {
                while (true) {
                    val next = openAt(WORKING_DIRECTORY, OsString("/dev/null"), O_RDONLY or O_CLOEXEC, 0)
                    if (next < 0) break
                    taken += next
                }
                check(errno == EMFILE)
                repeat(free) { close(taken.removeLast()) }
                block()
            } finally {
                taken.forEach { close(it) }
            }
        }
    }

    private fun makeTree() {
        createDirectoriesRaw(dir / "a" / "b" / "c")
        (dir / "a" / "b" / "c" / "f").writeRaw("f")
    }

    @Test
    fun `a walk with two descriptors left lists every folder`() {
        makeTree()

        val walked = withDescriptorsLeft(2) { dir.walkTopDown().assertSuccess().toList() }

        val expected = listOf(Path("a"), Path("a", "b"), Path("a", "b", "c"), Path("a", "b", "c", "f"))
        assertEquals(expected, walked.map { it.assertSuccess().relative })
    }

    @Test
    fun `a walk with three descriptors left follows links`() {
        makeTree()
        val root = dir / "root"
        createDirectoriesRaw(root)
        createLink(root / "link", Path("..", "a", "b", "c"))?.let { throw it }

        val walked = withDescriptorsLeft(3) { root.walkTopDown(Symlinks.Anywhere).assertSuccess().toList() }

        assertTrue(Path("link", "f") in walked.map { it.assertSuccess().relative })
    }

    @Test
    fun `a folder met with no descriptor left is yielded and fails for the open files`() {
        makeTree()
        val steps = dir.walkTopDown().assertSuccess().iterator()

        assertEquals(Path("a"), steps.next().assertSuccess().relative)
        val walked = withDescriptorsLeft(0) { steps.asSequence().toList() }

        assertEquals(Path("a", "b"), walked.first().assertSuccess().relative)
        val failure = (walked.last() as Result.Error).error
        assertEquals(Path("a", "b"), failure.relative)
        assertEquals(SystemCause.TooManyOpenFiles, (failure.error as FileError.Inaccessible).cause)
        assertEquals(2, walked.size)
    }

    @Test
    fun `a walk past PATH_MAX short of descriptors fails for the open files and nothing else`() {
        val name = "d".repeat(200)
        val upper = dir / "upper"
        val levels = foldersUnderPathMax(upper, name)
        fun chain(from: Path): Path = (1..levels).fold(from) { path, _ -> path / name }
        createDirectoriesRaw(chain(upper))
        createDirectoriesRaw(chain(dir / "lower") / "k")
        createDirectoriesRaw(dir / "root")
        fileCalls.move(dir / "lower", chain(upper) / "lower")
        createLink(dir / "hop", chain(upper))?.let { throw it }
        createLink(dir / "root" / "deep", dir / "hop" / "lower" / Path(name, *Array(levels - 1) { name }))
            ?.let { throw it }
        try {
            val causes = (0..8).map { free ->
                val steps = (dir / "root").walkTopDown(Symlinks.Anywhere).assertSuccess()
                withDescriptorsLeft(free) { steps.toList() }
                    .mapNotNull { ((it as? Result.Error)?.error?.error as? FileError.Inaccessible)?.cause }
            }

            assertEquals(setOf(SystemCause.TooManyOpenFiles), causes.flatten().toSet(), "$causes")
            assertEquals(emptyList(), causes.last())
        } finally {
            fileCalls.move(chain(upper) / "lower", dir / "lower")
        }
    }

    @Test
    fun `a deep path followed by its folders holds two descriptors at most and says when it has none`() {
        val name = "d".repeat(200)
        val deep = (1..8).fold(dir) { path, _ -> path / name }
        createDirectoriesRaw(deep)
        (deep / "f").writeRaw("deep")
        testPathsRefused.store(true)

        assertEquals("deep", withDescriptorsLeft(2) { (deep / "f").readText() }.assertSuccess())
        val refused = withDescriptorsLeft(0) { (deep / "f").info() }

        assertEquals(SystemCause.TooManyOpenFiles, refused.assertError<FileError.Inaccessible>().cause)
    }

    private companion object {
        /** Low enough to use up, and above what the test binary holds open. */
        const val DESCRIPTOR_LIMIT = 256L
    }
}
