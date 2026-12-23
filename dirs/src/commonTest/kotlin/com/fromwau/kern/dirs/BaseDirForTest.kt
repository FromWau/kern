package com.fromwau.kern.dirs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BaseDirForTest {
    private val xdgDataDirs = listOf(Path("/usr/local/share"), Path("/usr/share"))
    private val xdgConfigDirs = listOf(Path("/etc/xdg"))
    private val macHome = absolutePath("/Users/me")
    private val profile = absolutePath("/profile")
    private val linuxHome = absolutePath("/home/me")
    private val accountHome = absolutePath("/home/account")

    private fun envOf(vararg variables: Pair<String, String>): (String) -> OsString? = mapOf(*variables).lookup()

    private fun notAbsolute(
        name: String,
        value: String,
    ) = IgnoredVariable(name, OsString(value), IgnoredBecause.NotAbsolute)

    /** Linux's roots from [env], taking every runtime folder as private. */
    private fun linuxWith(
        env: (String) -> OsString?,
        userHome: () -> Path?,
    ) = linuxBaseDir(env, userHome, strict = false, isPrivateFolder = { true })

    /**
     * Linux's roots from [env] under strict, taking every runtime folder as not private. Not the real check: it stats
     * the folder, and on Windows [absolute] spells a share, so the stat waits on the network.
     */
    private fun strictLinuxWithoutPrivateFolder(env: (String) -> OsString?) =
        baseDirFor(HostOs.of("Linux"), env, userHome = null, strict = true, isPrivateFolder = { false })

    @Test
    fun `macOS and Darwin get the macOS rules`() {
        val caches = absolutePath("/Users/me/Library/Caches")

        assertEquals(caches, baseDirFor(HostOs.of("Mac OS X"), envOf(), userHome = macHome).assertSuccess().cacheHome)
        assertEquals(caches, baseDirFor(HostOs.of("Darwin"), envOf(), userHome = macHome).assertSuccess().cacheHome)
    }

    @Test
    fun `Windows gets the Windows rules and anything else the XDG rules`() {
        val env = envOf(
            "HOME" to absolute("/home/me"),
            "APPDATA" to absolute("/roaming"),
            "LOCALAPPDATA" to absolute("/local"),
            "TEMP" to absolute("/temp"),
        )

        assertEquals(
            absolutePath("/local"),
            baseDirFor(HostOs.of("Windows 11"), env, userHome = profile).assertSuccess().cacheHome,
        )
        assertEquals(
            absolutePath("/home/me/.cache"),
            baseDirFor(HostOs.of("Linux"), env, userHome = null).assertSuccess().cacheHome,
        )
    }

    @Test
    fun `a user home that is not an absolute path counts as unset`() {
        val unresolved = Err(DirsError.UnableToResolve(DirKind.Home))

        for (userHome in listOf("", " ", "?", "relative/home").map(::Path)) {
            assertEquals(unresolved, baseDirFor(HostOs.of("Linux"), envOf(), userHome))
            assertEquals(unresolved, baseDirFor(HostOs.of("Mac OS X"), envOf(), userHome))
        }
        assertEquals(
            absolutePath("/home/me"),
            baseDirFor(HostOs.of("Linux"), envOf("HOME" to absolute("/home/me")), Path("?")).assertSuccess().home,
        )
    }

    @Test
    fun `a blank variable is listed as Blank and counts as unset`() {
        val env = envOf("HOME" to absolute("/home/me"), "XDG_CONFIG_HOME" to " ")

        val base = baseDirFor(HostOs.of("Linux"), env, userHome = null).assertSuccess()

        assertEquals(absolutePath("/home/me/.config"), base.configHome)
        assertEquals(listOf(IgnoredVariable("XDG_CONFIG_HOME", OsString(" "), IgnoredBecause.Blank)), base.ignored)
    }

    @Test
    fun `a relative variable counts as unset`() {
        val env = envOf(
            "HOME" to absolute("/home/me"),
            "XDG_CONFIG_HOME" to "config",
            "XDG_DATA_HOME" to "./data",
            "XDG_STATE_HOME" to "state",
            "XDG_CACHE_HOME" to "~/.cache",
            "XDG_RUNTIME_DIR" to "run",
            "TMPDIR" to "tmp",
        )
        val ignored = listOf(
            notAbsolute("TMPDIR", "tmp"),
            notAbsolute("XDG_CONFIG_HOME", "config"),
            notAbsolute("XDG_DATA_HOME", "./data"),
            notAbsolute("XDG_STATE_HOME", "state"),
            notAbsolute("XDG_CACHE_HOME", "~/.cache"),
        )
        val expected = BaseDirs(
            home = absolutePath("/home/me"),
            configHome = absolutePath("/home/me/.config"),
            dataHome = absolutePath("/home/me/.local/share"),
            stateHome = absolutePath("/home/me/.local/state"),
            cacheHome = absolutePath("/home/me/.cache"),
            tempHome = Path("/tmp"),
            dataDirs = xdgDataDirs,
            configDirs = xdgConfigDirs,
            ignored = ignored,
        )
        val linuxIgnored = ignored + notAbsolute("XDG_RUNTIME_DIR", "run")

        assertEquals(Ok(expected.copy(ignored = linuxIgnored)), baseDirFor(HostOs.of("Linux"), env, userHome = null))
        assertEquals(Ok(expected), baseDirFor(HostOs.of("Mac OS X"), env, userHome = macHome, DirLayout.Xdg))
        assertEquals(Path("/tmp"), baseDirFor(HostOs.of("Mac OS X"), env, userHome = macHome).assertSuccess().tempHome)
    }

    @Test
    fun `a relative HOME and XDG_CONFIG_HOME are listed as ignored with their values`() {
        val env = envOf(
            "HOME" to "rel",
            "XDG_CONFIG_HOME" to "cfg",
            "XDG_DATA_HOME" to absolute("/data"),
            "XDG_STATE_HOME" to " ",
        )

        val dirs = baseDirFor(HostOs.of("Linux"), env, userHome = accountHome).assertSuccess()

        val blank = IgnoredVariable("XDG_STATE_HOME", OsString(" "), IgnoredBecause.Blank)
        assertEquals(listOf(notAbsolute("HOME", "rel"), notAbsolute("XDG_CONFIG_HOME", "cfg"), blank), dirs.ignored)
    }

    @Test
    fun `a relative HOME falls back to user home`() {
        val env = envOf("HOME" to "home/me")

        assertEquals(
            absolutePath("/home/account"),
            baseDirFor(HostOs.of("Linux"), env, accountHome).assertSuccess().home,
        )
        assertEquals(
            absolutePath("/Users/me/.config"),
            baseDirFor(HostOs.of("Mac OS X"), env, macHome, DirLayout.Xdg).assertSuccess().configHome,
        )
        val unresolved = DirsError.UnableToResolve(DirKind.Home, ignored = listOf(notAbsolute("HOME", "home/me")))
        assertEquals(Err(unresolved), baseDirFor(HostOs.of("Linux"), env, userHome = null))
    }

    @Test
    fun `linux uses HOME and the XDG defaults under it`() {
        val expected = BaseDirs(
            home = absolutePath("/home/me"),
            configHome = absolutePath("/home/me/.config"),
            dataHome = absolutePath("/home/me/.local/share"),
            stateHome = absolutePath("/home/me/.local/state"),
            cacheHome = absolutePath("/home/me/.cache"),
            tempHome = Path("/tmp"),
            dataDirs = xdgDataDirs,
            configDirs = xdgConfigDirs,
        )

        assertEquals(Ok(expected), linuxWith(envOf("HOME" to absolute("/home/me"))) { accountHome })
    }

    @Test
    fun `linux takes each root from its XDG variable`() {
        val env = envOf(
            "HOME" to absolute("/home/me"),
            "XDG_CONFIG_HOME" to absolute("/xdg/config"),
            "XDG_DATA_HOME" to absolute("/xdg/data"),
            "XDG_STATE_HOME" to absolute("/xdg/state"),
            "XDG_CACHE_HOME" to absolute("/xdg/cache"),
        )
        val expected = BaseDirs(
            home = absolutePath("/home/me"),
            configHome = absolutePath("/xdg/config"),
            dataHome = absolutePath("/xdg/data"),
            stateHome = absolutePath("/xdg/state"),
            cacheHome = absolutePath("/xdg/cache"),
            tempHome = Path("/tmp"),
            dataDirs = xdgDataDirs,
            configDirs = xdgConfigDirs,
        )

        assertEquals(Ok(expected), linuxWith(env) { accountHome })
    }

    @Test
    fun `linux takes the runtime root from XDG_RUNTIME_DIR and has none without it`() {
        val env = envOf("HOME" to absolute("/home/me"), "XDG_RUNTIME_DIR" to absolute("/run/user/1000"))

        assertEquals(absolutePath("/run/user/1000"), linuxWith(env) { null }.assertSuccess().runtimeHome)
        assertNull(linuxWith(envOf("HOME" to absolute("/home/me"))) { null }.assertSuccess().runtimeHome)
    }

    @Test
    fun `strict turns an XDG_RUNTIME_DIR that names no private folder into NotPrivate`() {
        val env = envOf("HOME" to absolute("/home/me"), "XDG_RUNTIME_DIR" to absolute("/nowhere/run"))

        val refused = Err(DirsError.NotPrivate("XDG_RUNTIME_DIR", OsString(absolute("/nowhere/run"))))
        assertEquals(refused, strictLinuxWithoutPrivateFolder(env))
    }

    @Test
    fun `strict names the first variable read when a relative one comes before a runtime folder that is not private`() {
        val env = envOf(
            "HOME" to absolute("/home/me"),
            "XDG_CACHE_HOME" to "cache",
            "XDG_RUNTIME_DIR" to absolute("/nowhere/run"),
        )

        val refused = Err(DirsError.NotAbsolute("XDG_CACHE_HOME", OsString("cache")))
        assertEquals(refused, strictLinuxWithoutPrivateFolder(env))
    }

    @Test
    fun `only linux has a runtime root`() {
        val env = envOf(
            "HOME" to absolute("/home/me"),
            "XDG_RUNTIME_DIR" to absolute("/run/user/1000"),
            "APPDATA" to absolute("/roaming"),
            "LOCALAPPDATA" to absolute("/local"),
            "TEMP" to absolute("/temp"),
        )

        assertNull(baseDirFor(HostOs.of("Windows 11"), env, userHome = profile).assertSuccess().runtimeHome)
        assertNull(baseDirFor(HostOs.of("Mac OS X"), env, userHome = macHome).assertSuccess().runtimeHome)
    }

    @Test
    fun `linux falls back to user home when HOME is unset`() {
        assertEquals(absolutePath("/home/account"), linuxWith(envOf()) { accountHome }.assertSuccess().home)
    }

    @Test
    fun `linux without any home is UnableToResolve Home`() {
        assertEquals(Err(DirsError.UnableToResolve(DirKind.Home)), linuxWith(envOf()) { null })
    }

    @Test
    fun `windows keeps config and data in APPDATA and state and cache in LOCALAPPDATA`() {
        val env = envOf(
            "APPDATA" to absolute("/roaming"),
            "LOCALAPPDATA" to absolute("/local"),
            "TEMP" to absolute("/temp"),
        )
        val expected = BaseDirs(
            home = absolutePath("/profile"),
            configHome = absolutePath("/roaming"),
            dataHome = absolutePath("/roaming"),
            stateHome = absolutePath("/local"),
            cacheHome = absolutePath("/local"),
            tempHome = absolutePath("/temp"),
            naming = AppNaming.Windows,
        )

        assertEquals(Ok(expected), windowsBaseDir(CheckedVariables(env)::invoke, userHome = profile))
    }

    @Test
    fun `windows searches ProgramData for system data and config and nothing without it`() {
        val all = mapOf(
            "APPDATA" to absolute("/roaming"),
            "LOCALAPPDATA" to absolute("/local"),
            "TEMP" to absolute("/temp"),
        )

        val set = baseDirFor(
            HostOs.of("Windows 11"),
            (all + ("ProgramData" to absolute("/programdata"))).lookup(),
            profile,
        ).assertSuccess()
        val unset = baseDirFor(HostOs.of("Windows 11"), all.lookup(), profile).assertSuccess()
        val relative = baseDirFor(
            HostOs.of("Windows 11"),
            (all + ("ProgramData" to "data")).lookup(),
            profile,
        ).assertSuccess()

        assertEquals(listOf(absolutePath("/programdata")), set.dataDirs)
        assertEquals(listOf(absolutePath("/programdata")), set.configDirs)
        assertEquals(emptyList(), unset.dataDirs)
        assertEquals(emptyList(), unset.configDirs)
        assertEquals(emptyList(), relative.dataDirs)
        assertEquals(listOf(notAbsolute("ProgramData", "data")), relative.ignored)
    }

    @Test
    fun `macos searches the system Application Support for data and config`() {
        val base = baseDirFor(HostOs.of("Mac OS X"), envOf(), userHome = macHome).assertSuccess()

        assertEquals(listOf(Path("/Library/Application Support")), base.dataDirs)
        assertEquals(listOf(Path("/Library/Application Support")), base.configDirs)
    }

    @Test
    fun `macos with the Xdg layout reads XDG_DATA_DIRS and XDG_CONFIG_DIRS as Linux does`() {
        val env = envOf("XDG_DATA_DIRS" to xdgList("/opt/homebrew/share", "/usr/share"))

        val base = baseDirFor(HostOs.of("Mac OS X"), env, userHome = macHome, DirLayout.Xdg).assertSuccess()

        assertEquals(listOf(absolutePath("/opt/homebrew/share"), absolutePath("/usr/share")), base.dataDirs)
        assertEquals(listOf(Path("/etc/xdg")), base.configDirs)
    }

    @Test
    fun `windows names the root it could not resolve`() {
        val all = mapOf(
            "APPDATA" to absolute("/roaming"),
            "LOCALAPPDATA" to absolute("/local"),
            "TEMP" to absolute("/temp"),
        )

        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Home)),
            windowsBaseDir(CheckedVariables(all.lookup())::invoke, userHome = null),
        )
        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Config)),
            windowsBaseDir(CheckedVariables((all - "APPDATA").lookup())::invoke, userHome = profile),
        )
        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Cache)),
            windowsBaseDir(CheckedVariables((all - "LOCALAPPDATA").lookup())::invoke, userHome = profile),
        )
        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Temp)),
            windowsBaseDir(CheckedVariables((all - "TEMP").lookup())::invoke, userHome = profile),
        )
    }

    @Test
    fun `windows counts a relative APPDATA LOCALAPPDATA or TEMP as unset`() {
        val all = mapOf(
            "APPDATA" to absolute("/roaming"),
            "LOCALAPPDATA" to absolute("/local"),
            "TEMP" to absolute("/temp"),
        )

        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Config, listOf(notAbsolute("APPDATA", "roaming")))),
            baseDirFor(HostOs.of("Windows 11"), (all + ("APPDATA" to "roaming")).lookup(), userHome = profile),
        )
        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Cache, listOf(notAbsolute("LOCALAPPDATA", "local")))),
            baseDirFor(HostOs.of("Windows 11"), (all + ("LOCALAPPDATA" to "local")).lookup(), userHome = profile),
        )
        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Temp, listOf(notAbsolute("TEMP", "temp")))),
            baseDirFor(HostOs.of("Windows 11"), (all + ("TEMP" to "temp")).lookup(), userHome = profile),
        )
    }

    @Test
    fun `macos keeps config data and state in Application Support and cache in Caches`() {
        val support = absolutePath("/Users/me/Library/Application Support")
        val expected = BaseDirs(
            home = absolutePath("/Users/me"),
            configHome = support,
            dataHome = support,
            stateHome = support,
            cacheHome = absolutePath("/Users/me/Library/Caches"),
            tempHome = Path("/tmp"),
            dataDirs = listOf(Path("/Library/Application Support")),
            configDirs = listOf(Path("/Library/Application Support")),
            naming = AppNaming.Apple,
        )

        assertEquals(Ok(expected), macosBaseDir(CheckedVariables(envOf())::invoke, userHome = macHome))
    }

    @Test
    fun `macos with the Xdg layout puts the XDG roots under the account home`() {
        val expected = BaseDirs(
            home = absolutePath("/Users/me"),
            configHome = absolutePath("/Users/me/.config"),
            dataHome = absolutePath("/Users/me/.local/share"),
            stateHome = absolutePath("/Users/me/.local/state"),
            cacheHome = absolutePath("/Users/me/.cache"),
            tempHome = Path("/tmp"),
            dataDirs = xdgDataDirs,
            configDirs = xdgConfigDirs,
        )

        assertEquals(Ok(expected), baseDirFor(HostOs.of("Mac OS X"), envOf(), userHome = macHome, DirLayout.Xdg))
    }

    @Test
    fun `macos with the Xdg layout takes each root from its XDG variable`() {
        val env = envOf(
            "XDG_CONFIG_HOME" to absolute("/xdg/config"),
            "XDG_DATA_HOME" to absolute("/xdg/data"),
            "XDG_STATE_HOME" to absolute("/xdg/state"),
            "XDG_CACHE_HOME" to absolute("/xdg/cache"),
        )
        val dirs = baseDirFor(HostOs.of("Mac OS X"), env, userHome = macHome, DirLayout.Xdg).assertSuccess()

        assertEquals(
            listOf(
                absolutePath("/xdg/config"),
                absolutePath("/xdg/data"),
                absolutePath("/xdg/state"),
                absolutePath("/xdg/cache"),
            ),
            listOf(dirs.configHome, dirs.dataHome, dirs.stateHome, dirs.cacheHome),
        )
    }

    @Test
    fun `macos with the Xdg layout puts the roots under HOME as Linux does`() {
        val dirs = baseDirFor(
            HostOs.of("Mac OS X"),
            envOf("HOME" to absolute("/tmp/sandbox")),
            userHome = macHome,
            DirLayout.Xdg,
        )

        assertEquals(absolutePath("/tmp/sandbox/.config"), dirs.assertSuccess().configHome)
    }

    @Test
    fun `the layout changes nothing on Linux and Windows`() {
        val env = envOf(
            "HOME" to absolute("/home/me"),
            "APPDATA" to absolute("/roaming"),
            "LOCALAPPDATA" to absolute("/local"),
            "TEMP" to absolute("/temp"),
        )

        for (os in listOf("Linux", "Windows 11").map(HostOs::of)) {
            assertEquals(baseDirFor(os, env, userHome = linuxHome), baseDirFor(os, env, linuxHome, DirLayout.Xdg))
        }
    }

    @Test
    fun `each platform names the folder of an app its own way`() {
        val env = envOf(
            "HOME" to absolute("/home/me"),
            "APPDATA" to absolute("/roaming"),
            "LOCALAPPDATA" to absolute("/local"),
            "TEMP" to absolute("/temp"),
        )
        val naming = { os: String, layout: DirLayout ->
            baseDirFor(HostOs.of(os), env, linuxHome, layout).assertSuccess().naming
        }

        assertEquals(AppNaming.Xdg, naming("Linux", DirLayout.Native))
        assertEquals(AppNaming.Windows, naming("Windows 11", DirLayout.Native))
        assertEquals(AppNaming.Apple, naming("Mac OS X", DirLayout.Native))
        assertEquals(AppNaming.Xdg, naming("Mac OS X", DirLayout.Xdg))
    }

    @Test
    fun `macos without a home is UnableToResolve Home`() {
        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Home)),
            macosBaseDir(CheckedVariables(envOf())::invoke, userHome = null),
        )
    }

    @Test
    fun `the Apple layout keeps config data and state in support and lists the system support folders`() {
        val support = absolutePath("/Users/me/Library/Application Support")
        val caches = absolutePath("/Users/me/Library/Caches")
        val temp = absolutePath("/private/var/folders/xy/T")
        val shared = listOf(Path("/Library/Application Support"))
        val expected = BaseDirs(
            home = absolutePath("/Users/me"),
            configHome = support,
            dataHome = support,
            stateHome = support,
            cacheHome = caches,
            tempHome = temp,
            dataDirs = shared,
            configDirs = shared,
            naming = AppNaming.Apple,
        )

        assertEquals(Ok(expected), appleBaseDir(absolutePath("/Users/me"), support, caches, temp, shared))
    }

    @Test
    fun `the Apple layout without a support or caches folder is UnableToResolve for that one`() {
        val home = absolutePath("/Users/me")
        val temp = Path("/tmp")
        val caches = absolutePath("/Users/me/Library/Caches")

        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Config)),
            appleBaseDir(home, support = null, caches = null, temp, systemSupport = emptyList()),
        )
        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Cache)),
            appleBaseDir(
                home,
                support = absolutePath("/Users/me/Library/Application Support"),
                caches = null,
                temp,
                emptyList(),
            ),
        )
        val withoutShared = appleBaseDir(
            home,
            absolutePath("/Users/me/Library/Application Support"),
            caches,
            temp,
            emptyList(),
        )
        assertEquals(emptyList(), withoutShared.assertSuccess().dataDirs)
    }

    @Test
    fun `TMPDIR is the temp root on Linux and macOS`() {
        val env = envOf("HOME" to absolute("/home/me"), "TMPDIR" to absolute("/run/user/1000/tmp"))
        val expected = absolutePath("/run/user/1000/tmp")

        assertEquals(expected, baseDirFor(HostOs.of("Linux"), env, userHome = null).assertSuccess().tempHome)
        assertEquals(expected, baseDirFor(HostOs.of("Mac OS X"), env, userHome = macHome).assertSuccess().tempHome)
    }

    @Test
    fun `a blank or missing TMPDIR leaves the temp root at slash tmp`() {
        val blank = envOf("HOME" to absolute("/home/me"), "TMPDIR" to " ")

        assertEquals(Path("/tmp"), baseDirFor(HostOs.of("Linux"), blank, userHome = null).assertSuccess().tempHome)
        assertEquals(
            Path("/tmp"),
            baseDirFor(HostOs.of("Mac OS X"), blank, userHome = macHome).assertSuccess().tempHome,
        )
        assertEquals(
            Path("/tmp"),
            baseDirFor(HostOs.of("Linux"), envOf("HOME" to absolute("/home/me")), null).assertSuccess().tempHome,
        )
    }

    @Test
    fun `trailing separators on HOME give the same roots`() {
        for (home in listOf(absolute("/x/home/"), absolute("/x/home//"))) {
            val roots = baseDirFor(HostOs.of("Linux"), envOf("HOME" to home), userHome = null).assertSuccess()

            assertEquals(absolutePath("/x/home"), roots.home)
            assertEquals(absolutePath("/x/home/.config"), roots.configHome)
            assertEquals(absolutePath("/x/home/.local/share"), roots.dataHome)
        }
    }

    @Test
    fun `a HOME at a root keeps the roots directly under it`() {
        val roots = baseDirFor(HostOs.of("Linux"), envOf("HOME" to absolute("/")), userHome = null).assertSuccess()

        assertEquals(absolutePath("/"), roots.home)
        assertEquals(absolutePath("/.config"), roots.configHome)
    }

    @Test
    fun `trailing separators on an XDG variable give the same root`() {
        for (config in listOf(absolute("/x/config/"), absolute("/x/config//"))) {
            val env = envOf("HOME" to absolute("/home/me"), "XDG_CONFIG_HOME" to config)

            assertEquals(
                absolutePath("/x/config"),
                baseDirFor(HostOs.of("Linux"), env, userHome = null).assertSuccess().configHome,
            )
        }
    }

    @Test
    fun `strict turns the first variable read as not absolute into NotAbsolute`() {
        val env = envOf("HOME" to "rel", "XDG_CONFIG_HOME" to "cfg")

        assertEquals(
            Err(DirsError.NotAbsolute("HOME", OsString("rel"))),
            baseDirFor(HostOs.of("Linux"), env, linuxHome, strict = true),
        )
        assertEquals(
            Err(DirsError.NotAbsolute("APPDATA", OsString("roaming"))),
            baseDirFor(HostOs.of("Windows 11"), envOf("APPDATA" to "roaming"), userHome = profile, strict = true),
        )
    }

    @Test
    fun `strict leaves roots read from absolute or unset variables as they are`() {
        val env = envOf("HOME" to absolute("/home/me"), "XDG_STATE_HOME" to absolute("/state"))

        assertEquals(
            baseDirFor(HostOs.of("Linux"), env, linuxHome),
            baseDirFor(HostOs.of("Linux"), env, linuxHome, strict = true),
        )
    }

    @Test
    fun `strict refuses a blank variable as Blank`() {
        val env = envOf("HOME" to absolute("/home/me"), "XDG_STATE_HOME" to " ")

        assertEquals(
            Err(DirsError.Blank("XDG_STATE_HOME", OsString(" "))),
            baseDirFor(HostOs.of("Linux"), env, linuxHome, strict = true),
        )
    }

    @Test
    fun `strict names the variable rather than the root it left missing`() {
        assertEquals(
            Err(DirsError.NotAbsolute("HOME", OsString("home/me"))),
            baseDirFor(HostOs.of("Linux"), envOf("HOME" to "home/me"), userHome = null, strict = true),
        )
    }

    @Test
    fun `linux reads HOME then TMPDIR then the XDG variables then the XDG lists in a fixed order`() {
        val read = mutableListOf<String>()

        linuxWith({ name -> OsString(absolute("/${name.lowercase()}")).also { read += name } }) { null }.assertSuccess()

        val expected = listOf(
            "HOME",
            "TMPDIR",
            "XDG_CONFIG_HOME",
            "XDG_DATA_HOME",
            "XDG_STATE_HOME",
            "XDG_CACHE_HOME",
            "XDG_RUNTIME_DIR",
            "XDG_DATA_DIRS",
            "XDG_CONFIG_DIRS",
        )
        assertEquals(expected, read)
    }

    @Test
    fun `strict with no home at all is UnableToResolve Home before a relative XDG variable is read`() {
        assertEquals(
            Err(DirsError.UnableToResolve(DirKind.Home)),
            baseDirFor(HostOs.of("Linux"), envOf("XDG_CACHE_HOME" to "cache"), userHome = null, strict = true),
        )
    }

    @Test
    fun `strict with the Xdg layout on macos turns a relative XDG variable into NotAbsolute`() {
        assertEquals(
            Err(DirsError.NotAbsolute("XDG_CONFIG_HOME", OsString("cfg"))),
            baseDirFor(HostOs.of("Mac OS X"), envOf("XDG_CONFIG_HOME" to "cfg"), macHome, DirLayout.Xdg, strict = true),
        )
    }
}
