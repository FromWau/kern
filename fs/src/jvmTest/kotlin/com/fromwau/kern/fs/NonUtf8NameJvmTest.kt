package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue

/** The program [NonUtf8NameJvmTest] starts under a C locale: runs [nonUtf8RoundTrip] in the folder it is given. */
object NonUtf8NameProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        nonUtf8RoundTrip(Path(args[0]))
        println("ok")
    }
}

/**
 * The program [NonUtf8NameJvmTest] starts in the working directory under test: writes, moves and deletes a file by a
 * relative path, printing what each call answers.
 */
object RelativeCallsProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        println(Path("a.txt").writeText("x").kind())
        println(Path("a.txt").moveTo(Path("b.txt")).kind())
        println(Path("b.txt").readText().kind())
        println(Path("b.txt").delete().kind())
        println(Path(".").list().kind())
    }
}

class NonUtf8NameJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a name not in UTF-8 round trips on the JVM`() = nonUtf8RoundTrip(dir)

    @Test
    fun `a name not in UTF-8 round trips under a C locale`() {
        val run = runToEnd(
            javaCommand(NonUtf8NameProgram::class, dir.toString(), jvmArgs = NATIVE_ACCESS),
            environment = C_LOCALE,
        )

        assertEquals(0, run.code, run.output)
        assertEquals(listOf("ok"), run.output.printedLines())
    }

    @Test
    fun `a relative path works in a working directory not named in UTF-8 under a C locale`() {
        assertRelativeCallsWorkInOddFolder(C_LOCALE)
    }

    @Test
    fun `a relative path works in a working directory not named in UTF-8 under a UTF-8 locale`() {
        assertRelativeCallsWorkInOddFolder(mapOf("LANG" to "C.UTF-8", "LC_ALL" to "C.UTF-8"))
    }

    // The JVM cannot name the folder `caf` E9 under a UTF-8 locale, so a shell makes it and starts the child there.
    private fun assertRelativeCallsWorkInOddFolder(locale: Map<String, String>) {
        if (onlyUtf8NamesHere) return println(ONLY_UTF8_NAMES)
        val oddName = "\"\$(printf 'caf\\351')\""
        val enterOddFolder = "cd \"\$0\" && mkdir $oddName && cd $oddName && exec \"\$@\""
        val child = javaCommand(RelativeCallsProgram::class, jvmArgs = NATIVE_ACCESS)
        val run = runToEnd(listOf("sh", "-c", enterOddFolder, dir.toString()) + child, environment = locale)

        assertEquals(0, run.code, run.output)
        assertEquals(listOf("Ok", "Ok", "Ok", "Ok", "Ok"), run.output.printedLines())
    }

    // The system reaches the working directory itself, so a folder above it that may not be searched blocks nothing.
    @Test
    fun `a relative path works in a working directory below a folder that may not be searched`() {
        assumeTrue(currentUserId() != 0L, "root searches every folder")
        val blocked = "cd \"\$0/t/a/b\" && chmod 000 \"\$0/t/a\" && exec \"\$@\""
        val child = javaCommand(RelativeCallsProgram::class, jvmArgs = NATIVE_ACCESS)
        (dir / "t/a/b").createDirectories().assertSuccess()
        val run = try {
            runToEnd(listOf("sh", "-c", blocked, dir.toString()) + child)
        } finally {
            setFilePermissions(dir / "t/a", 0b111_000_000)
        }

        assertEquals(0, run.code, run.output)
        assertEquals(listOf("Ok", "Ok", "Ok", "Ok", "Ok"), run.output.printedLines())
    }

    private fun String.printedLines(): List<String> = lines().filter { it.isNotBlank() && !it.startsWith("Picked up") }

    private companion object {
        val NATIVE_ACCESS = listOf("--enable-native-access=ALL-UNNAMED")
        val C_LOCALE = mapOf("LANG" to "C", "LC_ALL" to "C")
    }
}
