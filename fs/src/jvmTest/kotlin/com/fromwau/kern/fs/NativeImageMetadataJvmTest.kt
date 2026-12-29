package com.fromwau.kern.fs

import java.io.File
import java.lang.foreign.MemoryLayout
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import kotlin.jvm.optionals.getOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val METADATA = "/META-INF/native-image/com.fromwau.kern/fs-jvm/reachability-metadata.json"

/** The metadata a GraalVM native image reads from fs's jar, one downcall a line, against the calls fs binds. */
class NativeImageMetadataJvmTest {
    /** The entry each call needs, with the calls that share it. */
    private val needed: Map<String, List<Downcall>> = Downcall.entries.groupBy { it.metadataEntry() }

    @Test
    fun `the native image metadata lists each downcall fs binds and no other`() {
        val text = assertNotNull(javaClass.getResource(METADATA), "fs ships no $METADATA").readText()
        val listed = text
            .lines()
            .map { it.trim().removeSuffix(",") }
            .filter { it.startsWith("{\"returnType\"") }

        val missing = (needed.keys - listed.toSet()).map { "missing: $it for ${needed.getValue(it).joinToString()}" }
        val surplus = (listed - needed.keys).map { "surplus: $it" }
        assertEquals("", (missing + surplus).joinToString("\n"), "$METADATA and the downcalls fs binds differ")
        assertEquals(metadata(needed.keys), text)
    }

    @Test
    fun `only Downcall binds C functions`() {
        val classes = File(Downcall::class.java.protectionDomain.codeSource.location.toURI())
        val binding = classes
            .walk()
            .filter { it.extension == "class" }
            .filter { "downcallHandle" in it.readText(Charsets.ISO_8859_1) }
            .map { it.name }
            .toList()

        assertEquals(listOf("Downcall.class"), binding, "a call bound elsewhere is missing from $METADATA")
    }

    private fun metadata(entries: Collection<String>): String = entries.joinToString(
        separator = ",\n",
        prefix = "{\n  \"foreign\": {\n    \"downcalls\": [\n",
        postfix = "\n    ]\n  }\n}\n",
    ) { "      $it" }

    private fun Downcall.metadataEntry(): String {
        val returned = descriptor.returnLayout().getOrNull()?.typeName() ?: "void"
        val parameters = descriptor.argumentLayouts().joinToString { "\"${it.typeName()}\"" }
        val options = listOfNotNull(
            if (capturesErrno) "\"captureCallState\": true" else null,
            firstVariadicArg?.let { "\"firstVariadicArg\": $it" },
        )
        val chosen = if (options.isEmpty()) "" else options.joinToString(prefix = ", \"options\": {", postfix = "}")
        return "{\"returnType\": \"$returned\", \"parameterTypes\": [$parameters]$chosen}"
    }

    private fun MemoryLayout.typeName(): String = when (this) {
        JAVA_INT -> "jint"
        JAVA_LONG -> "jlong"
        ADDRESS -> "void*"
        else -> error("name the native image's type for $this here")
    }
}
