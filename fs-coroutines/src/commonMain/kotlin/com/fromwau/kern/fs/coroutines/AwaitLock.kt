package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.fs.DEFAULT_LOCK_WAIT
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileLocks
import com.fromwau.kern.fs.InstanceLock
import com.fromwau.kern.fs.Writer
import com.fromwau.kern.fs.instanceName
import com.fromwau.kern.fs.namingInstanceHolder
import com.fromwau.kern.fs.retryWhileLockBusy
import com.fromwau.kern.fs.runThenRelease
import com.fromwau.kern.fs.singleInstance
import com.fromwau.kern.fs.singleInstanceAttempt
import com.fromwau.kern.fs.tryLock
import com.fromwau.kern.fs.withLock
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.InternalKernApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlin.time.Duration

/**
 * Runs [block] holding the lock [withLock] takes on this file, waiting for another holder by suspending rather
 * than blocking the thread. Each attempt opens and locks the file on [dispatcher], so this is safe to call from a
 * main thread; the wait between attempts blocks nothing.
 *
 * ```kotlin
 * (dirs.state / ".sync.lock").awaitLock { syncNow() }.onError { println("not synced: $it") }
 * ```
 *
 * The rules of [withLock] apply: lock a file nothing else opens, and leave it in place afterwards. The lock is
 * released when [block] returns, throws, or is cancelled. A wait that is cancelled holds nothing and never runs
 * [block].
 *
 * @param wait how long to wait for a holder before giving up; zero or less tries once, as with `delay`. The pauses
 *   between attempts are those [withLock] describes.
 * @param dispatcher where each attempt and the release run; defaults to `Dispatchers.IO`. The wait between attempts
 *   and [block] run on the caller's dispatcher.
 * @param block the work, which may suspend and resume on another thread while the lock is held. A throw from this
 *   block is not caught, and is rethrown once the lock is released, also when it is cancelled.
 * @return what [block] returned; [FileError.LockBusy] when the lock was not free in time, naming the holder as
 *   [tryLock] does, and whose `waited` is the sum of the pauses between attempts; [FileError.NotRegularFile] when a
 *   folder, FIFO, device or socket is at this path; [FileError.LockFailed] when it could not be attempted, or the error
 *   creating the parent folders gave. A lock that will not be released once [block] returned goes to
 *   [FileLocks.onReleaseFailed], as for [withLock].
 */
@OptIn(InternalKernApi::class)
public suspend fun <T> Path.awaitLock(
    wait: Duration = DEFAULT_LOCK_WAIT,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: suspend () -> T,
): Result<T, FileError> = when (val held = whileBusy(wait, dispatcher) { tryLock() }) {
    is Result.Success -> Ok(held.value.runThenReleasing(dispatcher, block) { value -> runThenRelease { value } })
    is Result.Error -> held
}

/**
 * Runs [block] holding the lock [Writer.withLock] takes on the file [name] below this writer's root, waiting for
 * another holder by suspending rather than blocking the thread, as [awaitLock] on a path does.
 *
 * ```kotlin
 * state.awaitLock(".sync.lock") { syncNow() }.onError { println("not synced: $it") }
 * ```
 *
 * @param wait how long to wait for a holder before giving up; zero or less tries once, as with `delay`.
 * @param dispatcher where each attempt and the release run; defaults to `Dispatchers.IO`. The wait between attempts
 *   and [block] run on the caller's dispatcher.
 * @param block the work, which may suspend and resume on another thread while the lock is held. A throw from this
 *   block is not caught, and is rethrown once the lock is released, also when it is cancelled.
 * @return what [block] returned; [FileError.LockBusy] when the lock was not free in time; or what [Writer.tryLock]
 *   answers, such as [FileError.InvalidRelativePath] or [FileError.Escapes], with [block] never run.
 */
@OptIn(InternalKernApi::class)
public suspend fun <T> Writer.awaitLock(
    name: String,
    wait: Duration = DEFAULT_LOCK_WAIT,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: suspend () -> T,
): Result<T, FileError> = when (val held = whileBusy(wait, dispatcher) { tryLock(name) }) {
    is Result.Success -> Ok(held.value.runThenReleasing(dispatcher, block) { value -> runThenRelease { value } })
    is Result.Error -> held
}

/**
 * Runs [block] as the single instance of this app named [name], holding what [singleInstance] takes, and waits for
 * another holder by suspending rather than blocking the thread, as [awaitLock] does.
 *
 * ```kotlin
 * dirs.awaitSingleInstance("mirror", wait = 30.seconds) { runMirror() }.onError { failure ->
 *     val pid = (failure as? FileError.LockBusy)?.holderPid ?: "unknown"
 *     println("mirror still runs as pid $pid")
 * }
 * ```
 *
 * The rules of [singleInstance] apply: this process's pid is in the pid file while [block] runs, and both files stay
 * afterwards. Take that lock file with this or [singleInstance] alone, as "One instance of an app" in fs's locking
 * page explains. The instance is released when [block] returns, throws, or is cancelled. A wait that is cancelled holds
 * nothing and never runs [block].
 *
 * @param name the app's or the task's name, one name in a folder, as [singleInstance] takes it.
 * @param wait how long to wait for another holder before giving up; zero or less tries once, as with `delay`.
 * @param dispatcher where each attempt, the read naming a holder and the release run; defaults to `Dispatchers.IO`.
 *   The wait between attempts and [block] run on the caller's dispatcher.
 * @param block the work, which may suspend and resume on another thread while the instance is held. It is handed the
 *   [InstanceLock] it holds, so work that runs long can call [InstanceLock.check] to learn whether the lock file was
 *   since deleted or replaced. A throw from this block is not caught, and is rethrown once the instance is released,
 *   also when it is cancelled.
 * @return what [block] returned; [FileError.LockBusy] when the instance was not free in time, naming the holder as
 *   [singleInstance] does and whose `waited` is the sum of the pauses between attempts, as [awaitLock] makes them;
 *   otherwise what [singleInstance] answers, such as [FileError.InvalidName] for a [name] that is not one name.
 */
@OptIn(InternalKernApi::class)
public suspend fun <T> AppDirs.awaitSingleInstance(
    name: String,
    wait: Duration = DEFAULT_LOCK_WAIT,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: suspend (instance: InstanceLock) -> T,
): Result<T, FileError> = when (val held = whileBusy(wait, dispatcher) { singleInstanceAttempt(name) }) {
    is Result.Success -> {
        val instance = held.value
        Ok(instance.runThenReleasing(dispatcher, { block(instance) }) { value -> runThenRelease { value } })
    }
    is Result.Error -> Err(withContext(dispatcher) { namingHolder(name, held.error) })
}

/**
 * Runs [block] as the single instance of the work keyed by the path [key], as `singleInstance(key)` takes it, waiting
 * for another holder by suspending as [awaitLock] does. `out`, `src/../out/` and a link to `out` are one key.
 *
 * ```kotlin
 * dirs.awaitSingleInstance(outputFolder, wait = 30.seconds) { build(into = outputFolder) }.onError { println(it) }
 * ```
 *
 * @param key the path the work is about, resolved as `singleInstance(key)` resolves it, also before it exists.
 * @param wait how long to wait for another holder before giving up; zero or less tries once, as with `delay`.
 * @param dispatcher where each attempt and the release run, as for the [awaitSingleInstance] taking a name.
 * @param block the work, handed the [InstanceLock] it holds, as the [awaitSingleInstance] taking a name hands it. A
 *   throw from this block is not caught, and is rethrown once the instance is released, also when it is cancelled.
 * @return what the [awaitSingleInstance] taking a name answers for the key's instance name, or what resolving [key]
 *   answers when it cannot be resolved.
 */
@OptIn(InternalKernApi::class)
public suspend fun <T> AppDirs.awaitSingleInstance(
    key: Path,
    wait: Duration = DEFAULT_LOCK_WAIT,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: suspend (instance: InstanceLock) -> T,
): Result<T, FileError> = when (val name = key.instanceName()) {
    is Result.Success -> awaitSingleInstance(name.value, wait, dispatcher, block)
    is Result.Error -> name
}

/** [failure] naming the holder of the instance [name] as [singleInstance] does, reading again by suspending. */
@OptIn(InternalKernApi::class)
internal suspend fun AppDirs.namingHolder(
    name: String,
    failure: FileError,
): FileError = namingInstanceHolder(name, failure, pause = { delay(it) })

/**
 * What [attempt] answers once it is anything but [FileError.LockBusy], or [wait] is up, suspending between attempts as
 * [withLock] sleeps. Each attempt runs on [dispatcher].
 */
@OptIn(InternalKernApi::class)
private suspend fun <L> whileBusy(
    wait: Duration,
    dispatcher: CoroutineDispatcher,
    attempt: () -> Result<L, FileError>,
): Result<L, FileError> = retryWhileLockBusy(
    wait,
    pause = {
        delay(it)
        true
    },
    attempt = { runToEnd(dispatcher, attempt) },
)

/**
 * [block] run on the caller while this lock is held, then the lock let go on [dispatcher]: by [release] with what
 * [block] returned, or closed when it threw or was cancelled.
 */
private suspend fun <L : AutoCloseable, T> L.runThenReleasing(
    dispatcher: CoroutineDispatcher,
    block: suspend () -> T,
    release: L.(value: T) -> T,
): T {
    val value = try {
        // runToEnd hands the lock back even to a caller cancelled meanwhile, whose block must not run.
        currentCoroutineContext().ensureActive()
        block()
    } catch (thrown: Throwable) {
        runToEnd(dispatcher) { close() }
        throw thrown
    }
    return runToEnd(dispatcher) { release(value) }
}
