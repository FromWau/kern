package com.fromwau.kern.logger.sentry

import com.fromwau.kern.result.ResultError
import kotlin.test.Test
import kotlin.test.assertEquals

class GroupingNameJvmTest {
    @Test
    fun `a binary name, as R8 leaves a nested class whose outer class it removed, reads as the nested name`() {
        assertEquals("Payment.Declined", `Payment$Declined`.groupingName())
    }

    @Test
    fun `a binary name starting with a dollar sign reads as the names after it`() {
        assertEquals("Declined", `$Declined`.groupingName())
    }
}

// The binary name R8 leaves `Payment.Declined` with.
private data object `Payment$Declined` : ResultError

// Its binary name holds an empty name between the package and `Declined` once `$` reads as a nesting.
private data object `$Declined` : ResultError
