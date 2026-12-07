package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertSame

class NativeAccessJvmTest {
    @Test
    fun `a refusal of native access thrown or wrapped while loading is a refusal`() = assertEquals(
        listOf(true, true, false),
        listOf(
            nativeAccessRefused { throw IllegalCallerException() },
            nativeAccessRefused { throw ExceptionInInitializerError(IllegalCallerException()) },
            nativeAccessRefused {},
        ),
    )

    @Test
    fun `another failure wrapped while loading is rethrown unchanged`() {
        val failure = ExceptionInInitializerError(IllegalStateException())

        assertSame(failure, assertFails { nativeAccessRefused { throw failure } })
    }

    @Test
    fun `a library that fails to link is rethrown unchanged`() {
        val failure = UnsatisfiedLinkError("no libc")

        assertSame(failure, assertFails { nativeAccessRefused { throw failure } })
    }
}
