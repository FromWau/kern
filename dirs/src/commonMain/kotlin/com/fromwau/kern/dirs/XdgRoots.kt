package com.fromwau.kern.dirs

import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.toCBytesOrNull
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

/**
 * [env] with every value [asRoot], so a relative one reads as unset, and so does a blank one. Values are read as the
 * system holds them, so a folder whose name is not valid text is still that folder. Each value read as unset that way,
 * or by [privateFolder] or [rootList], is kept in [ignored], once per name and value, in the order it was first read.
 */
internal class CheckedVariables(private val env: (String) -> OsString?) {
    private val rejected = LinkedHashMap<Pair<String, OsString>, IgnoredVariable>()

    val ignored: List<IgnoredVariable> get() = rejected.values.toList()

    operator fun invoke(name: String): Path? {
        val value = valueOf(name) ?: return null
        return rootOrIgnored(name, value)
    }

    /**
     * The variable [name] as [invoke] reads it, also read as unset when [isPrivate] says the folder it names is not one
     * only this user may enter.
     */
    fun privateFolder(
        name: String,
        isPrivate: (Path) -> Boolean,
    ): Path? {
        val value = valueOf(name) ?: return null
        val root = rootOrIgnored(name, value) ?: return null
        return if (isPrivate(root)) root else ignore(name, value, IgnoredBecause.NotPrivateFolder)
    }

    /**
     * The list variable [name] split at `:` into roots, each relative entry dropped and kept in [ignored] on its own
     * and each blank one or repeat dropped silently; null when it is unset, blank, or leaves no root.
     */
    fun rootList(name: String): List<Path>? {
        val value = valueOf(name) ?: return null
        val roots = value
            .splitAtColons()
            .filterNot { it.isBlank() }
            .mapNotNull { entry -> rootOrIgnored(name, entry) }
            .distinct()
        return roots.ifEmpty { null }
    }

    /** [value] [asRoot], or null with the reason it is none kept in [ignored]. */
    private fun rootOrIgnored(
        name: String,
        value: OsString,
    ): Path? = when {
        NUL in value.encodedBytes() -> ignore(name, value, IgnoredBecause.HoldsNul)
        else -> Path(value).asRoot() ?: ignore(name, value, IgnoredBecause.NotAbsolute)
    }

    /** The variable [name] as set, a blank one read as unset. */
    private fun valueOf(name: String): OsString? {
        val value = env(name) ?: return null
        return if (value.isBlank()) ignore(name, value, IgnoredBecause.Blank) else value
    }

    private fun ignore(
        name: String,
        value: OsString,
        reason: IgnoredBecause,
    ): Nothing? {
        val key = name to value
        if (key !in rejected) rejected[key] = IgnoredVariable(name, value, reason)
        return null
    }
}

/** Whether this is empty or only whitespace; a value that is not text never is. */
private fun OsString.isBlank(): Boolean = toStringOrNull()?.isBlank() == true

/** This value cut at each `:`, as an XDG list is on every host; `:` is one byte in any of its encodings. */
private fun OsString.splitAtColons(): List<OsString> {
    val units = encodedBytes()
    val entries = mutableListOf<OsString>()
    var start = 0
    for (index in 0..units.size) {
        if (index < units.size && units[index] != COLON) continue
        entries += OsString.fromSystemBytes(units.copyOfRange(start, index))
        start = index + 1
    }
    return entries
}

private const val COLON = ':'.code.toByte()

/**
 * This answer with the variables [variables] ignored attached, to the roots or to the root that could not be had; or,
 * when [strict], the error for the first of them, as [toError] gives it.
 */
internal fun Result<BaseDirs, DirsError>.withIgnored(
    variables: CheckedVariables,
    strict: Boolean,
): Result<BaseDirs, DirsError> {
    val ignored = variables.ignored
    val first = ignored.firstOrNull()
    if (strict && first != null) return Err(first.toError())
    return when (this) {
        is Result.Success -> Ok(value.copy(ignored = ignored))
        is Result.Error -> Err((error as? DirsError.UnableToResolve)?.copy(ignored = ignored) ?: error)
    }
}

/**
 * This path as a root, or null when it holds a NUL, which no system call can take, or is not an absolute path, since a
 * relative one would move with the working directory. A trailing separator is kept as written.
 */
internal fun Path.asRoot(): Path? = takeIf { it.isAbsolute && it.toCBytesOrNull() != null }

private const val NUL: Byte = 0

/**
 * The XDG roots, the one rule every XDG layout resolves by: home from `$HOME`, else [accountHome], the account's own
 * home, asked only without it; [tempHome]; each root from its `XDG_*` variable in [env] when that is set, else under
 * home; when [isPrivateFolder] is given, the runtime root from `$XDG_RUNTIME_DIR` when it says only this user may
 * enter the folder it names; and the system search lists from `$XDG_DATA_DIRS` and `$XDG_CONFIG_DIRS`, else the
 * spec's defaults. The variables are read in that order.
 */
internal fun resolveXdg(
    env: CheckedVariables,
    accountHome: () -> Path?,
    tempHome: () -> Path,
    isPrivateFolder: ((Path) -> Boolean)?,
): Result<BaseDirs, DirsError> {
    // The account's home ignores $HOME, which XDG's defaults are relative to.
    val home = env("HOME") ?: accountHome() ?: return Err(DirsError.UnableToResolve(DirKind.Home))
    val temp = tempHome()

    fun root(
        variable: String,
        vararg underHome: String,
    ): Path = env(variable) ?: Path(home, *underHome)

    val configHome = root("XDG_CONFIG_HOME", ".config")
    val dataHome = root("XDG_DATA_HOME", ".local", "share")
    val stateHome = root("XDG_STATE_HOME", ".local", "state")
    val cacheHome = root("XDG_CACHE_HOME", ".cache")
    val runtimeHome = isPrivateFolder?.let { env.privateFolder("XDG_RUNTIME_DIR", it) }
    val dataDirs = env.rootList("XDG_DATA_DIRS") ?: listOf(Path("/usr/local/share"), Path("/usr/share"))
    val configDirs = env.rootList("XDG_CONFIG_DIRS") ?: listOf(Path("/etc/xdg"))
    return Ok(
        BaseDirs(
            home = home,
            configHome = configHome,
            dataHome = dataHome,
            stateHome = stateHome,
            cacheHome = cacheHome,
            tempHome = temp,
            runtimeHome = runtimeHome,
            dataDirs = dataDirs,
            configDirs = configDirs,
        ),
    )
}

/**
 * Whether [path] is a folder this user owns with access mode 0700, read through any link, as the XDG Base Directory
 * spec requires of `$XDG_RUNTIME_DIR`. False where the platform cannot tell. The owner is matched against the
 * effective user id, which access is checked against, not the real one, whose home the account home is.
 */
internal fun isPrivateFolder(path: Path): Boolean = folderStatusOrNull(path)?.isPrivateTo(effectiveUserId) == true

/** What [isPrivateFolder] reads of a folder: whether it is one, its owner's user id and its mode bits. */
internal class FolderStatus(
    val isDirectory: Boolean,
    val ownerId: Long,
    val mode: Int,
)

/** Whether this is a folder owned by [userId] with access mode 0700; never when there is no [userId]. */
internal fun FolderStatus.isPrivateTo(userId: Long?): Boolean =
    isDirectory && ownerId == userId && (mode and PERMISSION_BITS) == PRIVATE_MODE

/**
 * The [FolderStatus] of [path], read through any link, or null when it cannot be read or the platform keeps no owner
 * and mode bits.
 */
internal expect fun folderStatusOrNull(path: Path): FolderStatus?

/** The owner's, the group's and everyone else's permission bits. */
internal const val PERMISSION_BITS = 0b111_111_111

/** The access mode a private folder has: 0700, everything for the owner and nothing for anyone else. */
internal const val PRIVATE_MODE = 0b111_000_000
