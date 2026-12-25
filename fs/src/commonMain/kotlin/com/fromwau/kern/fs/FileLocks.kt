package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.result.onError
import com.fromwau.kern.text.InternalKernApi
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.io.IOException

/** How long [withLock] waits for another holder unless its caller says otherwise. */
public val DEFAULT_LOCK_WAIT: Duration = 500.milliseconds

/**
 * What [attempt] answers once it is anything but [FileError.LockBusy], trying again after each of the [lockPauses] of
 * [wait], which [pause] waits out, answering false to stop early; then the last [FileError.LockBusy], whose `waited` is
 * the sum of the pauses taken. For kern's own lock waits, blocking and suspending alike.
 */
@InternalKernApi
public inline fun <L> retryWhileLockBusy(
    wait: Duration,
    pause: (Duration) -> Boolean,
    attempt: () -> Result<L, FileError>,
): Result<L, FileError> {
    var waited = Duration.ZERO
    val pauses = lockPauses(wait).iterator()
    while (true) {
        val answer = attempt()
        val busy = answer.errorOrNull() as? FileError.LockBusy ?: return answer
        if (!pauses.hasNext()) return Err(busy.copy(waited = waited))
        val next = pauses.next()
        if (!pause(next)) return Err(busy.copy(waited = waited))
        waited += next
    }
}

/**
 * The pauses a lock wait of [wait] makes between attempts, as [withLock] describes them. None for a [wait] of zero or
 * less, and no end for [Duration.INFINITE].
 */
@PublishedApi
internal fun lockPauses(wait: Duration): Sequence<Duration> = sequence {
    var total = Duration.ZERO
    var next = FIRST_LOCK_PAUSE
    while (total < wait) {
        val pause = minOf(next, wait - total)
        yield(pause)
        total += pause
        next = minOf(next * 2, LONGEST_LOCK_PAUSE)
    }
}

private val FIRST_LOCK_PAUSE = 10.milliseconds

private val LONGEST_LOCK_PAUSE = 500.milliseconds

/**
 * Runs [block] holding an exclusive lock on this file, so it never runs at the same time as another [withLock]
 * on the same file, from another thread of this process or from another process, JVM, native and Node alike.
 *
 * ```kotlin
 * (dirs.state / ".mirror.lock").withLock { runMirror() }.onError { println("mirror not run: $it") }
 * ```
 *
 * Lock a file nothing else opens, a sibling `.lock` rather than the file the work is about: closing any
 * descriptor to a file drops this process's locks on it, so work that opens and closes the locked file itself
 * would let the next holder in early. The file and any missing parent folders are created, and both stay
 * afterwards. Do not delete the lock file to tidy up, even when it looks stale: a holder that opens the file
 * after the deletion locks a new one and runs at the same time as the holder still inside. A symlink at the path is
 * followed, unless it is one that [writeText] refuses to follow: that is [FileError.LockFailed] with
 * [SystemCause.Denied].
 *
 * The lock keeps out other [withLock] calls. On Linux and Apple it is advisory and keeps out nothing else; on Windows
 * it is mandatory, so another process reading or writing the lock file is refused while it is held. Waiting is bounded.
 * A holder that does not let go within [wait] is [FileError.LockBusy], and a [wait] of zero or less tries once, as
 * with `delay` and `withTimeout`. Between attempts the wait pauses 10 ms at first, twice as long each time after, at
 * most 500 ms, and the last pause is cut short so that together they come to [wait]. A wait on a JVM thread that is
 * interrupted stops and ends as [FileError.LockBusy] too, leaving the thread's interrupt set. A second [withLock] on
 * the same file from inside [block] waits for itself and ends the same way, naming this process as the holder: the
 * lock is not reentrant.
 *
 * @param wait how long to wait for a holder before giving up.
 * @param block the work, which runs on the calling thread and may call suspending functions when the caller can.
 *   A throw from this block is not caught, and is rethrown once the lock is released, also when it is cancelled.
 *   Waiting for the lock blocks the thread; `awaitLock` from kern:fs-coroutines waits by suspending.
 * @return what [block] returned; [FileError.LockBusy] when the lock was not free in time, its `waited` the sum of the
 *   pauses; [FileError.NotRegularFile] when a folder, FIFO, device or socket is at this path, [FileError.LockFailed]
 *   when it could not be attempted, [FileError.Unsupported] on a Node that takes no lock (no `node:ffi`, FFI denied,
 *   a CPU other than x64 or arm64, or a Windows host), or the error creating the parent folders gave. A lock that will
 *   not be released once [block] returned does not change the answer; it goes to [FileLocks.onReleaseFailed].
 */
@OptIn(InternalKernApi::class)
public inline fun <T> Path.withLock(
    wait: Duration = DEFAULT_LOCK_WAIT,
    block: () -> T,
): Result<T, FileError> = acquireLock(wait).map { held -> held.runThenRelease(block) }

/**
 * Runs [block] holding this lock, then releases it, and answers what [block] returned. A release that fails after
 * [block] returned, or after a `return` out of it, goes to [FileLocks.onReleaseFailed]. A throw from [block] is
 * not caught, and is rethrown as it is once the lock is released, also when the release fails. For kern's own
 * lock-holding functions.
 */
@InternalKernApi
public inline fun <T> FileLock.runThenRelease(block: () -> T): T {
    var threw = false
    // A return out of block skips the catch, so only the finally sees every way out.
    try {
        return block()
    } catch (thrown: Throwable) {
        threw = true
        throw thrown
    } finally {
        if (threw) close() else releaseReportingFailure()
    }
}

/**
 * Takes the lock [withLock] holds, waiting up to [wait] for another holder, with a lock file that would not open or be
 * created reported as [unopened] says; [osLock] tries the OS lock, which a test replaces with a fake.
 */
@OptIn(InternalKernApi::class)
@PublishedApi
internal fun Path.acquireLock(
    wait: Duration,
    unopened: (lockFile: Path, failure: Exception) -> FileError = ::lockFailed,
    osLock: (lockFile: Path) -> OsLock = { it.tryOsLock() },
): Result<FileLock, FileError> {
    val gate = when (val prepared = lockGate()) {
        is Result.Success -> prepared.value
        is Result.Error -> return prepared
    }
    return retryWhileLockBusy(wait, pause = { sleepMillis(it.inWholeMilliseconds) }) {
        attemptLock(gate, unopened) { osLock(this) }
    }
}

/**
 * Tries once for the lock [withLock] takes on this file, without waiting, and hands it over to hold for as long as
 * you need: until [FileLock.close], which a `use` block does for you.
 *
 * ```kotlin
 * val instance = (dirs.state / ".instance.lock").tryLock()   // held for the whole run of the app
 * ```
 *
 * The same rules as [withLock] apply: lock a file nothing else opens, and leave it in place afterwards. The lock
 * belongs to this process rather than to a thread, so it may be released from another thread than took it.
 *
 * @return the held lock; [FileError.LockBusy] with a `waited` of zero when another holder, in this process or
 *   another, has it; [FileError.NotRegularFile] when a folder, FIFO, device or socket is at this path;
 *   [FileError.LockFailed] when it could not be attempted, with [SystemCause.IsADirectory] for a path ending in a
 *   separator where no folder is; [FileError.Inaccessible] for a path ending in a separator that cannot be looked up,
 *   with [SystemCause.Denied] below a folder you may not search and [SystemCause.Loop] for links that go round;
 *   [FileError.Unsupported] on a Node that takes no lock (no `node:ffi`, FFI denied, a CPU other than x64 or arm64,
 *   or a Windows host); or the error creating the parent folders gave.
 */
public fun Path.tryLock(): Result<FileLock, FileError> =
    lockGate().flatMap { gate -> attemptLock(gate, unopened = ::lockFailed) { tryOsLock() } }

/**
 * [tryLock] on a lock file for its owner alone, `600`: made so, or one already there narrowed to it, so that no other
 * user can hold the lock. For kern's modules that lock a file beside one of the user's.
 */
@InternalKernApi
public fun Path.tryLockOwnerOnly(): Result<FileLock, FileError> =
    lockGate().flatMap { gate -> attemptLock(gate, unopened = ::lockFailed) { tryOsLock(ownerOnly = true) } }

/**
 * A lock [tryLock] took on [path]. Closing it releases the lock; closing it again does nothing. Closing never throws,
 * so it is safe in a `finally`: a release the OS refuses goes unreported.
 */
@OptIn(ExperimentalAtomicApi::class)
public class FileLock internal constructor(
    public val path: Path,
    private val lockedKey: FileKey?,
    private val heldDeleted: () -> Boolean,
    private val shown: (FileError) -> FileError,
    private val release: () -> Unit,
) : AutoCloseable {
    private val open = AtomicBoolean(true)

    /**
     * Whether [path] still names the file this lock holds. A lock file deleted, as `rm -rf` of its folder does, or
     * replaced by another, lets the next holder lock a new file there and run beside this one, so a holder that runs
     * long can check now and then and stop once the lock is lost.
     *
     * ```kotlin
     * lock.check().onError { failure -> if (failure is FileError.LockLost) return stopServing() }
     * ```
     *
     * Symlinks at [path] are followed, as taking the lock follows them. On Windows native it compares the file's volume
     * and file id. Once the lock is closed, it answers `Ok`.
     *
     * @return `Ok` while [path] names the locked file; [FileError.LockLost] when nothing is there or another file is;
     *   or the error looking [path] up gives when it cannot be looked up for another reason, such as
     *   [FileError.Inaccessible].
     */
    public fun check(): EmptyResult<FileError> {
        val locked = lockedKey
        if (locked == null || !open.load()) return Ok(Unit)
        if (heldDeleted()) return Err(shown(FileError.LockLost(path)))
        val found = fileKeyOrNull(path)
        if (found == locked) return Ok(Unit)
        if (found != null) return Err(shown(FileError.LockLost(path)))
        val failure = path.metadata().errorOrNull()
        return Err(shown(if (failure == null || failure is FileError.NotFound) FileError.LockLost(path) else failure))
    }

    override fun close() {
        val _ = releaseFailure()
    }

    /** Releases the lock as [close] does, telling [FileLocks.onReleaseFailed] of a release the OS refuses. */
    @PublishedApi
    internal fun releaseReportingFailure() {
        val failure = releaseFailure() ?: return
        FileLocks.onReleaseFailed(path, failure)
    }

    /** Releases the lock unless that already happened, answering what the release threw. */
    private fun releaseFailure(): IOException? {
        if (!open.compareAndSet(expectedValue = true, newValue = false)) return null
        return try {
            release()
            null
        } catch (e: IOException) {
            e
        }
    }
}

/** Settings shared by every lock kern:fs takes. */
@OptIn(ExperimentalAtomicApi::class)
public object FileLocks {
    private val releaseFailed = AtomicReference<(lockFile: Path, failure: IOException) -> Unit>(::printReleaseFailed)

    /**
     * Told of a lock that would not be released once the work that held it returned. [withLock], a [Writer]'s
     * `withLock` and `awaitLock` answer what the work returned all the same, so this is the only place the failure
     * shows. It runs on the thread that released the lock, once per failed release.
     *
     * By default it prints one warning line naming the lock file to standard error, followed by the failure's stack
     * trace. On Linux and Apple native, the rest of it is dropped once standard error has taken nothing for a second,
     * so a pipe that nobody reads does not hold your program. Set it once at startup to send the failure where the rest
     * of your app reports, such as kern's logger:
     *
     * ```kotlin
     * FileLocks.onReleaseFailed = { file, e -> Log.tag("kern.fs").w(e) { "the lock on $file was not released" } }
     * ```
     *
     * Setting it is safe from any thread, and a release that fails afterwards on any thread calls the new one. A throw
     * from it is not caught: it reaches the caller of the lock call in place of the work's answer.
     */
    public var onReleaseFailed: (lockFile: Path, failure: IOException) -> Unit
        get() = releaseFailed.load()
        set(value) {
            releaseFailed.store(value)
        }
}

/** The default [FileLocks.onReleaseFailed]: one warning line on standard error, then [failure]'s stack trace. */
private fun printReleaseFailed(
    lockFile: Path,
    failure: IOException,
) {
    val trace = failure.stackTraceToString().trimEnd()
    printToStandardError("kern.fs: warning: the lock on $lockFile was not released\n$trace")
}

/** Deletes this lock's file, then lets go of the lock, for a claim whose file has no use once it is released. */
internal fun FileLock.deleteFileAndRelease() {
    // Only the holder deletes it: a claimant that opened it before and locks it after sees it gone, and tries again.
    val _ = path.delete()
    close()
}

/**
 * Refuses anything at this path but a regular file, and a runtime with no lock to take, which [lockUnsupported]
 * answers, before it creates the lock file's missing folders and names its in-process [gate][gateName], once ahead of
 * every attempt.
 */
internal fun Path.lockGate(
    owners: LinkOwners? = systemLinkOwners,
    lockUnsupported: (Path) -> FileError.Unsupported? = ::lockUnsupportedHere,
): Result<Path, FileError> {
    refusedPath()?.let { return it }
    lockUnsupported(this)?.let { return Err(it) }
    refusedAsFile { FileError.LockFailed(this, it, null) }?.let { return Err(it) }
    // Looked up first, since the OS lock takes a FIFO without complaint and refuses a folder without naming it one.
    val found = metadata().getOrNull()
    if (found != null && found.type != FileType.Regular) {
        // What a link that is refused leads to is not told.
        openTarget(owners).onError { return Err(lockFailed(this, it.failure())) }
        return Err(FileError.NotRegularFile(this, typeOf(found)))
    }
    val created = folderOrNull()?.let { makeFolders(it) }
    if (created is Result.Error) return created
    return Ok(gateName())
}

/** [FileError.Unsupported] for [path] where this runtime takes no OS lock at all, else null. */
internal expect fun lockUnsupportedHere(path: Path): FileError.Unsupported?

/**
 * One try at the lock on this file, entering this process's [gate] first and leaving it again unless held, the OS lock
 * tried by [osLock]. A lock taken on a file this path no longer names is let go and tried again, since the holder
 * before may have deleted the file between this open and this lock, and the next claimant locks a new file there;
 * [FileError.LockBusy] when that keeps happening.
 */
internal fun Path.attemptLock(
    gate: Path,
    unopened: (lockFile: Path, failure: Exception) -> FileError,
    shown: (FileError) -> FileError = { it },
    osLock: () -> OsLock,
): Result<FileLock, FileError> {
    val entered = enterGate(gate)
        ?: return Err(FileError.LockBusy(this, currentProcessIdOrNull(), waited = Duration.ZERO))
    var held: OsLock.Held? = null
    try {
        return attemptInGate(entered, unopened, shown) { osLock().also { held = it as? OsLock.Held } }
    } catch (e: Throwable) {
        // Such as a full heap: no one was handed the lock, so no one else could let it go.
        held?.releaseQuietly()
        entered.leave()
        throw e
    }
}

/** [attemptLock] once this process's gate is [entered]. */
private fun Path.attemptInGate(
    entered: HeldGate,
    unopened: (lockFile: Path, failure: Exception) -> FileError,
    shown: (FileError) -> FileError,
    osLock: () -> OsLock,
): Result<FileLock, FileError> {
    repeat(LOCK_FILE_SWAPS) {
        val os = try {
            osLock()
        } catch (e: Exception) {
            OsLock.Failed(e)
        }
        if (os is OsLock.Held) {
            if (os.isAt(this)) {
                return Ok(
                    FileLock(this, os.key, os.deleted, shown) {
                        try {
                            os.release()
                        } finally {
                            entered.leave()
                        }
                    },
                )
            }
            os.releaseQuietly()
            return@repeat
        }
        entered.leave()
        return when (os) {
            is OsLock.Busy -> Err(FileError.LockBusy(this, os.holderPid, waited = Duration.ZERO))
            is OsLock.NotOpened -> Err(unopened(this, os.failure))
            is OsLock.Failed -> Err(lockFailed(this, os.failure))
        }
    }
    entered.leave()
    return Err(FileError.LockBusy(this, holderPid = null, waited = Duration.ZERO))
}

/** How many locks in a row [attemptLock] takes on a file already gone from its path before it answers busy. */
private const val LOCK_FILE_SWAPS = 5

/** Whether the file this lock holds is the one at [path] by now, as [FileLock.check] asks; true where none can tell. */
private fun OsLock.Held.isAt(path: Path): Boolean {
    if (key == null) return true
    if (deleted()) return false
    return (keyNow ?: { fileKeyOrNull(path) }).invoke() == key
}

private fun OsLock.Held.releaseQuietly() {
    try {
        release()
    } catch (_: Exception) {
        // A lock on a file no path names keeps out no one.
    }
}

internal fun lockFailed(
    lockFile: Path,
    failure: Exception,
): FileError = failure.unsupportedAt(lockFile)
    ?: failure.notUtf8At(lockFile)
    ?: FileError.LockFailed(lockFile, failure.causeAt(lockFile), failure)

/** What one try at the OS lock came to. */
internal sealed interface OsLock {
    /**
     * Taken; [release] closes the descriptor, which is what lets the lock go. [key] tells the locked file from
     * another put at its path later, or is null where the platform cannot tell. [deleted] answers true once the held
     * file is deleted while its name stays until the last close, as on Windows' FAT and some network shares.
     * [keyNow] reads the key of the file at the lock's path now, as the open reached it; without it, [fileKeyOrNull]
     * of the path.
     */
    class Held(
        val key: FileKey?,
        val deleted: () -> Boolean = { false },
        val keyNow: (() -> FileKey?)? = null,
        val release: () -> Unit,
    ) : OsLock

    /** Something else holds it; [holderPid] names the holder where the OS can say who. */
    data class Busy(val holderPid: Long?) : OsLock

    /** The lock file would not open, or could not be created. */
    data class NotOpened(val failure: Exception) : OsLock

    /** The OS refused the lock call itself. */
    data class Failed(val failure: Exception) : OsLock
}

/**
 * [tryOsLock] of this lock file where [openTarget] says it lands, looked at again when a link is put there meanwhile;
 * busy when that keeps happening, as other claimants are then at work on it. With [ownerOnly], the file is `600`.
 */
internal fun Path.tryOsLock(
    owners: LinkOwners? = systemLinkOwners,
    ownerOnly: Boolean = false,
): OsLock {
    repeat(OPEN_ATTEMPTS) {
        val target = openTarget(owners).getOrElse { return OsLock.NotOpened(it.failure()) }
        if (isMissingAndSwitchedFrom(target, owners).getOrElse { return OsLock.NotOpened(it.failure()) }) return@repeat
        // One taken on a file a link led to before is let go by [attemptLock], which compares the two.
        val lock = tryOsLock(this, target, ownerOnlyFileMode(ownerOnly))
        if (lock !is OsLock.NotOpened || target.followLinks) return lock
        val isSwitched = lock.failure.ioCause() == SystemCause.NotFound &&
            isSwitchedFrom(target, owners).getOrElse { return OsLock.NotOpened(it.failure()) }
        if (!isSwitched && !lock.failure.isReplacedMeanwhile()) return lock
    }
    return OsLock.Busy(holderPid = null)
}

/** What the platform threw for this lookup. */
private fun FileError.LookupError.failure(): Exception =
    (this as? FileError.Inaccessible)?.exception as? Exception ?: IOException("$this")

/**
 * Opens [lockFile] where [target] says it lands and tries its OS lock once, closing the descriptor again unless the
 * lock was taken. No thread of this process is contending by the time this is called, so the only holder left to meet
 * is another process. With [permissions], the lock file is created no wider than them and given them, where the
 * platform has POSIX permissions; without, a lock file the open creates asks for [newMode], which the umask narrows.
 */
internal expect fun tryOsLock(
    lockFile: Path,
    target: WriteTarget = WriteTarget(lockFile, followLinks = true),
    permissions: Int? = null,
    newMode: Int = LOCK_FILE_MODE,
): OsLock

/**
 * What tells the file at [path] from any other, following symlinks, as [OsLock.Held.key] records it for a lock: null
 * when nothing is there, it cannot be looked up, or the platform cannot tell files apart.
 */
@InternalKernApi
public expect fun fileKeyOrNull(path: Path): FileKey?

/** [fileKeyOrNull], but throwing why the file at [path] could not be looked up; null where the system has no key. */
internal expect fun fileKeyAt(path: Path): FileKey?

/**
 * What tells one file from another on a machine, as POSIX defines a file's identity: its device and inode. Windows ids
 * are 128 bits, the upper half in [inodeHigh], which is 0 everywhere else.
 */
@InternalKernApi
public data class FileKey(val device: Long, val inode: Long, val inodeHigh: Long = 0)

/**
 * This process's id as the OS knows it, the one [FileError.LockBusy.holderPid] names a holder by; null in a browser and
 * under WASI, which have no process ids.
 */
public expect fun currentProcessIdOrNull(): Long?

/** Blocks the calling thread, and answers false when it was interrupted before the time was up. */
internal expect fun sleepMillis(millis: Long): Boolean

/** Writes [text] and a line break to standard error. */
internal expect fun printToStandardError(text: String)

/**
 * One name for the file this path reaches, or would make, however it was spelled, so `dir/.app.lock`,
 * `dir/./.app.lock` and a symlink to either cannot pass the gate side by side. The OS lock would not stop them: fcntl
 * hands this process the lock it already holds.
 */
private fun Path.gateName(): Path = try {
    if (followedExists(this)) {
        realPath(this)
    } else {
        val missing = linkChainEnd() ?: this
        realPath(missing.folderOrDot()).entry(missing.nameOrEmpty())
    }
} catch (_: Exception) {
    this
}

/**
 * The lock files this process is inside, and those it left since it last entered one. An OS lock does not tell the
 * threads of one process apart: fcntl hands a process the lock it already holds, and a JVM channel refuses the second
 * thread outright instead of queueing it, so without this gate two holders in one process would both run. Nothing in
 * common code holds a lock table, so the gates are one list swapped atomically.
 */
@OptIn(ExperimentalAtomicApi::class)
private val heldGates = AtomicReference<List<HeldGate>>(emptyList())

/** One lock file this process is inside, until it [leaves][leave]. */
@OptIn(ExperimentalAtomicApi::class)
private class HeldGate(val lockFile: Path) {
    private val left = AtomicBoolean(false)

    val isHeld: Boolean get() = !left.load()

    /** Takes no memory, so a lock is let go on a full heap too; the next to enter any gate drops this one. */
    fun leave() = left.store(true)
}

/** Enters the gate of the lock file [gate], or answers null while something in this process is inside. */
@OptIn(ExperimentalAtomicApi::class)
private fun enterGate(gate: Path): HeldGate? {
    val entered = HeldGate(gate)
    while (true) {
        val known = heldGates.load()
        val held = known.filter { it.isHeld }
        if (held.any { it.lockFile == gate }) return null
        if (heldGates.compareAndSet(known, held + entered)) return entered
    }
}

/**
 * The process [pid] that `F_GETLK` names as a lock's holder, or null for none: -1 stands for a lock that belongs to an
 * open file rather than to a process, as kern's own on Node.js do, and 0 for a holder in another pid namespace.
 */
internal fun lockHolderOrNull(pid: Int): Long? = pid.toLong().takeIf { it > 0 }
