package com.fromwau.kern.dirs

import com.fromwau.kern.env.MapVariables
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BaseDirsFactoryJvmTest {
    private val xdgDataDirs = listOf(Path("/usr/local/share"), Path("/usr/share"))
    private val xdgConfigDirs = listOf(Path("/etc/xdg"))

    private fun envOf(vararg variables: Pair<String, String>): (String) -> OsString? = mapOf(*variables).lookup()

    private fun mode(bits: String) = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(bits))

    @Test
    fun `current gives the roots a factory with the default layout gives`() {
        assertEquals(BaseDirsFactory().create(), BaseDirs.current())
        assertEquals(BaseDirsFactory(strict = true).create(), BaseDirs.current(strict = true))
    }

    @Test
    fun `linux takes XDG_RUNTIME_DIR only for an existing folder of this user's with no group or other bits`() {
        val scratch = Files.createTempDirectory("kern-dirs")
        try {
            val private = Files.createDirectory(scratch.resolve("private"), mode("rwx------"))
            val open = Files.createDirectory(scratch.resolve("open"))
            // Set after creating, since the umask would narrow a mode given to createDirectory.
            Files.setPosixFilePermissions(open, PosixFilePermissions.fromString("rwxr-xr-x"))
            val link = Files.createSymbolicLink(scratch.resolve("link"), private)
            val file = Files.createFile(scratch.resolve("file"), mode("rwx------"))
            val missing = scratch.resolve("missing")
            val home = "HOME" to "/home/me"

            for (folder in listOf(private, link)) {
                val taken = baseDirFor(HostOs.of("Linux"), envOf(home, "XDG_RUNTIME_DIR" to "$folder"), userHome = null)
                assertEquals(Path("$folder"), taken.assertSuccess().runtimeHome)
            }
            for (folder in listOf(open, file, missing)) {
                val dirs = baseDirFor(HostOs.of("Linux"), envOf(home, "XDG_RUNTIME_DIR" to "$folder"), null).assertSuccess()

                assertNull(dirs.runtimeHome)
                val ignored = IgnoredVariable("XDG_RUNTIME_DIR", OsString("$folder"), IgnoredBecause.NotPrivateFolder)
                assertEquals(listOf(ignored), dirs.ignored)
            }
        } finally {
            Files.walk(scratch).sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
    }

    @Test
    fun `fromXdg with every variable set takes each root and the private runtime folder`() {
        val scratch = Files.createTempDirectory("kern-dirs")
        try {
            val private = Files.createDirectory(scratch.resolve("private"), mode("rwx------"))
            // Set after creating, since the umask may narrow a mode given to createDirectory.
            Files.setPosixFilePermissions(private, PosixFilePermissions.fromString("rwx------"))
            val env = mapOf(
                "HOME" to "/home/me",
                "TMPDIR" to "/scratch/tmp",
                "XDG_CONFIG_HOME" to "/x/config",
                "XDG_DATA_HOME" to "/x/data",
                "XDG_STATE_HOME" to "/x/state",
                "XDG_CACHE_HOME" to "/x/cache",
                "XDG_RUNTIME_DIR" to "$private",
            )

            val expected = BaseDirs(
                home = Path("/home/me"),
                configHome = Path("/x/config"),
                dataHome = Path("/x/data"),
                stateHome = Path("/x/state"),
                cacheHome = Path("/x/cache"),
                tempHome = Path("/scratch/tmp"),
                runtimeHome = Path("$private"),
                dataDirs = xdgDataDirs,
                configDirs = xdgConfigDirs,
            )
            val dirs = BaseDirs.fromXdg(MapVariables(env), accountHome = Path("/home/account"), strict = true)
            assertEquals(Ok(expected), dirs)
        } finally {
            Files.walk(scratch).sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
    }

    @Test
    fun `the runtime folder's owner is matched by user id rather than by user name`() {
        val scratch = Files.createTempDirectory("kern-dirs")
        val userName = System.getProperty("user.name")
        try {
            val private = Files.createDirectory(scratch.resolve("private"), mode("rwx------"))
            System.setProperty("user.name", "someone-else")

            assertTrue(isPrivateFolder(Path("$private")))
        } finally {
            System.setProperty("user.name", userName)
            Files.walk(scratch).sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
    }

    @Test
    fun `a runtime folder whose owner lacks read write or search is not private`() {
        val scratch = Files.createTempDirectory("kern-dirs")
        try {
            for (bits in listOf("r-x------", "-wx------", "rw-------")) {
                val folder = Files.createDirectory(scratch.resolve(bits))
                Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString(bits))

                val private = isPrivateFolder(Path("$folder"))
                // Back to a mode the cleanup can walk.
                Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"))
                assertFalse(private, bits)
            }
        } finally {
            Files.walk(scratch).sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
    }

    @Test
    fun `a runtime folder whose path the JDK refuses is not private`() {
        assertFalse(isPrivateFolder(Path("/run/user/1000\u0000")))
    }
}
