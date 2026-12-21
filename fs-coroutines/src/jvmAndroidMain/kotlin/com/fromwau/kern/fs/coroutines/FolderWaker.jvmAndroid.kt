package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.fileType
import com.fromwau.kern.fs.of
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.nativeUnavailableHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toJavaPathOrNull
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Ok
import java.nio.file.FileSystems
import java.nio.file.InvalidPathException
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path as JavaPath
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.StandardWatchEventKinds.OVERFLOW
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runInterruptible

/**
 * Linux's inotify reached through FFM where the JDK has it, as native Linux watches; elsewhere one `WatchService` with
 * each of [folders] registered on it. A [WatchRefusal] on macOS, whose `WatchService` polls every few seconds, or when
 * a folder cannot be registered, with the cause its exception gives and no errno, which the JDK keeps to itself.
 */
internal actual fun openFolderWaker(
    folders: Map<Path, Set<OsString>>,
    above: Map<Path, Set<OsString>>?,
): FolderWatch {
    if (!testWatchService.get()) inotify?.let { return it.subscribe(folders, above) }
    if (hostOs == HostOs.Apple.MacOs) return WatchRefusal(SystemCause.Unsupported, errno = null)
    val service = try {
        FileSystems.getDefault().newWatchService()
    } catch (e: Exception) {
        return WatchRefusal(SystemCause.of(e), errno = null)
    }
    return try {
        val watched = mutableMapOf<WatchKey, Set<OsString>>()
        for ((val folder = key, val names = value) in folders) {
            // Null for a NUL, or a name nio refuses on Windows.
            val nio = folder.toJavaPathOrNull() ?: throw InvalidPathException(folder.toString(), "no java.nio path")
            val key = nio.register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY)
            // One folder reached by two paths is one key.
            watched[key] = watched[key].orEmpty() + names
        }
        WatchServiceWaker(service, watched)
    } catch (e: Exception) {
        service.close()
        when {
            // Told by the failure itself, as a later look would take a folder made again meanwhile for a refusal.
            e is NoSuchFileException || e is NotDirectoryException -> FolderWatch.Missing
            // A file where a folder on the way belongs is a folder still to be made, as one not there is.
            folders.keys.any { it.fileType() != Ok(FileType.Directory) } -> FolderWatch.Missing
            else -> WatchRefusal(SystemCause.of(e), errno = null)
        }
    }
}

/** While set, [openFolderWaker] watches through the `WatchService` where it would use inotify through FFM. */
internal val testWatchService = AtomicBoolean(false)

/** The inotify calls through FFM, or null where this runtime has none or refuses native access. */
internal expect fun ffmInotifyCalls(): InotifyCalls?

private val inotify: SharedInotify? by lazy {
    if (nativeUnavailableHere != null) return@lazy null
    ffmInotifyCalls()?.let(::SharedInotify)
}

private class WatchServiceWaker(
    private val service: WatchService,
    private val watched: Map<WatchKey, Set<OsString>>,
) : FolderWaker {
    override suspend fun next(dispatcher: CoroutineDispatcher): Wake = runInterruptible(dispatcher) { awaitSlice() }

    /** Blocks until an event about a watched file, or at most one [WAIT_SLICE_MILLIS]. */
    private fun awaitSlice(): Wake {
        val sliceEnd = TimeSource.Monotonic.markNow() + WAIT_SLICE_MILLIS.milliseconds
        while (true) {
            val left = -sliceEnd.elapsedNow()
            val key = if (left.isPositive()) service.poll(left.inWholeMilliseconds, TimeUnit.MILLISECONDS) else null
            if (key == null) break
            wakeFor(key)?.let { return it }
        }
        // The service tells nothing of a change to a folder's mode or owner, so each slice ends in a lookup, which
        // answers only what differs.
        return Wake.Look
    }

    /** What the events [key] holds say, or null when none of them is about a watched file. */
    private fun wakeFor(key: WatchKey): Wake? {
        val names = watched[key].orEmpty()
        val events = key.pollEvents()
        return when {
            !key.reset() -> Wake.FolderGone
            events.any { it.kind() == OVERFLOW } -> Wake.Overflow
            events.any { event -> (event.context() as? JavaPath)?.toKernPath()?.toOsString() in names } -> Wake.Changed
            else -> null
        }
    }

    override fun close() {
        service.close()
    }
}
