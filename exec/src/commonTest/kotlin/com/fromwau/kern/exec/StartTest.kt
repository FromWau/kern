package com.fromwau.kern.exec

import com.fromwau.kern.env.NameProblem
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StartTest {
    @Test
    fun `echo gives its line on stdout then the exit and the close`() {
        val events = Command(listOf("/bin/echo", "hi")).events()
        assertEquals(ChildEvent.Output("hi\n", ChildStream.Stdout), events.first())
        assertEquals(setOf(ChildEvent.Exited(0), ChildEvent.OutputClosed), events.drop(1).toSet())
        assertEquals(3, events.size, "$events")
    }

    @Test
    fun `a missing program is ProgramNotFound`() = assertEquals(
        Err(ExecError.ProgramNotFound("kern-no-such-program")),
        SystemStarter.start(Command(listOf("kern-no-such-program"))),
    )

    @Test
    fun `a file that is not executable is NotExecutable`() = withFolder { folder ->
        val plain = "$folder/plain"
        assertTrue(ChildEvent.Exited(0) in sh("printf x > \"$1\" && chmod 644 \"$1\"", plain).events())

        assertEquals(Err(ExecError.NotExecutable(plain)), SystemStarter.start(Command(listOf(plain))))
        assertEquals(
            Err(ExecError.NotExecutable("plain")),
            SystemStarter.start(
                Command(listOf("plain"), environment = Environment.Exactly(mapOf("PATH" to folder.toString()))),
            ),
        )
    }

    @Test
    fun `a script whose interpreter is missing is InterpreterMissing and not ProgramNotFound`() = withFolder { folder ->
        val script = "$folder/script"
        val write = "printf '#!/kern-no-such-interpreter\\necho hi\\n' > \"$1\" && chmod 755 \"$1\""
        assertTrue(ChildEvent.Exited(0) in sh(write, script).events())

        assertEquals(
            Err(ExecError.InterpreterMissing(script)),
            SystemStarter.start(Command(listOf(script))),
        )
    }

    @Test
    fun `a script with no shebang line is StartFailed NotExecutable and not run by sh`() = withFolder { folder ->
        val script = "$folder/script"
        assertTrue(ChildEvent.Exited(0) in sh("printf 'echo hi\\n' > \"$1\" && chmod 755 \"$1\"", script).events())

        assertEquals(
            Err(ExecError.StartFailed(listOf(script), SystemCause.NotExecutable, Errno.ENOEXEC.linux)),
            SystemStarter.start(Command(listOf(script))),
        )
    }

    @Test
    fun `a missing working folder is WorkingDirectoryMissing`() {
        val missing = Path("/kern-no-such-folder/inside")
        assertEquals(
            Err(ExecError.WorkingDirectoryMissing(missing)),
            SystemStarter.start(Command(listOf("/bin/echo"), workingDirectory = missing)),
        )
    }

    @Test
    fun `a working folder this user may not enter is StartFailed Denied on both back-ends and not NotExecutable`() =
        withFolder { folder ->
            // Root enters any folder, so there is nothing to refuse.
            if (runsAsRoot) return@withFolder
            val shut = Path(folder, "shut")
            val made = sh("mkdir -m 600 \"$1\"", shut.toString()).events()
            check(ChildEvent.Exited(0) in made) { "mkdir: $made" }

            val started = SystemStarter.start(Command(listOf("/bin/echo"), workingDirectory = shut))

            val denied = ExecError.StartFailed(listOf("/bin/echo"), SystemCause.Denied, Errno.EACCES.linux)
            assertEquals(Err(denied), started)
        }

    @Test
    fun `a working folder inside one this user may not enter is StartFailed Denied on both back-ends`() =
        withFolder { folder ->
            if (runsAsRoot) return@withFolder
            val inside = Path(folder, "shut", "inside")
            val made = sh("mkdir -p \"$1\" && chmod 000 \"$2\"", inside.toString(), Path(folder, "shut").toString())
                .events()
            check(ChildEvent.Exited(0) in made) { "mkdir: $made" }
            try {
                val started = SystemStarter.start(Command(listOf("/bin/echo"), workingDirectory = inside))

                val denied = ExecError.StartFailed(listOf("/bin/echo"), SystemCause.Denied, Errno.EACCES.linux)
                assertEquals(Err(denied), started)
            } finally {
                val _ = sh("chmod 700 \"$1\"", Path(folder, "shut").toString()).events()
            }
        }

    @Test
    fun `a bare name is looked up in the PATH of the child only`() = withFolder { folder ->
        makeTool(folder)

        val found = Command(listOf("tool"), environment = Environment.Exactly(mapOf("PATH" to "::$folder")))
        assertEquals("tool\n", found.events().text(ChildStream.Stdout))
        assertEquals(
            Err(ExecError.ProgramNotFound("sh")),
            SystemStarter.start(Command(listOf("sh"), environment = Environment.Exactly(emptyMap()))),
        )
    }

    @Test
    fun `a relative program is found from the working folder`() = withFolder { folder ->
        makeTool(folder)

        assertEquals("tool\n", Command(listOf("./tool"), workingDirectory = folder).events().text(ChildStream.Stdout))
    }

    @Test
    fun `argv reaches the child untouched`() = assertEquals(
        "a b||c*|\"q\"|",
        sh("printf '%s|' \"$@\"", "a b", "", "c*", "\"q\"").events().text(ChildStream.Stdout),
    )

    @Test
    fun `the environment is inherited extended or replaced`() {
        val extended = Command(
            listOf("/usr/bin/env"),
            environment = Environment.InheritWith(set = mapOf("KERN_EXEC_K" to "V"), unset = setOf("HOME")),
        ).events().text(ChildStream.Stdout).lines()
        assertEquals(true, "KERN_EXEC_K=V" in extended, "$extended")
        assertEquals(true, extended.any { it.startsWith("PATH=") }, "$extended")
        assertEquals(false, extended.any { it.startsWith("HOME=") }, "$extended")

        val replaced = Command(listOf("/usr/bin/env"), environment = Environment.Exactly(mapOf("KERN_EXEC_K" to "V")))
        assertEquals("KERN_EXEC_K=V\n", replaced.events().text(ChildStream.Stdout))
    }

    @Test
    fun `a name both set and unset is removed`() {
        val both = Environment.InheritWith(set = mapOf("KERN_EXEC_BOTH" to "1"), unset = setOf("KERN_EXEC_BOTH"))
        val seen = Command(listOf("/usr/bin/env"), environment = both).events().text(ChildStream.Stdout).lines()

        assertEquals(false, seen.any { it.startsWith("KERN_EXEC_BOTH=") }, "$seen")
    }

    @Test
    fun `a NUL in an argument is InvalidCommand`() {
        val argv = listOf("/bin/echo", "a\u0000b")
        assertEquals(
            Err(ExecError.InvalidCommand(argv, CommandProblem.ArgumentHoldsNul(1))),
            SystemStarter.start(Command(argv)),
        )
    }

    @Test
    fun `an environment name that is empty or holds an equals sign or NUL or a lone surrogate is InvalidCommand`() {
        val argv = listOf("/usr/bin/env")
        val problems = mapOf(
            "" to NameProblem.Empty,
            "A=B" to NameProblem.HoldsEquals,
            "A\u0000B" to NameProblem.HoldsNul,
            "A${Char(0xD800)}" to NameProblem.UnpairedSurrogate,
        )
        for ((name, why) in problems) {
            assertEquals(
                Err(ExecError.InvalidCommand(argv, CommandProblem.BadEnvironmentName(name, why))),
                SystemStarter.start(Command(argv, environment = Environment.Exactly(mapOf(name to "v")))),
            )
        }
    }

    @Test
    fun `a NUL in an environment value is InvalidCommand`() {
        val argv = listOf("/usr/bin/env")
        assertEquals(
            Err(ExecError.InvalidCommand(argv, CommandProblem.EnvironmentValueHoldsNul("K"))),
            SystemStarter.start(Command(argv, environment = Environment.InheritWith(mapOf("K" to "a\u0000b")))),
        )
    }

    @Test
    fun `a NUL in the working folder is InvalidCommand`() {
        val argv = listOf("/bin/echo")
        assertEquals(
            Err(ExecError.InvalidCommand(argv, CommandProblem.WorkingDirectoryHoldsNul)),
            SystemStarter.start(Command(argv, workingDirectory = Path("/tmp/a\u0000b"))),
        )
    }

    @Test
    fun `the working folder is that of the child`() = withFolder { folder ->
        assertEquals("$folder\n", sh("pwd -P").copy(workingDirectory = folder).events().text(ChildStream.Stdout))
    }

    private fun makeTool(folder: Path) {
        val script = "printf '#!/bin/sh\\necho tool\\n' > \"$1\" && chmod 755 \"$1\""
        assertTrue(ChildEvent.Exited(0) in sh(script, "$folder/tool").events())
    }
}
