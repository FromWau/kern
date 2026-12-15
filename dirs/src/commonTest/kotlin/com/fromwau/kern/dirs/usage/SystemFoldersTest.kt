package com.fromwau.kern.dirs.usage

import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.absolute
import com.fromwau.kern.dirs.absolutePath
import com.fromwau.kern.dirs.xdgList
import com.fromwau.kern.env.test.FakeVariables
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import kotlin.test.Test
import kotlin.test.assertEquals

class SystemFoldersTest {
    private val env = mapOf("HOME" to absolute("/home/test"), "XDG_DATA_DIRS" to xdgList("/opt/x/share", "/usr/share"))

    @Test
    fun `an app searches its own config and then each system config folder`() {
        val dirs = BaseDirs.fromXdg(FakeVariables(env), accountHome = null)
            .flatMap { it.forApp("myapp") }
            .getOrElse { error("no folders for myapp: $it") }

        val candidates = (listOf(dirs.config) + dirs.configDirs).map { Path(it, "defaults.toml") }

        val expected = listOf(
            absolutePath("/home/test/.config/myapp/defaults.toml"),
            Path("/etc/xdg/myapp/defaults.toml"),
        )
        assertEquals(expected, candidates)
    }

    @Test
    fun `a shared folder under every data root is searched from the base dirs`() {
        val base = BaseDirs.fromXdg(FakeVariables(env), accountHome = null).getOrElse { error("no roots: $it") }

        val applications = (listOf(base.dataHome) + base.dataDirs).map { Path(it, "applications") }

        val expected = listOf(
            absolutePath("/home/test/.local/share/applications"),
            absolutePath("/opt/x/share/applications"),
            absolutePath("/usr/share/applications"),
        )
        assertEquals(expected, applications)
    }
}
