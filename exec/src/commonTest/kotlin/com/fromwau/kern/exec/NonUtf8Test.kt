package com.fromwau.kern.exec

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NonUtf8Test {
    /** The bytes of `<folder>/bin` and 0xE9, a folder name that is not UTF-8. */
    private fun binIn(folder: Path): ByteArray =
        folder.toOsString().encodedBytes() + "/bin".encodeToByteArray() + 0xE9.toByte()

    /** Makes the folder [binIn] names, holding an executable `tool` that prints `tool`. */
    private fun makeBin(folder: Path) {
        // Through xargs, since dash puts a byte 81 into an expansion holding some bytes beyond ASCII.
        val script = "printf '%s/bin\\351\\0' \"$1\" | xargs -0 sh -c " +
            "'mkdir \"\$0\" && printf \"#!/bin/sh\\necho tool\\n\" > \"\$0/tool\" && chmod 755 \"\$0/tool\"'"
        assertTrue(ChildEvent.Exited(0) in sh(script, folder.toString()).events())
    }

    @Test
    fun `a program in a folder on an inherited PATH whose name is not UTF-8 is found`() = withFolder { folder ->
        makeBin(folder)
        val path = "PATH=".encodeToByteArray() + binIn(folder)

        val output = withEnviron({ entries -> entries.filterNot { it.startsWithPath() } + path }) {
            Command(listOf("tool")).events().text(ChildStream.Stdout)
        }

        assertEquals("tool\n", output)
    }

    @Test
    fun `a program in a folder on a PATH the command sets whose name is not UTF-8 is found`() = withFolder { folder ->
        makeBin(folder)
        val path = OsString.fromSystemBytes(binIn(folder))

        val environments = listOf(
            Environment.Exactly(mapOf("PATH" to path)),
            Environment.InheritWith(mapOf("PATH" to path)),
        )
        for (environment in environments) {
            assertEquals("tool\n", Command(listOf("tool"), environment).events().text(ChildStream.Stdout))
        }
    }

    @Test
    fun `a program named by a path whose bytes are not UTF-8 starts`() = withFolder { folder ->
        makeBin(folder)
        val program = OsString.fromSystemBytes(binIn(folder) + "/tool".encodeToByteArray())

        assertEquals("tool\n", Command(listOf(program)).events().text(ChildStream.Stdout))
    }

    @Test
    fun `an argument and a variable value that are not UTF-8 reach the child as their bytes`() {
        val raw = OsString.fromSystemBytes(rawVariableBytes)
        val same = "[ \"$1\" = \"$(printf 'a\\377b')\" ] && [ \"\$KERN_RAW\" = \"$(printf 'a\\377b')\" ]"
        val script = OsString("if $same; then echo same; else echo changed; fi")
        val argv = listOf(OsString("/bin/sh"), OsString("-c"), script, OsString("sh"), raw)

        val environments = listOf(
            Environment.InheritWith(mapOf("KERN_RAW" to raw)),
            Environment.Exactly(mapOf("KERN_RAW" to raw)),
        )
        for (environment in environments) {
            assertEquals("same\n", Command(argv, environment).events().text(ChildStream.Stdout))
        }
    }

    /** `caf`, the byte 0xE9, a name that is not UTF-8. */
    private val oddName: OsString = OsString.fromSystemBytes("caf".encodeToByteArray() + 0xE9.toByte())

    /** Makes the folder [folder] names, its name given to `mkdir` as its bytes. */
    private fun makeFolder(folder: Path) =
        assertTrue(ChildEvent.Exited(0) in Command(listOf(OsString("/bin/mkdir"), folder.toOsString())).events())

    /** The bytes of [name] and a line break, as `od -An -tx1` prints them. */
    private fun hexLine(name: OsString): String = (name.encodedBytes() + '\n'.code.toByte())
        .joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    /** What the child printed to stdout, its spacing and line breaks as one space each. */
    private fun List<ChildEvent>.words(): String = text(ChildStream.Stdout)
        .trim()
        .split(Regex("\\s+"))
        .joinToString(" ")

    /** The names in [folder], through `od` so their bytes come back as text. */
    private fun namesIn(folder: Path): String = sh("ls | od -An -tx1")
        .copy(workingDirectory = folder)
        .events()
        .words()

    @Test
    fun `a child starts in a working folder whose name is not UTF-8`() = withFolder { folder ->
        val odd = folder / oddName
        makeFolder(odd)

        val printed = sh("pwd -P | od -An -tx1")
            .copy(workingDirectory = odd)
            .events()
            .words()

        assertEquals(hexLine(odd.toOsString()), printed)
    }

    @Test
    fun `output written to a file whose name is not UTF-8 lands in that name`() = withFolder { folder ->
        val file = folder / oddName

        val events = sh("echo out").copy(stdout = Output.File(file)).events()

        assertTrue(ChildEvent.Exited(0) in events)
        assertEquals(hexLine(oddName), namesIn(folder))
        val content = Command(listOf(OsString("/bin/cat"), file.toOsString())).events()
        assertEquals("out\n", content.text(ChildStream.Stdout))
    }

    @Test
    fun `a relative output file whose name is not UTF-8 lands in a working folder whose name is not UTF-8`() =
        withFolder { folder ->
            val odd = folder / oddName
            makeFolder(odd)

            val events = sh("echo out").copy(workingDirectory = odd, stdout = Output.File(Path(oddName))).events()

            assertTrue(ChildEvent.Exited(0) in events)
            assertEquals(hexLine(oddName), namesIn(odd))
        }

    private fun ByteArray.startsWithPath(): Boolean = "PATH=".encodeToByteArray().let { prefix ->
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
    }
}
