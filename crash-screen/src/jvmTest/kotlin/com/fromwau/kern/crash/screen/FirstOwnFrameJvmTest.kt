package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FirstOwnFrameJvmTest {
    @Test
    fun `the frame shown is the first in the code of the app past kortex and the JDK and Kotlin and Compose`() {
        val thrown = thrownAt(
            frame("java.util.ArrayList", "get"),
            frame("com.fromwau.kortex.wayland.KortexShell", "pass"),
            frame("kotlinx.coroutines.DispatchedTask", "run"),
            frame("androidx.compose.runtime.Recomposer", "run"),
            frame("com.fromwau.kortex.example.shell.BarSurface", "Content"),
            frame("com.fromwau.kortex.example.shell.MainKt", "main"),
        )

        assertEquals("com.fromwau.kortex.example.shell.BarSurface.Content(BarSurface.kt:7)", whereOf(thrown))
    }

    @Test
    fun `a throw from a library the app added is shown at the frame of that library`() {
        val thrown = thrownAt(
            frame("kotlin.collections.CollectionsKt", "first"),
            frame("org.example.parser.Parser", "parse"),
            frame("com.fromwau.kortex.example.shell.MainKt", "main"),
        )

        assertEquals("org.example.parser.Parser.parse(Parser.kt:7)", whereOf(thrown))
    }

    @Test
    fun `a throw with no frame outside kortex and the runtime names none`() {
        val thrown = thrownAt(frame("com.fromwau.kortex.wayland.Popup", "check"), frame("java.lang.Thread", "run"))

        assertNull(whereOf(thrown))
    }

    @Test
    fun `the frames of the Android framework are passed over`() {
        val thrown = thrownAt(
            frame("android.os.Handler", "dispatchMessage"),
            frame("com.android.internal.os.ZygoteInit", "main"),
            frame("dalvik.system.VMStack", "getThreadStackTrace"),
            frame("libcore.io.Linux", "open"),
        )

        assertNull(whereOf(thrown))
    }

    @Test
    fun `the frames of the JDK and of Compose itself are passed over`() {
        val thrown = thrownAt(
            frame("com.sun.java.swing.SwingUtilities3", "paint"),
            frame("org.jetbrains.compose.resources.ResourceReader", "read"),
        )

        assertNull(whereOf(thrown))
    }

    @Test
    fun `a trace that throws says so in its place`() {
        val expected = "${HostileException::class.java.name}: <the stack trace threw java.lang.IllegalStateException>"

        assertEquals(expected, APP.reportOf(HostileException()).trace)
    }

    @Test
    fun `a throw whose message throws still shows its frame`() {
        val thrown = HostileException().apply { stackTrace = arrayOf(frame("org.example.parser.Parser", "parse")) }

        assertEquals("org.example.parser.Parser.parse(Parser.kt:7)", whereOf(thrown))
    }

    @Test
    fun `the type is the full name of the class and its binary name where it has no other`() {
        val anonymous = object : Exception("boom") {}

        assertEquals("java.lang.IllegalStateException", APP.reportOf(IllegalStateException("boom")).type)
        assertEquals(anonymous.javaClass.name, APP.reportOf(anonymous).type)
    }

    private fun whereOf(thrown: Throwable): String? = APP.reportOf(thrown).where

    private fun thrownAt(vararg frames: StackTraceElement) =
        IllegalStateException("boom").apply { stackTrace = arrayOf(*frames) }

    private fun frame(className: String, method: String) =
        StackTraceElement(className, method, "${className.substringAfterLast('.').substringBefore("Kt")}.kt", 7)

    private companion object {
        val APP = CrashApp(AppId("com", "fromwau", "kortex"), ownPackage = "com.fromwau.kortex.example.shell")
    }
}
