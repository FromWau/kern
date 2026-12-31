package com.fromwau.kern.exec

import com.fromwau.kern.test.support.DowncallEntry
import com.fromwau.kern.test.support.classesHolding
import com.fromwau.kern.test.support.downcallDifferences
import com.fromwau.kern.test.support.nativeImageMetadata
import com.fromwau.kern.test.support.nativeImageMetadataOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val HELPER_ENTRY = "{\"glob\": \"$SPAWN_HELPER_RESOURCE\"}"

/** The metadata a GraalVM native image reads from exec's jar, one entry a line, against the calls exec binds. */
class NativeImageMetadataJvmTest {
    @Test
    fun `the native image metadata lists the spawn helper and each downcall exec binds and no other`() {
        val needed = Downcall.entries.groupBy(
            keySelector = { DowncallEntry(it.descriptor.toMethodType(), it.capturesErrno, it.firstVariadicArg) },
            valueTransform = { it.name },
        )
        val text = assertNotNull(nativeImageMetadataOrNull("exec-jvm"), "exec ships no native image metadata")

        assertEquals("", downcallDifferences(text, needed).joinToString("\n"))
        assertEquals(nativeImageMetadata(needed.keys, resources = listOf(HELPER_ENTRY)), text)
    }

    @Test
    fun `only Downcall binds C functions`() {
        val binding = classesHolding("downcallHandle", known = Downcall::class.java)

        assertEquals(listOf("Downcall.class"), binding, "a call bound elsewhere is missing from the metadata")
    }
}
