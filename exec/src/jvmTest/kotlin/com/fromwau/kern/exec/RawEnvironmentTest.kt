package com.fromwau.kern.exec

import com.fromwau.kern.test.support.javaExecutable
import com.fromwau.kern.test.support.testClassPath
import kotlin.test.Test
import kotlin.test.assertEquals

class RawEnvironmentTest {
    @Test
    fun `an inherited variable that is not UTF-8 reaches the child byte for byte`() {
        // A JVM cannot set a variable of its own, so a JVM started with one runs the check.
        val events = sh(
            "KERN_RAW=\"\$(printf 'a\\377b')\" exec \"\$1\" --enable-native-access=ALL-UNNAMED -cp \"\$2\" \"\$3\"",
            javaExecutable,
            testClassPath,
            CheckRawVariable::class.java.name,
        ).events()

        assertEquals("[same, same]\n", events.text(ChildStream.Stdout), events.text(ChildStream.Stderr))
    }

    @Test
    fun `inherited names that are not UTF-8 reach the child byte for byte and both stay`() {
        val events = sh(
            "exec env \"KERN_\$(printf '\\377')=1\" \"KERN_\$(printf '\\376')=2\" " +
                "\"\$1\" --enable-native-access=ALL-UNNAMED -cp \"\$2\" \"\$3\"",
            javaExecutable,
            testClassPath,
            CheckRawNames::class.java.name,
        ).events()

        assertEquals("[2, 2]\n", events.text(ChildStream.Stdout), events.text(ChildStream.Stderr))
    }
}

/** Prints what [rawNamesCheck] answers for each of [inheritingEnvironments]. */
object CheckRawNames {
    @JvmStatic
    fun main(args: Array<String>) {
        println(inheritingEnvironments.map(::rawNamesCheck))
    }
}

/** Prints what [rawVariableCheck] answers for each of [inheritingEnvironments]. */
object CheckRawVariable {
    @JvmStatic
    fun main(args: Array<String>) {
        println(inheritingEnvironments.map(::rawVariableCheck))
    }
}
