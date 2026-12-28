package com.fromwau.kern.process

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.fail

class InstallationTest {
    @Test
    fun aPlatformInstallThatThrowsLetsALaterCallInstall() {
        var calls = 0
        val installation = Installation(
            installStop = { fail("installed a stop") },
            installHandler = {
                calls++
                if (calls == 1) throw IllegalStateException("the platform refused")
                Ok(Unit)
            },
            // With nothing else installing, waiting could only spin forever.
            onWait = { fail("the later call waited for an install that had already ended") },
        )

        assertFailsWith<IllegalStateException> { installation.install(exitCode = null) {} }
        assertEquals<EmptyResult<ShutdownError>>(Ok(Unit), installation.install(exitCode = null) {})
    }

    @Test
    fun withoutAnExitCodeTheProcessEndsAsTheUnhandledRequestWould() {
        assertNull(exitCodeAfterHandling(exitCode = null, ShutdownRequest.Terminate))
    }

    @Test
    fun systemShutdownSourceIsOneSharedObject() {
        assertSame(systemShutdownSource(), systemShutdownSource())
    }

    @Test
    fun aHandlerThatThrowsEndsAsTheUnhandledRequestWouldEvenWithAnExitCodeGivenAtInstall() {
        val thrown = IllegalStateException("handler")
        // Not the real report, which on Android ends the test app, as an uncaught exception does there.
        val reported = mutableListOf<Throwable>()

        assertNull(exitCodeAfterHandling(exitCode = 0, ShutdownRequest.Terminate, reported::add) { throw thrown })

        assertEquals(listOf<Throwable>(thrown), reported)
    }

    @Test
    fun anExitCodeOutside0To255IsAnsweredExitCodeOutOfRangeBeforeAnythingIsInstalled() {
        val installation = Installation(
            installHandler = { fail("installed despite a bad exitCode") },
            installStop = { fail("installed despite a bad exitCode") },
        )

        for (exitCode in listOf(256, -1)) {
            assertEquals<EmptyResult<ShutdownError>>(
                Err(ShutdownError.ExitCodeOutOfRange(exitCode)),
                installation.install(exitCode) {},
            )
        }
    }

    @Test
    fun anExitCodeOutOfRangeLeavesTheInstallFreeForALaterCall() {
        val installation = Installation(installHandler = { Ok(Unit) }, installStop = { fail("installed a stop") })

        assertEquals<EmptyResult<ShutdownError>>(
            Err(ShutdownError.ExitCodeOutOfRange(256)),
            installation.install(exitCode = 256) {},
        )
        assertEquals<EmptyResult<ShutdownError>>(Ok(Unit), installation.install(exitCode = 0) {})
    }

    @Test
    fun exitCodes0And255AreAccepted() {
        assertEquals(0, exitCodeAfterHandling(exitCode = 0, ShutdownRequest.Terminate))
        assertEquals(255, exitCodeAfterHandling(exitCode = 255, ShutdownRequest.Terminate))
    }

    @Test
    fun aStopAfterAHandlerIsAlreadyInstalled() {
        val installation = Installation(
            installHandler = { Ok(Unit) },
            installStop = { fail("installed a stop after a handler") },
        )

        assertEquals<EmptyResult<ShutdownError>>(Ok(Unit), installation.install(exitCode = null) {})
        assertEquals(Err(ShutdownError.AlreadyInstalled), installation.stop(exitCode = null))
    }

    @Test
    fun aHandlerAfterAStopIsAlreadyInstalled() {
        val stop = FixedStop()
        val installation = Installation(
            installHandler = { fail("installed a handler after a stop") },
            installStop = { Ok(stop) },
        )

        assertEquals(Ok(stop), installation.stop(exitCode = null))
        assertEquals<EmptyResult<ShutdownError>>(Err(ShutdownError.AlreadyInstalled), installation.install(null) {})
    }

    @Test
    fun aStopGetsTheExitCodeGivenAtInstall() {
        var given: Int? = null
        val installation = Installation(
            installHandler = { fail("installed a handler") },
            installStop = { exitCode ->
                given = exitCode
                Ok(FixedStop())
            },
        )

        assertEquals(Ok(FixedStop()), installation.stop(exitCode = 0))
        assertEquals(0, given)
    }

    @Test
    fun aStopWithAnExitCodeOutside0To255IsAnsweredExitCodeOutOfRangeBeforeAnythingIsInstalled() {
        val installation = Installation(
            installHandler = { fail("installed a handler") },
            installStop = { fail("installed despite a bad exitCode") },
        )

        assertEquals(Err(ShutdownError.ExitCodeOutOfRange(256)), installation.stop(exitCode = 256))
    }

    @Test
    fun `a handler that returns the code gives it as it is`() {
        for (code in listOf(0, 3, 300, -1)) {
            assertEquals(code, exitCodeAfter(ShutdownRequest.Terminate) { it.installExiting { code } })
        }
    }

    @Test
    fun `a handler that returns the code but throws ends as the unhandled request would`() {
        val reported = mutableListOf<Throwable>()
        val thrown = IllegalStateException("handler")

        assertNull(exitCodeAfter(ShutdownRequest.Terminate, reported::add) { it.installExiting { throw thrown } })

        assertEquals(listOf<Throwable>(thrown), reported)
    }

    @Test
    fun `a handler that returns the code shares the one install`() {
        val installation = Installation(installHandler = { Ok(Unit) }, installStop = { fail("installed a stop") })

        assertEquals<EmptyResult<ShutdownError>>(Ok(Unit), installation.installExiting { 0 })
        assertEquals<EmptyResult<ShutdownError>>(Err(ShutdownError.AlreadyInstalled), installation.install(null) {})
        assertEquals<EmptyResult<ShutdownError>>(Err(ShutdownError.AlreadyInstalled), installation.installExiting { 0 })
    }

    private data class FixedStop(
        override val requested: Boolean = false,
        override val request: ShutdownRequest? = null,
    ) : ShutdownStop

    private fun exitCodeAfterHandling(
        exitCode: Int?,
        request: ShutdownRequest,
        report: (Throwable) -> Unit = { fail("the handler threw", it) },
        handler: (ShutdownRequest) -> Unit = {},
    ): Int? = exitCodeAfter(request, report) { it.install(exitCode, handler) }

    private fun exitCodeAfter(
        request: ShutdownRequest,
        report: (Throwable) -> Unit = { fail("the handler threw", it) },
        install: (Installation) -> EmptyResult<ShutdownError>,
    ): Int? {
        var onRequest: ((ShutdownRequest) -> Int?)? = null
        val installation = Installation(
            installStop = { fail("installed a stop") },
            installHandler = { platformOnRequest ->
                onRequest = platformOnRequest
                Ok(Unit)
            },
            report = report,
        )
        assertEquals<EmptyResult<ShutdownError>>(Ok(Unit), install(installation))
        return onRequest!!(request)
    }
}
