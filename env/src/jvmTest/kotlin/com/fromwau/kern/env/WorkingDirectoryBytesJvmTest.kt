package com.fromwau.kern.env

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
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
import kotlin.test.Test
import kotlin.test.assertEquals

private val nativeAccess = listOf("--enable-native-access=ALL-UNNAMED")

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
        try {
            Files.delete(Paths.get(args[0]))
        } catch (_: FileSystemException) {
            // Windows keeps a process's working directory from being deleted.
        }
        println(workingDirectory())
    }
}

/** As [DeletedFolderProgram], but answers as the JVM does on a host without `/proc`, as macOS. */
object DeletedFolderWithoutProcProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            Files.delete(Paths.get(args[0]))
        } catch (_: FileSystemException) {
            // Windows keeps a process's working directory from being deleted.
        }
        println(workingDirectoryWithoutProc())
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
        val dir = Files.createTempDirectory("kern-env-cwd")
        try {
            val inside = dir.resolve("gone").also(Files::createDirectory).toString()
            val run = runToEnd(
                javaCommand(DeletedFolderProgram::class, inside, jvmArgs = nativeAccess),
                directory = File(inside),
            )
            assertEquals(0, run.code, run.output)
            val answer = if (hostOs == HostOs.Windows) Ok(Path(inside)) else Err(WorkingDirectoryError.Deleted)
            assertEquals(listOf(answer.toString()), run.printed())
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun `a working directory deleted after the start is Deleted where there is no proc`() {
        val dir = Files.createTempDirectory("kern-env-cwd")
        try {
            val inside = dir.resolve("gone").also(Files::createDirectory).toString()
            val run = runToEnd(
                javaCommand(DeletedFolderWithoutProcProgram::class, inside, jvmArgs = nativeAccess),
                directory = File(inside),
            )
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
