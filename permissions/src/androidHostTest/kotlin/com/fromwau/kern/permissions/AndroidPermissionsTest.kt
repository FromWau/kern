package com.fromwau.kern.permissions

import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.CountingDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidPermissionsTest {
    private class Phone(
        asksIn: CoroutineDispatcher,
        deviceSdk: Int = 37,
        targetSdk: Int = 37,
        held: Set<String> = emptySet(),
        val undefined: Set<String> = emptySet(),
        activity: Boolean = true,
        asked: Set<String> = emptySet(),
        dispatcher: CoroutineDispatcher = asksIn,
    ) {
        val held = held.toMutableSet()
        val asked = asked.toMutableSet()
        val shown = mutableListOf<List<String>>()
        val permissions: AndroidPermissions = AndroidPermissions(
            deviceSdk = deviceSdk,
            targetSdk = targetSdk,
            holds = { it in this.held || it in undefined },
            defines = { it !in undefined },
            hasActivity = { activity },
            show = {
                shown += it
                permissions.launched()
            },
            askedBefore = object : AskedBefore {
                override fun asked(permission: Permission) = permission.id in this@Phone.asked

                override fun record(permission: Permission) {
                    this@Phone.asked += permission.id
                }
            },
            asksIn = asksIn,
            dispatcher = dispatcher,
        )
    }

    private val TestScope.asksIn: CoroutineDispatcher get() = StandardTestDispatcher(testScheduler)

    @Test
    fun `a permission held in full answers without a dialog`() = runTest {
        val phone = Phone(asksIn, held = setOf("android.permission.CAMERA"))

        assertEquals(Granted.Fully, phone.permissions.request(Permission.Camera).assertSuccess())
        assertEquals(emptyList(), phone.shown)
    }

    @Test
    fun `a grant is read with no Activity attached`() = runTest {
        val phone = Phone(asksIn, held = setOf("android.permission.CAMERA"), activity = false)

        assertEquals(Granted.Fully, phone.permissions.granted(Permission.Camera))
        assertNull(phone.permissions.granted(Permission.Notifications))
    }

    @Test
    fun `a permission held in full answers with no Activity attached`() = runTest {
        val phone = Phone(asksIn, held = setOf("android.permission.CAMERA"), activity = false)

        assertEquals(Granted.Fully, phone.permissions.request(Permission.Camera).assertSuccess())
        assertEquals(emptyList(), phone.shown)
    }

    @Test
    fun `a permission not held answers NoActivity at once with no Activity attached`() = runTest {
        val phone = Phone(asksIn, activity = false)
        val answer = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        assertTrue(answer.isCompleted)
        answer.await().assertError { it == NotGranted.NoActivity }
        assertEquals(emptyList(), phone.shown)
    }

    @Test
    fun `a permission the system does not define is granted without a dialog`() = runTest {
        val phone = Phone(asksIn, undefined = setOf("android.permission.OTHER_SENSORS"))

        assertEquals(Granted.Fully, phone.permissions.granted(Permission.Sensors))
        assertEquals(Granted.Fully, phone.permissions.request(Permission.Sensors).assertSuccess())
        assertEquals(emptyList(), phone.shown)
    }

    @Test
    fun `a grant in the dialog answers granted`() = runTest {
        val phone = Phone(asksIn)
        val answer = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        phone.held += "android.permission.CAMERA"
        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = false))

        assertEquals(Granted.Fully, answer.await().assertSuccess())
        assertEquals(listOf(listOf("android.permission.CAMERA")), phone.shown)
    }

    @Test
    fun `a denial Android would ask again for answers Denied`() = runTest {
        val phone = Phone(asksIn)
        val answer = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = true))

        answer.await().assertError { it == NotGranted.Denied }
    }

    @Test
    fun `a first dialog closed with Back answers Denied`() = runTest {
        val phone = Phone(asksIn)
        val answer = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = false))

        answer.await().assertError { it == NotGranted.Denied }
    }

    @Test
    fun `a first refusal answers Denied and is remembered as asked`() = runTest {
        val phone = Phone(asksIn)
        val answer = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = true))

        answer.await().assertError { it == NotGranted.Denied }
        assertEquals(setOf("camera"), phone.asked)
    }

    @Test
    fun `the file of permissions asked for before is read and written on the dispatcher given`() = runTest {
        val io = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val phone = Phone(asksIn, dispatcher = io)
        val answer = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = true))

        answer.await().assertError { it == NotGranted.Denied }
        assertEquals(setOf("camera"), phone.asked)
        // Once to read whether it was asked before, once to record the dialog that launched.
        assertEquals(2, io.dispatched)
    }

    @Test
    fun `a second refusal Android would not ask again for answers OnlyInSettings`() = runTest {
        val phone = Phone(asksIn)
        val first = async { phone.permissions.request(Permission.Camera) }
        runCurrent()
        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = true))
        first.await().assertError { it == NotGranted.Denied }

        val second = async { phone.permissions.request(Permission.Camera) }
        runCurrent()
        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = false))

        second.await().assertError { it == NotGranted.OnlyInSettings }
    }

    @Test
    fun `a refusal Android would not ask again for after an earlier run asked answers OnlyInSettings`() = runTest {
        val phone = Phone(asksIn, asked = setOf("camera"))
        val answer = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = false))

        answer.await().assertError { it == NotGranted.OnlyInSettings }
    }

    @Test
    fun `no Activity to show the dialog in answers NoActivity`() = runTest {
        val phone = Phone(asksIn)
        val answer = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        phone.permissions.answered(DialogAnswer.NoActivity)

        answer.await().assertError { it == NotGranted.NoActivity }
    }

    @Test
    fun `photos granted in part ask again for every name`() = runTest {
        val phone = Phone(asksIn, held = setOf("android.permission.READ_MEDIA_VISUAL_USER_SELECTED"))
        val answer = async { phone.permissions.request(Permission.PhotosAndVideos) }
        runCurrent()

        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = false))

        assertEquals(Granted.Partly, answer.await().assertSuccess())
        assertEquals(
            listOf(
                listOf(
                    "android.permission.READ_MEDIA_IMAGES",
                    "android.permission.READ_MEDIA_VIDEO",
                    "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
                ),
            ),
            phone.shown,
        )
    }

    @Test
    fun `the dialog leaves out a name the system does not define`() = runTest {
        val phone = Phone(asksIn, undefined = setOf("android.permission.OTHER_SENSORS"))
        val cameraAndSensors = object : Permission {
            override val id = "camera-and-sensors"

            override fun androidNames(sdk: Int) =
                listOf("android.permission.CAMERA", "android.permission.OTHER_SENSORS")
        }
        val answer = async { phone.permissions.request(cameraAndSensors) }
        runCurrent()

        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = true))

        answer.await().assertError { it == NotGranted.Denied }
        assertEquals(listOf(listOf("android.permission.CAMERA")), phone.shown)
    }

    @Test
    fun `names follow the older of the phone's version and the app's target`() = runTest {
        val phone = Phone(asksIn, targetSdk = 32, held = setOf("android.permission.READ_EXTERNAL_STORAGE"))

        assertEquals(Granted.Fully, phone.permissions.granted(Permission.PhotosAndVideos))
    }

    // Android gives an app targeting 32 or lower the notification permission too, and the user can deny it.
    @Test
    fun `notifications follow the phone's version for an app targeting an older one`() = runTest {
        val phone = Phone(asksIn, targetSdk = 32)
        assertNull(phone.permissions.granted(Permission.Notifications))

        val answer = async { phone.permissions.request(Permission.Notifications) }
        runCurrent()
        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = false))

        answer.await().assertError { it == NotGranted.Denied }
        assertEquals(listOf(listOf("android.permission.POST_NOTIFICATIONS")), phone.shown)
    }

    @Test
    fun `requests for one permission while its dialog is open share one dialog`() = runTest {
        val phone = Phone(asksIn)
        val downloads = List(5) { async { phone.permissions.request(Permission.Camera) } }
        runCurrent()

        phone.held += "android.permission.CAMERA"
        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = false))

        assertEquals(List(5) { Granted.Fully }, downloads.map { it.await().assertSuccess() })
        assertEquals(listOf(listOf("android.permission.CAMERA")), phone.shown)
    }

    @Test
    fun `a request reads the grant again when its turn comes`() = runTest {
        val phone = Phone(asksIn)
        val notifications = async { phone.permissions.request(Permission.Notifications) }
        val camera = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        phone.held += "android.permission.CAMERA"
        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = true))
        runCurrent()

        notifications.await().assertError { it == NotGranted.Denied }
        assertEquals(Granted.Fully, camera.await().assertSuccess())
        assertEquals(listOf(listOf("android.permission.POST_NOTIFICATIONS")), phone.shown)
    }

    @Test
    fun `cancelling one of two requests for a permission leaves its dialog for the other`() = runTest {
        val phone = Phone(asksIn)
        val first = async { phone.permissions.request(Permission.Camera) }
        val second = async { phone.permissions.request(Permission.Camera) }
        runCurrent()

        first.cancel()
        runCurrent()
        phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = true))

        second.await().assertError { it == NotGranted.Denied }
        assertEquals(listOf(listOf("android.permission.CAMERA")), phone.shown)
    }

    @Test
    fun `grants emits the grant now`() = runTest {
        val phone = Phone(asksIn, held = setOf("android.permission.CAMERA"))

        assertEquals(listOf(Granted.Fully), grantsSeen(phone, Permission.Camera) {})
        assertEquals(listOf<Granted?>(null), grantsSeen(phone, Permission.Notifications) {})
    }

    @Test
    fun `grants emits again when the grant changed and an Activity started`() = runTest {
        val phone = Phone(asksIn)

        val seen = grantsSeen(phone, Permission.Camera) {
            phone.held += "android.permission.CAMERA"
            phone.permissions.started()
            runCurrent()
            phone.held -= "android.permission.CAMERA"
            phone.permissions.started()
        }

        assertEquals(listOf(null, Granted.Fully, null), seen)
    }

    @Test
    fun `grants emits after a dialog was answered granted`() = runTest {
        val phone = Phone(asksIn)

        val seen = grantsSeen(phone, Permission.Camera) {
            val answer = async { phone.permissions.request(Permission.Camera) }
            runCurrent()
            phone.held += "android.permission.CAMERA"
            phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = false))
            answer.await().assertSuccess()
        }

        assertEquals(listOf(null, Granted.Fully), seen)
    }

    @Test
    fun `grants stays quiet when nothing changed`() = runTest {
        val phone = Phone(asksIn)

        val seen = grantsSeen(phone, Permission.Camera) {
            phone.permissions.started()
            runCurrent()
            val answer = async { phone.permissions.request(Permission.Camera) }
            runCurrent()
            phone.permissions.answered(DialogAnswer.Answered(mayAskAgain = true))
            answer.await().assertError { it == NotGranted.Denied }
        }

        assertEquals(listOf<Granted?>(null), seen)
    }

    /** What [phone]'s grants of [permission] emitted while [events] ran. */
    private suspend fun TestScope.grantsSeen(
        phone: Phone,
        permission: Permission,
        events: suspend TestScope.() -> Unit,
    ): List<Granted?> {
        val seen = mutableListOf<Granted?>()
        val collecting = launch { phone.permissions.grants(permission).toList(seen) }
        runCurrent()
        events()
        runCurrent()
        collecting.cancel()
        return seen
    }
}
