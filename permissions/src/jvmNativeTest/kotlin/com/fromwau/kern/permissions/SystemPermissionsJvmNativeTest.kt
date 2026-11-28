package com.fromwau.kern.permissions

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.exists
import com.fromwau.kern.fs.readText
import com.fromwau.kern.fs.test.LeftoverKind
import com.fromwau.kern.fs.test.leaveLeftover
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SystemPermissionsJvmNativeTest {
    private val root = scratchDir()
    private val dirs = AppDirs(
        config = root / "config",
        data = root / "data",
        state = root / "state",
        cache = root / "cache",
        temp = root / "temp",
    )
    private val record = dirs.config / "permissions.json"

    /** A prompt that answers each ask with the next of [answers], the last one repeating. */
    private class Prompt(vararg answers: Consent) {
        private val answers = answers.toList()
        val asked = mutableListOf<Permission>()

        suspend fun ask(permission: Permission): Consent {
            asked += permission
            return answers[minOf(asked.size - 1, answers.lastIndex)]
        }
    }

    private fun TestScope.permissions(
        prompt: Prompt,
        settings: (() -> Unit)? = null,
    ) = permissions(prompt::ask, settings)

    private fun TestScope.permissions(
        ask: suspend (Permission) -> Consent,
        settings: (() -> Unit)? = null,
    ): SystemPermissions {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return SystemPermissions(dirs, ask, settings, asksIn = dispatcher, dispatcher = dispatcher)
    }

    private fun recordedIds(key: String): List<String> {
        val text = record.readText().assertSuccess()
        val ids = (Json.parseToJsonElement(text) as JsonObject).getValue(key).jsonArray
        return ids.map { (it as JsonPrimitive).content }
    }

    @Test
    fun `a permission with no record is not granted`() = runTest {
        assertNull(permissions(Prompt(Consent.Always)).granted(Permission.Camera))
    }

    @Test
    fun `allowing once grants that request alone and records nothing`() = runTest {
        val prompt = Prompt(Consent.Once)
        val permissions = permissions(prompt)

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertNull(permissions.granted(Permission.Camera))
        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())

        assertEquals(listOf<Permission>(Permission.Camera, Permission.Camera), prompt.asked)
        assertFalse(record.exists())
    }

    @Test
    fun `always grants from then on without asking and is remembered`() = runTest {
        val prompt = Prompt(Consent.Always)
        val permissions = permissions(prompt)

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertEquals(Granted.Fully, permissions.granted(Permission.Camera))
        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())

        assertEquals(listOf<Permission>(Permission.Camera), prompt.asked)
        assertEquals(Granted.Fully, permissions(Prompt(Consent.Deny)).granted(Permission.Camera))
        assertEquals(listOf("camera"), recordedIds("granted"))
    }

    @Test
    fun `deny answers OnlyInSettings from then on without asking and is remembered`() = runTest {
        val prompt = Prompt(Consent.Deny)
        val permissions = permissions(prompt)

        permissions.request(Permission.Network).assertError { it == NotGranted.OnlyInSettings }
        assertNull(permissions.granted(Permission.Network))
        permissions.request(Permission.Network).assertError { it == NotGranted.OnlyInSettings }

        assertEquals(listOf<Permission>(Permission.Network), prompt.asked)
        val later = Prompt(Consent.Always)
        permissions(later).request(Permission.Network).assertError { it == NotGranted.OnlyInSettings }
        assertEquals(emptyList(), later.asked)
        assertEquals(listOf("network"), recordedIds("revoked"))
    }

    @Test
    fun `requiring runs the work once the prompt answers always`() = runTest {
        val permissions = permissions(Prompt(Consent.Always))

        assertEquals("photo", permissions.requiring(Permission.Camera) { "photo" }.assertSuccess())
    }

    @Test
    fun `ids the app does not know are kept when the record is rewritten`() = runTest {
        record.writeText("""{"granted":["com.example.contacts"],"revoked":["com.example.location"]}""")
            .assertSuccess()

        permissions(Prompt(Consent.Always)).request(Permission.Camera).assertSuccess()

        assertEquals(listOf("com.example.contacts", "camera"), recordedIds("granted"))
        assertEquals(listOf("com.example.location"), recordedIds("revoked"))
    }

    @Test
    fun `a record that is not JSON counts as empty`() = runTest {
        record.writeText("granted: camera").assertSuccess()
        val prompt = Prompt(Consent.Always)
        val permissions = permissions(prompt)

        assertNull(permissions.granted(Permission.Camera))
        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertEquals(listOf<Permission>(Permission.Camera), prompt.asked)
        assertEquals(listOf("camera"), recordedIds("granted"))
    }

    @Test
    fun `a record that cannot be read counts as empty`() = runTest {
        record.createDirectories().assertSuccess()

        assertNull(permissions(Prompt(Consent.Always)).granted(Permission.Camera))
    }

    @Test
    fun `an answer that cannot be written is given but not remembered`() = runTest {
        root.createDirectories().assertSuccess()
        dirs.config.writeText("a file where the config folder belongs").assertSuccess()
        val prompt = Prompt(Consent.Always, Consent.Deny, Consent.Always)
        val permissions = permissions(prompt)

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertNull(permissions.granted(Permission.Camera))
        permissions.request(Permission.Camera).assertError { it == NotGranted.OnlyInSettings }
        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())

        assertEquals(3, prompt.asked.size)
    }

    @Test
    fun `recorded answers always or deny for each permission with a record`() = runTest {
        val permissions = permissions(Prompt(Consent.Always, Consent.Deny, Consent.Once))
        permissions.request(Permission.Camera).assertSuccess()
        permissions.request(Permission.Network).assertError { true }
        permissions.request(Permission.Sensors).assertSuccess()

        assertEquals(
            mapOf<Permission, Consent>(Permission.Camera to Consent.Always, Permission.Network to Consent.Deny),
            permissions.recorded(Permission.Camera, Permission.Network, Permission.Sensors, Permission.BodySensors),
        )
    }

    @Test
    fun `forget drops the record so the next request asks again`() = runTest {
        val prompt = Prompt(Consent.Deny, Consent.Always)
        val permissions = permissions(prompt)
        permissions.request(Permission.Camera).assertError { true }

        permissions.forget(Permission.Camera).assertSuccess()

        assertEquals(emptyMap(), permissions.recorded(Permission.Camera))
        assertEquals(emptyList(), recordedIds("revoked"))
        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertEquals(2, prompt.asked.size)
    }

    @Test
    fun `forgetting a permission with no record writes nothing`() = runTest {
        permissions(Prompt(Consent.Always)).forget(Permission.Camera).assertSuccess()

        assertFalse(record.exists())
    }

    @Test
    fun `a forget that cannot be written keeps the record and answers why`() = runTest {
        record.writeText("""{"granted":["camera"],"revoked":[]}""").assertSuccess()
        val permissions = permissions(Prompt(Consent.Deny))
        assertEquals(Granted.Fully, permissions.granted(Permission.Camera))
        record.leaveLeftover(LeftoverKind.Backup)

        permissions.forget(Permission.Camera).assertError { it is FileError.PendingBackup }

        assertEquals(Granted.Fully, permissions.granted(Permission.Camera))
    }

    @Test
    fun `grants follows always and forget and skips once`() = runTest {
        val permissions = permissions(Prompt(Consent.Once, Consent.Always))
        val seen = mutableListOf<Granted?>()
        val collecting = launch { permissions.grants(Permission.Camera).toList(seen) }
        runCurrent()

        permissions.request(Permission.Camera).assertSuccess()
        runCurrent()
        permissions.request(Permission.Camera).assertSuccess()
        runCurrent()
        permissions.forget(Permission.Camera).assertSuccess()
        runCurrent()
        collecting.cancel()

        assertEquals(listOf(null, Granted.Fully, null), seen)
    }

    @Test
    fun `grants follows deny`() = runTest {
        record.writeText("""{"granted":["camera"],"revoked":[]}""").assertSuccess()
        val permissions = permissions(Prompt(Consent.Deny))
        val seen = mutableListOf<Granted?>()
        val collecting = launch { permissions.grants(Permission.Camera).toList(seen) }
        runCurrent()

        permissions.forget(Permission.Camera).assertSuccess()
        permissions.request(Permission.Camera).assertError { it == NotGranted.OnlyInSettings }
        runCurrent()
        collecting.cancel()

        assertEquals(listOf(Granted.Fully, null), seen)
        assertEquals(listOf("camera"), recordedIds("revoked"))
    }

    @Test
    fun `requests for one permission while its prompt is open share it`() = runTest {
        val answer = CompletableDeferred<Consent>()
        val asked = mutableListOf<Permission>()
        val permissions = permissions(
            { permission ->
                asked += permission
                answer.await()
            },
        )
        val downloads = List(5) { async { permissions.request(Permission.Network) } }
        runCurrent()

        answer.complete(Consent.Once)

        assertEquals(List(5) { Granted.Fully }, downloads.map { it.await().assertSuccess() })
        assertEquals(listOf<Permission>(Permission.Network), asked)
    }

    @Test
    fun `one prompt shows at a time in the order the requests came`() = runTest {
        val answers = mutableListOf<CompletableDeferred<Consent>>()
        val asked = mutableListOf<Permission>()
        val permissions = permissions(
            { permission ->
                asked += permission
                CompletableDeferred<Consent>().also(answers::add).await()
            },
        )
        val camera = async { permissions.request(Permission.Camera) }
        val network = async { permissions.request(Permission.Network) }
        runCurrent()

        assertEquals(listOf<Permission>(Permission.Camera), asked)
        answers[0].complete(Consent.Always)
        runCurrent()
        assertEquals(listOf<Permission>(Permission.Camera, Permission.Network), asked)
        answers[1].complete(Consent.Deny)

        assertEquals(Granted.Fully, camera.await().assertSuccess())
        network.await().assertError { it == NotGranted.OnlyInSettings }
    }

    @Test
    fun `a prompt every request left still runs and its answer is remembered`() = runTest {
        val answer = CompletableDeferred<Consent>()
        val permissions = permissions({ answer.await() })
        val request = async { permissions.request(Permission.Camera) }
        runCurrent()

        request.cancel()
        runCurrent()
        answer.complete(Consent.Always)
        runCurrent()

        assertEquals(Granted.Fully, permissions.granted(Permission.Camera))
    }

    @Test
    fun `a throw from the prompt reaches the request and the next request is asked`() = runTest {
        val prompt = Prompt(Consent.Always)
        var first = true
        val permissions = permissions(
            { permission ->
                if (first) {
                    first = false
                    throw IllegalStateException("no window")
                }
                prompt.ask(permission)
            },
        )

        assertFailsWith<IllegalStateException> { permissions.request(Permission.Camera) }
        assertNull(permissions.granted(Permission.Camera))
        assertFalse(record.exists())

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertEquals(listOf<Permission>(Permission.Camera), prompt.asked)
    }

    /** A prompt whose first ask times out, and whose later asks answer [then]. */
    private fun timingOutOnce(then: Prompt): suspend (Permission) -> Consent {
        var first = true
        return { permission ->
            if (first) {
                first = false
                withTimeout(1.seconds) { awaitCancellation() }
            }
            then.ask(permission)
        }
    }

    @Test
    fun `a prompt that times out answers Denied and the next request is asked`() = runTest {
        val prompt = Prompt(Consent.Always)
        val permissions = permissions(timingOutOnce(then = prompt))

        permissions.request(Permission.Camera).assertError { it == NotGranted.Denied }

        assertTrue(isActive)
        assertNull(permissions.granted(Permission.Camera))
        assertFalse(record.exists())
        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertEquals(listOf<Permission>(Permission.Camera), prompt.asked)
    }

    @Test
    fun `requiring with a prompt that times out answers Denied`() = runTest {
        val permissions = permissions(timingOutOnce(then = Prompt(Consent.Always)))

        val error = permissions.requiring(Permission.Camera) { "photo" }.assertError<RequiringError>()

        assertEquals(RequiringError(setOf(Permission.Camera), mapOf(Permission.Camera to NotGranted.Denied)), error)
    }

    @Test
    fun `two instances on one record keep each other's answers`() = runTest {
        val camera = permissions(Prompt(Consent.Always))
        val network = permissions(Prompt(Consent.Deny))
        assertNull(network.granted(Permission.Camera))

        camera.request(Permission.Camera).assertSuccess()
        network.request(Permission.Network).assertError { it == NotGranted.OnlyInSettings }

        assertEquals(listOf("camera"), recordedIds("granted"))
        assertEquals(listOf("network"), recordedIds("revoked"))
        assertEquals(
            mapOf<Permission, Consent>(Permission.Camera to Consent.Always, Permission.Network to Consent.Deny),
            permissions(Prompt(Consent.Once)).recorded(Permission.Camera, Permission.Network),
        )
    }

    @Test
    fun `a forget keeps the answers another instance remembered since`() = runTest {
        val camera = permissions(Prompt(Consent.Always))
        val network = permissions(Prompt(Consent.Deny))
        network.request(Permission.Network).assertError { it == NotGranted.OnlyInSettings }
        camera.request(Permission.Camera).assertSuccess()

        network.forget(Permission.Network).assertSuccess()

        assertEquals(listOf("camera"), recordedIds("granted"))
        assertEquals(emptyList(), recordedIds("revoked"))
        assertEquals(
            mapOf<Permission, Consent>(Permission.Camera to Consent.Always),
            network.recorded(Permission.Camera),
        )
    }

    @Test
    fun `open settings calls the app's settings`() = runTest {
        var opened = 0
        val permissions = permissions(Prompt(Consent.Always), settings = { opened++ })

        permissions.openSettings().assertSuccess()

        assertEquals(1, opened)
    }

    @Test
    fun `without settings there is no settings page to open`() = runTest {
        permissions(Prompt(Consent.Always)).openSettings().assertError { it == SettingsError.NoSettingsPage }
    }
}
