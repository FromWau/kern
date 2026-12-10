package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.div
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.files.Path
import kotlin.time.Duration.Companion.milliseconds

/**
 * The one inotify instance every watch in this process shares through [calls], so a process watching thousands of
 * folders holds one of the user's few instances. It opens with the first subscription and closes with the last; one
 * reader hands each event to the subscriptions that hold its watch.
 */
internal class SharedInotify(private val calls: InotifyCalls) {
    // A blocking lock, not a Mutex: a watch opens and closes outside any coroutine. The reader takes it only between
    // waits, so no one waits on it for longer than a read.
    private val lock = reentrantLock()
    private var current: Instance? = null
    private val readers = CoroutineScope(WatchWaits)

    /**
     * A watch on each of [folders] and on each file of its names in it, and on each folder [above] where inotify
     * allows; [FolderWatch.Refused] when inotify refuses a folder or a new instance, and [FolderWatch.Missing] when a
     * folder is not there.
     */
    fun subscribe(
        folders: Map<Path, Set<String>>,
        above: Map<Path, Set<String>>? = null,
    ): FolderWatch = lock.withLock {
        val instance = current ?: when (val opened = calls.openInotify()) {
            is InotifyFds -> start(opened)
            is OpenedInotify.Refused -> return FolderWatch.Refused(opened.why)
        }
        val files = folders.flatMap { (folder, names) -> names.map { folder / it } }
        val subscription = Subscription(instance, files)
        instance.subscriptions += subscription
        for ((folder, names) in folders) {
            when (val added = instance.holdNeeded(subscription, folder.toString(), FOLDER_WATCH_MASK)) {
                is AddedWatch.Added -> subscription.watchFolder(added.wd, names)
                AddedWatch.Missing -> return subscription.closeWith(FolderWatch.Missing)
                is AddedWatch.LimitReached -> return subscription.closeWith(FolderWatch.Refused(added.why))
                is AddedWatch.Refused -> return subscription.closeWith(FolderWatch.Refused(added.why))
            }
        }
        // Before the folders above, which a watch can do without, so near the watch limit they are what gives way.
        subscription.watchFiles()
        var allAboveWatched = above != null
        for ((folder, names) in above.orEmpty()) {
            when (val added = instance.hold(subscription, folder.toString(), ABOVE_WATCH_MASK)) {
                is AddedWatch.Added -> subscription.watchAbove(added.wd, names)
                else -> allAboveWatched = false
            }
        }
        subscription.waitsForNews = allAboveWatched
        subscription
    }

    private fun start(fds: InotifyFds): Instance {
        val instance = Instance(fds)
        current = instance
        readers.launch { instance.read() }
        return instance
    }

    /** One open inotify descriptor, and who holds each of its watches; every field is guarded by [lock]. */
    private inner class Instance(private val fds: InotifyFds) {
        private val fd = fds.inotify
        var closed = false
        val subscriptions = mutableSetOf<Subscription>()

        // Each watch with how many times each subscription holds it: a folder and a file in it can be one watch.
        private val holders = mutableMapOf<Int, MutableMap<Subscription, Int>>()

        // Watches removed here whose IN_IGNORED has not been read yet. Every event before it is the removed watch's,
        // even once the kernel hands the same number to a new watch.
        private val retired = mutableSetOf<Int>()

        /** Adds [subscription]'s hold on a watch of [path], adding to the events another holder asked for. */
        fun hold(
            subscription: Subscription,
            path: String,
            mask: Int,
        ): AddedWatch {
            if (closed) return AddedWatch.Refused("the shared inotify instance is closed")
            // Without MASK_ADD a second holder's mask would replace the first's on their shared watch.
            val added = calls.addWatch(fd, path, mask or InotifyEvent.MASK_ADD.bit)
            if (added is AddedWatch.Added) {
                val counts = holders.getOrPut(added.wd) { mutableMapOf() }
                counts[subscription] = (counts[subscription] ?: 0) + 1
            }
            return added
        }

        /**
         * [hold] for a watch [subscription] cannot do without: near the watch limit every watch's folders above give
         * way first, as each can do without them.
         */
        fun holdNeeded(
            subscription: Subscription,
            path: String,
            mask: Int,
        ): AddedWatch {
            val added = hold(subscription, path, mask)
            if (added !is AddedWatch.LimitReached || subscriptions.none { it.holdsAbove }) return added
            subscriptions.forEach { it.giveUpAbove() }
            return hold(subscription, path, mask)
        }

        /** Drops one of [subscription]'s holds on [wd], and the watch itself with its last holder. */
        fun release(
            subscription: Subscription,
            wd: Int,
        ) {
            // Gone already when the kernel ended the watch, as for a deleted file.
            val counts = holders[wd] ?: return
            val left = (counts[subscription] ?: return) - 1
            if (left > 0) {
                counts[subscription] = left
                return
            }
            counts -= subscription
            if (counts.isEmpty()) {
                holders -= wd
                retired += wd
                if (!closed) calls.removeWatch(fd, wd)
            }
        }

        fun leave(subscription: Subscription) {
            subscriptions -= subscription
            if (subscriptions.isEmpty()) shut()
        }

        // Closed here rather than by the reader, so the descriptor is gone when the last watch's close returns. The
        // reader is woken first, as its wait would keep the instance open in the kernel until its slice ends.
        private fun shut() {
            closed = true
            calls.wake(fds)
            calls.close(fds)
            if (current === this) current = null
        }

        fun read() {
            // Checked before each wait too: a reader started after the close would wait on numbers reused since.
            while (!lock.withLock { closed }) {
                val wait = calls.await(fds, WAIT_SLICE_MILLIS)
                val goesOn = lock.withLock {
                    when {
                        closed -> false
                        wait == InotifyWait.Quiet -> true
                        wait == InotifyWait.Failed -> fail()
                        else -> {
                            val records = calls.read(fd) ?: return@withLock fail()
                            records.forEach(::dispatch)
                            true
                        }
                    }
                }
                if (!goesOn) return
            }
        }

        private fun dispatch(record: InotifyRecord) {
            if (record.wd in retired) {
                if (InotifyEvent.IGNORED.isIn(record.mask)) retired -= record.wd
                return
            }
            val receivers = when {
                InotifyEvent.Q_OVERFLOW.isIn(record.mask) -> subscriptions
                else -> holders[record.wd]?.keys.orEmpty()
            }
            receivers.forEach { it.deliver(record) }
            // The kernel ended this watch, as when its file or folder went away.
            if (InotifyEvent.IGNORED.isIn(record.mask)) holders -= record.wd
        }

        /** Refuses every subscription and closes this instance, so the next watch opens another; always false. */
        private fun fail(): Boolean {
            subscriptions.toList().forEach { it.refuse() }
            subscriptions.clear()
            shut()
            return false
        }
    }

    /** One watcher's share of [instance]: its folders, the files in them, and the wake its records add up to. */
    private inner class Subscription(
        private val instance: Instance,
        private val files: List<Path>,
    ) : FolderWaker {
        private val namesByWatch = mutableMapOf<Int, Set<String>>()
        private val folderWatches = mutableListOf<Int>()
        private val fileWatches = mutableMapOf<Path, Int>()
        private val namesAboveByWatch = mutableMapOf<Int, Set<String>>()

        // One entry per hold taken, as two spellings of one folder above are one watch held twice.
        private val aboveHolds = mutableListOf<Int>()

        /** Whether [next] waits [IDLE_RECHECK_MILLIS] for news, not a quiet slice: every folder above is watched. */
        var waitsForNews = false

        // A file there but not watched because the watch limit is reached would lose writes through its other names.
        private var refusal: String? = null
        private var pending: Wake? = null
        private var rewatch = false
        private val news = Channel<Unit>(Channel.CONFLATED)

        fun watchFolder(
            wd: Int,
            names: Set<String>,
        ) {
            folderWatches += wd
            // One folder reached by two paths is one watch.
            namesByWatch[wd] = namesByWatch[wd].orEmpty() + names
        }

        fun watchAbove(
            wd: Int,
            names: Set<String>,
        ) {
            aboveHolds += wd
            namesAboveByWatch[wd] = namesAboveByWatch[wd].orEmpty() + names
        }

        /** Watches whatever file is at each of [files] now, following a link, and drops a watch on one replaced. */
        fun watchFiles() {
            for (file in files) {
                val added = instance.holdNeeded(this, file.toString(), FILE_WATCH_MASK)
                if (added is AddedWatch.LimitReached) refuse(added.why)
                val old = if (added is AddedWatch.Added) fileWatches.put(file, added.wd) else fileWatches.remove(file)
                if (old != null) instance.release(this, old)
            }
        }

        val holdsAbove: Boolean get() = aboveHolds.isNotEmpty()

        fun giveUpAbove() {
            if (aboveHolds.isEmpty()) return
            aboveHolds.forEach { instance.release(this, it) }
            aboveHolds.clear()
            namesAboveByWatch.clear()
            waitsForNews = false
            // What they would have told, unread events included, is told no more, so a waiting watch looks now.
            pending = strongest(setOfNotNull(pending, Wake.Look))
            val _ = news.trySend(Unit)
        }

        /** Adds what [record] says to the wake waiting for [next], when it is about something this watch asked for. */
        fun deliver(record: InotifyRecord) {
            namesAboveByWatch[record.wd]?.let { names ->
                // A name with no record is the folder above itself going or moving.
                val told = record.mask and (ABOVE_WATCH_MASK or ALWAYS_TOLD) != 0
                if (told && (record.name == null || record.name in names)) {
                    pending = strongest(setOfNotNull(pending, Wake.Look))
                    val _ = news.trySend(Unit)
                }
            }
            val onFolderWatch = record.wd in namesByWatch
            val asked = (if (onFolderWatch) FOLDER_WATCH_MASK else 0) or
                (if (record.wd in fileWatches.values) FILE_WATCH_MASK else 0)
            // A watch held only for a folder above tells of a move on the way, never of a change to the file.
            if (asked == 0 && record.wd in namesAboveByWatch) return
            // Another holder's events on a shared watch are not this one's news.
            if (record.mask and (asked or ALWAYS_TOLD) == 0) return
            val wake = wakeFor(record.mask, onFolderWatch, hasName = record.name != null) {
                record.name in namesByWatch[record.wd].orEmpty()
            } ?: return
            if (wake == Wake.Changed && onFolderWatch) rewatch = true
            pending = strongest(setOfNotNull(pending, wake))
            val _ = news.trySend(Unit)
        }

        fun refuse(why: String = SYSTEM_ENDED_WATCH) {
            if (refusal == null) refusal = why
            val _ = news.trySend(Unit)
        }

        override val refusedWhy: String get() = lock.withLock { refusal } ?: SYSTEM_ENDED_WATCH

        // Taking the news may wait for the reader's lock and add watches; only waiting for it suspends.
        override suspend fun next(dispatcher: CoroutineDispatcher): Wake {
            withContext(dispatcher) { take() }?.let { return it }
            val slice = if (lock.withLock { waitsForNews }) IDLE_RECHECK_MILLIS else WAIT_SLICE_MILLIS
            withTimeoutOrNull(slice.milliseconds) { news.receive() }
            return withContext(dispatcher) { take() } ?: Wake.Quiet
        }

        private fun take(): Wake? = lock.withLock {
            if (refusal != null) return Wake.Refused
            val wake = pending
            pending = null
            if (rewatch) {
                rewatch = false
                watchFiles()
            }
            wake
        }

        fun closeWith(watch: FolderWatch): FolderWatch {
            close()
            return watch
        }

        override fun close(): Unit = lock.withLock {
            if (this !in instance.subscriptions) return
            folderWatches.forEach { instance.release(this, it) }
            fileWatches.values.forEach { instance.release(this, it) }
            aboveHolds.forEach { instance.release(this, it) }
            instance.leave(this)
        }
    }
}
