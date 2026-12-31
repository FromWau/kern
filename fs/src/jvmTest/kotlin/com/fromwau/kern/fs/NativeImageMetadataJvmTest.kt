package com.fromwau.kern.fs

import com.fromwau.kern.test.support.DowncallEntry
import com.fromwau.kern.test.support.classesHolding
import com.fromwau.kern.test.support.downcallDifferences
import com.fromwau.kern.test.support.nativeImageMetadata
import com.fromwau.kern.test.support.nativeImageMetadataOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The metadata a GraalVM native image reads from fs's jar, one downcall a line, against the calls fs binds. */
class NativeImageMetadataJvmTest {
    @Test
    fun `the native image metadata lists each downcall fs binds and no other`() {
        val needed = Downcall.entries.groupBy(
            keySelector = { DowncallEntry(it.descriptor.toMethodType(), it.capturesErrno, it.firstVariadicArg) },
            valueTransform = { it.name },
        )
        val text = assertNotNull(nativeImageMetadataOrNull("fs-jvm"), "fs ships no native image metadata")

        assertEquals("", downcallDifferences(text, needed).joinToString("\n"))
        assertEquals(nativeImageMetadata(needed.keys), text)
    }

    @Test
    fun `only Downcall binds C functions`() {
        val binding = classesHolding("downcallHandle", known = Downcall::class.java)

        assertEquals(listOf("Downcall.class"), binding, "a call bound elsewhere is missing from the metadata")
    }
}
