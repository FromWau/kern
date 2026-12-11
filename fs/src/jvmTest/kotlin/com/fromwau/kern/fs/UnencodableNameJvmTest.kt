package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.io.files.Path

/**
 * The program [UnencodableNameJvmTest] starts under a C locale: prints what each call answers for `größe.toml`, without
 * the path, which an ASCII standard output would print with `?` for each letter it cannot spell.
 */
object UnencodableNameProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val file = Path(args[0], "größe.toml")
        println(file.info().kind())
        println(file.writeText("a = 1").kind())
        println(file.name.nameProblem())
        println(Path(args[0]).writer().getOrNull()?.use { it.writeText(file.name, "a = 1") }?.kind())
    }
}

/** What this result answered, by kind alone: `Ok`, or the error's class with an InvalidName's reason. */
internal fun Result<*, FileError>.kind(): String = when (this) {
    is Result.Success -> "Ok"
    is Result.Error -> when (val error = error) {
        is FileError.InvalidName -> "InvalidName ${error.reason}"
        is FileError.InvalidRelativePath ->
            "InvalidRelativePath ${(error.problem as? RelativePathProblem.BadName)?.problem}"
        else -> error::class.simpleName.orEmpty()
    }
}

class UnencodableNameJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        val _ = dir.deleteRecursively()
    }

    // Under a C locale the JVM names files in ASCII alone, so this name cannot reach the file system at all.
    @Test
    fun `a name the JVM cannot spell under a C locale is Unencodable to every check of a name`() {
        val run = runToEnd(
            javaCommand(
                UnencodableNameProgram::class,
                dir.toString(),
                jvmArgs = listOf("--enable-native-access=ALL-UNNAMED"),
            ),
            environment = mapOf("LANG" to "C", "LC_ALL" to "C"),
        )
        assertEquals(0, run.code, run.output)
        assertEquals(
            listOf(
                "InvalidName Unencodable",
                "InvalidName Unencodable",
                "Unencodable",
                "InvalidRelativePath Unencodable",
            ),
            run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up") },
        )
    }

    // Linux parses `?` and refuses only NUL, standing in for Windows refusing `?`: a refusal is no encoding failure.
    @Test
    fun `a name the file name encoding spells is not Unencodable though the platform may refuse it`() {
        assertFalse("notes?.md".isUnencodablePath())
        assertFalse("a${NUL}b".isUnencodablePath())
    }
}
