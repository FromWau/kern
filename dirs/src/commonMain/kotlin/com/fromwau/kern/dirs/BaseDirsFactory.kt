package com.fromwau.kern.dirs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

/**
 * Resolves the current platform's [BaseDirs]. Common code can hold and call one; only platform code
 * constructs it, because Android's needs a `Context`:
 *
 * ```kotlin
 * // androidMain
 * val factory = BaseDirsFactory(context)
 * // jvmMain and macosMain, for a command-line tool that wants the XDG layout on macOS
 * val factory = BaseDirsFactory(DirLayout.Xdg)
 * // every other target
 * val factory = BaseDirsFactory()
 * // JVM, Linux, macOS and Windows native: a relative variable is an error rather than ignored
 * val factory = BaseDirsFactory(strict = true)
 * // common code
 * factory.create().flatMap { it.forApp("myapp") }
 * ```
 */
public expect class BaseDirsFactory {
    /**
     * Reads the environment and asks the OS where its directories are. It never creates or touches them,
     * except on Android, where the Context's own directory getters create the app's sandbox directories
     * when they are missing.
     */
    public fun create(): Result<BaseDirs, DirsError>
}

/**
 * Picks the rules for [os]. [env] reads the raw environment, values as the system holds them; a blank value counts as
 * unset unless [strict] makes it [DirsError.Blank], and so does a relative one unless [strict] makes it
 * [DirsError.NotAbsolute]. A [userHome] that is not an absolute path counts as unset as well: the JDK reports `?` when
 * it cannot find the account.
 * [isPrivateFolder] decides whether `XDG_RUNTIME_DIR` is taken.
 */
internal fun baseDirFor(
    os: HostOs,
    env: (String) -> OsString?,
    userHome: Path?,
    layout: DirLayout = DirLayout.Native,
    strict: Boolean = false,
    isPrivateFolder: (Path) -> Boolean = ::isPrivateFolder,
): Result<BaseDirs, DirsError> {
    val pathVariable = CheckedVariables(env)
    val home = userHome?.asRoot()
    val dirs = when (os) {
        HostOs.Apple.MacOs -> when (layout) {
            DirLayout.Native -> macosBaseDir(pathVariable::invoke, home)
            DirLayout.Xdg -> return macosXdgBaseDir(env, { home }, strict) { tempRoot(it::invoke) }
        }
        HostOs.Windows -> windowsBaseDir(pathVariable::invoke, home)
        else -> return linuxBaseDir(env, { home }, strict, isPrivateFolder)
    }
    return dirs.withIgnored(pathVariable, strict)
}

/** macOS's roots under [userHome] as Foundation lays them out, with `$TMPDIR`, else `/tmp`, as the temp root. */
internal fun macosBaseDir(
    env: (String) -> Path?,
    userHome: Path?,
): Result<BaseDirs, DirsError> {
    val home = userHome ?: return Err(DirsError.UnableToResolve(DirKind.Home))
    return appleBaseDir(
        home = home,
        support = Path(home, "Library", "Application Support"),
        caches = Path(home, "Library", "Caches"),
        temp = tempRoot(env),
        systemSupport = listOf(SYSTEM_SUPPORT),
    )
}

/**
 * Apple's layout: [support], the user's Application Support, for config, data and state; [caches] for the cache; and
 * [systemSupport], the Application Support folders shared by every user, as the system lists. A [support] or [caches]
 * the system did not name is [DirsError.UnableToResolve].
 */
internal fun appleBaseDir(
    home: Path,
    support: Path?,
    caches: Path?,
    temp: Path,
    systemSupport: List<Path>,
): Result<BaseDirs, DirsError> {
    val config = support ?: return Err(DirsError.UnableToResolve(DirKind.Config))
    val cache = caches ?: return Err(DirsError.UnableToResolve(DirKind.Cache))
    return Ok(
        BaseDirs(
            home = home,
            configHome = config,
            dataHome = config,
            stateHome = config,
            cacheHome = cache,
            tempHome = temp,
            dataDirs = systemSupport,
            configDirs = systemSupport,
            naming = AppNaming.Apple,
        ),
    )
}

/** macOS's Application Support for every user, which Foundation names in its local domain. */
private val SYSTEM_SUPPORT = Path("/Library/Application Support")

/**
 * Windows' roots: [userHome] as the home, the rest from `%APPDATA%`, `%LOCALAPPDATA%` and `%TEMP%`, and `%ProgramData%`
 * as the one system folder for data and config, none when it is unset.
 */
internal fun windowsBaseDir(
    env: (String) -> Path?,
    userHome: Path?,
): Result<BaseDirs, DirsError> {
    val home = userHome ?: return Err(DirsError.UnableToResolve(DirKind.Home))
    val appData = env("APPDATA") ?: return Err(DirsError.UnableToResolve(DirKind.Config))
    val localAppData = env("LOCALAPPDATA") ?: return Err(DirsError.UnableToResolve(DirKind.Cache))
    val temp = env("TEMP") ?: return Err(DirsError.UnableToResolve(DirKind.Temp))
    val programData = listOfNotNull(env("ProgramData"))

    return Ok(
        BaseDirs(
            home = home,
            configHome = appData,
            dataHome = appData,
            stateHome = localAppData,
            cacheHome = localAppData,
            tempHome = temp,
            dataDirs = programData,
            configDirs = programData,
            naming = AppNaming.Windows,
        ),
    )
}

/**
 * Linux's roots from [env]: the XDG rules, with `$TMPDIR`, else `/tmp`, as the temp root and the runtime root checked
 * by [isPrivateFolder], with the variables read as unset attached, or the first of them as the error when [strict].
 */
internal fun linuxBaseDir(
    env: (String) -> OsString?,
    accountHome: () -> Path?,
    strict: Boolean,
    isPrivateFolder: (Path) -> Boolean = ::isPrivateFolder,
): Result<BaseDirs, DirsError> {
    val variables = CheckedVariables(env)
    return resolveXdg(variables, accountHome, { tempRoot(variables::invoke) }, isPrivateFolder)
        .withIgnored(variables, strict)
}

/**
 * macOS's roots under the XDG layout: Linux's rules with [tempHome] as the temp root and no runtime root, which no
 * folder on macOS has the guarantees of.
 */
internal fun macosXdgBaseDir(
    env: (String) -> OsString?,
    accountHome: () -> Path?,
    strict: Boolean,
    tempHome: (CheckedVariables) -> Path,
): Result<BaseDirs, DirsError> {
    val variables = CheckedVariables(env)
    return resolveXdg(variables, accountHome, { tempHome(variables) }, isPrivateFolder = null)
        .withIgnored(variables, strict)
}

/** Where scratch files go on Linux and macOS: `$TMPDIR`, else `/tmp`. */
internal fun tempRoot(env: (String) -> Path?): Path = env("TMPDIR") ?: Path("/tmp")

/** This account's own home as the platform knows it apart from `HOME`, when it is an absolute path; null where none. */
internal expect fun platformAccountHome(): Path?
