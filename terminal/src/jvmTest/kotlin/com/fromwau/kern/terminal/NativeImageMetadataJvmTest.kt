package com.fromwau.kern.terminal

import com.fromwau.kern.test.support.DowncallEntry
import com.fromwau.kern.test.support.ReflectedMember
import com.fromwau.kern.test.support.classesHolding
import com.fromwau.kern.test.support.nativeImageMetadata
import com.fromwau.kern.test.support.nativeImageMetadataOrNull
import com.fromwau.kern.test.support.reflectionEntries
import java.lang.invoke.MethodType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The metadata a GraalVM native image reads from terminal's jar, against what terminal looks up and calls. */
class NativeImageMetadataJvmTest {
    @Test
    fun `the native image metadata lists each method and constant terminal looks up and its call of isatty`() {
        val members = ForeignConstant.entries.map { ReflectedMember(it.owner, it.field) } +
            ForeignMethod.entries.map { ReflectedMember(it.owner, it.method, it.parameters.toList()) }
        val int = Int::class.javaPrimitiveType
        val isatty = DowncallEntry(MethodType.methodType(int, int), capturesErrno = false)
        val text = assertNotNull(nativeImageMetadataOrNull("terminal-jvm"), "terminal ships no native image metadata")

        assertEquals(nativeImageMetadata(listOf(isatty), reflection = reflectionEntries(members)), text)
    }

    @Test
    fun `only the two enums and their helpers look up a class by name`() {
        val looking = classesHolding("forName", known = ForeignMethod::class.java)

        assertEquals(listOf("ForeignNamesKt.class"), looking, "a class looked up elsewhere is missing from the metadata")
    }
}
