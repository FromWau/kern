package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map

/**
 * Spells the real paths [lookups] tells one way, so one place has one path, where the system repeats the spelling it
 * is asked by though a folder on the way ignores case: a name is spelled as its folder lists it, but one that [root],
 * the real path of the walk's root, leads through as it has it there, which is how the walk spells what is below.
 */
internal class ListedSpelling(
    private val lookups: WalkLookups,
    root: () -> Path,
) {
    private val root: Path by lazy(LazyThreadSafetyMode.NONE, root)

    /** What the folders that have a name on some way in two cases were listed to hold. */
    private val listings = mutableMapOf<Path, NamesListed>()

    /** The real path [place] so spelled, [known] being one that already is, or why a folder on the way is unlisted. */
    fun of(
        place: Path,
        known: Path? = null,
    ): Result<Path, FileError> {
        if (lookups.tellsListedNames || known != null && place == known) return Ok(place)
        var spelled = place.root()
        for (name in place.steps()) {
            val there = spelled.entry(name)
            val isKnown = root.startsWith(there) || known != null && known.startsWith(there)
            spelled = if (isKnown) {
                there
            } else {
                when (val listed = nameIn(spelled, name)) {
                    is Result.Success -> spelled.entry(listed.value)
                    is Result.Error -> return listed
                }
            }
        }
        return Ok(spelled)
    }

    private fun nameIn(
        folder: Path,
        name: OsString,
    ): Result<OsString, FileError> {
        // Where the name in another case is not there, its folder heeds case or the name has none.
        val other = name.inOtherCaseOrNull()
        if (other == null || lookups.ownInfo(folder.entry(other)) is Result.Error) return Ok(name)
        val names = when (val found = namesIn(folder)) {
            is Result.Success -> found.value
            is Result.Error -> return found
        }
        val spelled = names.spelling(name)
        val onWayToRoot = if (root.startsWith(folder)) root.steps().getOrNull(folder.steps().size) else null
        return Ok(onWayToRoot?.takeIf { names.spelling(it) == spelled } ?: spelled)
    }

    /** The names listed in [folder], listed again once it changed. */
    private fun namesIn(folder: Path): Result<Set<OsString>, FileError> {
        // Asked before it is listed, so a change made meanwhile shows the next time.
        val now = when (val found = lookups.ownInfo(folder)) {
            is Result.Success -> found.value
            is Result.Error -> return found
        }
        listings[folder]?.takeIf { it.isOf(now) }?.let { return Ok(it.names) }
        return lookups.list(folder).map { entries ->
            val names = entries.mapTo(mutableSetOf()) { it.nameOrEmpty() }
            listings[folder] = NamesListed(now, names)
            names
        }
    }

    private fun Set<OsString>.spelling(name: OsString): OsString =
        if (name in this) name else name.folded().let { fold -> firstOrNull { it.folded() == fold } } ?: name
}
