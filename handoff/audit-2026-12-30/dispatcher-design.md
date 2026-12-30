# Logger: an app can say where its sinks run

Design only: nothing was compiled or run, code blocks are sketches. Read: `kern-logger-split` at `b3bb2954`, the branch
`logger-sink-state` as of 2026-12-30 08:38, the plan in `audit2/logger-rule/plan.md`, kotlinx-coroutines 1.11.0 (core,
test; the Android dispatcher at tag 1.11.0), and Ktor, OkHttp, Room 3 and Log4j2 2.x on their main branches.

## 1. The answer

```kotlin
public data class LoggerConfig(
    val sinks: List<ConfiguredSink> = listOf(ConfiguredSink(PlatformSink())),
    val dispatcher: CoroutineDispatcher? = null,      // null: threads of the logger's own
    val onReport: ((LoggerReport) -> Unit)? = null,   // stays last, for a trailing lambda
)
```

- One optional dispatcher for each logger. It moves the sinks' own code and nothing else.
- Without it the logger runs on threads of its own everywhere there are threads. Native gets them with two lines.
- No machinery of its own: a dispatcher that refuses a task is the case "no thread can be had", which the logger has
  already. The entry stays queued, the failure is reported once, the next call tries again.
- About 40 lines of main code, if it is built after the worker is a plain task (plan `logger-rule`). In today's worker it
  needs one more change first, the claim of question 5.

## 2. What it moves

The internal seam `SinkTerms.dispatchers` serves five jobs. The public dispatcher takes the first two:

| job | made in | runs on |
|---|---|---|
| `write`, `close()`, `givenUp`, the transform | the worker | **the app's** |
| the pieces of a `send` | `InsideSink`, through the worker's | **the app's** |
| the deadline of a close or a removal | `SinkRunner.watch` | own |
| the end of the wait in `awaitFlushed`, `awaitClosed` | `Waiter` | own |
| reports in a task, the end of an old config | `Logger.scope`, `tellLater`, `endLater` | own |

If the app's took all five, a write that hangs on a single thread would also hold the watch that is to give up on it: no
sink would be `Abandoned` and `awaitClosed` would not return.

`onReport` stays where the trouble is met: on the app's dispatcher from a sink's worker, else on an own thread or in the
log call. A collector that the worker resumes in place runs on the app's too.

A `configure` that changes the dispatcher holds for the sinks that stay as well, from their next wake. Otherwise
`Log.configure { it.copy(dispatcher = Dispatchers.IO) }` would not reach the `PlatformSink` that is there already. A
worker that is busy goes on where it is until its queue is empty.

## 3. In an app's code

**Android.** Nothing to do. To share the app's pool in place of own threads:

```kotlin
Log.configure { it.copy(dispatcher = Dispatchers.IO) }
    .onError { error -> Log.tag("App").w(error) { "logging on its own threads" } }
```

`Dispatchers.IO.limitedParallelism(1)`, which the logger makes of it, is elastic: views do not count against the 64
threads of `Dispatchers.IO` (KDoc of `limitedParallelism`).

**A server** with virtual threads (JDK 21). The logger is closed before the dispatcher:

```kotlin
val logThreads = Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher()
Log.configure { LoggerConfig(listOf(ConfiguredSink(FileSink(path))), dispatcher = logThreads) }
    .onError { error -> System.err.println("bad log settings: $error") }

server.stop()
Log.close().onError { error -> System.err.println("log entries lost: $error") }
logThreads.close()
```

**A CLI.** Nothing to do. The logger's threads keep no program alive; an executor with ordinary threads would.

**A test.** Writes happen on the test's own thread, when the test lets them:

```kotlin
@Test
fun `the scan logs its count`() = runTest {
    val sink = TestSink()
    val logger = Logger()
    logger.configure {
        LoggerConfig(listOf(ConfiguredSink(sink)), dispatcher = StandardTestDispatcher(testScheduler))
    }.assertSuccess()

    Scanner(logger.tag("Scanner")).scan()
    runCurrent()

    assertEquals(412, sink.received.single().fields["count"])
    assertEquals(Ok(Unit), logger.awaitClosed())   // not close(), which blocks the thread the sink needs
}
```

## 4. What each dispatcher does

| passed | what happens |
|---|---|
| `null` | own threads; also moves the sinks back |
| `Dispatchers.IO` | works, takes none of the app's 64 threads |
| `Dispatchers.Default` | works; a write that blocks holds one of as many threads as there are cores |
| `Dispatchers.Main`, `Main.immediate` | works, every write on the UI thread. The worker empties the whole queue before it gives the thread back, so a backlog freezes the UI. `flush()` or `close()` from the main thread blocks the writes it waits for and returns at its timeout |
| `Dispatchers.Main` that is missing | JVM: typed error (question 7). Native: throws only at a dispatch, so it counts as refusing |
| `Dispatchers.Unconfined` | typed error (question 7): its `limitedParallelism` throws |
| `UnconfinedTestDispatcher` | its `dispatch` throws, so it counts as refusing; `StandardTestDispatcher` is the one to use |
| a direct executor, `Executor { it.run() }` | cannot be told apart. Writes run inside the log call, and in a replay under the logger's lock. The docs say: not supported |
| `EmptyCoroutineContext` | does not compile (question 1); "no wish" is `null` |
| one that is busy | entries wait in the queue, then give way by `DropPolicy` |
| one that hangs | `close` returns by its timeout, a removed sink is `Abandoned` at its deadline |
| closed, JVM | the library itself moves the task to `Dispatchers.IO` (KDoc of `asCoroutineDispatcher`, "Rejected execution"). The sink goes on there without a word |
| closed, native | `dispatch` throws `IllegalStateException`: refusing (question 6) |
| closed `Handler`, Android | as on the JVM, but the library also cancels the job in the context. So the worker must be dispatched with an empty context, as the plan `logger-rule` does. Today's worker would be cancelled each time, and entries stay queued until a flush or close says so |

**The deadline watch, `flush`, `close`:** unchanged, as they need no thread of the app's. Two things to know: a blocking
`flush` or `close` on the dispatcher's only thread waits out its timeout, and so does a log call under
`DropPolicy.Wait`. Both go in the docs; the logger cannot see it coming.

## 5. Promises that hold no longer with a dispatcher of the app's

| today | then |
|---|---|
| a call that hangs holds no thread the app needs | true for `Dispatchers.IO`; of any other pool it holds one |
| a sink waits for no thread the app holds | it does |
| a sink that hangs keeps no program alive | as the pool's threads do |
| a sink sees no interrupt of the app's | `shutdownNow` on the pool interrupts the write |
| a log call on a full stack never harms the app's coroutines | unlikely with the check of question 8, not ruled out |
| after a full JVM heap a sink goes on | it may stay silent: a pool does not tell that its thread died in a task, and a mark left on a pool thread can make a later `flush` there answer `CalledFromSink` |
| **kept** | order, one call at a time, `flush` and `close` by their timeout, removal by its deadline, typed errors |

KDoc, which says the first three and the last:

```kotlin
 * @param dispatcher where the sinks' own code runs: their writes, sends and closes and each [ConfiguredSink.transform],
 *   one call at a time for each sink. Null, the default, for threads of the logger's own, which hold up nothing of your
 *   app and keep no program running. On one of yours an entry waits until it has a thread free, and a sink that hangs
 *   holds that thread. Timeouts hold all the same. Do not call [Logger.flush] or [Logger.close] on its only thread,
 *   such as the main thread for `Dispatchers.Main`: they block the writes they wait for. Close the logger before you
 *   close the dispatcher.
```

The rest goes in a section "Where sinks run" of `docs/platforms.md`.

## 6. "Its own thread" on each platform

- **JVM, Android:** as now, daemon threads that are reused and end after 10 s without work.
- **Native:** question 4.
- **JS, Wasm:** one thread, so `TurnDispatcher` as now. A passed dispatcher changes when a sink gets its turn. The blocking
  `flush` and `close` run the sinks on the calling stack whatever is passed.

## 7. How others do it

| library | takes | for each | when it refuses |
|---|---|---|---|
| Ktor client | `dispatcher: CoroutineDispatcher? = null`, else `ioDispatcher()` | engine | nothing special |
| OkHttp | `Dispatcher(executorService)`, else a cached pool of its own | client | the call fails with `InterruptedIOException("executor rejected")` |
| Room | `setQueryCoroutineContext(context)` | database | throws `IllegalArgumentException` for a context with no dispatcher |
| Log4j2 | found no way to pass one; one daemon thread for each logger context, one for each `AsyncAppender` | | |

Read in `HttpClientEngineConfig.kt`, `HttpClientEngineBase.kt`; `Dispatcher.kt`, `RealCall.kt`; `room3/RoomDatabase.kt` and
the reference page of `RoomDatabase.Builder`; `AsyncLoggerDisruptor.java` and the manual's pages on async loggers and
delegating appenders. Everyone who takes something takes it once per instance, and none per destination.

## 8. Decisions for the owner

### 1. A dispatcher, or a whole coroutine context?

Before:
```kotlin
Log.configure { LoggerConfig(listOf(ConfiguredSink(file))) }   // no way to say where
```
After:
```kotlin
Log.configure { LoggerConfig(listOf(ConfiguredSink(file)), dispatcher = Dispatchers.IO) }
// from a context the app has:
val mine = scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher
Log.configure { it.copy(dispatcher = mine) }
```
- **A. `CoroutineDispatcher?`** Says all the logger can honour, and cannot be passed wrongly.
- **B. `CoroutineContext`, of which only the dispatcher counts.** One parameter takes both, as a dispatcher is a context.
  But a `Job` or a handler in it is ignored without a word, and one with no dispatcher means "own threads".
- **C. `CoroutineContext`, all of it used.** Then cancelling the app's scope kills the workers, and the last lines before
  the exit are lost.

**Pick: A.** You asked for "a dispatcher or a coroutine context"; if you want to hand over a context as it is, B is the
honest version of that and costs the same.

### 2. For the whole logger, or for each sink?

Before: as above. After, with two sinks:
```kotlin
LoggerConfig(listOf(ConfiguredSink(console), ConfiguredSink(file)), dispatcher = Dispatchers.IO)                 // A
LoggerConfig(listOf(ConfiguredSink(console), ConfiguredSink(file, dispatcher = Dispatchers.IO)))                  // B
LoggerConfig(listOf(ConfiguredSink(console), ConfiguredSink(file, dispatcher = one)), dispatcher = Dispatchers.IO) // C
```
- **A. The logger.** One line, `PlatformSink` included. A sink that needs a place of its own can use
  `withContext(other)` in a `SuspendingSink`.
- **B. The sink.** Exact, but to be repeated for each, and a forgotten one runs elsewhere unnoticed.
- **C. Both, the sink's first.** A rule of precedence, and no way for one sink to ask for own threads again.

**Pick: A.** C can follow without breaking anyone.

### 3. The sinks' code alone, or all the logger does?

```kotlin
val one = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
Log.configure { LoggerConfig(listOf(ConfiguredSink(hangs)), dispatcher = one) }
Log.tag("App").i { "1" }
Log.awaitClosed(2.seconds)
```
Before: returns after about two seconds, all on own threads. After:
- **A. The sinks' code alone:** the same, `Err(Failed({hangs=[TimedOut(1)]}))`. The logger still starts a thread of its own
  while something waits.
- **B. All of it:** never returns, as the only thread is in the write that hangs. No thread of the logger's at all.

**Pick: A.**

### 4. Native: which threads are the logger's own?

Before, a view of the app's pool, so 1,000 removed sinks that hang can fill it for the app:
```kotlin
internal actual fun sinkDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
```
After:
```kotlin
// Never closed, as closing waits for a write that hangs.
private val sinkThreads = newFixedThreadPoolContext(2048, "kern-logger")
internal actual fun sinkDispatcher(): CoroutineDispatcher = sinkThreads.limitedParallelism(1)
```
- **A. A pool for all loggers, as above.** `Dispatchers.IO` is built just so on native (`DefaultIoScheduler`: 2048 threads,
  made on demand, never closed). Nobody has to close it. Its idle threads are no longer shared with the app.
- **B. `newSingleThreadContext` for each logger.** One sink that hangs stops all others, and nobody can close it, as a
  logger has no end.
- **C. `newSingleThreadContext` for each sink.** The logger closes it once a removed sink is done, but `close()` waits for
  the thread's task: never for a sink that hangs, and never from its own thread. Deadlines need threads beside it.
- **D. Stay on `Dispatchers.IO`.** No change, and your sentence "on its own thread wherever it is" is not true on native.

**Pick: A.** It can be built today, alone. It needs the opt-ins `DelicateCoroutinesApi` and `ExperimentalCoroutinesApi`.

### 5. The double send: which way out, and when?

`dispatch` may throw only if the task will not run (its KDoc says that is assumed). Three break it: `Dispatchers.Default`
and `IO` on the JVM queue the task and then start a thread, which can fail; the view of `limitedParallelism` passes that
on; and kern's own `SinkDispatcher` keeps the task for its next dispatch. So this is no new danger of the parameter, only
a likelier one.

Before, today's worker, where a pool throws at the resumption of a send and runs it all the same:
```
send 1 of [a] waits for the server          log call: worker counts as broken, a new one starts
server answers, dispatch throws, task kept  -> send 2 of [a] begins
the kept task runs: send 1 goes on          -> two sends at once
```
After: send 1 never goes on beside send 2.
- **A. Build the parameter after the plan `logger-rule`.** There the worker is a plain task that claims its sink as it runs,
  and nobody starts a second send while one is out. The double send cannot happen, and nothing is added for it. The price
  is in that plan already: a send whose resumption was refused stays "still running", so that sink is silent until it is
  replaced, and every `flush` says so.
- **B. A claim in today's worker, now.** The smallest change that rules it out: each task runs once or was refused for
  good.
  ```kotlin
  // Watched.dispatch
  val piece = Piece(context, block)
  try {
      behind.dispatch(context, piece)
  } catch (e: Throwable) {
      if (!piece.refuse()) return            // it runs already
      if (!isBeginning(context) && isOwn(context)) isBroken = true   // only after that
      throw e
  }
  // Piece: private val isClaimed = AtomicBoolean(false)
  fun refuse(): Boolean = isClaimed.compareAndSet(expectedValue = false, newValue = true)
  // first line of run(): if (!refuse()) return
  ```
  It replaces `InsideSink.refusal`, so it adds about nothing. It ends the reports of `CoroutinesInternalError` as well, as
  a refused task no longer runs. `logger-sink-state` calls a sink with a broken worker still in use (`5b94e601`), since a
  dispatcher may run later what it refused; with the claim that reason is gone. The code goes again with the plan.
- **C. Ship it with a sentence in the docs.** The app cannot act on it, as `Dispatchers.Default` does it by itself.

**Pick: A if you take the plan, else B.** Not both: B repairs what A removes.

### 6. The dispatcher refuses a task

```kotlin
val threads = newSingleThreadContext("log")    // native
Log.configure { it.copy(dispatcher = threads) }
threads.close()
Log.tag("App").i { "still here?" }
Log.close()
```
Before: not possible. After:
- **A. The one rule.** The entry stays queued, the refusal is reported once, `health.failingSince` is set, the next call
  tries again. `close` returns `Err(Failed({platform=[TimedOut(1), Lost(1)]}))`. No new code. The sink's own `close()` does
  not run then, as there is nowhere to run it.
- **B. Go on on the logger's own thread.** The entry is written. About five lines, needs the claim of question 5 B, and a
  sink that must be on the UI thread is suddenly off it.

**Pick: A.** The JVM differs all the same, as the library goes on on `Dispatchers.IO` there and the logger cannot tell.

### 7. `Dispatchers.Unconfined`, or a `Dispatchers.Main` that is not there

```kotlin
val result = Log.configure { it.copy(dispatcher = Dispatchers.Unconfined) }
```
Before: not possible. After:
- **A. A typed error, nothing changed:** `Err(ConfigError.UnusableDispatcher(Thrown(e)))`. `configure` calls
  `limitedParallelism(1)`, which throws for both, and catches that. One new case, no check of kinds.
- **B. `Ok`, and then question 6:** nothing is ever written, reported once.

**Pick: A.** kern never throws, so the throw has to become something.

### 8. A log call near the end of a full stack, on the app's pool

```kotlin
Log.configure { it.copy(dispatcher = Dispatchers.IO) }
fun deep(): Int = try { deep() + 1 } catch (_: StackOverflowError) { Log.tag("App").i { "deep" }; 0 }
```
Before, on own threads: the app goes on. On the shared pool, measured on 2026-12-29: the pool of the whole app stopped in
42 of 45 programs. After:
- **A. One line, `requireStackRoom()` before a dispatch to the app's.** With too little room the wake fails, the entry stays
  queued and the next call wakes the sink: the one rule. It costs a walk of 800 frames for each wake of a sleeping sink on
  the app's dispatcher, none on own threads. The number is measured for JS and needs its own for the JVM.
- **B. A sentence in the docs.**

**Pick: A**, provided `PoolStackOverflowJvmTest` in a third mode shows that it helps. If it does not, B.

### 9. Virtual time in tests

```kotlin
// SuspendingSink(gather = 1.seconds) on StandardTestDispatcher(testScheduler)
logger.tag("app").i { "1" }
advanceTimeBy(2.seconds)
```
Before: real time. After:
- **A. Still real time** for `gather`, backoffs, the timeout of a send and a `delay` in it. Not sent yet; `awaitFlushed()`
  sends at once. The logger's dispatchers are no `Delay`, so the library takes its own timer, and deadlines are marks of
  `TimeSource.Monotonic`. The README says so of `awaitFlushed` already.
- **B. Virtual.** Needs a `TimeSource` through the core and `Delay` passed on. Passing only `Delay` on would be worse: the
  wait ends at once, the mark is not reached, and the worker spins until real time is over.

**Pick: A.** B is machinery for tests alone.

## 9. Steps

1. **Native's own pool** (question 4). Independent. `nativeTest`: `a sink writes on a thread of the logger`, by the name of
   `Worker.current`; a removed sink is abandoned while 64 tasks hold `Dispatchers.IO`. The program end tests again, in CI
   on mingw and macOS too: a program must end with a sink that hangs.
2. **The double send** (question 5). With A: steps 5 and 6 of the plan `logger-rule`, not of this one. With B: first the
   test `a send whose resumption was refused never goes on` in `LostSendTest`, for a dispatcher that throws at the first
   task of an `InsideSink` whose `around` is set and runs it `moment` later. The send sets `hasGoneOn` after its wait;
   complete that wait, catch the throw, log "2", expect `hasGoneOn` to stay false for `moment * 4` and both entries to
   land. Do not assert the number of sends: a second one is right. Then the claim, then `InsideSink.refusal` out.
3. **The parameter**: `LoggerConfig.dispatcher`, `ConfigError.UnusableDispatcher`, tried in `Logger.change` before anything
   changes, handed to the runner by `SinkRunner.configure` beside the sink's settings, used by the worker alone. Tests:
   - commonTest: `writes sends and closes run on the passed dispatcher` (`CountingDispatcher.isRunning` read in each)
   - commonTest: `a changed dispatcher holds for a sink that stays and keeps the order`, and back to null
   - commonTest: `what was logged is written once the test scheduler runs`, with `runCurrent()` alone
   - commonTest: `configure refuses Unconfined and changes nothing`; jvmTest: the same for a missing Main
   - threadedTest: `close awaitClosed and awaitFlushed return in time while the dispatcher is blocked`, and
     `a removed sink is abandoned while the dispatcher is blocked`
   - threadedTest: `entries of many threads stay in order on a pool`
   - nativeTest: `a closed dispatcher leaves entries queued and is reported once`
   - jvmTest: the third mode "passed" of `PoolStackOverflowJvmTest`, which decides question 8
4. **Docs**: the KDoc above, "Where sinks run" in `docs/platforms.md`, a line in `docs/shutdown.md` and in
   `docs/your-own-sink.md` ("A call that hangs never holds a thread that other sinks or your app need" gets its
   condition), the test dispatcher in `logger-test/README.md`, a snippet in `ReadmeSnippetsTest`.
5. **Measure** `logCallWithoutFields`, `logCallSixteenThreads` and the drain, before and after steps 2 and 3.

## 10. Not checked

- Nothing was run. The refused resumption, the closed `Handler` and the missing Main are read in the source only.
- One gap read in the library and left alone: where a `send` starts coroutines of its own and the pool refuses while two
  threads dispatch to one view, `LimitedDispatcher` can drop the task of the one it told nothing. That sink may stay silent
  until it is replaced.
- Whether 800 frames are enough for a pool's own frames in interpreted code, and their cost.
- What the idle threads of a second native pool cost on iOS and watchOS.
