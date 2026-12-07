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

        const val F_GETFD = 1
        const val EBADF = 9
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
    // A number the JVM reused meanwhile is someone's open descriptor again, which a dup2 would silently replace.
    @AfterTest
    fun giveBackTheNumbers() {
        check(devNull.fd.valid())
        // Before JDK 22 every test is skipped and closed nothing, and there is no foreign function API to ask with.
        if (closed.isEmpty()) return
        val source = descriptorsOn("/dev/null").first()
        check(!isFree(source))
        val (free, reused) = closed.partition(::isFree)
        free.forEach { fd -> assertEquals(fd, libc("dup2", 2).invokeWithArguments(source, fd)) }
        closed.clear()
        assertEquals(emptyList(), reused, "descriptors reused before they were given back, left alone")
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

    /** Whether [fd] names no open descriptor: `fcntl(fd, F_GETFD)` answers -1 with `EBADF`. */
    private fun isFree(fd: Int): Boolean {
        val state = arenaType
            .getMethod("allocate", layoutType)
            .invoke(arenaType.getMethod("ofAuto").invoke(null), stateLayout)
        val answer = libc("fcntl", 2, captureErrno = true).invokeWithArguments(state, fd, F_GETFD)
        val errno = segmentType
            .getMethod("get", intLayoutType, Long::class.javaPrimitiveType)
            .invoke(state, intLayout, errnoOffset)
        return answer == -1 && errno == EBADF
    }

    /**
     * The C library's [name], taking [arity] ints and answering an int; where [captureErrno], the handle takes a
     * [stateLayout] segment first, which the call leaves its errno in.
     */
    private fun libc(
        name: String,
        arity: Int,
        captureErrno: Boolean = false,
    ): MethodHandle {
        val descriptorType = Class.forName("java.lang.foreign.FunctionDescriptor")
        val linker = linkerType.getMethod("nativeLinker").invoke(null)
        val lookup = linkerType.getMethod("defaultLookup").invoke(linker)
        val find = Class.forName("java.lang.foreign.SymbolLookup").getMethod("find", String::class.java)
        val address = (find.invoke(lookup, name) as Optional<*>).orElseThrow()
        val layouts = java.lang.reflect.Array.newInstance(layoutType, arity)
        repeat(arity) { java.lang.reflect.Array.set(layouts, it, intLayout) }
        val descriptor = descriptorType.getMethod("of", layoutType, layouts.javaClass).invoke(null, intLayout, layouts)
        val options = java.lang.reflect.Array.newInstance(optionType, if (captureErrno) 1 else 0)
        if (captureErrno) java.lang.reflect.Array.set(options, 0, captureErrnoOption)
        val downcall = linkerType.getMethod("downcallHandle", segmentType, descriptorType, options.javaClass)
        return downcall.invoke(linker, address, descriptor, options) as MethodHandle
    }

    private val linkerType by lazy { Class.forName("java.lang.foreign.Linker") }
    private val layoutType by lazy { Class.forName("java.lang.foreign.MemoryLayout") }
    private val segmentType by lazy { Class.forName("java.lang.foreign.MemorySegment") }
    private val arenaType by lazy { Class.forName("java.lang.foreign.Arena") }
    private val optionType by lazy { Class.forName("java.lang.foreign.Linker\$Option") }
    private val intLayoutType by lazy { Class.forName("java.lang.foreign.ValueLayout\$OfInt") }
    private val intLayout by lazy { Class.forName("java.lang.foreign.ValueLayout").getField("JAVA_INT").get(null) }
    private val captureErrnoOption by lazy {
        optionType
            .getMethod("captureCallState", Array<String>::class.java)
            .invoke(null, arrayOf("errno"))
    }
    private val stateLayout by lazy { optionType.getMethod("captureStateLayout").invoke(null) }
    private val errnoOffset: Long by lazy {
        val pathElementType = Class.forName("java.lang.foreign.MemoryLayout\$PathElement")
        val errnoElement = pathElementType.getMethod("groupElement", String::class.java).invoke(null, "errno")
        val path = java.lang.reflect.Array.newInstance(pathElementType, 1)
        java.lang.reflect.Array.set(path, 0, errnoElement)
        layoutType.getMethod("byteOffset", path.javaClass).invoke(stateLayout, path) as Long
    }
}
