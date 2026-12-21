package com.fromwau.kern.fs

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.path.Path
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import com.fromwau.kern.text.InternalKernApi
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

/** The program [NativeAccessDeniedJvmTest] starts on a JVM that denies native access: prints what a read answers. */
object NativeAccessDeniedProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val file = Path(args[0], "a.txt")
        println(file.readText())
        println(file.info())
        println(file.fileType())
        println(file.exists())
        println(file.mayExecute())
    }
}

/**
 * The program [NativeAccessDeniedJvmTest] starts on a JVM that denies native access: prints what each call that reads
 * or makes a link answers for the link `link` in the folder it is given.
 */
object NativeAccessDeniedLinksProgram {
    @OptIn(InternalKernApi::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = Path(args[0])
        val link = dir / "link"
        println(link.readSymlink())
        println(link.isSymlink())
        println((dir / "made").createSymlink(Path("a.txt")))
        println(link.canonicalPath())
        println(link.linkChain())
        println(link.linksOnTheWay())
        println(dir.writer(create = false))
        println(dir.writer(create = true))
        println(dir.walkTopDown())
        println(dir.deleteRecursively())
    }
}

/**
 * The program [NativeAccessDeniedJvmTest] starts on a JVM that denies native access: prints what each call that writes,
 * renames or holds a folder answers for `a.txt` and the app folders in the folder it is given.
 */
object NativeAccessDeniedWritesProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = Path(args[0])
        val file = dir / "a.txt"
        val dirs = AppDirs(
            config = dir / "config",
            data = dir / "data",
            state = dir / "state",
            cache = dir / "cache",
            temp = dir / "tmp",
        )
        println(file.writeText("b", WriteMode.Atomic))
        println(file.writeText("b", WriteMode.InPlace))
        println(file.writeStreamed { val _ = it.writeText("b") })
        println(file.copyTo(dir / "copy.txt"))
        println(file.moveTo(dir / "moved.txt"))
        println((dir / "built").createDirectoryAtomically { })
        println(dirs.withRunTemp { })
        println(dirs.staleTempRuns())
        println(dirs.clearStaleTempRuns())
    }
}

class NativeAccessDeniedJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        val _ = dir.deleteRecursively()
    }

    @Test
    fun `a JVM that denies native access answers Unsupported for every file call and exists is false`() {
        // --illegal-native-access is there from Java 24 on.
        assumeTrue(Runtime.version().feature() >= 24, "no --illegal-native-access before JDK 24")
        val file = (dir / "a.txt").writeRaw("a")

        val denied = listOf("--illegal-native-access=deny")
        val run = runToEnd(javaCommand(NativeAccessDeniedProgram::class, dir.toString(), jvmArgs = denied))

        val unsupported = "Error(error=Unsupported(path=$file, why=NativeAccessDenied))"
        // The JVM announces _JAVA_OPTIONS from the environment on its own line.
        val printed = run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up ") }
        assertEquals(listOf(unsupported, unsupported, unsupported, "false", unsupported), printed, run.output)
    }

    @Test
    fun `a JVM that denies native access answers Unsupported for every call that reads or makes a link`() {
        assumeTrue(Runtime.version().feature() >= 24, "no --illegal-native-access before JDK 24")
        val file = (dir / "a.txt").writeRaw("a")
        val link = dir / "link"
        val _ = Files.createSymbolicLink(java.nio.file.Path.of(link.toString()), java.nio.file.Path.of("a.txt"))

        val denied = listOf("--illegal-native-access=deny")
        val run = runToEnd(javaCommand(NativeAccessDeniedLinksProgram::class, dir.toString(), jvmArgs = denied))

        fun unsupported(path: Path) = "Error(error=Unsupported(path=$path, why=NativeAccessDenied))"
        val printed = run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up ") }
        val expected = listOf(
            unsupported(link),
            unsupported(link),
            unsupported(dir / "made"),
            unsupported(link),
            listOf(link).toString(),
            emptyList<Path>().toString(),
            unsupported(dir),
            unsupported(dir),
            unsupported(dir),
            unsupported(dir),
        )
        assertEquals(expected, printed, run.output)
        val made = java.nio.file.Path.of((dir / "made").toString())
        assertFalse(Files.exists(made, LinkOption.NOFOLLOW_LINKS), "a link was made through java.nio")
        assertTrue(Files.exists(java.nio.file.Path.of(file.toString())), "the folder was deleted")
    }

    @Test
    fun `a JVM that denies native access answers Unsupported for every call that writes renames or holds a folder`() {
        assumeTrue(Runtime.version().feature() >= 24, "no --illegal-native-access before JDK 24")
        val file = (dir / "a.txt").writeRaw("a")

        val denied = listOf("--illegal-native-access=deny")
        val run = runToEnd(javaCommand(NativeAccessDeniedWritesProgram::class, dir.toString(), jvmArgs = denied))

        fun unsupported(path: Path) = "Error(error=Unsupported(path=$path, why=NativeAccessDenied))"
        val printed = run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up ") }
        val expected = List(5) { unsupported(file) } + unsupported(dir / "built") + List(3) { unsupported(dir) }
        assertEquals(expected, printed, run.output)
        val left = Files.list(java.nio.file.Path.of(dir.toString())).use { entries ->
            entries.map { it.fileName.toString() }.toList()
        }
        assertEquals(listOf("a.txt"), left, "the calls left something behind")
        assertEquals("a", Files.readString(java.nio.file.Path.of(file.toString())))
    }
}
