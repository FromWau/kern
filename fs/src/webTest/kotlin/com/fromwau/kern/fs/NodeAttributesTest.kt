@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.io.writeString

private const val USER_ATTRIBUTE = "user.kern-test"

// The ACL setfacl gives a file with the user 65534, nobody, allowed to read and write it.
private const val NAMED_USER_ENTRY = "u:65534:rw"

/** The attributes the setfattr and setfacl tools set and read, so the check never goes through the code under test. */
class NodeAttributesTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `an Auto write on Linux renames a file with a user attribute and keeps it`() {
        if (hostOs != HostOs.Linux) return println("skipped: extended attributes are copied on Linux only")
        val file = (dir / "a.toml").writeRaw("old")
        if (!runs("setfattr", "-n", USER_ATTRIBUTE, "-v", "0x010203", file.toString())) {
            return println("skipped: setfattr is missing or $dir takes no $USER_ATTRIBUTE")
        }
        val before = file.fileKey()

        assertEquals(Ok(WriteWay.Renamed), file.writeText("new").way())

        assertEquals("new", file.readRaw())
        assertNotEquals(before, file.fileKey())
        val attribute = output("getfattr", "--absolute-names", "-e", "hex", "-n", USER_ATTRIBUTE, file.toString())
        assertEquals("$USER_ATTRIBUTE=0x010203", attribute.lines().last())
    }

    @Test
    fun `an Auto write on Linux renames a file with a named ACL entry and keeps the ACL`() {
        if (hostOs != HostOs.Linux) return println("skipped: extended attributes are copied on Linux only")
        val file = (dir / "a.toml").writeRaw("old")
        if (!runs("setfacl", "-m", NAMED_USER_ENTRY, file.toString())) {
            return println("skipped: setfacl is missing or $dir takes no ACL")
        }
        val acl = output("getfacl", "--omit-header", "--numeric", file.toString())

        assertEquals(Ok(WriteWay.Renamed), file.writeText("new").way())

        assertEquals(acl, output("getfacl", "--omit-header", "--numeric", file.toString()))
    }

    @Test
    fun `the backup of a file with an ACL on Linux is for its owner alone`() {
        if (hostOs != HostOs.Linux) return println("skipped: extended attributes are copied on Linux only")
        val file = (dir / "a.toml").writeRaw("old")
        if (!runs("setfacl", "-m", NAMED_USER_ENTRY, file.toString())) {
            return println("skipped: setfacl is missing or $dir takes no ACL")
        }
        var backupPermissions: Permissions? = null

        file.write(WriteMode.InPlace) { sink ->
            val backup = fileCalls.list(dir).single { it.nameOrEmpty().endsWithText(".bak") }
            backupPermissions = backup.permissions().assertSuccess()
            sink.writeString("new")
        }.assertSuccess()

        assertEquals(Permissions(OWNER_READ_WRITE), backupPermissions)
        assertEquals("new", file.readRaw())
    }

    @Test
    fun `an Auto write on Linux of a file with no attributes renames`() {
        if (hostOs != HostOs.Linux) return println("skipped: extended attributes are copied on Linux only")
        val file = (dir / "a.toml").writeRaw("old")

        assertEquals(Ok(WriteWay.Renamed), file.writeText("new").way())
    }
}

private fun runs(vararg command: String): Boolean = spawn(command.toList().toJsStrings()).status == 0

private fun output(vararg command: String): String {
    val run = spawn(command.toList().toJsStrings())
    check(run.status == 0) { "${command.first()} failed: ${run.stderr}" }
    return run.stdout.trim()
}

private fun List<String>.toJsStrings(): JsArray<JsString> = JsArray<JsString>().also { array ->
    forEachIndexed { index, word -> array[index] = word.toJsString() }
}

private external interface SpawnResult : JsAny {
    val status: Int?
    val stdout: String
    val stderr: String
}

private fun spawn(command: JsArray<JsString>): SpawnResult = js(
    """process.getBuiltinModule('child_process')
        .spawnSync(command[0], command.slice(1), { encoding: 'utf8', timeout: 20000 })""",
)
