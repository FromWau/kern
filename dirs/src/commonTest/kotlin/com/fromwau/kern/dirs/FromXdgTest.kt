package com.fromwau.kern.dirs

import com.fromwau.kern.env.MapVariables
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FromXdgTest {
    @Test
    fun `fromXdg lists a blank variable as Blank and keeps the root under HOME`() {
        val variables = MapVariables(mapOf("HOME" to absolute("/home/me"), "XDG_CONFIG_HOME" to " "))
        val base = BaseDirs.fromXdg(variables, accountHome = null)
            .assertSuccess()

        assertEquals(Path(absolute("/home/me"), ".config"), base.configHome)
        assertEquals(listOf(IgnoredVariable("XDG_CONFIG_HOME", OsString(" "), IgnoredBecause.Blank)), base.ignored)
    }

    @Test
    fun `fromXdg lists an empty HOME as Blank and takes the account home`() {
        val base = BaseDirs
            .fromXdg(MapVariables(mapOf("HOME" to "")), accountHome = absolutePath("/home/account"))
            .assertSuccess()

        assertEquals(absolutePath("/home/account"), base.home)
        assertEquals(listOf(IgnoredVariable("HOME", OsString(""), IgnoredBecause.Blank)), base.ignored)
    }

    @Test
    fun `fromXdg lists a blank TMPDIR and XDG_RUNTIME_DIR as Blank`() {
        val env = mapOf("HOME" to absolute("/home/me"), "TMPDIR" to "", "XDG_RUNTIME_DIR" to "\t")

        val base = BaseDirs.fromXdg(MapVariables(env), accountHome = null).assertSuccess()

        assertEquals(Path("/tmp"), base.tempHome)
        assertNull(base.runtimeHome)
        val blank = listOf(
            IgnoredVariable("TMPDIR", OsString(""), IgnoredBecause.Blank),
            IgnoredVariable("XDG_RUNTIME_DIR", OsString("\t"), IgnoredBecause.Blank),
        )
        assertEquals(blank, base.ignored)
    }

    @Test
    fun `fromXdg with strict refuses a blank variable as Blank`() {
        val env = mapOf("HOME" to absolute("/home/me"), "XDG_STATE_HOME" to " ")
        val refused = BaseDirs.fromXdg(MapVariables(env), accountHome = null, strict = true)

        assertEquals(Err(DirsError.Blank("XDG_STATE_HOME", OsString(" "))), refused)
    }

    @Test
    fun `fromXdg with strict refuses a blank HOME as Blank though the account home would answer`() {
        val refused = BaseDirs.fromXdg(
            MapVariables(mapOf("HOME" to " ")),
            accountHome = absolutePath("/home/account"),
            strict = true,
        )

        assertEquals(Err(DirsError.Blank("HOME", OsString(" "))), refused)
    }

    @Test
    fun `fromXdg lists a variable holding NUL as HoldsNul and keeps the root under HOME`() {
        val base = BaseDirs.fromXdg(
            MapVariables(mapOf("HOME" to absolute("/home/me"), "XDG_CONFIG_HOME" to absolute("/x\u0000y"))),
            accountHome = null,
        )
            .assertSuccess()

        assertEquals(Path(absolute("/home/me"), ".config"), base.configHome)
        assertEquals(
            listOf(IgnoredVariable("XDG_CONFIG_HOME", OsString(absolute("/x\u0000y")), IgnoredBecause.HoldsNul)),
            base.ignored,
        )
    }

    @Test
    fun `fromXdg lists a HOME holding NUL as HoldsNul and takes the account home`() {
        val base = BaseDirs.fromXdg(
            MapVariables(mapOf("HOME" to absolute("/home/me\u0000"))),
            accountHome = absolutePath("/home/account"),
        )
            .assertSuccess()

        assertEquals(absolutePath("/home/account"), base.home)
        assertEquals(
            listOf(IgnoredVariable("HOME", OsString(absolute("/home/me\u0000")), IgnoredBecause.HoldsNul)),
            base.ignored,
        )
    }

    @Test
    fun `fromXdg lists an XDG_RUNTIME_DIR holding NUL as HoldsNul and has no runtime root`() {
        val runtime = absolute("/run/user/1000\u0000x")
        val base = BaseDirs.fromXdg(
            MapVariables(mapOf("HOME" to absolute("/home/me"), "XDG_RUNTIME_DIR" to runtime)),
            accountHome = null,
        )
            .assertSuccess()

        assertNull(base.runtimeHome)
        assertEquals(
            listOf(IgnoredVariable("XDG_RUNTIME_DIR", OsString(runtime), IgnoredBecause.HoldsNul)),
            base.ignored,
        )
    }

    @Test
    fun `fromXdg drops an entry of a list variable holding NUL and lists it as HoldsNul`() {
        val env = mapOf("HOME" to absolute("/home/me"), "XDG_DATA_DIRS" to xdgList("/a\u0000", "/b"))

        val base = BaseDirs.fromXdg(MapVariables(env), accountHome = null).assertSuccess()

        assertEquals(listOf(absolutePath("/b")), base.dataDirs)
        assertEquals(
            listOf(IgnoredVariable("XDG_DATA_DIRS", OsString(absolute("/a\u0000")), IgnoredBecause.HoldsNul)),
            base.ignored,
        )
    }

    @Test
    fun `fromXdg with strict refuses a variable holding NUL as HoldsNul`() {
        val env = mapOf("HOME" to absolute("/home/me"), "XDG_CACHE_HOME" to absolute("/c\u0000"))

        assertEquals(
            Err(DirsError.HoldsNul("XDG_CACHE_HOME", OsString(absolute("/c\u0000")))),
            BaseDirs.fromXdg(MapVariables(env), null, strict = true),
        )
    }

    @Test
    fun `fromXdg lists no variable that is unset`() {
        val base = BaseDirs
            .fromXdg(MapVariables(mapOf("HOME" to absolute("/home/me"))), accountHome = null)
            .assertSuccess()

        assertEquals(emptyList(), base.ignored)
    }

    @Test
    fun `fromXdg lists a relative variable as ignored and keeps the root under HOME`() {
        val base = BaseDirs.fromXdg(
            MapVariables(mapOf("HOME" to absolute("/home/me"), "XDG_CONFIG_HOME" to "cfg")),
            accountHome = null,
        )
            .assertSuccess()

        assertEquals(Path(absolute("/home/me"), ".config"), base.configHome)
        assertEquals(
            listOf(IgnoredVariable("XDG_CONFIG_HOME", OsString("cfg"), IgnoredBecause.NotAbsolute)),
            base.ignored,
        )
    }

    @Test
    fun `fromXdg with strict refuses a relative variable as NotAbsolute`() {
        val env = mapOf("HOME" to absolute("/home/me"), "XDG_CONFIG_HOME" to "cfg")

        assertEquals(
            Err(DirsError.NotAbsolute("XDG_CONFIG_HOME", OsString("cfg"))),
            BaseDirs.fromXdg(MapVariables(env), accountHome = null, strict = true),
        )
    }

    @Test
    fun `fromXdg lists an XDG_RUNTIME_DIR naming no private folder as ignored and has no runtime root`() {
        val env = mapOf("HOME" to absolute("/home/me"), "XDG_RUNTIME_DIR" to absolute("/nowhere/run"))

        val base = BaseDirs.fromXdg(MapVariables(env), accountHome = null).assertSuccess()

        assertNull(base.runtimeHome)
        assertEquals(
            listOf(
                IgnoredVariable("XDG_RUNTIME_DIR", OsString(absolute("/nowhere/run"),
            ), IgnoredBecause.NotPrivateFolder),
            ),
            base.ignored,
        )
    }

    @Test
    fun `fromXdg with strict refuses an XDG_RUNTIME_DIR naming no private folder as NotPrivate`() {
        val env = mapOf("HOME" to absolute("/home/me"), "XDG_RUNTIME_DIR" to absolute("/nowhere/run"))

        assertEquals(
            Err(DirsError.NotPrivate("XDG_RUNTIME_DIR", OsString(absolute("/nowhere/run")))),
            BaseDirs.fromXdg(MapVariables(env), accountHome = null, strict = true),
        )
    }

    @Test
    fun `fromXdg without HOME or an account home is UnableToResolve Home`() {
        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Home)),
            BaseDirs.fromXdg(MapVariables(emptyMap()), accountHome = null),
        )
    }

    @Test
    fun `fromXdg without HOME takes the account home and a relative one counts as missing`() {
        val base = BaseDirs
            .fromXdg(MapVariables(emptyMap()), accountHome = absolutePath("/home/account"))
            .assertSuccess()

        assertEquals(absolutePath("/home/account"), base.home)
        assertEquals(Path(absolute("/home/account"), ".cache"), base.cacheHome)
        val relative = BaseDirs.fromXdg(MapVariables(emptyMap()), accountHome = Path("account"))
        assertEquals(Err(DirsError.UnableToResolve(DirKind.Home)), relative)
    }

    @Test
    fun `fromXdg takes TMPDIR as the temp root and slash tmp without it`() {
        val env = mapOf("HOME" to absolute("/home/me"))

        assertEquals(Path("/tmp"), BaseDirs.fromXdg(MapVariables(env), null).assertSuccess().tempHome)
        assertEquals(
            absolutePath("/scratch"),
            BaseDirs.fromXdg(MapVariables(env + ("TMPDIR" to absolute("/scratch"))), null).assertSuccess().tempHome,
        )
    }

    @Test
    fun `fromXdg without XDG_DATA_DIRS or XDG_CONFIG_DIRS takes the spec defaults`() {
        val base = BaseDirs
            .fromXdg(MapVariables(mapOf("HOME" to absolute("/home/me"))), accountHome = null)
            .assertSuccess()

        assertEquals(listOf(Path("/usr/local/share"), Path("/usr/share")), base.dataDirs)
        assertEquals(listOf(Path("/etc/xdg")), base.configDirs)
    }

    @Test
    fun `fromXdg splits XDG_DATA_DIRS and XDG_CONFIG_DIRS at colons in their order`() {
        val env = mapOf(
            "HOME" to absolute("/home/me"),
            "XDG_DATA_DIRS" to xdgList("/opt/share/", "/usr/share"),
            "XDG_CONFIG_DIRS" to xdgList("/etc/a", "/etc/b"),
        )

        val base = BaseDirs.fromXdg(MapVariables(env), accountHome = null).assertSuccess()

        assertEquals(listOf(absolutePath("/opt/share"), absolutePath("/usr/share")), base.dataDirs)
        assertEquals(listOf(absolutePath("/etc/a"), absolutePath("/etc/b")), base.configDirs)
        assertEquals(emptyList(), base.ignored)
    }

    @Test
    fun `fromXdg lists each relative entry of a list variable with the entry as its value`() {
        val env = mapOf("HOME" to absolute("/home/me"), "XDG_DATA_DIRS" to xdgList("share", "/usr/share", "apps"))

        val base = BaseDirs.fromXdg(MapVariables(env), accountHome = null).assertSuccess()

        assertEquals(listOf(absolutePath("/usr/share")), base.dataDirs)
        val relative = listOf(
            IgnoredVariable("XDG_DATA_DIRS", OsString("share"), IgnoredBecause.NotAbsolute),
            IgnoredVariable("XDG_DATA_DIRS", OsString("apps"), IgnoredBecause.NotAbsolute),
        )
        assertEquals(relative, base.ignored)
    }

    @Test
    fun `fromXdg with strict refuses the first relative entry of a list variable as NotAbsolute`() {
        val env = mapOf("HOME" to absolute("/home/me"), "XDG_DATA_DIRS" to xdgList("share", "/usr/share", "apps"))

        assertEquals(
            Err(DirsError.NotAbsolute("XDG_DATA_DIRS", OsString("share"))),
            BaseDirs.fromXdg(MapVariables(env), accountHome = null, strict = true),
        )
    }

    @Test
    fun `fromXdg skips empty entries of a list variable without listing them`() {
        val env = mapOf(
            "HOME" to absolute("/home/me"),
            "XDG_DATA_DIRS" to xdgList("", "/opt/x/share", "", "/usr/share", ""),
        )

        val lenient = BaseDirs.fromXdg(MapVariables(env), accountHome = null).assertSuccess()
        val strict = BaseDirs.fromXdg(MapVariables(env), accountHome = null, strict = true).assertSuccess()

        assertEquals(listOf(absolutePath("/opt/x/share"), absolutePath("/usr/share")), lenient.dataDirs)
        assertEquals(emptyList(), lenient.ignored)
        assertEquals(lenient, strict)
    }

    @Test
    fun `fromXdg keeps the first of a folder a list variable names twice`() {
        val env = mapOf(
            "HOME" to absolute("/home/me"),
            "XDG_DATA_DIRS" to xdgList("/usr/share/", "/usr/local/share", "/usr/share"),
        )

        val base = BaseDirs.fromXdg(MapVariables(env), accountHome = null).assertSuccess()

        assertEquals(listOf(absolutePath("/usr/share"), absolutePath("/usr/local/share")), base.dataDirs)
    }

    @Test
    fun `fromXdg skips whitespace-only entries of a list variable as it skips empty ones`() {
        val env = mapOf("HOME" to absolute("/home/me"), "XDG_DATA_DIRS" to xdgList("/usr/share", " ", "\t"))

        val lenient = BaseDirs.fromXdg(MapVariables(env), accountHome = null).assertSuccess()
        val strict = BaseDirs.fromXdg(MapVariables(env), accountHome = null, strict = true).assertSuccess()

        assertEquals(listOf(absolutePath("/usr/share")), lenient.dataDirs)
        assertEquals(emptyList(), lenient.ignored)
        assertEquals(lenient, strict)
    }

    @Test
    fun `fromXdg takes the default for a list variable with no usable entry and lists what it dropped`() {
        val defaults = listOf(Path("/usr/local/share"), Path("/usr/share"))
        fun with(
            name: String,
            value: String,
        ) = BaseDirs
            .fromXdg(MapVariables(mapOf("HOME" to absolute("/home/me"), name to value)), accountHome = null)
            .assertSuccess()

        val relative = with("XDG_DATA_DIRS", "share")
        val onlyEmpty = with("XDG_DATA_DIRS", ":")
        val blank = with("XDG_DATA_DIRS", "   ")

        assertEquals(defaults, relative.dataDirs)
        assertEquals(
            listOf(IgnoredVariable("XDG_DATA_DIRS", OsString("share"), IgnoredBecause.NotAbsolute)),
            relative.ignored,
        )
        assertEquals(defaults, onlyEmpty.dataDirs)
        assertEquals(emptyList(), onlyEmpty.ignored)
        assertEquals(defaults, blank.dataDirs)
        assertEquals(listOf(IgnoredVariable("XDG_DATA_DIRS", OsString("   "), IgnoredBecause.Blank)), blank.ignored)
        assertEquals(listOf(Path("/etc/xdg")), with("XDG_CONFIG_DIRS", "xdg").configDirs)
    }
}
