package com.fromwau.kern.path

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.test.support.Ended
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val nativeAccess = listOf("--enable-native-access=ALL-UNNAMED")

private val cafe = OsString.fromSystemBytes(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte()))

private fun Path.crossesExactly(): Boolean {
    val nio = toJavaPathOrNull() ?: return false
    return nio.isAbsolute == isAbsolute && nio.toKernPath().toOsString() == toOsString()
}

private fun deleteTree(root: java.nio.file.Path) {
    Files.walk(root).use { entries -> entries.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
}

/** The program [NioPathsJvmTest] starts under a C locale: prints `exact` per name that lists back as created. */
object NioPathsProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = Paths.get(args[0])
        for (name in listOf(OsString("größe.toml"), cafe)) {
            val created = Path(OsString(args[0] + "/") + name)
            Files.createFile(assertNotNull(created.toJavaPathOrNull()))
            val listed = dir.listDirectoryEntries().map { it.toKernPath().toOsString() }
            println(if (created.toOsString() in listed) "exact" else "lost $listed")
        }
    }
}

/** The program [NioPathsJvmTest] starts in a folder named `caf` and byte E9: prints `exact` per relative path. */
object NioRelativeProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val relatives = listOf(
            Path(OsString("sub/") + cafe),
            Path(OsString("../") + cafe + "/./x"),
            Path(cafe),
        )
        relatives.forEach { println(if (it.crossesExactly()) "exact" else "lost ${it.toEscapedString()}") }
    }
}

class NioPathsJvmTest {
    @Test
    fun `a path that is not UTF-8 crosses to nio through its file URI and back exactly`() {
        notWtf8Here?.let { return println(it) }
        val path = Path(OsString("/tmp/a/") + cafe)
        val nio = assertNotNull(path.toJavaPathOrNull())
        assertEquals("/tmp/a/caf%E9", nio.toUri().rawPath)
        assertEquals(path.toOsString(), nio.toKernPath().toOsString())
    }

    @Test
    fun `a relative path stays relative on the way to nio and back`() {
        notWtf8Here?.let { return println(it) }
        val path = Path(OsString("a/") + cafe)
        val nio = assertNotNull(path.toJavaPathOrNull())
        assertFalse(nio.isAbsolute)
        assertEquals(path.toOsString(), nio.toKernPath().toOsString())
    }

    @Test
    fun `a relative path keeps its dot and parent components on the way to nio and back`() {
        notWtf8Here?.let { return println(it) }
        listOf(
            Path(OsString("./a/") + cafe),
            Path(OsString("a/../") + cafe),
            Path(OsString("../../") + cafe + "/."),
        ).forEach { assertTrue(it.crossesExactly(), it.toEscapedString()) }
    }

    @Test
    fun `a relative path comes back as written whatever stands at the root under its name`() {
        val replacement = Char(0xFFFD).toString()
        listOf("tmp", "tmp/x", "nosuch-kern-entry", "a/../b", "caf$replacement", "größe").forEach {
            assertEquals(OsString(hostSpelling(it)), Paths.get(it).toKernPath().toOsString(), it)
        }
    }

    @Test
    fun `text beyond ASCII crosses to nio and back exactly`() {
        assertTrue(Path(hostSpelling("a/größe")).crossesExactly())
        // Only Windows' UTF-16 names hold half of a surrogate pair as text.
        if (hostOs == HostOs.Windows) assertTrue(Path("a\\caf${Char(0xD800)}").crossesExactly())
    }

    @Test
    fun `a JDK before 20 on macOS hands every path in NFD`() {
        assertTrue(handsPathsInNfd(HostOs.Apple.MacOs, feature = 17, formD = null))
        assertTrue(handsPathsInNfd(HostOs.Apple.MacOs, feature = 19, formD = "false"))
    }

    @Test
    fun `a JDK from 20 on macOS hands paths in NFD only when its property asks`() {
        assertFalse(handsPathsInNfd(HostOs.Apple.MacOs, feature = 21, formD = null))
        assertFalse(handsPathsInNfd(HostOs.Apple.MacOs, feature = 21, formD = "false"))
        assertTrue(handsPathsInNfd(HostOs.Apple.MacOs, feature = 21, formD = "true"))
        assertTrue(handsPathsInNfd(HostOs.Apple.MacOs, feature = 21, formD = ""))
    }

    @Test
    fun `a JDK off macOS hands paths as written`() {
        assertFalse(handsPathsInNfd(HostOs.Linux, feature = 17, formD = "true"))
    }

    @Test
    fun `NFD bytes compose to the NFC text`() {
        val decomposed = "gro\u0308\u00dfe".encodeToByteArray()
        assertEquals("gr\u00f6\u00dfe", decomposed.composedToNfc().decodeToString())
    }

    @Test
    fun `bytes that are not UTF-8 are not composed`() {
        val notUtf8 = byteArrayOf(0x6F, 0xCC.toByte(), 0x63)
        assertTrue(notUtf8.composedToNfc().contentEquals(notUtf8))
    }

    @Test
    fun `the URI route keeps a parent component`() {
        notWtf8Here?.let { return println(it) }
        assertTrue(Path(OsString("/a/../b/") + cafe).crossesExactly())
    }

    @Test
    fun `a path holding a NUL does not cross to nio`() {
        assertNull(Path("a\u0000b").toJavaPathOrNull())
        assertNull(Path(OsString("a\u0000") + cafe).toJavaPathOrNull())
    }

    @Test
    fun `a path of another flavour does not cross to nio`() {
        if (hostFlavour == Flavour.Windows) {
            assertNull(Path(OsString("/a/") + cafe, Flavour.Posix).toJavaPathOrNull())
            assertNull(Path("/tmp/a", Flavour.Posix).toJavaPathOrNull())
            assertNull(Path("a", Flavour.Posix).toJavaPathOrNull())
            return
        }
        val surrogate = Char(0xD800).toString()
        assertNull(Path("C:\\a$surrogate", Flavour.Windows).toJavaPathOrNull())
        assertNull(Path("\\\\server\\share\\a$surrogate", Flavour.Windows).toJavaPathOrNull())
        assertNull(Path("C:\\a", Flavour.Windows).toJavaPathOrNull())
    }

    @Test
    fun `a Windows path that is not WTF-8 does not cross to nio on Windows`() {
        assertNull(Path(OsString("C:\\") + cafe, Flavour.Windows).toJavaPathOrNull(host = Flavour.Windows))

        val halves = OsString.fromSystemBytes(listOf(0xED, 0xA0, 0x80, 0xED, 0xB0, 0x80).map(Int::toByte).toByteArray())
        assertNull(Path(OsString("C:\\") + halves, Flavour.Windows).toJavaPathOrNull(host = Flavour.Windows))
    }

    @Test
    fun `repeated and trailing separators do not reach nio`() {
        assertEquals("a", Path("a/").toJavaPathOrNull()?.toString())
        assertEquals(hostSpelling("a/b"), Path("a//b").toJavaPathOrNull()?.toString())
        // On Windows a leading `//` starts a UNC path, no repeated separator.
        if (hostOs != HostOs.Windows) assertEquals("/a", Path("//a").toJavaPathOrNull()?.toString())
    }

    @Test
    fun `a folder comes back without the separator its URI adds`() {
        assertEquals(OsString(hostSpelling("/")), Paths.get("/").toKernPath().toOsString())
        val tmp = System.getProperty("java.io.tmpdir").trimEnd(hostSpelling("/").single())
        assertEquals(OsString(tmp), Paths.get(tmp).toKernPath().toOsString())
        assertEquals(OsString(""), Paths.get("").toKernPath().toOsString())
        assertEquals(OsString("."), Paths.get(".").toKernPath().toOsString())
    }

    @Test
    fun `a link target that ends in a separator reads back with it`() {
        val dir = Files.createTempDirectory("kern-nio-paths")
        try {
            // mklink reads the / in a target as the start of a switch.
            val missing = hostSpelling("missing/")
            val tmp = hostSpelling("tmp/")
            symlinkAsWritten(dir.resolve("link"), missing)
            symlinkAsWritten(dir.resolve("folder"), tmp)
            assertEquals(OsString(missing), Files.readSymbolicLink(dir.resolve("link")).toKernPath().toOsString())
            assertEquals(OsString(tmp), Files.readSymbolicLink(dir.resolve("folder")).toKernPath().toOsString())
        } finally {
            deleteTree(dir)
        }
    }

    // java.nio drops the separator from a target it parses, so the host's own tool stores it as written.
    private fun symlinkAsWritten(
        link: java.nio.file.Path,
        target: String,
    ) {
        val command = when (hostOs) {
            HostOs.Windows -> listOf("cmd", "/c", "mklink", link.toString(), target)
            else -> listOf("ln", "-s", target, link.toString())
        }
        val run = runToEnd(command)
        assertEquals(0, run.code, run.output)
    }

    @Test
    fun `a name that is not UTF-8 lists back as the bytes it was created with`() {
        noSuchNameHere?.let { return println(it) }
        val dir = Files.createTempDirectory("kern-nio-paths")
        try {
            val created = Path(OsString("$dir/") + cafe)
            Files.createFile(assertNotNull(created.toJavaPathOrNull()))
            assertEquals(listOf(created.toOsString()), dir.listDirectoryEntries().map { it.toKernPath().toOsString() })
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun `a name the C locale cannot spell still crosses to nio exactly`() {
        noSuchNameHere?.let { return println(it) }
        val dir = Files.createTempDirectory("kern-nio-paths")
        try {
            val run = runToEnd(
                javaCommand(NioPathsProgram::class, dir.toString(), jvmArgs = nativeAccess),
                environment = mapOf("LANG" to "C", "LC_ALL" to "C"),
            )
            assertEquals(0, run.code, run.output)
            assertEquals(listOf("exact", "exact"), run.printed())
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun `a relative path crosses exactly in a working directory that is not UTF-8 under any locale`() {
        noSuchNameHere?.let { return println(it) }
        val dir = Files.createTempDirectory("kern-nio-paths")
        try {
            for (locale in listOf("C", "C.UTF-8")) {
                // Through a shell: a JVM cannot name a folder that is not UTF-8 as the working directory of its child.
                val inFolder = listOf(
                    "sh",
                    "-c",
                    "d=\"\$1/\$(printf 'caf\\351')\" && mkdir -p \"\$d\" && cd \"\$d\" && shift && exec \"\$@\"",
                    "sh",
                    "$dir/$locale",
                )
                val run = runToEnd(
                    inFolder + javaCommand(NioRelativeProgram::class, jvmArgs = nativeAccess),
                    environment = mapOf("LANG" to locale, "LC_ALL" to locale),
                )
                assertEquals(0, run.code, run.output)
                assertEquals(listOf("exact", "exact", "exact"), run.printed(), locale)
            }
        } finally {
            deleteTree(dir)
        }
    }

    private fun Ended.printed(): List<String> =
        output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up") }
}

/** Why a test of a path not in UTF-8 checks nothing on Windows, where no such path names an entry. */
private val notWtf8Here: String? =
    if (hostOs == HostOs.Windows) "skipped: Windows holds no name not in WTF-8" else null

/** Why a test that makes a name not in UTF-8 checks nothing on this host, or null where such a name exists. */
private val noSuchNameHere: String? =
    if (hostOs is HostOs.Apple) "skipped: APFS holds no name not in UTF-8" else notWtf8Here

/** [posix] as the host spells it: Windows' nio turns each `/` into `\`. */
private fun hostSpelling(posix: String): String =
    if (hostOs == HostOs.Windows) posix.replace('/', '\\') else posix

class SpelledBytesTest {
    private val big5 = Charset.forName("Big5")

    @Test
    fun `text beyond ASCII is spelled in UTF-8 without a file system call off macOS`() {
        val spelled = "größe".spelledBytesOrNull(Charsets.UTF_8)
        if (hostOs == HostOs.Apple.MacOs) {
            assertNull(spelled)
        } else {
            assertTrue(spelled.contentEquals("größe".toByteArray()))
        }
    }

    @Test
    fun `ASCII text is spelled in Big5 without a file system call`() {
        assertTrue(assertNotNull("a.toml".spelledBytesOrNull(big5)).contentEquals("a.toml".toByteArray()))
    }

    @Test
    fun `text beyond ASCII is spelled in a charset of one byte per character without a file system call off macOS`() {
        val spelled = "café".spelledBytesOrNull(Charsets.ISO_8859_1)
        if (hostOs == HostOs.Apple.MacOs) {
            assertNull(spelled)
        } else {
            assertTrue(spelled.contentEquals(cafe.encodedBytes()))
        }
    }

    @Test
    fun `text a charset of one byte per character reads from two bytes is not spelled`() {
        val ibm874 = Charset.forName("x-IBM874")
        // 0xA0 and 0xE8 both read as U+0E48.
        assertNull(String(byteArrayOf(0xE8.toByte()), ibm874).spelledBytesOrNull(ibm874))
    }

    @Test
    fun `text Big5 reads from two byte sequences is not spelled as the other one`() {
        val held = byteArrayOf(0xA1.toByte(), 0x5A)
        val spelled = String(held, big5).spelledBytesOrNull(big5)
        val hex = spelled?.joinToString(" ") { "%02X".format(it) }
        assertTrue(spelled == null || spelled.contentEquals(held), "spelled $hex")
    }
}
