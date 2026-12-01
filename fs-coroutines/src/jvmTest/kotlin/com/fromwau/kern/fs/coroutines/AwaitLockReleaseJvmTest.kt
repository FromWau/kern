package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileLocks
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.realPath
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.result.assertSuccess
import java.io.RandomAccessFile
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.util.Optional
import kotlin.io.path.Path as JavaPath
import kotlin.io.path.listDirectoryEntries
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Closes the lock's descriptor through the C library's `close`, which the JDK has no call for, by its foreign function
 * API, reached by reflection since this module compiles against an older JDK. Linux only, for `/proc/self/fd`.
 */
class AwaitLockReleaseJvmTest : AwaitLockReleaseTest() {
    private val closed = mutableListOf<Int>()

    private companion object {
        // Open before any number is freed, so it never takes one of them; held for the whole run, never collected.
        val devNull = RandomAccessFile("/dev/null", "r")
    }

    @BeforeTest
    fun needsTheForeignFunctionApi() {
        assumeTrue(Runtime.version().feature() >= 22, "no foreign function API to close the descriptor before JDK 22")
    }

    override fun closeDescriptorOn(file: Path) {
        val fd = descriptorsOn(file.toString()).single()
        assertEquals(0, libc("close", 1).invokeWithArguments(fd))
        closed += fd
    }

    // The JDK's close failed on each of these, which leaves a cleaner that closes the number on a later collection,
    // whoever holds it by then; /dev/null put there takes the close instead of a later test's descriptor.
    @AfterTest
    fun giveBackTheNumbers() {
        check(devNull.fd.valid())
        val source = descriptorsOn("/dev/null").first()
        closed.forEach { fd -> assertEquals(fd, libc("dup2", 2).invokeWithArguments(source, fd)) }
        closed.clear()
    }

    @Test
    fun `a file opened after a failed release stays open through a garbage collection`() = runTest {
        val dir = scratchDir()
        val lockFile = dir / ".app.lock"
        val before = FileLocks.onReleaseFailed
        FileLocks.onReleaseFailed = { _, _ -> }
        try {
            lockFile.awaitLock { closeDescriptorOn(lockFile.realPath().assertSuccess()) }.assertSuccess()
        } finally {
            FileLocks.onReleaseFailed = before
        }
        giveBackTheNumbers()

        RandomAccessFile((dir / "other").toString(), "rw").use { other ->
            repeat(5) {
                System.gc()
                Thread.sleep(100)
            }
            other.write(1)
        }
        val _ = dir.deleteRecursively()
    }

    /** The numbers of this process's descriptors open on [target]. */
    private fun descriptorsOn(target: String): List<Int> = JavaPath("/proc/self/fd").listDirectoryEntries()
        .filter { runCatching { Files.readSymbolicLink(it).toString() }.getOrNull() == target }
        .map { it.fileName.toString().toInt() }

    /** The C library's [name], taking [arity] ints and answering an int. */
    private fun libc(
        name: String,
        arity: Int,
    ): MethodHandle {
        val linkerType = Class.forName("java.lang.foreign.Linker")
        val layoutType = Class.forName("java.lang.foreign.MemoryLayout")
        val descriptorType = Class.forName("java.lang.foreign.FunctionDescriptor")
        val segmentType = Class.forName("java.lang.foreign.MemorySegment")
        val optionType = Class.forName("java.lang.foreign.Linker\$Option")
        val int = Class.forName("java.lang.foreign.ValueLayout").getField("JAVA_INT").get(null)
        val linker = linkerType.getMethod("nativeLinker").invoke(null)
        val lookup = linkerType.getMethod("defaultLookup").invoke(linker)
        val find = Class.forName("java.lang.foreign.SymbolLookup").getMethod("find", String::class.java)
        val address = (find.invoke(lookup, name) as Optional<*>).orElseThrow()
        val layouts = java.lang.reflect.Array.newInstance(layoutType, arity)
        repeat(arity) { java.lang.reflect.Array.set(layouts, it, int) }
        val descriptor = descriptorType.getMethod("of", layoutType, layouts.javaClass).invoke(null, int, layouts)
        val options = java.lang.reflect.Array.newInstance(optionType, 0)
        val downcall = linkerType.getMethod("downcallHandle", segmentType, descriptorType, options.javaClass)
        return downcall.invoke(linker, address, descriptor, options) as MethodHandle
    }
}
