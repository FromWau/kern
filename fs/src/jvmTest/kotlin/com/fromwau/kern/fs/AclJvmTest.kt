package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.io
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import org.junit.jupiter.api.Assumptions.assumeTrue

private const val NAMED_ENTRY = "user:nobody:r--"

class AclJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    /** Runs [block] on a file with a named ACL entry, on Linux, where `setfacl` gives this file system one. */
    private fun withAcl(block: (Path) -> Unit) {
        assumeTrue(System.getProperty("os.name") == "Linux", "POSIX ACLs are Linux's")
        val file = (dir / "a.toml").writeRaw("old")
        assumeTrue(run("setfacl", "-m", "u:nobody:r", file.toString()) != null, "$dir takes no ACL")
        block(file)
    }

    @Test
    fun `an Auto write of a file with a named ACL entry renames and keeps the ACL`() = withAcl { file ->
        assertEquals(Ok(WriteWay.Renamed), file.writeText("new").way())

        assertEquals("new", file.readRaw())
        assertTrue(NAMED_ENTRY in file.acl(), file.acl().toString())
    }

    @Test
    fun `a Replace write of a file with a named ACL entry renames and keeps the ACL`() = withAcl { file ->
        assertEquals(Ok(WriteWay.Renamed), file.writeText("new", WriteMode.Replace).way())

        assertTrue(NAMED_ENTRY in file.acl(), file.acl().toString())
    }

    @Test
    fun `the backup of a file with an ACL is for its owner alone`() = withAcl { file ->
        var backupMode: String? = null

        file.write(WriteMode.InPlace) { sink ->
            val backup = SystemFileSystem
                .list(dir.io)
                .map { it.toKernPath() }
                .single { it.nameOrEmpty().endsWithText(".bak") }
            backupMode = PosixFilePermissions.toString(Files.getPosixFilePermissions(Paths.get(backup.toString())))
            sink.writeString("new")
        }.assertSuccess()

        assertEquals("rw-------", backupMode)
        assertEquals("new", file.readRaw())
    }
}

/** The entries `getfacl` lists for this file, without its header. */
private fun Path.acl(): List<String> =
    checkNotNull(run("getfacl", "--omit-header", "--absolute-names", toString())).lines().filter { it.isNotBlank() }

/** What [command] printed, or null where it failed. */
private fun run(vararg command: String): String? {
    val process = ProcessBuilder(*command).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    check(process.waitFor(10, TimeUnit.SECONDS)) { "${command.first()} did not end" }
    return output.takeIf { process.exitValue() == 0 }
}
