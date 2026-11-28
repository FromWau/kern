package com.fromwau.kern.permissions

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.current
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.test.LeftoverKind
import com.fromwau.kern.fs.test.leaveLeftover
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.onError
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The examples of docs/desktop.md, run so they keep matching the API, and the README's quick start, compiled.
class DesktopReadmeSnippets {
    private val root = scratchDir()
    private val dirs = AppDirs(
        config = root / "config",
        data = root / "data",
        state = root / "state",
        cache = root / "cache",
        temp = root / "temp",
    )

    private enum class Choice {
        JustThisTime,
        Allow,
        DontAllow,
    }

    /** The app's own dialogs, answering each choice with the next of [choices]. */
    private class Dialogs(vararg choices: Choice) {
        private val choices = choices.toMutableList()
        val titles = mutableListOf<String>()

        suspend fun choose(title: String): Choice {
            titles += title
            return choices.removeFirst()
        }
    }

    private class Screen {
        val shown = mutableListOf<String>()

        fun show(message: String) {
            shown += message
        }
    }

    private data object Contacts : Permission {
        override val id = "com.example.contacts"

        override fun androidNames(sdk: Int): List<String> = listOf("android.permission.READ_CONTACTS")
    }

    // Ask on the desktop.
    private class PermissionPrompt(private val dialogs: Dialogs) {
        suspend fun show(permission: Permission): Consent = when (dialogs.choose(titleFor(permission))) {
            Choice.JustThisTime -> Consent.Once
            Choice.Allow -> Consent.Always
            Choice.DontAllow -> Consent.Deny
        }
    }

    @Test
    fun `the quick start's answer is remembered so the next run asks nothing`() = runTest {
        var asked = 0
        val ask: suspend (Permission) -> Consent = {
            asked++
            Consent.Always
        }

        SystemPermissions(dirs = dirs, ask = ask).request(Permission.Camera).assertSuccess()
        SystemPermissions(dirs = dirs, ask = ask).request(Permission.Camera).assertSuccess()

        assertEquals(1, asked)
    }

    @Test
    fun `the prompt maps the user's choice to a consent`() = runTest {
        val dialogs = Dialogs(Choice.JustThisTime, Choice.Allow, Choice.DontAllow)
        val permissions = SystemPermissions(dirs = dirs, ask = PermissionPrompt(dialogs)::show)

        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertNull(permissions.granted(Permission.Camera))
        assertEquals(Granted.Fully, permissions.request(Permission.Camera).assertSuccess())
        assertEquals(Granted.Fully, permissions.granted(Permission.Camera))
        permissions.request(Permission.Network).assertError { it == NotGranted.OnlyInSettings }

        assertEquals(listOf("Allow camera?", "Allow camera?", "Allow network?"), dialogs.titles)
    }

    @Test
    fun `recorded lists the answers kept and forget drops one`() = runTest {
        val screen = Screen()
        val prompt = PermissionPrompt(Dialogs(Choice.Allow, Choice.DontAllow))
        val permissions = SystemPermissions(dirs = dirs, ask = prompt::show)
        permissions.request(Permission.Camera).assertSuccess()
        permissions.request(Permission.Network).assertError { it == NotGranted.OnlyInSettings }

        // Let the user change their answer.
        val choices: Map<Permission, Consent> = permissions.recorded(Permission.Camera, Permission.Network, Contacts)
        // for example {Camera=Always, Network=Deny}: Contacts has no record

        permissions.forget(Permission.Network).onError { failure -> screen.show("could not reset: $failure") }

        assertEquals("{Camera=Always, Network=Deny}", choices.toString())
        assertEquals(
            mapOf<Permission, Consent>(Permission.Camera to Consent.Always),
            permissions.recorded(Permission.Network, Permission.Camera),
        )
        assertEquals(emptyList(), screen.shown)
    }

    @Test
    fun `a forget that cannot be written shows why`() = runTest {
        val screen = Screen()
        val prompt = PermissionPrompt(Dialogs(Choice.DontAllow))
        val permissions = SystemPermissions(dirs = dirs, ask = prompt::show)
        permissions.request(Permission.Network).assertError { it == NotGranted.OnlyInSettings }
        (dirs.config / "permissions.json").leaveLeftover(LeftoverKind.Backup)

        permissions.forget(Permission.Network).onError { failure -> screen.show("could not reset: $failure") }

        assertTrue(screen.shown.single().startsWith("could not reset: "))
        assertEquals(
            mapOf<Permission, Consent>(Permission.Network to Consent.Deny),
            permissions.recorded(Permission.Network),
        )
    }
}

private fun titleFor(permission: Permission): String = "Allow ${permission.id}?"

// The quick start's main, renamed so that this file declares no entry point. It reads the terminal, so no test runs
// it.
private fun quickStartMain() = runBlocking {
    val dirs = BaseDirs.current().flatMap { it.forApp("myapp") }.getOrElse {
        println("no app folders: $it")
        return@runBlocking
    }
    val permissions = SystemPermissions(
        dirs = dirs,
        ask = { permission ->
            print("Allow ${permission.id}? [y/n] ")
            if (readln() == "y") Consent.Always else Consent.Deny
        },
    )
    when (val camera = permissions.request(Permission.Camera)) {
        is Result.Success -> println("camera allowed")
        is Result.Error -> println("camera not allowed: ${camera.error}")
    }
}
