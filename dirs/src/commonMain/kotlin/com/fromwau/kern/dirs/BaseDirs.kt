package com.fromwau.kern.dirs

import com.fromwau.kern.env.Variables
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.path.printed
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.text.oneNameProblem
import kotlin.uuid.Uuid

/**
 * The platform's roots for each kind of app file, before any app name is applied. Get the current
 * platform's from [BaseDirsFactory.create]. To override one root, copy it: `base.copy(stateHome = override)`.
 *
 * [home] is `$HOME` on Linux, or the account's home when that is unset, blank or relative. It is the account's
 * home on macOS, except in a sandboxed native app, where it is the app's container; the user profile on Windows;
 * `filesDir` on Android; and the app's sandbox on iOS, tvOS and watchOS.
 *
 * On tvOS [configHome], [dataHome] and [stateHome] are a folder in Caches, the one place an Apple TV lets an app write
 * files. The system may empty it while the app is not running, so keep there only what the app can fetch or make again.
 *
 * [tempHome] is where scratch files go: `$TMPDIR` on Linux and on the JVM on Linux and macOS, falling back to `/tmp`;
 * the folder Foundation reports on every native Apple platform, which is the container's inside a sandbox; `%TEMP%`
 * on Windows, native or JVM; and `tmp` in the app's cache directory on Android.
 *
 * [runtimeHome] is `$XDG_RUNTIME_DIR` on Linux, a folder only this user may enter that is emptied at logout,
 * for sockets and other per-session files. It is taken only when it names an existing folder this user owns with
 * access mode 0700, as the XDG Base Directory spec requires of it. Otherwise, or when unset, or off Linux, it is null;
 * a value that was refused is listed in [ignored]. No other platform has a folder with those guarantees.
 *
 * [dataDirs] and [configDirs] are the system-wide folders to search after [dataHome] and [configHome], most important
 * first, for files installed for every user. On Linux and macOS under [DirLayout.Xdg] they are `$XDG_DATA_DIRS` and
 * `$XDG_CONFIG_DIRS` split at `:`, else `/usr/local/share`, `/usr/share` and `/etc/xdg`. A relative entry is listed in
 * [ignored], a blank one is skipped, and a list with no absolute entry left counts as unset. Both are
 * `/Library/Application Support` on macOS's own layout and `%ProgramData%` on Windows, when set. Android, iOS,
 * tvOS and watchOS have no folder shared between apps, so both are empty there.
 *
 * [naming] is how this platform names an app's folder from an [AppId], set by the factory.
 *
 * [ignored] lists each environment variable the factory read as unset because of its value, with the reason: one set
 * but blank, one set to something other than an absolute path, such as a relative `XDG_CONFIG_HOME=cfg`, or an
 * `XDG_RUNTIME_DIR` that names no private folder. A list variable is listed once per relative entry, with that entry
 * as its value. An unset variable is not listed. It is always empty on Android, iOS, tvOS and
 * watchOS, which read none, and from a factory made with `strict = true`, which answers [DirsError.Blank],
 * [DirsError.NotAbsolute] or [DirsError.NotPrivate] instead.
 */
public data class BaseDirs(
    val home: Path,
    val configHome: Path,
    val dataHome: Path,
    val stateHome: Path,
    val cacheHome: Path,
    val tempHome: Path,
    val runtimeHome: Path? = null,
    val naming: AppNaming = AppNaming.Xdg,
    val ignored: List<IgnoredVariable> = emptyList(),
    val dataDirs: List<Path> = emptyList(),
    val configDirs: List<Path> = emptyList(),
) {
    /**
     * Each root with [name] appended; on Linux, `forApp("echod")` gives `~/.config/echod` and its siblings. Where
     * the cache and state roots are one folder, as on Windows, cache is a `cache` folder inside the app's state
     * folder. Call this once per run and pass the result around, since every call draws a new [runId] by default.
     *
     * @param name the app's folder name under each root, which has to be one folder name: an empty name, `.`,
     *   `..`, a name holding `/` (or `\` on Windows), a NUL or half of a surrogate pair, or one longer than 255 bytes
     *   in UTF-8 is [DirsError.InvalidAppName].
     * @param runId the last segment of [AppDirs.temp], so every run gets a scratch folder of its own. Pass a fixed
     *   id to reuse one.
     * @return the app's directories. They are only computed: nothing is created.
     */
    public fun forApp(
        name: String,
        runId: Uuid = Uuid.random(),
    ): Result<AppDirs, DirsError> = forFolders(listOf(name), runId)

    /**
     * Each root with [id]'s folder appended, named the way this platform names an app's folder ([naming]):
     * `AppId("com", "Foo Corp", "Bar App")` is `barapp` on Linux, `com.Foo-Corp.Bar-App` on macOS's own layout and
     * `Foo Corp\Bar App` on Windows. Otherwise as [forApp] with a name.
     *
     * @return the app's directories, or [DirsError.InvalidAppName] naming the folder when one would not be a
     *   single folder name.
     */
    public fun forApp(
        id: AppId,
        runId: Uuid = Uuid.random(),
    ): Result<AppDirs, DirsError> =
        // Checked before naming, which drops empty parts and would leave the organization's folder.
        if (id.application.isOneFolderName()) {
            forFolders(naming.foldersOf(id), runId)
        } else {
            Err(DirsError.InvalidAppName(id.application))
        }

    private fun forFolders(
        folders: List<String>,
        runId: Uuid,
    ): Result<AppDirs, DirsError> {
        folders.firstOrNull { !it.isOneFolderName() }?.let { return Err(DirsError.InvalidAppName(it)) }
        val under = { root: Path -> folders.fold(root) { path, folder -> path.entry(OsString(folder)) } }
        return Ok(
            AppDirs(
                config = under(configHome),
                data = under(dataHome),
                state = under(stateHome),
                cache = if (cacheHome == stateHome) Path(under(stateHome), "cache") else under(cacheHome),
                temp = Path(under(tempHome), runId.toString()),
                runtime = runtimeHome?.let(under),
                dataDirs = dataDirs.map(under),
                configDirs = configDirs.map(under),
                ignored = ignored,
            ),
        )
    }

    public companion object {
        /**
         * This account's own home, which [current] takes when `HOME` is unset, blank or relative, and on Windows native
         * `USERPROFILE`: the account database's on Linux native, Foundation's `NSHomeDirectory()` on macOS native,
         * `user.home` on the JVM, `os.homedir()` on Node and the profile folder `GetUserProfileDirectoryW` names on
         * Windows native. Null where the platform has no such home, as on Android, iOS, tvOS, watchOS, WASI and in
         * a browser, or when it is not an absolute path. Pass it to [fromXdg] to resolve a set of variables as
         * [current] resolves the real environment.
         *
         * ```kotlin
         * val base = BaseDirs.fromXdg(variables, accountHome = BaseDirs.accountHome())
         * ```
         */
        public fun accountHome(): Path? = platformAccountHome()

        /**
         * Every root in a folder of its own below [root], such as a test's scratch folder: `home`, `config`, `data`,
         * `state`, `cache`, `tmp` and `run`, the last as [BaseDirs.runtimeHome]. Nothing is created, and
         * [BaseDirs.ignored], [BaseDirs.dataDirs] and [BaseDirs.configDirs] are empty.
         *
         * ```kotlin
         * val dirs = BaseDirs.under(scratch).forApp("myapp").getOrElse { error("not one folder name: $it") }
         * ```
         *
         * @param naming how [BaseDirs.forApp] names an app's folder from an [AppId].
         */
        public fun under(
            root: Path,
            naming: AppNaming = AppNaming.Xdg,
        ): BaseDirs = BaseDirs(
            home = Path(root, "home"),
            configHome = Path(root, "config"),
            dataHome = Path(root, "data"),
            stateHome = Path(root, "state"),
            cacheHome = Path(root, "cache"),
            tempHome = Path(root, "tmp"),
            runtimeHome = Path(root, "run"),
            naming = naming,
        )

        /**
         * The roots the Linux factory resolves, read from [variables] instead of this process's environment, so a test
         * can check how an app starts under any set of variables. Each variable is read as the Linux factory reads it,
         * `strict` included, `XDG_DATA_DIRS` and `XDG_CONFIG_DIRS` among them. macOS under [DirLayout.Xdg] takes the
         * same home and XDG roots, but keeps the system's temp folder and has no runtime root.
         *
         * ```kotlin
         * val variables = MapVariables(mapOf("HOME" to "/home/test"))
         * val base = BaseDirs.fromXdg(variables, accountHome = null).getOrElse { error("$it") }
         * ```
         *
         * It follows Linux's layout, and its defaults (`/tmp`, `/usr/local/share`, `/usr/share`, `/etc/xdg`) are POSIX
         * paths, meaningful on a POSIX host. A value is absolute by the rules of the host it runs on: on Windows that
         * takes a drive such as `C:\` or a share, so pass such values there. `/home/test` counts as relative on
         * Windows and, without [accountHome], gives no home.
         *
         * It touches the file system only to check that the folder `XDG_RUNTIME_DIR` names is private, as the Linux
         * factory does. That check can pass on Linux, native or on the JVM, on Apple native and on Android; on the JVM
         * on macOS and on Windows the folder counts as not private.
         *
         * @param variables the environment variables, such as kern:env's `MapVariables`, values read as the system
         *   would hold them, so one that is not valid text names its folder byte for byte. A blank value counts as
         *   unset and is listed in [BaseDirs.ignored] as [IgnoredBecause.Blank], or is [DirsError.Blank] with
         *   [strict]: a blank `HOME` then is that error even when [accountHome] would give a home.
         * @param accountHome the account's own home, which the factory reads from the account database on native Linux
         *   and from `user.home` on the JVM, taken when `HOME` is unset, blank or relative. One that is not absolute
         *   counts as missing.
         * @param strict whether a blank variable is [DirsError.Blank], one holding a NUL [DirsError.HoldsNul], one set
         *   to something other than an absolute path [DirsError.NotAbsolute], and an `XDG_RUNTIME_DIR` that names no
         *   private folder [DirsError.NotPrivate], rather than listed in [BaseDirs.ignored].
         * @return the roots; [DirsError.UnableToResolve] with [DirKind.Home] when neither `HOME` nor [accountHome]
         *   gives a home; or, when [strict], the error for the first variable it would list in [BaseDirs.ignored].
         */
        public fun fromXdg(
            variables: Variables,
            accountHome: Path?,
            strict: Boolean = false,
        ): Result<BaseDirs, DirsError> = linuxBaseDir(variables::getOs, { accountHome?.asRoot() }, strict)
    }
}

/** An environment variable a [BaseDirsFactory] read as unset because of its [value], for the [reason] given. */
public data class IgnoredVariable(
    val name: String,
    val value: OsString,
    val reason: IgnoredBecause,
) {
    override fun toString(): String = printed("IgnoredVariable", "name" to name, "value" to value, "reason" to reason)
}

/** Why a [BaseDirsFactory] read an environment variable as unset. */
public enum class IgnoredBecause {
    /** The value is not an absolute path, so it would move with the working directory. */
    NotAbsolute,

    /**
     * `XDG_RUNTIME_DIR` names no folder that this user owns with access mode 0700: it is missing, not a folder,
     * another user's, or has another mode.
     */
    NotPrivateFolder,

    /** The variable is set, but empty or only whitespace. */
    Blank,

    /** The value holds a NUL character, which no path can hold. */
    HoldsNul,
}

/**
 * The error a factory made with `strict = true` answers for this variable instead of listing it in [BaseDirs.ignored]:
 * [DirsError.NotAbsolute] for [IgnoredBecause.NotAbsolute], [DirsError.NotPrivate] for
 * [IgnoredBecause.NotPrivateFolder], [DirsError.Blank] for [IgnoredBecause.Blank], and [DirsError.HoldsNul] for
 * [IgnoredBecause.HoldsNul], each naming the variable and its value.
 *
 * ```kotlin
 * val refused = base.ignored.firstOrNull { it.reason != IgnoredBecause.NotPrivateFolder }?.toError()
 * ```
 */
public fun IgnoredVariable.toError(): DirsError = when (reason) {
    IgnoredBecause.NotAbsolute -> DirsError.NotAbsolute(name, value)
    IgnoredBecause.NotPrivateFolder -> DirsError.NotPrivate(name, value)
    IgnoredBecause.Blank -> DirsError.Blank(name, value)
    IgnoredBecause.HoldsNul -> DirsError.HoldsNul(name, value)
}

/** Whether this names exactly one folder below a root, rather than none, the root's parent or several. */
private fun String.isOneFolderName(): Boolean = oneNameProblem() == null

/**
 * One app's directories. Outside the XDG layout (Linux, or macOS under [DirLayout.Xdg]), config and data are the
 * same directory, and so is state on Apple's platforms. Cache never shares a directory with state, so clearing it
 * never loses state.
 *
 * [temp] is this run's own scratch folder, `tempHome/<name>/<runId>`. Like every path here it is only
 * computed: `withRunTemp` from `kern:fs` creates it, claims it for this run and clears it when the run is done.
 *
 * [runtime] is null wherever [BaseDirs.runtimeHome] is.
 *
 * [dataDirs] and [configDirs] are [BaseDirs.dataDirs] and [BaseDirs.configDirs] with the app's folder appended, where
 * a package installs files for every user, such as `/usr/share/myapp`. Search them after [data] and [config].
 *
 * [ignored] is [BaseDirs.ignored] of the roots these came from, so an app holding only these can still report a
 * variable the factory read as unset.
 */
public data class AppDirs(
    val config: Path,
    val data: Path,
    val state: Path,
    val cache: Path,
    val temp: Path,
    val runtime: Path? = null,
    val ignored: List<IgnoredVariable> = emptyList(),
    val dataDirs: List<Path> = emptyList(),
    val configDirs: List<Path> = emptyList(),
)

/**
 * Which root [DirsError.UnableToResolve] is about. [Config] also stands for data and state wherever they share
 * its directory, and [Cache] for state on Windows, where both are `%LOCALAPPDATA%`.
 */
public enum class DirKind {
    Home,
    Config,
    Cache,
    Temp,
}

/** Why [BaseDirsFactory.create] or [BaseDirs.forApp] failed. */
public sealed interface DirsError : ResultError {
    /**
     * The environment or the OS had no answer for the [kind] root. Linux, and macOS on the JVM, can only miss
     * [DirKind.Home]. Windows can miss [DirKind.Home], `%APPDATA%` ([DirKind.Config]), `%LOCALAPPDATA%`
     * ([DirKind.Cache]) or `%TEMP%` ([DirKind.Temp]). Apple native's own layout can miss [DirKind.Config] or
     * [DirKind.Cache], and Android never fails. [ignored] lists the variables read as unset on the way, as
     * [BaseDirs.ignored] does, such as a relative `%APPDATA%` behind a missing [DirKind.Config].
     */
    public data class UnableToResolve(
        val kind: DirKind,
        val ignored: List<IgnoredVariable> = emptyList(),
    ) : DirsError

    /**
     * The name given to [BaseDirs.forApp], or a folder an [AppId] makes, is not one folder name: it is empty, `.`,
     * `..`, holds a `/` (or a `\` on Windows), a NUL or half of a surrogate pair standing alone, or is longer than 255
     * bytes in UTF-8.
     */
    public data class InvalidAppName(val name: String) : DirsError

    /**
     * A factory made with `strict = true` read the environment variable [name] as [value], which is not an absolute
     * path, where one that is not strict would list it in [BaseDirs.ignored] and count it as unset.
     */
    public data class NotAbsolute(
        val name: String,
        val value: OsString,
    ) : DirsError {
        override fun toString(): String = printed("NotAbsolute", "name" to name, "value" to value)
    }

    /**
     * A factory made with `strict = true` read `XDG_RUNTIME_DIR`, as [name], as [value], which names no folder this
     * user owns with access mode 0700. A factory that is not strict lists it in [BaseDirs.ignored] as
     * [IgnoredBecause.NotPrivateFolder] instead and leaves [BaseDirs.runtimeHome] null.
     */
    public data class NotPrivate(
        val name: String,
        val value: OsString,
    ) : DirsError {
        override fun toString(): String = printed("NotPrivate", "name" to name, "value" to value)
    }

    /**
     * A factory made with `strict = true` read the environment variable [name] as [value], which is empty or only
     * whitespace, where one that is not strict would list it in [BaseDirs.ignored] as [IgnoredBecause.Blank] and count
     * it as unset.
     */
    public data class Blank(
        val name: String,
        val value: OsString,
    ) : DirsError {
        override fun toString(): String = printed("Blank", "name" to name, "value" to value)
    }

    /**
     * A factory made with `strict = true` read the environment variable [name] as [value], which holds a NUL
     * character, where one that is not strict would list it in [BaseDirs.ignored] as [IgnoredBecause.HoldsNul] and
     * count it as unset.
     */
    public data class HoldsNul(
        val name: String,
        val value: OsString,
    ) : DirsError {
        override fun toString(): String = printed("HoldsNul", "name" to name, "value" to value)
    }
}
