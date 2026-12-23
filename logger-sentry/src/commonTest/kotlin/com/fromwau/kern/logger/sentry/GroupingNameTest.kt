package com.fromwau.kern.logger.sentry

import com.fromwau.kern.result.ResultError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Whether this target keeps a class's package and enclosing classes at run time, which Kotlin/JS does not. */
internal expect val enclosingClassesKept: Boolean

class GroupingNameTest {
    @Test
    fun `a top-level error is named without its package`() {
        assertEquals("TopLevelError", TopLevelError.groupingName())
    }

    @Test
    fun `a nested error is named by the classes it sits in`() {
        val expected = if (enclosingClassesKept) "StoreError.Disk.Full" else "Full"

        assertEquals(expected, StoreError.Disk.Full(3).groupingName())
    }

    @Test
    fun `cases of the same name in two hierarchies are named apart`() {
        if (!enclosingClassesKept) return

        assertNotEquals(StoreError.NotFound.groupingName(), FetchError.NotFound.groupingName())
    }

    @Test
    fun `a local class is named by its simple name`() {
        class Local : ResultError

        assertEquals("Local", Local().groupingName())
    }

    @Test
    fun `an anonymous object is named ResultError`() {
        assertEquals("ResultError", object : ResultError {}.groupingName())
    }
}

private data object TopLevelError : ResultError

private sealed interface StoreError : ResultError {
    data object NotFound : StoreError

    sealed interface Disk : StoreError {
        data class Full(val free: Int) : Disk
    }
}

private sealed interface FetchError : ResultError {
    data object NotFound : FetchError
}
