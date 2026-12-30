# One rule for a full stack and a full heap in kern's logger

Read: `kern-logger-split` at `b3bb2954` (line numbers below are from there), `kern-logger-sink` at `ad5e6aa3`, `full-memory.md`, the tests, `todo.md`, and the source of coroutines 1.11.0. Nothing was built or run, and no code was changed or deleted. "Measured" means a number that stands in `todo.md`, a report in `handoff/` or the docs, or a run of the coordinator's. Line counts of whole files are exact, all others are my count of the blocks, comments included, to about a fifth.

Both logger branches are merged in `kern-integration` (`ef27f71f`); the plan is meant for that tree.

## The answer first

- **The code already has one path for both.** `orWithoutRoom` catches a full stack and a full heap alike. The patches came from what sits around the catch.
- **The three things are not enough, by six points.** None of the six is recovery machinery. Each is a choice of how the ordinary code is built.
  1. The one catch must know how far the entry got. Two sinks, the first has the line, the second finds no room: counting for both is wrong, counting for none is silent. One number (`next`) does it.
  2. What threads share must change in plain writes after everything that can throw. Else the next call meets a broken queue, and no catch repairs that.
  3. Locks must be monitors on the JVM, and thread marks arrays. HotSpot can end a compiled method on a full heap without its `catch` and `finally`. A lock of our own then stays taken: 2 of 100 runs hung (measured).
  4. The sinks need threads of the logger's own on the JVM. A log call that overflows in `Dispatchers.IO` stops the whole app's pool: 42 of 45 and 45 of 45 programs without and with `-Xint` (measured).
  5. "The old worker is gone" must be true when we say it. **A coroutine cannot say it.** When the library fails to resume one, its job stays active for ever, and nobody starts another.
  6. **On Wasm no catch runs at all**, so a rule built on catches does nothing there. Today one full stack inside a sink's `write` stops every sink of every logger for good (3 of 3 tests fail, run by the coordinator). The fix is small, see part 2, "Wasm".
- **Point 5 is where the patches come from.** The worker is a coroutine, so its death has to be guessed: from an exception handler, a dispatcher wrapper, a task wrapper, a one second limit, and flags for each way it can be lost. Make the worker a plain task and all that goes.
- **On JS the check for room stays as it is**, and should also stand once at the start of `flush`, `close` and `configure` on the JVM.

## 1. What exists for a full stack or heap, piece by piece

What is lost without it: **U** a line lost and uncounted, **D** a line counted and written, or written twice, **N** silent until the next call, **E** silent for ever, **T** a flush or close waits out its time, **P** the app's pool broken, **C** a throw at the caller, **H** a hang.
"Else" says what other case needs it. "Thread" is a thread that cannot be started. Paths are under `logger/src/commonMain/.../logger/` unless said.
Verdict: **keep** = the rule itself needs it; **go** = I would remove it; the number is the step of part 2 that does so.

### The log call

| # | what, where | lines | lost without it | how likely | else | verdict |
|---|---|---:|---|---|---|---|
| 1 | The catch around each log call. `FullStack.kt` and 5 actuals, `TaggedLogger.kt` 286-300 and `logError`, `Logger.kt` 638-805 | 130 | C, U | every overflow that logs | no | **keep** |
| 2 | Counting with no call and no loop. `NoRoomCounts.kt`, `Logger.kt` 76-82 | 100 | U on JS: 13 to 16 calls of each full stack (measured) | certain on JS | no | **keep**, about 75 |
| 3 | The same count also by tag and by the sink that logged. `TagLevels.kt` 13-36, `Delivery.placeOf`, `NoRoomCounts.lostTo` | 45 | count one too high for a sink that takes the level for other tags only, or that logged the line itself | only with levels per tag, or a sink that logs | no | **go** (7) |
| 4 | How far the entry got, in an object that outlives a dropped frame. `Sent.kt` and 3 actuals (144), its uses | 130 | D by one, on HotSpot only | needs a full heap and compiled code | the writer's identity | **go** (7), one local number stays |
| 5 | Notes a wake whose `catch` HotSpot skipped. `Sent.waking`, `noteLostWake`, `notingLostWake`, `wakeBrokeOff` | 30 | N | seen in CI, then provoked | no | **go** (4) |
| 6 | `isWakeLost`: the next call wakes the sink. `SinkRunner.kt` 88-91, 180-192 | 15 | N, or **E** if nothing else asks | common: a wake is the deepest part of a log call | **thread** | **keep** |
| 7 | An entry goes into the queue in one step. `EntryQueue.kt` 420-484 | 0, order only | E or C: a broken queue | common on a full stack | no | **keep** |
| 8 | Asks again for a worker once twice as many wait. `EntryQueue.kt` 432-433 | 2 | N | HotSpot only | gathering | **keep** |
| 9 | Takes a log call out of line when its wait breaks. `EntryQueue.kt` 106-111, 583-601, `SinkRunner.kt` 205-210, 316-331 | 40 | lines of one thread out of order under `DropPolicy.Wait` | 29 of 200 runs before, 6 of 200 after, on a full heap (measured) | no | **go** (9), owner's call |
| 10 | `missedExits`: a log call that could not sign off. `Delivery.kt`, `Logger.kt` 889-911 | 12 | a removed sink closes up to 5 s late, once | very rare | no: the 5 s limit is there for calls that stand still | **go** (3) |

### The worker

| # | what, where | lines | lost without it | how likely | else | verdict |
|---|---|---:|---|---|---|---|
| 11 | Sleep of the worker without a `Channel`. `Mailbox.kt` | 60 | H: a thread spins for ever | seen on a full heap (`4cca7138`) | no | **go** (4) |
| 12 | Asleep, awake, and the one second limit. `SinkRunner.kt` `Place`, `askedAt`, `isOverdue` | 30 | **E** | each lost wake | no | **go** (4) |
| 13 | Guesses from the exception handler that the coroutine died. `isBroken`, `hasRun`, `hasEnded`, `noting`, `isOwn`, `broke` | 55 | **E** | rare, but several rounds of fixes on 12-23 and 12-29 | no | **go** (4) |
| 14 | The same at the dispatcher and the task. `Watched`, `Piece`, `SinkRunner.kt` 498-533 | 36 | **E** | same | no | **go** (4) |
| 15 | H1: sees that `withContext` failed to begin. `SinkCalls.kt` 240-288, `InsideSink`, `Worker.isLost` | 60 | **E** for a `SuspendingSink` | 28 of 200 programs silent before, 0 of 200 after (measured) | no | **go** (5), never before 4 |
| 16 | Ends the call a worker died in. `SinkBooks.kt` 364-401, `again`, `SinkRunner.kt` 619 | 70 | **E**: the state says "calling" for ever | whenever a worker dies | no | **keep**, about 45. It is the rule for the worker |
| 17 | Makes a call again that never reached the sink, keeps what a broken one threw. `isMade`, `thrown`, `diedHere`; in `kern-integration` also `isAgain`, `Unmade`, `Unclosed` | 60, more there | a batch counts as failed that could have been tried; a general error in place of the real one | rare | no | **go** (6) |
| 18 | Keeps the sink's answer when the noting of it breaks. `Batch.answer`, `notTaken`, `answerOf` | 25 | D: under `Retry` the batch goes out twice | rare | no | **go** (6), one field `call.result` stays |
| 19 | Taking a batch can break off anywhere. `isUnlinking`, `unlinkTaken`, `Single`, `strandedBatch` | 50 | U or D | only a `flush` or `close` on a full stack: the worker has a stack of its own | no | 40 **go** (3), `strandedBatch` (8, for a heap) **keep** |
| 20 | Own threads, and a word when one dies. `SinkThreads.jvmAndroid.kt` | 202 | **P**, and E | 42 of 45, 45 of 45 | **thread**, daemon threads | **keep** (B1) |
| 21 | The same for JS. `TurnDispatcher.kt` | 51 | **P** | certain once a dispatch meets the full stack | fair turns | **keep**, gets the Wasm fix |

### Flush, close, configure and hold

| # | what, where | lines | lost without it | how likely | else | verdict |
|---|---|---:|---|---|---|---|
| 22 | `NoRoom` results made ahead, and their catches. `Logger.kt` 111-115, 410-566, `InstalledSink.kt` 60-61, 138-153 | 60 | C | a `flush` in a `finally` after an overflow | no | **keep** (typed errors) |
| 23 | Room before a write, on JS. `requireStackRoom` | 15 | U: nobody knows if the sink wrote | certain on JS near the end of a stack | no | **keep**, and use it more |
| 24 | Three notes of what a removal still lacks. `isWatchOwed`, `owedRemoval`, `isNewsOwed` | 50 | **E** for the removed sink: never closed | rare | **thread** | 35 **go** (3): one note is enough |
| 25 | The same for a config change. `unsettled`, `isRetired`, `unfinished`, `Progress`, `isAnyBehind` | 110 | same | rare | **thread** | 95 **go** (3): the same one note |
| 26 | Six flags of what is not told yet, taken and put back. `SinkBooks.kt` `News`, `takeNews`, `telling` | 75 | T; `state` of a removed sink may never show its end | rare, still open on HotSpot (`todo.md`) | telling outside the lock | 55 **go** (2): one flag is enough |
| 27 | An entry of a hold stays held or counts. `offerHeld`, `replay` | 25 | D or U | a `flush` that ends a hold on a full stack | no | **go** (7) |
| 28 | The hold is linked by hand. `HeldEntries.kt` 21-49 | 6 | C: a broken `ArrayDeque` | seen (`17b02444`) | no | **keep** |
| 29 | Ends `awaitFlushed` in time without the library's timer thread. `Waiter.kt` | 236 | `awaitFlushed` and `awaitClosed` outlast their timeout | only where a full heap killed that thread; every `delay` of the app is dead then too | one thread for many waiting callers | 225 **go** (8), owner's call |
| 30 | A wait cut short says `NoRoom`, not "time over". `SinkWait.endWaited` | 6 | a wrong reason in the answer | rare | no | **keep** |

### Marks, locks, loading

| # | what | lines | lost without it | else | verdict |
|---|---|---:|---|---|---|
| 31 | Marks in an array per thread, cleared on Wasm. `ThreadMarks.kt` and 4 actuals | 95 | **E and never counted** for that thread: a mark left set says "you are inside this sink". On JS that is the whole program | the marks themselves | **keep** |
| 32 | Monitors as locks on the JVM. `Lock.kt`, `QueueLock.jvmAndroid.kt` | 22 | **H** for every thread that logs: 2 of 100 runs (measured) | it is the lock | **keep** |
| 33 | No initializer that can break. `Log.kt`, `Logger.kt` 129-132 | 15 | a class broken for good | no | **keep** |

**Sum:** about 1,070 lines go, 225 of them the `Waiter`. **Only rows 6, 20, 24 and 25 also serve a thread that cannot be started**, and all four keep what that case needs. `RefusedStart*` and `RefusedRemovalTest` stay as they are.

## 2. The smallest core that keeps the rule

### Three building rules
1. In the queue, the books and the hold: compute first, then plain writes.
2. The worker is a **task**, not a coroutine. It claims the sink on its own stack, so a log call never holds a claim it could lose.
3. One field of the call says what came of it. Whoever comes next reads that.

### The log call: one catch, one number

```kotlin
var next = 0                             // the first sink that may still lack the entry
orWithoutRoom(
    call = {
        val entry = build(...)
        current.forEachTaking(severity, levels) { index, sink ->
            next = index
            val offered = sink.runner.queue(entry)   // in the queue, or it threw
            next = index + 1
            sink.runner.follow(offered)              // wakes; if this throws the entry is queued all the same
        }
        next = SENT_TO_ALL
    },
    failed = { if (next != SENT_TO_ALL) countNoRoom(cells, cellOf(severity) + next) },
)
```

`cells` has one row for each level and one place for each sink, so the count for sink `p` is the sum of its levels' rows up to `p`. The loop and the catch are in one function (an inline one shared with the hold), so `next` is a local and `Sent` goes.

### The worker: one task, one catch

```kotlin
private val isRunning = AtomicBoolean(false)   // set and cleared by the task alone
@Volatile private var isWakeLost = false       // also where no thread can be had

private fun wake() {                           // from a log call, flush, close, alarm
    isWakeLost = false
    orWithoutRoom(
        call = { dispatchers().dispatch(EmptyCoroutineContext, Work()) },
        failed = { thrown -> isWakeLost = true; books.startFailed(thrown) },
    )
}

private inner class Work : WatchedTask {
    private var hasClaim = false
    override fun run() {
        if (!isRunning.compareAndSet(false, true)) return    // another one is at it
        hasClaim = true
        try { steps() } catch (_: Throwable) { died() }      // the one catch around the worker
        // steps() has given the claim back and looked at the queue once more
    }
    override fun died() {                      // also called by the thread, where HotSpot skipped the catch
        if (!hasClaim) return
        isWakeLost = true                      // the next call starts another
        isRunning.store(false)
    }
}

private fun steps() {
    books.settleCallInHand()                   // see below
    while (true) when (val todo = books.ask()) {
        is Todo.Write -> if (isSuspending) return release(send(todo.call)) else books.returned(todo.call, calls.write(todo.call))
        is Todo.Close -> ...
        is Todo.SleepUntil -> return release(alarm(todo.mark))
        else -> return release()
    }
}
```

`settleCallInHand`: is a call in hand that nobody makes?
- `call.result` is there: that is the answer. This is a send that ended, or a sink that answered before the memory ran out.
- `call.isOut`: a send is under way. Nothing to do.
- else the worker died in it: `Dropped(NoRoom)`, and `onFailure` decides. A close that never reached the sink's own `close()` is asked for again within its time.

That replaces `endBrokenCall`, `again`, `isMade`, `thrown`, `Batch.answer`, and `Unmade`, `Unclosed`, `isAgain` of the sink branch.

An extra wake costs one empty task. The queue asks at 1, 2, 4, 8 waiting entries (it does so today), so a burst starts few, and a wake that vanished without a trace is made up for by a later log call.

**To watch in review:** `release()` gives the claim back and then looks at the queue again, or an entry that came in between waits. `SinkDispatcher.runTasks` does the same dance today.

### The send: one coroutine nobody waits for

```kotlin
// On the worker's own thread, up to the first suspension.
val sending = scope.launch(Job() + InsideSink(dispatchers()) + handler, CoroutineStart.UNDISPATCHED) {
    call.result = try {
        withTimeoutOrNull(sink.timeout) { sink.send(entries, config) } ?: timedOut
    } catch (e: Throwable) { Err(SinkError.Dropped(Thrown(e))) }
    wake()
}
if (call.result == null && sending.isActive) call.isOut = true
```

Why H1 cannot happen here (read in 1.11.0, not run): a scope joins its parent as it is made (`AbstractCoroutine.init`). If it then fails, the parent waits for it for ever. Today the worker is behind two such parents. Here the only scope inside is `withTimeoutOrNull`, whose failure lands in the `catch`, and the outer coroutine that may never finish has a `Job` of its own that nobody waits for.

Why `UNDISPATCHED`: there is no moment in which a send is started and has not begun. So a send is either on the worker's thread, where the worker's one catch or `died()` ends it as failed, or it waits, and `isOut` says so. Without it a lost dispatch would leave the sink silent for ever.

**Open point:** today one call can hand the sink a warning and then the batch. Either the coroutine does both and lifts the "inside" mark in between, or the warning becomes a call of its own. I would take the second. This is the riskiest piece.

### Wasm: a full stack runs no catch and no finally

**What breaks today** (the three tests of the untracked `FullStackHostNodeTest.kt` in `kern-integration`; causes by reading):
1. *Another logger stays silent.* `TurnDispatcher.run` clears `hasTurn` in a `finally`. That never runs, so every later dispatch believes a turn is coming. All sinks of all loggers stop.
2. *The sink itself stays silent.* Its worker ended in the middle, but its job is active and its place says awake. Nobody replaces it.
3. *The same after a `flush` that ran the write on the caller's stack.* The state says "calling". The sleeping worker wakes, asks, and is told to sleep. `isStepping` also stays set.

**The fix, about 20 lines, works on today's code and in the small core.** The JVM has the answer already: `SinkThread` calls `WatchedTask.died()` for the task its thread died in. On Wasm the next microtask can do that, as `ThreadMarks.wasmJs.kt` does for the marks:

```kotlin
// TurnDispatcher
private var running: Runnable? = null

private fun run() {
    runSoon(::endBroken)                     // comes after this turn, whatever became of it
    ... running = task; task.run(); running = null ...
}

private fun endBroken() {
    val broken = running ?: return           // the turn ended as it should
    running = null
    hasTurn = false
    if (tasks.isNotEmpty()) { runLater(::run); hasTurn = true }
    (broken as? WatchedTask)?.died()         // starts another worker, which counts the batch as failed
}
```

- That is for 1 and 2: today's `Piece.died()` marks the worker as broken and starts the next one.
- For 3: `thenWake` sets `isWakeLost = true` **before** the steps and puts the old value back after them, in place of setting it in a catch. The next call then starts a new worker, which ends the call and clears `isStepping`. In the small core, where the steps take the claim of the worker, they run as a `running` task too, so that `endBroken` gives the claim back.
- Cost: one microtask for each turn of up to 16 tasks. None for a log call.
- It holds where the host goes on after the error, as a page does. Node.js ends the program by default.
- If the app's own code fills the stack in a coroutine of a `send`, that is the one silent case of a `SuspendingSink`, as on the JVM.

**Not covered: the count of a log call that itself hits the full stack.** Nothing can count after the fact. It would have to count first and take that back at the end, for every log call. The docs say "nothing is counted" there today. I would leave that. **Question for the owner:** is that exception to "drop and count" all right on Wasm?

**The lesson for all targets:** note it before, take it back after. That works with a catch, without one, and where HotSpot drops the frame.

### Flush, close, configure

- One `requireStackRoom()` first, on the JVM and JS. Not on native, where a full stack ends the process. Then one catch that returns `NoRoom`. (The owner chose one check up front on 2026-12-27 already; the rebuild replaced it with catches.) The 800 frames were measured for JS; the JVM needs its own number.
- One flag `isBehind` on the logger and one idempotent `settle()`: for each removed sink, tell it again of its removal and start what is missing. `core.remove` told twice changes nothing today. Gone: `unsettled`, `isRetired`, `unfinished`, `finish`, `Progress`, `missedExits`, `owedRemoval`, `isNewsOwed`, `isWatchOwed`.
- One flag `isUntold` in the books. Telling works out health, state, answers and reports from the state, so doing it twice does no harm. Gone: `News`, `takeNews`, putting back.
- A replay takes the entry out of the hold and offers it as a log call does. What finds no room is counted.
- `awaitFlushed` waits as JS does today: `withContext(sinkDispatcher()) { withTimeoutOrNull(...) { over.join() } }`. `Waiter` goes.

### What it saves (estimates)

| | lines |
|---|---:|
| goes, by the tables of part 1 | 1,070 |
| new: task worker, send, one `settle`, Wasm | about 120 |
| **net** | **about 950 of 9,178**, somewhere in 800 to 1,100 |
| net if the `Waiter` stays | about 725 |

Tests: about 35 to 40 of 956 go, as what they pin is gone: `MailboxTest` 7, `WaiterThreadedTest` about 10, `HeldOffer*` 6, about 7 of `LostSendTest`, `StoppedCoroutineJvmTest`, `LostSendMemoryJvmTest`, 2 of `NoRoomCountsTest`, the 3 of `UnmadeCloseJvmTest`, 1 of `DeadDelayJvmTest`. Each needs the owner's yes, since a promise goes with it. About 8 new ones come. **The long programs on full stacks and heaps all stay**: they are the proof of the rule. So test time hardly falls.

### Order of steps, each green by itself

1. **The Wasm fix** with the three tests, and for each promise a test through `Logger` alone where one is missing: a lost wake with nothing after but one log call, for each kind of sink. Good on its own, whatever the owner decides on the rest.
2. One flag in the books for `News`. (row 26, 55 lines)
3. `requireStackRoom` first in `flush`, `close`, `configure`; one `isBehind` and one `settle`. (rows 10, 19, 24, 25: 180)
4. **The worker becomes a task**, sends still through a coroutine it starts. (rows 5, 11 to 14: 210)
5. The send as above. (row 15: 60) Never before 4.
6. `call.result` for `isMade`, `thrown`, `answer`, `again`. (rows 16 to 18: 105)
7. One number in one catch; `Sent`, `offerHeld`, the count by tag and writer go. (rows 3, 4, 27: 200) After 4, as `Sent` notes the lost wakes until then.
8. The `Waiter`. (row 29: 225) Independent; at any time or not at all.
9. The order of lines under `Wait` (row 9: 40), and `full-memory.md` cut to the rule.

After 4, 5 and 6 run `FullHeapJvmTest`, `LostSend*`, `DroppedFrameJvmTest` and the pool test many times, not once: such failures were 1 in 7 to 1 in 100. Steps 4 to 6 are one design and should have one owner.

`Unmade`, `Unclosed` and `isAgain` came in with the sink branch and are merged in `kern-integration`. They go in the opposite direction of the rule, and step 6 removes them again. If the owner says yes, build nothing more on them. The open item "a replay calls `job.cancel()` under `Logger.lock`" goes with 4: a wake only dispatches.

## 3. What the owner gives up

- **A count can be one too high.** A `DEBUG` line for tag `net` finds no room before its tag is looked at. A sink that takes `DEBUG` only for `db` counts it too. The docs say so already for the very last frames; it would hold for more of the call. Never too low by this.
- **On a full JVM heap a line can be written and counted.** HotSpot drops the frame that knew the first sink had it. `FullHeapJvmTest` asks for an exact sum today, so it may need "not fewer". Measure first.
- **A sink further down the list loses a line it had room for.** Three sinks, the wake of the first overflows: the entry is counted for the second and third and not offered.
- **Order under `DropPolicy.Wait`.** A thread's line 7 can stand before its line 6 when the heap ran out while 6 waited.
- **A call that never reached the sink fails instead of being made again.** Under `Drop` the batch is lost and counted. Under `Retry` it goes out later, as after any failure.
- **`awaitFlushed` may outlast its timeout** where a full heap killed the coroutine library's timer thread. Every `delay` in the app is dead then too. `flush` still returns in time.
- **A removed sink may close up to 5 s late**, if a log call overflowed just as it signed off.

### The lost send (H1)

- **Taking the two commits out as the code is now: no.** Example: an app sends its log to a server, the heap is full for a moment, `withContext` fails to begin. Memory is free a second later, and the app logs for a week. Nothing arrives, and every `flush` says "still queued" until the queue is full and drops. That was 28 of 200 programs. It breaks the rule itself, "the next call that has room works again".
- **With steps 4 and 5: the code goes and nothing is given up**, by reading. The batch in hand counts as failed and the next one goes out.

### Can a full heap leave a sink silent for ever?

- **A plain or batch sink: no path found by reading**, after the steps. The claim is only ever taken on the worker's own thread, and given back by the catch or by the thread as it dies.
- **A `SuspendingSink`: yes, one case, as today.** The sink's own code has begun, waits for its server, and the library fails to resume it. The logger cannot tell that from a send that is still running, and two sends at once would break "one call at a time". `queued` grows, each `flush` says so, and a new sink in its place works. The docs say this now.
- **Wasm, a full stack:** yes today, for every sink of the program. No after step 1, by reading, but for the case of the `SuspendingSink` above.
- **A class that first loads on the full heap** stays broken, for any code. Hence "use `Log` once at the start".

## 4. Recommendation

**Take the rule. Do step 1 now in any case. Then steps 2 to 7.** Stop patching the coroutine worker. Leave step 8 for a separate yes, as `Waiter` also keeps many waiting callers on one thread.

The coordinator's sentence, corrected: *one catch around the log call that knows how far it got; one catch around a worker that is a plain task; the next call starts another. Shared state changes in one step, locks and threads are ones a full memory cannot break.*

What would change my mind:
- Step 4 costs more than a tenth on the benchmark of a log call to an idle sink. Then keep the coroutine and do 1, 2, 3, 8 and 9 only (about 500 lines), and keep H1's code.
- After step 5 one of 200 `FullHeapProgram suspending` runs is still silent. Then my reading of the library is wrong somewhere, and the tested code of today is worth more.
- The owner wants no more work on this core now. Then do step 1 and nothing else: but for Wasm, today's code keeps the rule. Reverting single patches, H1 first, is the one choice I advise against.
- The exact sum on a full JVM heap matters. Then `Sent` stays (130 lines).

## Not checked
- Nothing was compiled; the sketches show shape, not final code.
- `requireStackRoom` on the JVM needs its own number of frames, and a look at threads with small stacks.
- The Wasm fix is by reading. In particular: that the host runs the next microtask after an error in a task, which the marks of `ThreadMarks.wasmJs.kt` rest on too.
- Android and Windows: by reading only.
