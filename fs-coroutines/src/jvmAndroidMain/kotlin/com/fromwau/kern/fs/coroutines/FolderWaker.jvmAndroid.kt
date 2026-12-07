package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.currentLinuxFfmProblem
import com.fromwau.kern.host.hostOs
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Paths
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
import kotlinx.io.files.Path

/**
 * Linux's inotify reached through FFM where the JDK has it, as native Linux watches; elsewhere one `WatchService` with
 * each of [folders] registered on it. [FolderWatch.Refused] on macOS, whose `WatchService` polls every few seconds, or
 * when a folder cannot be registered.
 */
internal actual fun openFolderWaker(
    folders: Map<Path, Set<String>>,
    above: Map<Path, Set<String>>?,
): FolderWatch {
    if (!testWatchService.get()) inotify?.let { return it.subscribe(folders, above) }
    if (hostOs == HostOs.MacOs) return FolderWatch.Refused("the macOS WatchService only polls")
    val service = try {
        FileSystems.getDefault().newWatchService()
    } catch (e: Exception) {
        return FolderWatch.Refused("newWatchService: $e")
    }
    return try {
        val watched = mutableMapOf<WatchKey, Set<String>>()
        for ((folder, names) in folders) {
            val key = Paths.get(folder.toString()).register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY)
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
            folders.keys.any { !File(it.toString()).isDirectory } -> FolderWatch.Missing
            else -> FolderWatch.Refused("WatchService register: $e")
        }
    }
}

/** While set, [openFolderWaker] watches through the `WatchService` where it would use inotify through FFM. */
internal val testWatchService = AtomicBoolean(false)

// FfmInotifyCalls is compiled for Java 22 into the jar's META-INF/versions/22. Android's java.specification.version
// is 0.9, so it never looks. A JDK that denies native access refuses it while it is made, as a LinkageError or wrapped.
private val inotify: SharedInotify? by lazy {
    val feature = System.getProperty("java.specification.version")?.toIntOrNull() ?: 0
    if (currentLinuxFfmProblem != null || feature < 22) return@lazy null
    try {
        val calls = Class
            .forName("com.fromwau.kern.fs.coroutines.FfmInotifyCalls")
            .getDeclaredConstructor()
            .newInstance()
        SharedInotify(calls as InotifyCalls)
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: LinkageError) {
        null
    }
}

private class WatchServiceWaker(
    private val service: WatchService,
    private val watched: Map<WatchKey, Set<String>>,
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
            events.any { it.context()?.toString() in names } -> Wake.Changed
            else -> null
        }
    }

    override fun close() {
        service.close()
    }
}
