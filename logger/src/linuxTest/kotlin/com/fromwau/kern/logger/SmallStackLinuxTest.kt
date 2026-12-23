package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.posix.PATH_MAX
import platform.posix.pthread_attr_init
import platform.posix.pthread_attr_setstacksize
import platform.posix.pthread_attr_t
import platform.posix.pthread_create
import platform.posix.pthread_join
import platform.posix.pthread_tVar
import platform.posix.getenv
import platform.posix.readlink
import platform.posix.system

private const val IN_CHILD = "KERN_SMALL_STACK_CHILD"

/** The logger takes less than 96 KB in a debug build. */
private const val STACK = 128 * 1024

@OptIn(ExperimentalForeignApi::class)
class SmallStackLinuxTest {
    // In a process of its own, as a full stack ends it, and as no other test may have used the logger there.
    @Test
    fun `a thread with a small stack can be the first to use a logger`() {
        if (getenv(IN_CHILD) != null) return logOnSmallStack()
        val self = memScoped {
            val path = allocArray<ByteVar>(PATH_MAX)
            val length = readlink("/proc/self/exe", path, (PATH_MAX - 1).convert())
            check(length > 0) { "no path of this program" }
            path.toKString()
        }
        val status = system("$IN_CHILD=1 timeout 30 '$self' --ktest_filter='*SmallStackLinuxTest*' > /dev/null 2>&1")
        assertEquals(0, status)
    }

    private fun logOnSmallStack() {
        var written = 0
        val sink = LogSink("counting") { _, _ ->
            written++
            Ok(Unit)
        }
        memScoped {
            val attributes = alloc<pthread_attr_t>()
            assertEquals(0, pthread_attr_init(attributes.ptr))
            assertEquals(0, pthread_attr_setstacksize(attributes.ptr, STACK.convert()))
            val thread = alloc<pthread_tVar>()
            val log = staticCFunction<COpaquePointer?, COpaquePointer?> {
                Log.tag("app").i { "small" }
                Log.tag("app").i { error("broken") }
                null
            }
            assertEquals(0, pthread_create(thread.ptr, attributes.ptr, log, null))
            assertEquals(0, pthread_join(thread.value, null))
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        Log.tag("app").i { "after" }
        assertEquals(Ok(Flushed.FullyWritten), Log.flush())
        assertEquals(1, written)
    }
}
