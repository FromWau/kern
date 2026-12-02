package com.fromwau.kern.exec

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Where kern's spawn helper is written for this user, and why one cannot be used. */
class SpawnHelperJvmTest {
    private val cache = Files.createTempDirectory("kern-helper-test")
    private val helper = "kern's spawn helper, as the jar holds it".encodeToByteArray()

    @AfterTest
    fun cleanUp() {
        cache.toFile().walkBottomUp().forEach {
            it.setWritable(true)
            it.delete()
        }
    }

    private fun Path.permissions(): String = PosixFilePermissions.toString(Files.getPosixFilePermissions(this))

    @Test
    fun `the helper is written once for this user with owner-only permissions and then reused`() {
        val first = spawnHelperIn(cache, helper).assertSuccess()
        val again = spawnHelperIn(cache, helper).assertSuccess()

        assertEquals(first, again)
        assertContentEquals(helper, first.readBytes())
        assertEquals("r-x------", first.permissions())
        assertEquals("rwx------", first.parent.permissions())
        assertEquals(listOf(first), first.parent.listDirectoryEntries())
    }

    @Test
    fun `the helper refuses a start of another protocol version before running anything`() {
        val jarHelper = ExecError::class.java.classLoader.getResourceAsStream(SPAWN_HELPER_RESOURCE)!!
            .use { it.readBytes() }
        val written = spawnHelperIn(cache, jarHelper).assertSuccess()

        val run = ProcessBuilder(written.toString(), "99", "3").redirectErrorStream(true).start()
        val said = run.inputStream.bufferedReader().readText()

        assertEquals(SPAWN_HELPER_REFUSED, run.waitFor())
        assertEquals("kern spawn helper: speaks protocol $SPAWN_HELPER_PROTOCOL, asked for 99\n", said)
    }

    @Test
    fun `writing the helper removes the helpers of other kern versions beside it`() {
        val folder = cache.resolve("kern/exec").createDirectories()
        val stale = folder.resolve("spawn-helper-0123456789abcdef")
        stale.writeBytes("an older kern's helper".encodeToByteArray())
        Files.setPosixFilePermissions(stale, PosixFilePermissions.fromString("r-x------"))

        val written = spawnHelperIn(cache, helper).assertSuccess()

        assertEquals(listOf(written), folder.listDirectoryEntries())
    }

    @Test
    fun `a jar without the helper is Unsupported`() {
        val answer = spawnHelperIn(cache, null)

        assertEquals(Err(ExecError.Unsupported("this jar holds no spawn helper for x86_64 Linux")), answer)
    }

    @Test
    fun `a cache folder that cannot be written is Unsupported naming it`() {
        Files.setPosixFilePermissions(cache, PosixFilePermissions.fromString("r-x------"))

        val answer = spawnHelperIn(cache, helper)

        val reason = (answer as Err).error.let { (it as ExecError.Unsupported).reason }
        val folder = cache.resolve("kern/exec")
        assertEquals(true, reason.startsWith("the spawn helper could not be written to $folder"), reason)
    }

    @Test
    fun `a file at the helper's name with other content is Unsupported and left as it is`() {
        val written = spawnHelperIn(cache, helper).assertSuccess()
        Files.setPosixFilePermissions(written, PosixFilePermissions.fromString("rw-------"))
        written.writeBytes("other".encodeToByteArray())

        val answer = spawnHelperIn(cache, helper)

        assertEquals(Err(ExecError.Unsupported("$written does not hold this kern's spawn helper")), answer)
        assertContentEquals("other".encodeToByteArray(), written.readBytes())
    }
}
