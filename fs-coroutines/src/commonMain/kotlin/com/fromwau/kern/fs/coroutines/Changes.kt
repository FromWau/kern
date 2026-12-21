package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.FileKey
import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.Permissions
import com.fromwau.kern.fs.canonicalPath
import com.fromwau.kern.fs.fileKeyOrNull
import com.fromwau.kern.fs.folderOrNull
import com.fromwau.kern.fs.info
import com.fromwau.kern.fs.linkChain
import com.fromwau.kern.fs.linksOnTheWay
import com.fromwau.kern.fs.nameOrEmpty
import com.fromwau.kern.fs.pathError
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrNull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * What [info] answers for this path now, and again each time that answer changes, for as long as you collect.
 *
 * ```kotlin
 * config.changes(Watch.System()).collect { change ->
 *     change.onSuccess { reload() }.onError { println("$config: $it") }
 * }
 * share.changes(Watch.Poll(5.seconds)).collect { change -> change.onSuccess { reload() } }
 * ```
 *
 * The first answer comes when collection starts, not when you call this, once its lookup on [dispatcher] returns. A
 * collector launched on the same thread before code that does not suspend sees nothing until that code suspends; to
 * have the file loaded before such code runs, read [info] yourself first and skip a first answer equal to it. After it,
 * an answer comes whenever it differs from the last one: another [FileInfo], an error where there was info or the
 * reverse, or another error. An error never ends the flow, but for those below that say no watch can go on, so a
 * deleted file is one [FileError.NotFound], and a file made there again is info once more; a lookup racing the delete
 * may answer one last info, with no links left, before it. Changes close together may come as one answer. A write that leaves the info as it was, as a same-size write
 * within one tick of a file system that keeps whole seconds does, gives no answer here; to act on every write, collect
 * a [FileWatcher].
 *
 * Under [Watch.System] the operating system says when the file changed: inotify on Linux, the JVM included, kqueue on
 * Apple, `ReadDirectoryChangesW` on Windows, and `WatchService` on Android and other JVMs. With inotify and kqueue the
 * file itself is watched too, so a write through a hard link elsewhere is seen. A missing folder, one behind links that
 * go round, or one deleted or moved away while watched, is waited for through a watch on the nearest folder above it
 * that is there. Where the system will not watch, as past Linux's limit on inotify watches, or ends a watch it had
 * begun, the answer is [FileError.WatchRefused], with the cause and the errno of the call that refused, and the flow
 * goes on, asking the system again as [Watch.System] says; so it does for a root such as a drive that is missing, and
 * on the JVM on macOS, whose `WatchService` polls at a pace you cannot set and is refused each time. Use [Watch.Poll]
 * there, and where the system's watch misses changes, such as on a network file system. On Windows a watch holds its
 * folder open, so while you collect, Windows refuses to rename any folder above it.
 *
 * A symlink is watched in the folder of every link in its chain and in the folder of the file the chain ends at, up
 * to as many links as Linux follows, each folder once however the chain spells it. On Linux every watch in the process
 * shares one inotify instance, so thousands of watched folders hold one of the user's few instances; elsewhere each
 * collector has a system watch of its own. The chain is found again after each answer, so any link in it pointed
 * elsewhere moves the watch, and a folder the chain no longer passes through is no longer watched.
 *
 * A link to a folder on the way, such as `current -> releases/v1`, is followed too. The watched folders are checked
 * again after each change, both where their real paths lead and whether another folder was put at a path, as
 * `mv top top.old; mv new top` does. Either moves the watch, with an answer when that changes what [info] answers. With
 * inotify each folder above is watched too, above the path as spelled and above where each link leads, so such a move
 * is told as it happens, and they are checked again every five seconds for what no event tells, as a mount; elsewhere
 * they are also checked each quarter second. When the system refuses to watch any of these folders or any folder
 * above, as one you may not read or one past its limit on watches, it answers [FileError.WatchRefused] and asks
 * again.
 *
 * A file on procfs or sysfs keeps its size and times while its text moves, so neither watch could ever tell it changed:
 * there the only answer is [FileError.Unwatchable], and the flow ends. Read such a file with [textChanges] and
 * [TextWatch.Read]. A path no call can take, such as an empty one, one holding a NUL or a name the platform cannot
 * spell, is answered with the error every call gives it, and the flow ends.
 *
 * @param watch how a change is noticed: the system's watch, or a lookup on a timer. One given a duration that is not
 *   positive is answered with [FileError.NotPositive], and the flow ends.
 * @param dispatcher where the lookups and the system's watch run; defaults to `Dispatchers.IO` threads not bound by
 *   its limit of 64, so many watches never starve other work there. `Dispatchers.Unconfined` runs them on the
 *   collector's thread, the waits for a change too, which on the JVM, Android, Apple and Windows hold it up to a
 *   quarter second each.
 * @return a cold flow: each collector watches on its own, and what it watches with is released once it stops.
 */
public fun Path.changes(
    watch: Watch,
    dispatcher: CoroutineDispatcher = WatchWaits,
): Flow<Result<FileInfo, FileError>> = everyChange(watch, dispatcher).distinctUntilChanged()

/** An answer each time this path may have changed: what [changes] answers, and the same info again for each write. */
internal fun Path.everyChange(
    watch: Watch,
    dispatcher: CoroutineDispatcher,
): Flow<Result<FileInfo, FileError>> {
    val watched = changes(watch, dispatcher, ::openFolderWaker)
    return flow {
        watch.notPositiveFor(this@everyChange)?.let { error ->
            emit(Err(error))
            return@flow
        }
        // A path no call can take never changes into one that can, so its error is the one answer.
        pathError()?.let { error ->
            emit(Err(error))
            return@flow
        }
        val pseudo = withContext(dispatcher) { pseudoFileSystemOf(this@everyChange) }
        if (pseudo == null) emitAll(watched) else emit(Err(FileError.Unwatchable(this@everyChange, pseudo)))
    }
}

/**
 * [changes] under [watch]: under [Watch.System] through what [openWaker] opens for the folders to watch, each with the
 * file names in it, asking it again after a [FileError.WatchRefused] on the watch's backoff.
 */
internal fun Path.changes(
    watch: Watch,
    dispatcher: CoroutineDispatcher,
    openWaker: (folders: Map<Path, Set<OsString>>, above: Map<Path, Set<OsString>>?) -> FolderWatch,
    timeSource: TimeSource = TimeSource.Monotonic,
): Flow<Result<FileInfo, FileError>> {
    return flow {
        var last: Result<FileInfo, FileError>? = null
        // Each folder's trust as last seen, so a folder that appears or cannot be looked up for a while is no answer.
        var seenTrust = emptyMap<Path, FolderTrust>()

        // The refusal answered last, while no watch has been granted since, so the same one again is no answer.
        var answeredRefusal: WatchRefusal? = null

        // When an answer to a wake was given, so the other events of that write, as a replace by rename raises, repeat
        // nothing.
        var wokenAnswerAt: TimeMark? = null

        // A change the system told of is answered even when the info looks the same, as a same-size write in the same
        // time tick of a file system with coarse times does.
        suspend fun look(folders: Set<Path>, wake: Wake? = null) {
            answeredRefusal = null
            val (trust, now) = withContext(dispatcher) {
                folders.mapNotNull { folder -> folder.trust()?.let { folder to it } }.toMap() to info()
            }
            val trustChanged = trust.any { (folder, current) -> seenTrust[folder].let { it != null && it != current } }
            seenTrust = seenTrust + trust
            val sameWrite = wokenAnswerAt?.let { it.elapsedNow() < SAME_WRITE } == true
            val told = wake == Wake.Overflow || wake == Wake.Changed && !sameWrite
            if (now != last || trustChanged || told) {
                last = now
                wokenAnswerAt = wake?.let { timeSource.markNow() }
                emit(now)
            }
        }

        if (watch is Watch.Poll) {
            while (true) {
                look(withContext(dispatcher) { watchedFolders(linkChain()).keys })
                delay(watch.every)
            }
        }

        val system = watch as Watch.System
        val firstRetry = minOf(system.retryAfter, system.retryAtMost)
        var retryIn = firstRetry

        // Answered unless it is the refusal answered last; then the system is asked again after the backoff.
        suspend fun refuse(refusal: WatchRefusal) {
            if (refusal != answeredRefusal) {
                val answer = Err(FileError.WatchRefused(this@changes, refusal.cause, refusal.errno))
                last = answer
                emit(answer)
                answeredRefusal = refusal
            }
            delay(retryIn)
            retryIn = (retryIn * 2).coerceAtMost(system.retryAtMost)
        }

        while (true) {
            val (chain, folders, identities) = withContext(dispatcher) {
                val chain = linkChain()
                // Read before the watch is set, so a folder put at its path while it is set up is told apart.
                Triple(chain, watchedFolders(chain), folderIdentities(chain))
            }
            val above = withContext(dispatcher) { foldersAbove(chain, folders.keys) }

            // A link on the way to a watched folder, such as `current -> releases/v1`, tells its folder nothing when
            // pointed elsewhere, nor does a folder further up moved away, so both are checked after every wake.
            suspend fun unmoved() = withContext(dispatcher) {
                linkChain() == chain && folderIdentities(chain) == identities
            }

            val waker = when (val opened = runToEnd(dispatcher) { openWaker(folders, above) }) {
                is FolderWaker -> opened
                is WatchRefusal -> {
                    refuse(opened)
                    continue
                }
                FolderWatch.Missing -> {
                    // While refused, the path is looked up again only once the folder above is watched.
                    if (answeredRefusal == null) look(folders.keys)
                    val refusal = awaitMissingFolder(
                        folders.keys,
                        dispatcher,
                        openWaker,
                        watching = { if (answeredRefusal != null) look(folders.keys) },
                        woke = { retryIn = firstRetry },
                        unmoved = { unmoved() },
                    )
                    refusal?.let { refuse(it) }
                    continue
                }
            }
            // While refused, a watch that holds a refusal already, as a file's own watch past the limit, is no grant.
            val refusedAgain = waker.refusedSoFar.takeIf { answeredRefusal != null }
            if (refusedAgain != null) {
                runToEnd(dispatcher) { waker.close() }
                refuse(refusedAgain)
                continue
            }
            val lost = waker.useOn(dispatcher) {
                // Looked up after the watch is set, so a change made while it was set up, a link pointed elsewhere
                // included, is not missed.
                look(folders.keys)
                var wake = Wake.Look
                while (wake in WATCH_GOES_ON && unmoved()) {
                    wake = waker.nextThenYield(dispatcher)
                    if (wake != Wake.Refused) retryIn = firstRetry
                    if (wake != Wake.Quiet) look(folders.keys, wake)
                }
                wake
            }
            // A watch that fails because its folder went away, as on Windows, is no refusal.
            if (lost == Wake.Refused && unmoved()) refuse(waker.refusal)
        }
    }
        // On the dispatcher throughout, so a quiet wake costs no thread hop; Unconfined already runs in place, and its
        // yield would no longer let the collector's thread do other work.
        .let { if (dispatcher == Dispatchers.Unconfined) it else it.flowOn(dispatcher) }
}

/**
 * Waits until the first of [folders] that is missing may be there, or until the path is not [unmoved], watching the
 * nearest folder above it that is there for the name on the way down; why the system would not watch it, or null.
 * A path with no folder above it that is there, as a drive not mounted, is [SystemCause.NotFound]. [watching] runs
 * once that folder is watched, and [woke] on each wake that is no refusal.
 */
private suspend fun awaitMissingFolder(
    folders: Set<Path>,
    dispatcher: CoroutineDispatcher,
    openWaker: (folders: Map<Path, Set<OsString>>, above: Map<Path, Set<OsString>>?) -> FolderWatch,
    watching: suspend () -> Unit,
    woke: () -> Unit,
    unmoved: suspend () -> Boolean,
): WatchRefusal? {
    val spot = withContext(dispatcher) { missingSpot(folders) } ?: return null
    val watched = spot.watched ?: return WatchRefusal(SystemCause.NotFound, errno = null)
    val watch = runToEnd(dispatcher) { openWaker(mapOf(watched to setOf(spot.below.nameOrEmpty())), null) }
    if (watch !is FolderWaker) return watch as? WatchRefusal
    return watch.useOn(dispatcher) { waker ->
        watching()
        // A folder made while the watch was set up, a link on the way pointed elsewhere, or the folder above swapped
        // tells this watch nothing, so each is looked for after every wake. A look names nothing on the way down.
        var wake = Wake.Quiet
        while (wake in AWAIT_GOES_ON && withContext(dispatcher) { spot.isStillMissing() } && unmoved()) {
            wake = waker.nextThenYield(dispatcher)
            if (wake != Wake.Refused) woke()
        }
        watch.refusal.takeIf { wake == Wake.Refused }
    }
}

/**
 * The first missing folder, [below], and [watched], the nearest folder above it that is there, with its [identity];
 * [watched] is null when there is none up to a root.
 */
private class MissingSpot(
    val below: Path,
    val watched: Path?,
    val identity: FileKey?,
) {
    fun isStillMissing(): Boolean = !below.isFolder() && watched?.let(::fileKeyOrNull) == identity
}

/** Where the first of [folders] that is missing sits, or null when every one is there. */
private fun missingSpot(folders: Set<Path>): MissingSpot? {
    var below = folders.firstOrNull { !it.isFolder() } ?: return null
    var above = below.above() ?: return MissingSpot(below, watched = null, identity = null)
    while (!above.isFolder()) {
        below = above
        above = above.above() ?: return MissingSpot(below, watched = null, identity = null)
    }
    val watched = above.canonicalPath().getOrNull() ?: above
    return MissingSpot(below, watched, fileKeyOrNull(watched))
}

/** [FolderWaker.next], then a turn for other work on the collector's thread. */
private suspend fun FolderWaker.nextThenYield(dispatcher: CoroutineDispatcher): Wake {
    val wake = next(dispatcher)
    // On a dispatcher that runs in place, such as Dispatchers.Unconfined, the wait itself never suspends.
    yield()
    return wake
}

/** Runs [block] with this watch, then closes it on [dispatcher], also when [block] throws or is cancelled. */
private suspend inline fun <T> FolderWaker.useOn(
    dispatcher: CoroutineDispatcher,
    block: (FolderWaker) -> T,
): T = try {
    block(this)
} finally {
    runToEnd(dispatcher) { close() }
}

private fun Path.isFolder(): Boolean = info().getOrNull()?.type == FileType.Directory

/** The folder this path is in, the working folder for a relative name, or null above a root, such as a drive's. */
private fun Path.above(): Path? = folderOrNull() ?: Path(".").takeIf { startsInWorkingDirectory && it != this }

/**
 * The identity of the folder each path in [chain] is in, looked up through any link on the way, so a link above
 * pointed elsewhere or a folder put at its path answers another identity.
 */
private fun Path.folderIdentities(chain: List<Path>?): List<FileKey?> =
    (chain ?: listOf(this)).map { stop -> fileKeyOrNull(stop.above() ?: stop) }

/**
 * Each folder above the folder of every path in [chain], as that path spells it, above each [watched] folder's real
 * path, and above every link the lookup follows, up to the root, with the name below it on the way down, so a folder or
 * link on the way that moves is told by the folder it moves in.
 */
private fun Path.foldersAbove(
    chain: List<Path>?,
    watched: Set<Path>,
): Map<Path, Set<OsString>> {
    val namesByFolder = LinkedHashMap<Path, MutableSet<OsString>>()
    val links = linksOnTheWay().orEmpty()
    for (start in (chain ?: listOf(this)).mapNotNull { it.above() } + watched + links) {
        var below = start
        while (true) {
            val folder = below.above() ?: break
            namesByFolder.getOrPut(folder) { linkedSetOf() } += below.nameOrEmpty()
            below = folder
        }
    }
    return namesByFolder
}

/**
 * The folders to watch for this path, each with the names in it to watch for: every folder its [chain] of links passes
 * through, its own folder first; a chain that goes round, null, is watched in its own folder alone. Each folder is
 * keyed by its [canonicalPath], so two spellings of one folder are one watch.
 */
internal fun Path.watchedFolders(chain: List<Path>?): Map<Path, Set<OsString>> {
    val namesByFolder = LinkedHashMap<Path, MutableSet<OsString>>()
    for (stop in chain ?: listOf(this)) {
        val folder = stop.above()
        if (folder == null) {
            // A root has no folder above it: it is watched as a folder of its own, whose own changes wake a lookup.
            val _ = namesByFolder.getOrPut(stop) { linkedSetOf() }
            continue
        }
        namesByFolder.getOrPut(folder.canonicalPath().getOrNull() ?: folder) { linkedSetOf() } += stop.nameOrEmpty()
    }
    return namesByFolder
}

/** What a `trusted` read judges of a folder the file is reached through: who may change it. */
private data class FolderTrust(
    val permissions: Permissions?,
    val ownedByMe: Boolean?,
)

/** This folder's [FolderTrust], or null when it cannot be looked up. */
private fun Path.trust(): FolderTrust? = info().getOrNull()?.let { FolderTrust(it.permissions, it.ownedByMe) }

/** Why a [FolderWaker] woke. */
internal enum class Wake {
    /** The system told of a change to a watched file. */
    Changed,

    /** Nothing said a watched file changed, but its folders may have, as with a folder's own mode. */
    Look,

    /** The system dropped events, so anything may have changed, a folder moved away too; the watch is set again. */
    Overflow,

    /** A wait slice passed with no news of a watched file; the watch goes on once its folders prove unmoved. */
    Quiet,

    /** The folder was deleted or moved away, which ends this watch. */
    FolderGone,

    /** The watch failed and the system may refuse another. */
    Refused,
}

// The events one write raises come within a wait slice of each other.
private val SAME_WRITE = WAIT_SLICE_MILLIS.milliseconds

private val WATCH_GOES_ON = setOf(Wake.Changed, Wake.Look, Wake.Quiet)

private val AWAIT_GOES_ON = setOf(Wake.Look, Wake.Quiet)

/** What [openFolderWaker] answers: the [FolderWaker], [Missing], or the [WatchRefusal] of the call that refused. */
internal sealed interface FolderWatch {
    /** The folder was not there to watch. */
    data object Missing : FolderWatch
}

/**
 * Why the system would not watch, or ended a watch: the [cause] the refusing call gave, and its [errno], the
 * platform's own number, or null where the call set none.
 */
internal data class WatchRefusal(
    val cause: SystemCause,
    val errno: Int?,
) : FolderWatch,
    OpenedInotify,
    AddedWatch {
    companion object {
        /** A watch the system ended after it began, which gives no reason. */
        val ENDED = WatchRefusal(SystemCause.Other, errno = null)
    }
}

/** The system's watch on some folders, for some file names in each. */
internal interface FolderWaker : FolderWatch, AutoCloseable {
    /**
     * Suspends until the system tells of a change to a watched file or folder, the watch ends, or a slice passes,
     * waiting on [dispatcher].
     */
    suspend fun next(dispatcher: CoroutineDispatcher): Wake

    /** Why the system ended this watch, once [next] answered [Wake.Refused]. */
    val refusal: WatchRefusal get() = WatchRefusal.ENDED

    /** Why the system refused a part of this watch already, as a file's own watch, before [next] tells it; or null. */
    val refusedSoFar: WatchRefusal? get() = null
}

/**
 * One watch on all of [folders], each for the file names it maps to, or why the system has none: the first folder
 * missing or refused answers for all of them. With [above], each folder above them for the next name down too, so a
 * move on the way is told where the system can, and the watch then waits for news alone.
 */
internal expect fun openFolderWaker(
    folders: Map<Path, Set<OsString>>,
    above: Map<Path, Set<OsString>>? = null,
): FolderWatch
