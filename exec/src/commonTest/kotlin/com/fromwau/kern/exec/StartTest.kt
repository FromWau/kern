package com.fromwau.kern.exec

import com.fromwau.kern.env.NameProblem
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.test.support.linuxNumber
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
        Err(ExecError.ProgramNotFound(OsString("kern-no-such-program"))),
        SystemStarter.start(Command(listOf("kern-no-such-program"))),
    )

    @Test
    fun `a file that is not executable is NotExecutable`() = withFolder { folder ->
        val plain = "$folder/plain"
        assertTrue(ChildEvent.Exited(0) in sh("printf x > \"$1\" && chmod 644 \"$1\"", plain).events())

        assertEquals(Err(ExecError.NotExecutable(OsString(plain))), SystemStarter.start(Command(listOf(plain))))
        assertEquals(
            Err(ExecError.NotExecutable(OsString("plain"))),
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
            Err(ExecError.InterpreterMissing(OsString(script))),
            SystemStarter.start(Command(listOf(script))),
        )
    }

    @Test
    fun `a program named with a lone surrogate starts by the name it was checked by`() = withFolder { folder ->
        makeTool(folder)
        // Through xargs, since dash puts a byte 81 into an expansion holding these bytes.
        val rename = "printf '%s/run\\355\\240\\200\\0' \"$1\" | xargs -0 mv \"$1/tool\""
        assertTrue(ChildEvent.Exited(0) in sh(rename, folder.toString()).events())

        val program = "$folder/run" + Char(0xD800)
        assertEquals("tool\n", Command(listOf(program)).events().text(ChildStream.Stdout))
    }

    @Test
    fun `a script with no shebang line is StartFailed NotExecutable and not run by sh`() = withFolder { folder ->
        val script = "$folder/script"
        assertTrue(ChildEvent.Exited(0) in sh("printf 'echo hi\\n' > \"$1\" && chmod 755 \"$1\"", script).events())

        assertEquals(
            Err(ExecError.StartFailed(listOf(OsString(script)), SystemCause.NotExecutable, Errno.ENOEXEC.linuxNumber)),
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

            val echo = listOf(OsString("/bin/echo"))
            val denied = ExecError.StartFailed(echo, SystemCause.Denied, Errno.EACCES.linuxNumber)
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

                val echo = listOf(OsString("/bin/echo"))
            val denied = ExecError.StartFailed(echo, SystemCause.Denied, Errno.EACCES.linuxNumber)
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
            Err(ExecError.ProgramNotFound(OsString("sh"))),
            SystemStarter.start(Command(listOf("sh"), environment = Environment.Exactly(emptyMap()))),
        )
    }

    @Test
    fun `an empty PATH entry is the working folder of the child wherever it stands`() = withFolder { folder ->
        makeTool(folder)

        for (path in listOf(":", "/kern-no-such-folder:", ":/kern-no-such-folder", "/kern-no-such-folder::/bin")) {
            val found = Command(
                listOf("tool"),
                environment = Environment.Exactly(mapOf("PATH" to path)),
                workingDirectory = folder,
            )
            assertEquals("tool\n", found.events().text(ChildStream.Stdout), path)
        }
    }

    @Test
    fun `without a PATH a bare name is not found even in the working folder of the child`() = withFolder { folder ->
        makeTool(folder)

        val noPath = Command(listOf("tool"), environment = Environment.Exactly(emptyMap()), workingDirectory = folder)
        assertEquals(Err(ExecError.ProgramNotFound(OsString("tool"))), SystemStarter.start(noPath))
    }

    @Test
    fun `a PATH entry of spaces names a folder of that name`() = withFolder { folder ->
        val spaces = Path(folder, "  ")
        assertTrue(ChildEvent.Exited(0) in sh("mkdir \"$1\"", spaces.toString()).events())
        makeTool(spaces)

        val found = Command(
            listOf("tool"),
            environment = Environment.Exactly(mapOf("PATH" to "  ")),
            workingDirectory = folder,
        )
        assertEquals("tool\n", found.events().text(ChildStream.Stdout))
    }

    @Test
    fun `a PATH folder this user may not search is NotExecutable when no later folder has the program`() =
        withFolder { folder ->
            if (runsAsRoot) return@withFolder
            val shut = Path(folder, "shut")
            val open = Path(folder, "open")
            assertTrue(ChildEvent.Exited(0) in sh("mkdir \"$1\" \"$2\"", shut.toString(), open.toString()).events())
            makeTool(shut)
            makeTool(open)
            assertTrue(ChildEvent.Exited(0) in sh("chmod 600 \"$1\"", shut.toString()).events())
            try {
                val alone = Environment.Exactly(mapOf("PATH" to shut.toString()))
                val started = SystemStarter.start(Command(listOf("tool"), alone))
                assertEquals(Err(ExecError.NotExecutable(OsString("tool"))), started)

                val later = Environment.Exactly(mapOf("PATH" to "$shut:$open"))
                assertEquals("tool\n", Command(listOf("tool"), later).events().text(ChildStream.Stdout))
            } finally {
                val _ = sh("chmod 700 \"$1\"", shut.toString()).events()
            }
        }

    @Test
    fun `a folder named like the program in PATH is NotExecutable when no later folder has the program`() =
        withFolder { folder ->
            assertTrue(ChildEvent.Exited(0) in sh("mkdir \"$1\"", "$folder/tool").events())

            val path = Environment.Exactly(mapOf("PATH" to folder.toString()))
            val started = SystemStarter.start(Command(listOf("tool"), path))
            assertEquals(Err(ExecError.NotExecutable(OsString("tool"))), started)
        }

    @Test
    fun `a PATH folder in a link loop ends the search with StartFailed Loop`() = withFolder { folder ->
        val loop = Path(folder, "loop")
        val open = Path(folder, "open")
        val made = sh("ln -s loop \"$1\" && mkdir \"$2\"", loop.toString(), open.toString()).events()
        assertTrue(ChildEvent.Exited(0) in made, "$made")
        makeTool(open)

        val argv = listOf("tool").map(::OsString)
        assertEquals(
            Err(ExecError.StartFailed(argv, SystemCause.Loop, Errno.ELOOP.linuxNumber)),
            SystemStarter.start(Command(argv, Environment.Exactly(mapOf("PATH" to "$loop:$open")))),
        )
    }

    @Test
    fun `a PATH folder whose name is too long is passed over as execvp does`() = withFolder { folder ->
        makeTool(folder)

        val path = Environment.Exactly(mapOf("PATH" to "/${"a".repeat(300)}:$folder"))
        assertEquals("tool\n", Command(listOf("tool"), path).events().text(ChildStream.Stdout))
    }

    @Test
    fun `a bare name longer than a file name may be is StartFailed NameTooLong`() {
        val argv = listOf("a".repeat(256)).map(::OsString)
        assertEquals(
            Err(ExecError.StartFailed(argv, SystemCause.NameTooLong, Errno.ENAMETOOLONG.linuxNumber)),
            SystemStarter.start(Command(argv)),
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
    fun `an inherited entry with no equals sign or no name reaches the child untouched in its place`() {
        val odd = listOf("KERN_EXEC_NO_EQUALS", "=kern-exec-no-name")
        withEnviron({ listOf(it.first()) + odd.map(String::encodeToByteArray) + it.drop(1) }) {
            for (environment in inheritingEnvironments) {
                val seen = Command(listOf("cat", "/proc/self/environ"), environment)
                    .events()
                    .text(ChildStream.Stdout)
                    .split('\u0000')
                assertEquals(odd, seen.subList(1, 3), "$environment: $seen")
            }
        }
    }

    @Test
    fun `an entry with no equals sign is not changed by a name InheritWith sets or unsets`() {
        withEnviron({ it + "KERN_EXEC_BARE".encodeToByteArray() }) {
            val changes = listOf(
                Environment.InheritWith(set = mapOf("KERN_EXEC_BARE" to "1")),
                Environment.InheritWith(set = emptyMap(), unset = setOf("KERN_EXEC_BARE")),
            )
            for (environment in changes) {
                val seen = Command(listOf("cat", "/proc/self/environ"), environment)
                    .events()
                    .text(ChildStream.Stdout)
                    .split('\u0000')
                assertTrue("KERN_EXEC_BARE" in seen, "$environment: $seen")
            }
        }
    }

    @Test
    fun `a name both set and unset is removed`() {
        val both = Environment.InheritWith(set = mapOf("KERN_EXEC_BOTH" to "1"), unset = setOf("KERN_EXEC_BOTH"))
        val seen = Command(listOf("/usr/bin/env"), environment = both).events().text(ChildStream.Stdout).lines()

        assertEquals(false, seen.any { it.startsWith("KERN_EXEC_BOTH=") }, "$seen")
    }

    @Test
    fun `a NUL in an argument is InvalidCommand`() {
        val argv = listOf("/bin/echo", "a\u0000b").map(::OsString)
        assertEquals(
            Err(ExecError.InvalidCommand(argv, CommandProblem.ArgumentHoldsNul(1))),
            SystemStarter.start(Command(argv)),
        )
    }

    @Test
    fun `an environment name that is empty or holds an equals sign or NUL or a lone surrogate is InvalidCommand`() {
        val argv = listOf("/usr/bin/env").map(::OsString)
        val problems = mapOf(
            "" to NameProblem.Empty,
            "A=B" to NameProblem.HoldsEquals,
            "A\u0000B" to NameProblem.HoldsNul,
            "A${Char(0xD800)}" to NameProblem.UnpairedSurrogate,
        )
        for ((val name = key, val why = value) in problems) {
            assertEquals(
                Err(ExecError.InvalidCommand(argv, CommandProblem.BadEnvironmentName(name, why))),
                SystemStarter.start(Command(argv, environment = Environment.Exactly(mapOf(name to "v")))),
            )
        }
    }

    @Test
    fun `a NUL in an environment value is InvalidCommand`() {
        val argv = listOf("/usr/bin/env").map(::OsString)
        assertEquals(
            Err(ExecError.InvalidCommand(argv, CommandProblem.EnvironmentValueHoldsNul("K"))),
            SystemStarter.start(Command(argv, environment = Environment.InheritWith(mapOf("K" to "a\u0000b")))),
        )
    }

    @Test
    fun `a NUL in the working folder is InvalidCommand`() {
        val argv = listOf("/bin/echo").map(::OsString)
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
