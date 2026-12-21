package com.fromwau.kern.env

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.Ended
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.io.File
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals

private val nativeAccess = listOf("--enable-native-access=ALL-UNNAMED")

private const val FIRST_JDK_WITH_FFM = 22

/** The program [WorkingDirectoryBytesJvmTest] starts in a folder: prints the units of its last name as hex. */
object LastNameProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val name = (workingDirectory() as Ok).value.nameOrNull()
        println(name?.encodedBytes()?.joinToString("") { "%02x".format(it) })
    }
}

/** The program [WorkingDirectoryBytesJvmTest] starts in the folder [args] names: deletes it, prints the answer. */
object DeletedFolderProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        deleteUnlessHeld(args[0])
        println(workingDirectory())
    }
}

/** As [DeletedFolderProgram], but answers as the JVM does on a host without `/proc`, as macOS. */
object DeletedFolderWithoutProcProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        deleteUnlessHeld(args[0])
        println(workingDirectoryWithoutProc())
    }
}

/**
 * The program [WorkingDirectoryBytesJvmTest] starts in the folder `args[0]`: moves it to `args[1]`, prints the answer
 * the JVM gives on a host without `/proc`.
 */
object MovedFolderWithoutProcProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        moveUnlessHeld(args[0], args[1])
        println(workingDirectoryWithoutProc())
    }
}

/** As [MovedFolderWithoutProcProgram], but answers as the JVM does without `/proc` on a JDK without FFM. */
object MovedFolderWithoutProcOrFfmProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        moveUnlessHeld(args[0], args[1])
        println(workingDirectoryWithoutProc(getcwd = null))
    }
}

/**
 * The program [WorkingDirectoryBytesJvmTest] starts in a folder under `args[0]`: takes every right on `args[0]`, prints
 * the answer the JVM gives without `/proc` on a JDK without FFM.
 */
object LockedParentWithoutProcOrFfmProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        File(args[0]).setExecutable(false, false)
        println(workingDirectoryWithoutProc(getcwd = null))
    }
}

private fun moveUnlessHeld(
    folder: String,
    to: String,
) {
    try {
        Files.move(Paths.get(folder), Paths.get(to))
    } catch (_: FileSystemException) {
        // Windows keeps a process's working directory from being moved.
    }
}

private fun deleteUnlessHeld(folder: String) {
    try {
        Files.delete(Paths.get(folder))
    } catch (_: FileSystemException) {
        // Windows keeps a process's working directory from being deleted.
    }
}

/** Why a test that makes a folder not named in UTF-8 checks nothing on this host, or null where such a name exists. */
private val noSuchNameHere: String? = when {
    hostOs is HostOs.Apple -> "skipped: APFS holds no name not in UTF-8"
    hostOs == HostOs.Windows -> "skipped: Windows holds no name not in WTF-8"
    else -> null
}

class WorkingDirectoryBytesJvmTest {
    @Test
    fun `a working directory not in UTF-8 comes back byte for byte`() {
        noSuchNameHere?.let { return println(it) }
        assertEquals(listOf("636166e9"), inFolderNamedCafE9("C.UTF-8").printed())
    }

    @Test
    fun `a working directory not in UTF-8 comes back byte for byte under a C locale`() {
        noSuchNameHere?.let { return println(it) }
        assertEquals(listOf("636166e9"), inFolderNamedCafE9("C").printed())
    }

    @Test
    fun `a working directory deleted after the start is Deleted`() {
        assertDeletedIn(DeletedFolderProgram::class)
    }

    @Test
    fun `a working directory deleted after the start is Deleted where there is no proc`() {
        assertDeletedIn(DeletedFolderWithoutProcProgram::class)
    }

    @Test
    fun `a working directory moved after the start is named where it is now where there is no proc`() {
        val viaFfm = Runtime.version().feature() >= FIRST_JDK_WITH_FFM
        assertMovedIn(MovedFolderWithoutProcProgram::class) { moved -> if (viaFfm) Ok(Path(moved)) else null }
    }

    @Test
    fun `a working directory moved after the start is Deleted where there is no proc nor FFM`() {
        assertMovedIn(MovedFolderWithoutProcOrFfmProgram::class) { null }
    }

    @Test
    fun `a working directory under a folder that cannot be searched is Refused where there is no proc nor FFM`() {
        if (hostOs == HostOs.Windows) return println("skipped: Windows has no search right on a folder")
        val dir = Files.createTempDirectory("kern-env-cwd").toRealPath()
        val locked = dir.resolve("locked")
        try {
            val inside = locked.resolve("here").also(Files::createDirectories).toString()
            val program = LockedParentWithoutProcOrFfmProgram::class
            val run = runToEnd(javaCommand(program, locked.toString()), directory = File(inside))
            assertEquals(0, run.code, run.output)
            val refused = Err(WorkingDirectoryError.Refused(SystemCause.Denied, Errno.EACCES.valueHere()!!))
            assertEquals(listOf(refused.toString()), run.printed())
        } finally {
            locked.toFile().setExecutable(true, false)
            deleteTree(dir)
        }
    }

    /**
     * Runs [program] in a folder it moves; it answers what [answer] gives for the new path, Deleted for null, or the
     * folder on Windows, which keeps it.
     */
    private fun assertMovedIn(
        program: KClass<*>,
        answer: (String) -> Ok<Path>?,
    ) {
        // The real path: getcwd answers /private/var on macOS, where the temp folder is named under /var.
        val dir = Files.createTempDirectory("kern-env-cwd").toRealPath()
        try {
            val inside = dir.resolve("here").also(Files::createDirectory).toString()
            val moved = dir.resolve("there").toString()
            val run = runToEnd(javaCommand(program, inside, moved, jvmArgs = nativeAccess), directory = File(inside))
            assertEquals(0, run.code, run.output)
            val expected = when {
                hostOs == HostOs.Windows -> Ok(Path(inside))
                else -> answer(moved) ?: Err(WorkingDirectoryError.Deleted)
            }
            assertEquals(listOf(expected.toString()), run.printed())
        } finally {
            deleteTree(dir)
        }
    }

    /** Runs [program] in a folder it deletes; it answers Deleted, or the folder on Windows, which keeps it. */
    private fun assertDeletedIn(program: KClass<*>) {
        val dir = Files.createTempDirectory("kern-env-cwd")
        try {
            val inside = dir.resolve("gone").also(Files::createDirectory).toString()
            val run = runToEnd(javaCommand(program, inside, jvmArgs = nativeAccess), directory = File(inside))
            assertEquals(0, run.code, run.output)
            val answer = if (hostOs == HostOs.Windows) Ok(Path(inside)) else Err(WorkingDirectoryError.Deleted)
            assertEquals(listOf(answer.toString()), run.printed())
        } finally {
            deleteTree(dir)
        }
    }

    private fun inFolderNamedCafE9(locale: String): Ended {
        val dir = Files.createTempDirectory("kern-env-cwd")
        try {
            // Through a shell: a JVM cannot name a folder that is not UTF-8 as the working directory of its child.
            val inFolder = listOf(
                "sh",
                "-c",
                "d=\"\$1/\$(printf 'caf\\351')\" && mkdir -p \"\$d\" && cd \"\$d\" && shift && exec \"\$@\"",
                "sh",
                dir.toString(),
            )
            val run = runToEnd(
                inFolder + javaCommand(LastNameProgram::class, jvmArgs = nativeAccess),
                environment = mapOf("LANG" to locale, "LC_ALL" to locale),
            )
            assertEquals(0, run.code, run.output)
            return run
        } finally {
            deleteTree(dir)
        }
    }

    private fun deleteTree(root: java.nio.file.Path) {
        Files.walk(root).use { entries -> entries.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }

    private fun Ended.printed(): List<String> =
        output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up") }
}
