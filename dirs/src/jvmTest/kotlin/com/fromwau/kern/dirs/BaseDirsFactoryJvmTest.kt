package com.fromwau.kern.dirs

import com.fromwau.kern.env.MapVariables
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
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

class BaseDirsFactoryJvmTest {
    private val xdgDataDirs = listOf(Path("/usr/local/share"), Path("/usr/share"))
    private val xdgConfigDirs = listOf(Path("/etc/xdg"))

    private fun envOf(vararg variables: Pair<String, String>): (String) -> OsString? = mapOf(*variables).lookup()

    private fun mode(bits: String) = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(bits))

    /** Windows keeps no owner id or mode bits, so no folder is private there and none is made with a mode. */
    private val windows = hostOs == HostOs.Windows

    /** A folder at [path] with access mode 0700, or on Windows a plain one. */
    private fun privateFolder(path: java.nio.file.Path): java.nio.file.Path {
        if (windows) return Files.createDirectory(path)
        val folder = Files.createDirectory(path, mode("rwx------"))
        // Set after creating, since the umask may narrow a mode given to createDirectory.
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"))
        return folder
    }

    @Test
    fun `current gives the roots a factory with the default layout gives`() {
        assertEquals(BaseDirsFactory().create(), BaseDirs.current())
        assertEquals(BaseDirsFactory(strict = true).create(), BaseDirs.current(strict = true))
    }

    @Test
    fun `linux takes XDG_RUNTIME_DIR only for an existing folder of this user's with no group or other bits`() {
        val scratch = Files.createTempDirectory("kern-dirs")
        try {
            val private = privateFolder(scratch.resolve("private"))
            val file = Files.createFile(scratch.resolve("file"))
            val missing = scratch.resolve("missing")
            val home = "HOME" to absolute("/home/me")
            val taken = mutableListOf<java.nio.file.Path>()
            val refused = mutableListOf(file, missing)
            if (windows) {
                refused.add(private)
            } else {
                val open = Files.createDirectory(scratch.resolve("open"))
                // Set after creating, since the umask would narrow a mode given to createDirectory.
                Files.setPosixFilePermissions(open, PosixFilePermissions.fromString("rwxr-xr-x"))
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"))
                taken.addAll(listOf(private, Files.createSymbolicLink(scratch.resolve("link"), private)))
                refused.add(open)
            }

            for (folder in taken) {
                val taken = baseDirFor(HostOs.of("Linux"), envOf(home, "XDG_RUNTIME_DIR" to "$folder"), userHome = null)
                assertEquals(Path("$folder"), taken.assertSuccess().runtimeHome)
            }
            for (folder in refused) {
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
            val private = privateFolder(scratch.resolve("private"))
            val env = mapOf(
                "HOME" to absolute("/home/me"),
                "TMPDIR" to absolute("/scratch/tmp"),
                "XDG_CONFIG_HOME" to absolute("/x/config"),
                "XDG_DATA_HOME" to absolute("/x/data"),
                "XDG_STATE_HOME" to absolute("/x/state"),
                "XDG_CACHE_HOME" to absolute("/x/cache"),
                "XDG_RUNTIME_DIR" to "$private",
            )

            val roots = BaseDirs(
                home = absolutePath("/home/me"),
                configHome = absolutePath("/x/config"),
                dataHome = absolutePath("/x/data"),
                stateHome = absolutePath("/x/state"),
                cacheHome = absolutePath("/x/cache"),
                tempHome = absolutePath("/scratch/tmp"),
                dataDirs = xdgDataDirs,
                configDirs = xdgConfigDirs,
            )
            val variables = MapVariables(env)
            if (windows) {
                val dirs = BaseDirs.fromXdg(variables, accountHome = absolutePath("/home/account"))
                val ignored = IgnoredVariable("XDG_RUNTIME_DIR", OsString("$private"), IgnoredBecause.NotPrivateFolder)
                assertEquals(Ok(roots.copy(ignored = listOf(ignored))), dirs)
                return
            }
            val dirs = BaseDirs.fromXdg(variables, accountHome = absolutePath("/home/account"), strict = true)
            assertEquals(Ok(roots.copy(runtimeHome = Path("$private"))), dirs)
        } finally {
            Files.walk(scratch).sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
    }

    @Test
    fun `the runtime folder's owner is matched by user id rather than by user name`() {
        val scratch = Files.createTempDirectory("kern-dirs")
        val userName = System.getProperty("user.name")
        try {
            val private = privateFolder(scratch.resolve("private"))
            System.setProperty("user.name", "someone-else")

            assertEquals(!windows, isPrivateFolder(Path("$private")))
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
                if (!windows) Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString(bits))

                val private = isPrivateFolder(Path("$folder"))
                // Back to a mode the cleanup can walk.
                if (!windows) Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"))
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
