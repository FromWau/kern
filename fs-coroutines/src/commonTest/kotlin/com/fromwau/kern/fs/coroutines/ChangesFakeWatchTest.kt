package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.canonicalPath
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.createSymlink
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.permissions
import com.fromwau.kern.fs.switchSymlinkTo
import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.linuxNumber
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val REFUSED = WatchRefusal(SystemCause.NoResources, Errno.ENOSPC.linuxNumber)

// The operating system's watch is replaced here, so these run on virtual time and say when changes() looks.
@OptIn(ExperimentalCoroutinesApi::class)
class ChangesFakeWatchTest {
    private val dir = scratchDir()
    private val file = dir / "app.toml"
    private val pollEvery = 1.seconds

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    /** A watch whose wake-ups the test sends. */
    private class FakeWaker : FolderWaker {
        val wakes = Channel<Wake>(Channel.UNLIMITED)
        var closed = false

        override suspend fun next(dispatcher: CoroutineDispatcher): Wake = wakes.receive()

        override fun close() {
            closed = true
        }
    }

    /**
     * Hands out [watches] in turn, [REFUSED] once they run out, and counts the calls; [onCall] runs with
     * each call's number before it answers.
     */
    private class Opener(
        vararg watches: FolderWatch,
        private val onCall: (Int) -> Unit = {},
    ) : (Map<Path, Set<OsString>>, Map<Path, Set<OsString>>?) -> FolderWatch {
        private val left = ArrayDeque(watches.toList())
        var calls = 0
        val asked = mutableListOf<Map<Path, Set<String>>>()
        val askedAbove = mutableListOf<Map<Path, Set<String>>?>()

        override fun invoke(
            folders: Map<Path, Set<OsString>>,
            above: Map<Path, Set<OsString>>?,
        ): FolderWatch {
            calls++
            asked += folders.mapValues { (_, names) -> names.mapTo(mutableSetOf()) { it.toString() } }
            askedAbove += above?.mapValues { (_, names) -> names.mapTo(mutableSetOf()) { it.toString() } }
            onCall(calls)
            return left.removeFirstOrNull() ?: REFUSED
        }
    }

    /** [folder] as the watch is asked for it, every link on the way resolved. */
    private fun real(folder: Path): Path = folder.canonicalPath().assertSuccess()

    private fun TestScope.answers(opener: Opener, path: Path = file): ReceiveChannel<Result<FileInfo, FileError>> {
        val answers = path
            .changes(Watch.System(), StandardTestDispatcher(testScheduler), opener, testScheduler.timeSource)
            .produceIn(backgroundScope)
        runCurrent()
        return answers
    }

    private fun ReceiveChannel<Result<FileInfo, FileError>>.size(): Long? =
        (tryReceive().getOrNull() as? Result.Success)?.value?.size

    /** Takes the [FileError.WatchRefused] a watch answers, for [path] and [why]. */
    private fun ReceiveChannel<Result<FileInfo, FileError>>.takeRefusal(
        path: Path = file,
        why: WatchRefusal = REFUSED,
    ) = assertEquals(Err(FileError.WatchRefused(path, why.cause, why.errno)), tryReceive().getOrNull())

    /** Asserts the flow behind these answers has no answer waiting and goes on. */
    private fun ReceiveChannel<Result<FileInfo, FileError>>.assertQuietAndOpen() {
        val next = tryReceive()
        assertFalse(next.isClosed, "the watch ended")
        assertNull(next.getOrNull())
    }

    private fun TestScope.wait(time: Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    @Test
    fun `it watches the folder of the file for the file name`() = runTest {
        val opener = Opener(FakeWaker())

        val _ = answers(opener)

        assertEquals(listOf(mapOf(real(dir) to setOf("app.toml"))), opener.asked)
    }

    /** `app.toml` a link to `dotfiles/app.toml`, which holds `a = 1`. */
    private fun linkToDotfiles(): Path {
        val target = dir / "dotfiles" / "app.toml"
        target.writeText("a = 1").assertSuccess()
        file.createSymlink(Path("dotfiles/app.toml")).assertSuccess()
        return target
    }

    @Test
    fun `a link is watched in its own folder and in the folder of the file it leads to`() = runTest {
        val _ = linkToDotfiles()
        val opener = Opener(FakeWaker())

        val _ = answers(opener)

        val folders = mapOf(real(dir) to setOf("app.toml"), real(dir / "dotfiles") to setOf("app.toml"))
        assertEquals(listOf(folders), opener.asked)
    }

    /** `app.toml` the first of [links] links in a row, the last leading to `dotfiles/app.toml`. */
    private fun chainOf(links: Int) {
        (dir / "dotfiles" / "app.toml").writeText("a = 1").assertSuccess()
        val names = listOf("app.toml") + (1 until links).map { "link$it" }
        names.zipWithNext().forEach { (link, next) -> (dir / link).createSymlink(Path(next)).assertSuccess() }
        (dir / names.last()).createSymlink(Path("dotfiles/app.toml")).assertSuccess()
    }

    @Test
    fun `a chain of 40 links is watched in each folder it passes through once`() = runTest {
        chainOf(40)
        val opener = Opener(FakeWaker())

        val _ = answers(opener)

        val links = setOf("app.toml") + (1 until 40).map { "link$it" }
        assertEquals(listOf(mapOf(real(dir) to links, real(dir / "dotfiles") to setOf("app.toml"))), opener.asked)
    }

    @Test
    fun `a chain of 40 links over 41 folders is one watch`() = runTest {
        (dir / "dotfiles" / "app.toml").writeText("a = 1").assertSuccess()
        repeat(40) { index ->
            val next = if (index == 39) "../dotfiles/app.toml" else "../f${index + 1}/app.toml"
            (dir / "f$index").createDirectories().assertSuccess()
            (dir / "f$index" / "app.toml").createSymlink(Path(next)).assertSuccess()
        }
        val opener = Opener(FakeWaker())

        val _ = answers(opener, dir / "f0" / "app.toml")

        assertEquals(1, opener.calls)
        val folders = (0 until 40).map { real(dir / "f$it") } + real(dir / "dotfiles")
        assertEquals(folders, opener.asked.single().keys.toList())
    }

    @Test
    fun `a folder the chain spells two ways is one watch`() = runTest {
        (dir / "app.real.toml").writeText("a = 1").assertSuccess()
        file.createSymlink(Path("./app.real.toml")).assertSuccess()
        val opener = Opener(FakeWaker())

        val _ = answers(opener)

        assertEquals(listOf(mapOf(real(dir) to setOf("app.toml", "app.real.toml"))), opener.asked)
    }

    /**
     * `app.toml` a link to `mid/app.toml`, itself a link to `dotfiles/app.toml`, which holds `a = 1`, beside
     * `other/app.toml`, which holds `a = 22`.
     */
    private fun chainThroughMid() {
        (dir / "dotfiles" / "app.toml").writeText("a = 1").assertSuccess()
        (dir / "other" / "app.toml").writeText("a = 22").assertSuccess()
        (dir / "mid").createDirectories().assertSuccess()
        (dir / "mid" / "app.toml").createSymlink(Path("../dotfiles/app.toml")).assertSuccess()
        file.createSymlink(Path("mid/app.toml")).assertSuccess()
    }

    @Test
    fun `a folder spelled with a dot on the way is watched above as the plain spelling is`() = runTest {
        (dir / "x" / "app.toml").writeText("a = 1").assertSuccess()
        val plain = Opener(FakeWaker())
        val dotted = Opener(FakeWaker())

        val _ = answers(plain, dir / "x" / "app.toml")
        val _ = answers(dotted, dir / "." / "x" / "app.toml")

        assertEquals(plain.askedAbove, dotted.askedAbove)
        assertEquals(setOf("x"), dotted.askedAbove.single()?.get(real(dir)))
    }

    @Test
    fun `a link in the middle of a chain is watched in its own folder`() = runTest {
        chainThroughMid()
        val opener = Opener(FakeWaker())

        val _ = answers(opener)

        val folders = listOf(dir, dir / "mid", dir / "dotfiles")
        assertEquals(listOf(folders.associate { real(it) to setOf("app.toml") }), opener.asked)
    }

    @Test
    fun `a middle link pointed elsewhere answers the new file and moves the watch`() = runTest {
        chainThroughMid()
        val first = FakeWaker()
        val opener = Opener(first, FakeWaker())
        val answers = answers(opener)
        assertEquals(5, answers.size())

        (dir / "mid" / "app.toml").switchSymlinkTo(Path("../other/app.toml")).assertSuccess()
        first.wakes.send(Wake.Changed)
        runCurrent()

        assertEquals(6, answers.size())
        assertTrue(first.closed)
        assertEquals(listOf(dir, dir / "mid", dir / "other").map { real(it) }, opener.asked.last().keys.toList())
        assertEquals(2, opener.calls)
    }

    @Test
    fun `a folder link on the way pointed elsewhere is found at the next quiet wake and moves the watch`() = runTest {
        (dir / "releases" / "v1" / "config.toml").writeText("a = 1").assertSuccess()
        (dir / "releases" / "v2" / "config.toml").writeText("a = 22").assertSuccess()
        val current = dir / "app" / "current"
        (dir / "app").createDirectories().assertSuccess()
        current.createSymlink(Path("../releases/v1")).assertSuccess()
        val first = FakeWaker()
        val opener = Opener(first, FakeWaker())
        val answers = answers(opener, current / "config.toml")
        assertEquals(5, answers.size())

        current.switchSymlinkTo(Path("../releases/v2")).assertSuccess()
        first.wakes.send(Wake.Quiet)
        runCurrent()

        assertEquals(6, answers.size())
        assertTrue(first.closed)
        assertEquals(listOf(mapOf(real(dir / "releases" / "v2") to setOf("config.toml"))), opener.asked.drop(1))
    }

    @Test
    fun `a quiet wake with nothing moved is no answer and keeps the watch`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val opener = Opener(waker)
        val answers = answers(opener)
        assertEquals(5, answers.size())

        waker.wakes.send(Wake.Quiet)
        runCurrent()

        assertNull(answers.tryReceive().getOrNull())
        assertFalse(waker.closed)
        assertEquals(1, opener.calls)
    }

    @Test
    fun `a chain of 41 links goes round and is watched in its own folder alone`() = runTest {
        chainOf(41)
        val opener = Opener(FakeWaker())

        val _ = answers(opener)

        assertEquals(listOf(mapOf(real(dir) to setOf("app.toml"))), opener.asked)
    }

    @Test
    fun `a dangling link is watched in the folder its target would be in`() = runTest {
        (dir / "dotfiles").createDirectories().assertSuccess()
        file.createSymlink(Path("dotfiles/app.toml")).assertSuccess()
        val opener = Opener(FakeWaker())

        val _ = answers(opener)

        val folders = mapOf(real(dir) to setOf("app.toml"), real(dir / "dotfiles") to setOf("app.toml"))
        assertEquals(listOf(folders), opener.asked)
    }

    @Test
    fun `a link to a file in its own folder is one watch for both names`() = runTest {
        (dir / "app.real.toml").writeText("a = 1").assertSuccess()
        file.createSymlink(Path("app.real.toml")).assertSuccess()
        val opener = Opener(FakeWaker())

        val _ = answers(opener)

        assertEquals(listOf(mapOf(real(dir) to setOf("app.toml", "app.real.toml"))), opener.asked)
    }

    @Test
    fun `a link pointed elsewhere while its watch is set is watched where it leads now`() = runTest {
        val _ = linkToDotfiles()
        (dir / "other" / "app.toml").writeText("a = 22").assertSuccess()
        val first = FakeWaker()
        val opener = Opener(first, FakeWaker()) { call ->
            if (call == 1) file.switchSymlinkTo(Path("other/app.toml")).assertSuccess()
        }

        val answers = answers(opener)

        assertEquals(listOf(real(dir), real(dir / "other")), opener.asked.last().keys.toList())
        assertTrue(first.closed)
        assertEquals(6, answers.size())
    }

    @Test
    fun `a refused watch answers WatchRefused with its cause and errno and goes on`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val opener = Opener(REFUSED)

        val answers = answers(opener)

        answers.takeRefusal()
        answers.assertQuietAndOpen()
        assertEquals(1, opener.calls)
    }

    @Test
    fun `a refused watch is asked for again after one second then twice as long each time up to thirty`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val asked = mutableListOf<Long>()
        val opener = Opener(onCall = { asked += testScheduler.currentTime })
        val answers = answers(opener)

        wait(120.seconds)

        assertEquals(listOf(0L, 1_000, 3_000, 7_000, 15_000, 31_000, 61_000, 91_000), asked)
        answers.takeRefusal()
        answers.assertQuietAndOpen()
    }

    @Test
    fun `a refused watch is asked for again on the backoff it was given`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val asked = mutableListOf<Long>()
        val opener = Opener(onCall = { asked += testScheduler.currentTime })
        val watch = Watch.System(retryAfter = 2.seconds, retryAtMost = 5.seconds)
        val _ = file.changes(watch, StandardTestDispatcher(testScheduler), opener).produceIn(backgroundScope)
        runCurrent()

        wait(20.seconds)

        assertEquals(listOf(0L, 2_000, 6_000, 11_000, 16_000), asked)
    }

    @Test
    fun `a watch granted on a retry answers the info again and watches on`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val answers = answers(Opener(REFUSED, waker))
        answers.takeRefusal()

        wait(1.seconds)
        assertEquals(5, answers.size())
        file.writeText("a = 10").assertSuccess()
        waker.wakes.send(Wake.Changed)
        runCurrent()

        assertEquals(6, answers.size())
    }

    @Test
    fun `another refusal on a retry is answered`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val denied = WatchRefusal(SystemCause.Denied, Errno.EACCES.linuxNumber)
        val answers = answers(Opener(REFUSED, denied))
        answers.takeRefusal()

        wait(1.seconds)

        answers.takeRefusal(why = denied)
        answers.assertQuietAndOpen()
    }

    @Test
    fun `a granted watch that woke before it was refused asks again after one second`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val asked = mutableListOf<Long>()
        val waker = FakeWaker()
        val opener = Opener(REFUSED, REFUSED, waker, onCall = { asked += testScheduler.currentTime })
        val answers = answers(opener)
        answers.takeRefusal()
        wait(3.seconds)
        assertEquals(5, answers.size())

        waker.wakes.send(Wake.Quiet)
        waker.wakes.send(Wake.Refused)
        runCurrent()
        wait(1.seconds)

        assertEquals(listOf(0L, 1_000, 3_000, 4_000), asked)
        answers.takeRefusal(why = WatchRefusal.ENDED)
        answers.takeRefusal()
    }

    @Test
    fun `a granted watch refused before it woke asks again twice as long after`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val asked = mutableListOf<Long>()
        val waker = FakeWaker()
        waker.wakes.trySend(Wake.Refused)
        val opener = Opener(REFUSED, waker, onCall = { asked += testScheduler.currentTime })
        val _ = answers(opener)

        wait(4.seconds)

        assertEquals(listOf(0L, 1_000, 3_000), asked)
    }

    @Test
    fun `a refused watch on the folders of a link goes on`() = runTest {
        val _ = linkToDotfiles()
        val answers = answers(Opener(REFUSED))

        answers.takeRefusal()
        answers.assertQuietAndOpen()
    }

    @Test
    fun `a watch past the inotify watch limit answers WatchRefused with NoResources and ENOSPC and holds nothing`() =
        runTest {
            file.writeText("a = 1").assertSuccess()
            val kernel = FakeInotifyCalls(existing = setOf(real(dir).toString()), watchLimit = 0)
            val inotify = SharedInotify(kernel)

            val answers = file
                .changes(Watch.System(), StandardTestDispatcher(testScheduler), inotify::subscribe)
                .produceIn(backgroundScope)
            runCurrent()

            val refused = FileError.WatchRefused(file, SystemCause.NoResources, Errno.ENOSPC.linuxNumber)
            assertEquals(Err(refused), answers.tryReceive().getOrNull())
            answers.assertQuietAndOpen()
            assertEquals(emptySet(), kernel.watched())
            assertEquals(emptySet(), kernel.openFds())
        }

    @Test
    fun `a folder above that inotify will not watch answers WatchRefused with Denied and EACCES and holds nothing`() =
        runTest {
            file.writeText("a = 1").assertSuccess()
            val above = setOf(dir.parentOrNull()!!.toString(), real(dir).parentOrNull()!!.toString())
            val existing = above + real(dir).toString() + (real(dir) / "app.toml").toString()
            val kernel = FakeInotifyCalls(existing, forbidden = above)

            val answers = file
                .changes(Watch.System(), StandardTestDispatcher(testScheduler), SharedInotify(kernel)::subscribe)
                .produceIn(backgroundScope)
            runCurrent()

            val refused = FileError.WatchRefused(file, SystemCause.Denied, Errno.EACCES.linuxNumber)
            assertEquals(Err(refused), answers.tryReceive().getOrNull())
            answers.assertQuietAndOpen()
            assertEquals(emptySet(), kernel.watched())
            assertEquals(emptySet(), kernel.openFds())
        }

    @Test
    fun `a file past the inotify watch limit answers its info then WatchRefused once and holds nothing`() = runTest {
        file.writeText("a = 1").assertSuccess()
        // Room for the folder alone, so the file's own watch finds the limit reached.
        val kernel = FakeInotifyCalls(setOf(real(dir).toString(), (real(dir) / "app.toml").toString()), watchLimit = 1)
        val inotify = SharedInotify(kernel)

        val answers = file
            .changes(Watch.System(), StandardTestDispatcher(testScheduler), inotify::subscribe)
            .produceIn(backgroundScope)
        runCurrent()

        assertEquals(5, answers.size())
        val refused = FileError.WatchRefused(file, SystemCause.NoResources, Errno.ENOSPC.linuxNumber)
        assertEquals(Err(refused), answers.tryReceive().getOrNull())
        wait(1.seconds)
        answers.assertQuietAndOpen()
        assertEquals(emptySet(), kernel.openFds())
    }

    @Test
    fun `a file watched once the inotify watch limit leaves room answers its info again`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val kernel = FakeInotifyCalls(setOf(real(dir).toString(), (real(dir) / "app.toml").toString()), watchLimit = 1)
        val answers = file
            .changes(Watch.System(), StandardTestDispatcher(testScheduler), SharedInotify(kernel)::subscribe)
            .produceIn(backgroundScope)
        runCurrent()
        assertEquals(5, answers.size())
        answers.takeRefusal(why = WatchRefusal(SystemCause.NoResources, Errno.ENOSPC.linuxNumber))
        wait(1.seconds)

        kernel.limitWatches(Int.MAX_VALUE)
        wait(2.seconds)

        assertEquals(5, answers.size())
        assertTrue(real(dir) / "app.toml" in kernel.watched())
    }

    @Test
    fun `a file inotify will not watch answers its info then WatchRefused with Denied and EACCES`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val watchedFile = (real(dir) / "app.toml").toString()
        val kernel = FakeInotifyCalls(setOf(real(dir).toString(), watchedFile), forbidden = setOf(watchedFile))

        val answers = file
            .changes(Watch.System(), StandardTestDispatcher(testScheduler), SharedInotify(kernel)::subscribe)
            .produceIn(backgroundScope)
        runCurrent()

        val refused = FileError.WatchRefused(file, SystemCause.Denied, Errno.EACCES.linuxNumber)
        val seen = generateSequence { answers.tryReceive().getOrNull() }.toList()
        assertEquals(Err(refused), seen.lastOrNull(), "answers: $seen")
        wait(1.seconds)
        answers.assertQuietAndOpen()
        assertEquals(emptySet(), kernel.openFds())
    }

    @Test
    fun `a missing folder whose folder above the system will not watch answers WatchRefused once`() = runTest {
        val config = dir / "config" / "app.toml"
        val opener = Opener(FolderWatch.Missing, REFUSED, FolderWatch.Missing)

        val answers = answers(opener, config)
        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())
        answers.takeRefusal(config)
        wait(1.seconds)

        answers.assertQuietAndOpen()
        assertEquals(4, opener.calls)
    }

    @Test
    fun `a missing folder whose folder above is watched on a retry answers NotFound again`() = runTest {
        val config = dir / "config" / "app.toml"
        val above = FakeWaker()
        val answers = answers(Opener(FolderWatch.Missing, REFUSED, FolderWatch.Missing, above), config)
        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())
        answers.takeRefusal(config)

        wait(1.seconds)

        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())
        answers.assertQuietAndOpen()
        assertFalse(above.closed)
    }

    @Test
    fun `a missing folder whose watch above the system ends answers WatchRefused and asks again`() = runTest {
        val config = dir / "config" / "app.toml"
        val above = FakeWaker()
        val opener = Opener(FolderWatch.Missing, above, FakeWaker())
        val answers = answers(opener, config)
        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())

        above.wakes.send(Wake.Refused)
        runCurrent()

        answers.takeRefusal(config, WatchRefusal.ENDED)
        assertTrue(above.closed)
        assertEquals(2, opener.calls)
        wait(1.seconds)
        assertEquals(3, opener.calls)
    }

    @Test
    fun `a missing folder is waited for in the nearest folder that is there without lookups on the timer`() = runTest {
        val folder = dir / "config"
        val config = folder / "app.toml"
        val above = FakeWaker()
        val opener = Opener(FolderWatch.Missing, above, FakeWaker())
        val answers = answers(opener, config)
        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())
        assertEquals(mapOf(real(dir) to setOf("config")), opener.asked[1])

        wait(pollEvery * 5)
        assertEquals(2, opener.calls)

        config.writeText("a = 1").assertSuccess()
        above.wakes.send(Wake.Changed)
        runCurrent()

        assertEquals(5, answers.size())
        assertTrue(above.closed)
        assertEquals(mapOf(real(folder) to setOf("app.toml")), opener.asked[2])
    }

    @Test
    fun `a look while a missing folder is awaited keeps waiting without asking for the watch again`() = runTest {
        val config = dir / "config" / "app.toml"
        val above = FakeWaker()
        val opener = Opener(FolderWatch.Missing, above, FakeWaker())
        val answers = answers(opener, config)
        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())

        above.wakes.send(Wake.Look)
        runCurrent()

        assertEquals(2, opener.calls)
        assertFalse(above.closed)
    }

    @Test
    fun `a missing folder two levels down is waited for one folder at a time`() = runTest {
        val config = dir / "a" / "b" / "app.toml"
        val aboveA = FakeWaker()
        val aboveB = FakeWaker()
        val opener = Opener(FolderWatch.Missing, aboveA, FolderWatch.Missing, aboveB, FakeWaker())
        val answers = answers(opener, config)
        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())

        (dir / "a").createDirectories().assertSuccess()
        aboveA.wakes.send(Wake.Look)
        runCurrent()
        assertEquals(mapOf(real(dir / "a") to setOf("b")), opener.asked[3])

        config.writeText("a = 1").assertSuccess()
        aboveB.wakes.send(Wake.Changed)
        runCurrent()
        assertEquals(5, answers.size())
        assertEquals(5, opener.calls)
    }

    @Test
    fun `a folder made while the watch above it is set is watched at once`() = runTest {
        val config = dir / "config" / "app.toml"
        val opener = Opener(FolderWatch.Missing, FakeWaker(), FakeWaker()) { call ->
            if (call == 2) config.writeText("a = 1").assertSuccess()
        }

        val answers = answers(opener, config)

        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())
        assertEquals(5, answers.size())
        assertEquals(3, opener.calls)
    }

    @Test
    fun `an event looks at once and the watch goes on`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val opener = Opener(waker)
        val answers = answers(opener)
        assertEquals(5, answers.size())

        file.writeText("a = 10").assertSuccess()
        waker.wakes.send(Wake.Changed)
        runCurrent()
        assertEquals(6, answers.size())

        file.writeText("a = 100").assertSuccess()
        waker.wakes.send(Wake.Changed)
        runCurrent()
        assertEquals(7, answers.size())
        assertEquals(1, opener.calls)
        assertFalse(waker.closed)
    }

    @Test
    fun `an overflow looks at once and opens the watch again`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val again = FakeWaker()
        val opener = Opener(waker, again)
        val answers = answers(opener)
        assertEquals(5, answers.size())

        file.writeText("a = 10").assertSuccess()
        waker.wakes.send(Wake.Overflow)
        runCurrent()
        assertEquals(6, answers.size())
        assertTrue(waker.closed)
        assertEquals(2, opener.calls)

        file.writeText("a = 100").assertSuccess()
        again.wakes.send(Wake.Changed)
        runCurrent()
        assertEquals(7, answers.size())
    }

    @Test
    fun `a folder above swapped for another at its path is found at the next quiet wake and moves the watch`() =
        runTest {
            val config = dir / "top" / "mid" / "app.toml"
            config.writeText("a = 1").assertSuccess()
            (dir / "new" / "mid" / "app.toml").writeText("a = 10").assertSuccess()
            val waker = FakeWaker()
            val opener = Opener(waker, FakeWaker())
            val answers = answers(opener, config)
            assertEquals(5, answers.size())

            (dir / "top").moveTo(dir / "top.old").assertSuccess()
            (dir / "new").moveTo(dir / "top").assertSuccess()
            waker.wakes.send(Wake.Quiet)
            runCurrent()

            assertEquals(6, answers.size())
            assertTrue(waker.closed)
            assertEquals(2, opener.calls)
        }

    @Test
    fun `a watch that fails once its folder is gone waits for the folder and does not end`() = runTest {
        val folder = dir / "config"
        val config = folder / "app.toml"
        config.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val opener = Opener(waker, FolderWatch.Missing, FakeWaker())
        val answers = answers(opener, config)
        assertEquals(5, answers.size())

        folder.deleteRecursively().assertSuccess()
        waker.wakes.send(Wake.Refused)
        runCurrent()

        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())
        assertEquals(3, opener.calls)
        assertEquals(mapOf(real(dir) to setOf("config")), opener.asked[2])
    }

    @Test
    fun `a link into a missing folder pointed elsewhere is found at the next quiet wake`() = runTest {
        val link = dir / "link"
        (dir / "real").writeText("a = 1").assertSuccess()
        link.createSymlink(dir / "missing" / "app.toml").assertSuccess()
        val above = FakeWaker()
        val opener = Opener(FolderWatch.Missing, above, FakeWaker())
        val answers = answers(opener, link)
        assertEquals(Err(FileError.NotFound(link)), answers.tryReceive().getOrNull())

        link.switchSymlinkTo(dir / "real").assertSuccess()
        above.wakes.send(Wake.Quiet)
        runCurrent()

        assertEquals(5, answers.size())
        assertTrue(above.closed)
    }

    @Test
    fun `a folder link whose target folder is made later is found at the next quiet wake`() = runTest {
        (dir / "releases").createDirectories().assertSuccess()
        (dir / "current").createSymlink(Path("releases/v1")).assertSuccess()
        val config = dir / "current" / "app.toml"
        val above = FakeWaker()
        val opener = Opener(FolderWatch.Missing, above, FakeWaker())
        val answers = answers(opener, config)
        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())

        (dir / "releases" / "v1" / "app.toml").writeText("a = 1").assertSuccess()
        above.wakes.send(Wake.Quiet)
        runCurrent()

        assertEquals(5, answers.size())
        assertTrue(above.closed)
    }

    @Test
    fun `a change the system tells of answers again though the file looks the same`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val answers = answers(Opener(waker))
        val first = answers.tryReceive().getOrNull()

        waker.wakes.send(Wake.Changed)
        runCurrent()

        assertEquals(first, answers.tryReceive().getOrNull())
        assertNull(answers.tryReceive().getOrNull())
    }

    @Test
    fun `two events the system tells of one write by rename give one answer`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val answers = answers(Opener(waker))
        assertEquals(5, answers.size())

        file.writeText("a = 10").assertSuccess()
        waker.wakes.send(Wake.Changed)
        waker.wakes.send(Wake.Changed)
        runCurrent()

        assertEquals(6, answers.size())
        assertNull(answers.tryReceive().getOrNull())
    }

    @Test
    fun `a folder event then an event of the replaced file give one answer`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val answers = answers(Opener(waker))
        assertEquals(5, answers.size())

        file.writeText("a = 10").assertSuccess()
        waker.wakes.send(Wake.Look)
        waker.wakes.send(Wake.Changed)
        runCurrent()

        assertEquals(6, answers.size())
        assertNull(answers.tryReceive().getOrNull())
    }

    @Test
    fun `a change told a wait slice after the last answer answers again though the file looks the same`() =
        runTest {
            file.writeText("a = 1").assertSuccess()
            val waker = FakeWaker()
            val answers = answers(Opener(waker))
            assertEquals(5, answers.size())
            file.writeText("a = 10").assertSuccess()
            waker.wakes.send(Wake.Changed)
            runCurrent()
            val written = answers.tryReceive().getOrNull()

            advanceTimeBy(WAIT_SLICE_MILLIS.milliseconds)
            waker.wakes.send(Wake.Changed)
            runCurrent()

            assertEquals(written, answers.tryReceive().getOrNull())
        }

    @Test
    fun `an overflow answers again though the file looks the same`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val answers = answers(Opener(waker))
        val first = answers.tryReceive().getOrNull()

        waker.wakes.send(Wake.Overflow)
        runCurrent()

        assertEquals(first, answers.tryReceive().getOrNull())
    }

    @Test
    fun `a look answers only what differs`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val answers = answers(Opener(waker))
        assertEquals(5, answers.size())

        waker.wakes.send(Wake.Look)
        runCurrent()
        assertNull(answers.tryReceive().getOrNull())

        file.writeText("a = 10").assertSuccess()
        waker.wakes.send(Wake.Look)
        runCurrent()
        assertEquals(6, answers.size())
    }

    @Test
    fun `a lookup on the timer answers only what differs`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val opener = Opener()
        val answers = file
            .changes(Watch.Poll(pollEvery), StandardTestDispatcher(testScheduler), opener)
            .produceIn(backgroundScope)
        runCurrent()
        assertEquals(5, answers.size())

        wait(pollEvery * 3)

        assertNull(answers.tryReceive().getOrNull())
        assertEquals(0, opener.calls)
    }

    @Test
    fun `a mode change of a watched folder answers again and a file edit answers once`() = runTest {
        if (dir.permissions().assertSuccess() == null) return@runTest
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val answers = answers(Opener(waker))
        val first = answers.tryReceive().getOrNull()

        dir.chmod(0b111_111_111).assertSuccess()
        waker.wakes.send(Wake.Look)
        runCurrent()
        assertEquals(first, answers.tryReceive().getOrNull())

        file.writeText("a = 10").assertSuccess()
        waker.wakes.send(Wake.Changed)
        runCurrent()
        assertEquals(6, answers.size())
        assertNull(answers.tryReceive().getOrNull())

        dir.chmod(0b111_101_101).assertSuccess()
        waker.wakes.send(Wake.Look)
        waker.wakes.send(Wake.Look)
        runCurrent()
        assertEquals(6, answers.size())
        assertNull(answers.tryReceive().getOrNull())
    }

    @Test
    fun `a folder gone closes the watch and waits in the folder above until it is back`() = runTest {
        val folder = dir / "config"
        val config = folder / "app.toml"
        config.writeText("a = 1").assertSuccess()
        val first = FakeWaker()
        val above = FakeWaker()
        val second = FakeWaker()
        val opener = Opener(first, FolderWatch.Missing, above, second)
        val answers = answers(opener, config)
        assertEquals(5, answers.size())

        folder.deleteRecursively().assertSuccess()
        first.wakes.send(Wake.FolderGone)
        runCurrent()
        assertEquals(Err(FileError.NotFound(config)), answers.tryReceive().getOrNull())
        assertTrue(first.closed)
        assertEquals(3, opener.calls)

        config.writeText("a = 10").assertSuccess()
        above.wakes.send(Wake.Changed)
        runCurrent()
        assertEquals(6, answers.size())
        assertEquals(4, opener.calls)

        config.writeText("a = 100").assertSuccess()
        second.wakes.send(Wake.Changed)
        runCurrent()
        assertEquals(7, answers.size())
    }

    @Test
    fun `a watch the system ends later closes it and answers WatchRefused with cause Other and no errno`() =
        runTest {
            file.writeText("a = 1").assertSuccess()
            val waker = FakeWaker()
            val opener = Opener(waker, FakeWaker())
            val answers = answers(opener)
            assertEquals(5, answers.size())

            waker.wakes.send(Wake.Refused)
            runCurrent()

            assertTrue(waker.closed)
            answers.takeRefusal(why = WatchRefusal(SystemCause.Other, errno = null))
            answers.assertQuietAndOpen()
            assertEquals(1, opener.calls)
        }

    @Test
    fun `cancelling the collection closes the watch`() = runTest {
        val waker = FakeWaker()
        val answers = answers(Opener(waker))

        answers.cancel()
        runCurrent()

        assertTrue(waker.closed)
    }

    @Test
    fun `a collector that stops at the first answer closes the watch`() = runTest {
        val waker = FakeWaker()

        val _ = file.changes(Watch.System(), StandardTestDispatcher(testScheduler), Opener(waker)).first()

        assertTrue(waker.closed)
    }

    @Test
    fun `a watch that waits in place still lets other work on the collector thread run`() = runTest {
        file.writeText("a = 1").assertSuccess()
        var ran = false
        val waker = object : FolderWaker {
            var waits = 0

            // Fails rather than spins forever when nothing else gets a turn.
            override suspend fun next(dispatcher: CoroutineDispatcher): Wake {
                check(ran || ++waits < 1_000) { "nothing else ran while the watch waited" }
                return Wake.Quiet
            }

            override fun close() {}
        }
        val _ = backgroundScope.launch {
            file.changes(Watch.System(), Dispatchers.Unconfined, Opener(waker)).collect {}
        }

        launch { ran = true }.join()

        assertTrue(ran)
    }

    @Test
    fun `text read on each answer passes a WatchRefused on and is read again once the watch is granted`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val texts = file
            .changes(Watch.System(), dispatcher, Opener(REFUSED, FakeWaker()))
            .readOnEach(file, maxBytes = 1_024, trusted = false, dispatcher)
            .distinctUntilChanged()
            .produceIn(backgroundScope)
        runCurrent()
        assertEquals(Err(FileError.WatchRefused(file, REFUSED.cause, REFUSED.errno)), texts.tryReceive().getOrNull())

        wait(1.seconds)

        assertEquals(Result.Success("a = 1"), texts.tryReceive().getOrNull())
    }

    /** Runs what it is handed on [inner], counting each hand-over. */
    private class Counting(private val inner: CoroutineDispatcher) : CoroutineDispatcher() {
        var handed = 0

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = inner.isDispatchNeeded(context)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            handed++
            inner.dispatch(context, block)
        }
    }

    @Test
    fun `quiet wakes of an idle watch hand nothing to the collector thread`() = runTest {
        file.writeText("a = 1").assertSuccess()
        val waker = FakeWaker()
        val collector = Counting(StandardTestDispatcher(testScheduler))
        val watching = Counting(StandardTestDispatcher(testScheduler))
        val _ = backgroundScope.launch(collector) { file.changes(Watch.System(), watching, Opener(waker)).collect {} }
        runCurrent()
        val before = collector.handed

        repeat(10) {
            waker.wakes.send(Wake.Quiet)
            runCurrent()
        }

        assertEquals(0, collector.handed - before)
    }
}
