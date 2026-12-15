package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The program [NonAsciiNameJvmTest] starts under a C locale: prints what each call answers for `größe.toml`, without
 * the path, which an ASCII standard output would print with `?` for each letter it cannot spell.
 */
object NonAsciiNameProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val file = Path(args[0], "größe.toml")
        println(file.info().kind())
        println(file.writeText("a = 1").kind())
        println(file.nameOrEmpty().nameProblem())
        println(Path(args[0]).writer().getOrNull()?.use { it.writeText(file.nameOrEmpty(), "a = 1") }?.kind())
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

class NonAsciiNameJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        val _ = dir.deleteRecursively()
    }

    @Test
    fun `a name not in ASCII works under a C locale`() {
        val run = runToEnd(
            javaCommand(
                NonAsciiNameProgram::class,
                dir.toString(),
                jvmArgs = listOf("--enable-native-access=ALL-UNNAMED"),
            ),
            environment = mapOf("LANG" to "C", "LC_ALL" to "C"),
        )
        assertEquals(0, run.code, run.output)
        assertEquals(
            listOf("NotFound", "Ok", "null", "Ok"),
            run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up") },
        )
    }
}
