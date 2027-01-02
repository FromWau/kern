# Flushing and closing

What to do before you close, what `close` and `flush` wait for, what they report, and how they count what was lost. The
[README](../README.md#shutdown-and-tests) shows where to close the logger.

Part of [`logger`](../README.md).

## Before you close

**Stop your threads first.** `close` covers what was logged before it. A thread that goes on logging gets no error,
since the sinks take entries after a close too, but those entries are lost if the process ends before they are written.
So stop your server, thread pools and coroutines, wait until they have ended, and close the logger last:

```kotlin
workers.shutdown()
workers.awaitTermination(10, TimeUnit.SECONDS)
Log.close().onError { error -> System.err.println("log entries lost: $error") }
```

**The logger has no exit hook of its own.** Entries still queued when the process ends are lost. A `finally` in `main`
does not run when the program is ended by Ctrl-C, `kill` or `exitProcess`. On the JVM, a shutdown hook does:

```kotlin
Runtime.getRuntime().addShutdownHook(
    thread(start = false) {
        Log.close().onError { error -> System.err.println("log entries lost: $error") }
    },
)
```

The JVM runs its hooks side by side, and your threads go on meanwhile. So when you have more to stop, stop it in this
same hook, before the close. No hook runs on `kill -9`. On native there is no such hook: handle the request with
[`kern:process`](../../process/README.md#stopping-a-server), which works on the JVM too.

**A crash.** An exception that nothing catches ends its thread, and on Android the app. The logger does not see it. On
the JVM and Android, log it in a handler and flush before the handler that was there takes over:

```kotlin
val previous = Thread.getDefaultUncaughtExceptionHandler()
Thread.setDefaultUncaughtExceptionHandler { thread, thrown ->
    Log.tag("App").wtf(thrown, "thread" to thread.name) { "uncaught exception" }
    Log.flush(2.seconds).onError { error -> System.err.println("log entries lost: $error") }
    if (previous != null) previous.uncaughtException(thread, thrown) else thrown.printStackTrace()
}
```

It flushes rather than closes, since on the JVM the other threads go on. Install it after a crash reporter's, so yours
runs first. With a `SentrySink`, use
[the handler that only flushes](../../logger-sentry/README.md#breadcrumbs-and-your-own-events).

## A command line tool

A terminal may stop reading, as after Ctrl-S, and `Log.close()` would then wait its whole five seconds for the console.
So close the log file first, with the time it needs. Then give everything else a short time:

```kotlin
val console = StderrSink(drop = DropPolicy.Wait(1.seconds))
val file = FileSink(Path(arg), onFailure = SinkFailure.Drop(), drop = DropPolicy.Wait(10.seconds))

fun closeLogs(): Boolean {
    val closed = Log.sinks.value.single { it.sink === file }.close(5.seconds)
    val failed = (Log.close(300.milliseconds).errorOrNull() as? CloseError.Failed)?.errors.orEmpty()
    if (closed.isError() && console.name !in failed) System.err.println("the log file is not complete: $closed")
    return !closed.isError()
}

fun main() {
    Log.configure { LoggerConfig(listOf(ConfiguredSink(console), ConfiguredSink(file))) }
        .onError { error ->
            System.err.println("bad log settings: $error")
            exitProcess(2)
        }
    val status = run()
    exitProcess(if (closeLogs()) status else maxOf(status, 1))
}
```

- The console has 300 milliseconds after the file is done. Lines it has not taken by then are lost, also when it is only
  slow, such as a pipe into a slow program. Give it more time where those lines matter.
- It prints only while the console still takes lines, since [a print of your own](#closing) to a stuck one waits for
  ever.
- For Ctrl-C and `kill`, call `closeLogs()` in the handler of
  [`kern:process`](../../process/README.md#stopping-a-server) too.
- On native Linux, `yourtool | head -1` ends your program at its next line to that pipe, before it gets to close
  anything, and the file loses what was still queued. Call `kern:process`'s
  [`handleWriteSignals()`](../../process/README.md#writes-to-a-closed-pipe) first thing in `main`. The console sink then
  fails instead, and the file gets every line.

## Closing

`close(timeout)` waits up to `timeout`, five seconds by default, for every sink's queue. Then it closes each sink.

`close` returns by its timeout, or at most a second after it, whatever a sink does. A sink may hang in its `write` or
in its own `close()`, and your thread may be interrupted. JS and Wasm are the exception, as
[below](#on-js-and-wasm).

- Each sink is closed on its own worker, all of them side by side. So a sink that hangs costs the others neither their
  last lines nor their close.
- A sink that has not finished by then is reported as `TimedOut`, and `close` returns without it. If it finishes later,
  no later call reports that `TimedOut` again.
- A sink that hangs keeps no program alive. The process ends when `main` returns or at `exitProcess`, and a shutdown
  hook that closes the logger ends too. So it is with a console sink whose pipe is open but never read.
- Your own output is another matter. A `println`, an error printed for a failed close or the trace of an uncaught
  exception waits for ever on a pipe that nobody reads, and your program with it. On native an uncaught exception
  writes to both streams: its first words, `Uncaught Kotlin exception:`, go to stdout and the trace to stderr. So a
  stuck stdout holds up that end even when stderr is read.
- A sink stays closed until something is written to it. A `close` that finds it closed returns the result of the close
  before and does not call the sink again. One that finds it closing waits for that.
- Of two calls that wait at the same time, the shorter timeout holds for both.

What `close` waits for:

- It also waits for a sink you removed with `configure` that is [still writing](sinks.md#removing-a-sink).
- A sink in a `Retry` backoff tries again at once.
- A `Retry` write that fails while close waits is tried again after the sink's backoff. That goes on until it is
  written or the time runs out.
- Entries logged after the call are not waited for. They can be dropped with the others when the time runs out.

With no time, as in `close(Duration.ZERO)`, it drops what is queued before it returns and starts no write of it:

- Only a write already under way goes on. It counts in `TimedOut`, as the dropped entries do.
- The sink is still closed. The warning that says how many entries it dropped may be written before its `close()`.
- `awaitClosed(Duration.ZERO)` does the same.
- A removed sink that is not done yet keeps its own time and goes on writing.

`close` returns `Ok` only when every sink did all of this:

- wrote everything queued before the call,
- never lost an entry since it was added, and had no log call that found
  [the stack or the memory full](full-memory.md#a-log-call),
- closed cleanly.

So its result alone can decide an exit status. For a stop signal, return the status from the handler of
[`kern:process`](../../process/README.md#stopping-a-server)'s `exitOnShutdownRequest`:

```kotlin
exitOnShutdownRequest { if (Log.close(4.seconds).isError()) 3 else 0 }
    .onError { error -> Log.tag("App").w(error) { "stop signals are not handled" } }
```

Dropping an entry is a failure,
[whatever dropped it](failures.md#watching-a-sinks-health), an earlier close that ran out of time included. Every later
`close` reports it again. A sink you removed with `configure` counts until it is done. What it lost is
[reported as it ends](sinks.md#removing-a-sink), and no later `close` tells of it.

Otherwise `close` returns a `CloseError`:

- `CloseError.Failed(errors)` when a sink did not do all of the above. `errors` maps its name to its `SinkError`s.
- `CloseError.CalledFromSink(sink)` when it was [called from inside a sink](#from-inside-a-sink). Nothing was closed.
- `CloseError.NoRoom` when [the stack or the memory is full](full-memory.md#flush-close-and-configure).

The errors of a sink come in this order:

- `TimedOut(pending)` when the time ran out. `pending` counts every entry not yet written, a write still running
  included. All but the running write are dropped. That write may yet land, and the sink is closed once it returns.
  When the process gave the logger no thread in time to drop them, they stay queued and may yet be written too.
  `TimedOut(0)` means that nothing is left in the queue, but the sink's own `close()` did not return in time, and it
  prints that.
- The sink's own error when its close failed. One case is a `FileSink` that could not write lines again after its
  file was deleted. Another is an error when the warning for entries the sink dropped could not be written. A sink that
  [rejects](your-own-sink.md#what-a-server-refuses) that warning has closed cleanly all the same.
- `Lost(count, lastError, hadNoRoom)` when the sink lost entries. `count` is all it lost since it was added, those that
  this close dropped included. `lastError` is what the sink failed with last, or null if it never failed. `hadNoRoom`
  says that it may have lost more, as [the stack or the memory was full](full-memory.md#a-log-call). `count` is then 0
  if nothing else was lost, or null if nobody can say how many.

So a close that runs out of time with three entries queued reports `TimedOut(3)` and `Lost(3)`. The next one reports
`Lost(3)` alone.

Each name is one entry. A removed sink that is not done yet adds into the entry of its name, with one `TimedOut` and one
`Lost`, each summed over those sinks. Each sink's own [`health`](failures.md#watching-a-sinks-health) counts only what
it dropped. Look a sink up by its name:

```kotlin
Log.close().onError { error ->
    if (error is CloseError.Failed) {
        error.errors["file:app.log"]?.let { errors -> System.err.println("app.log: $errors") }
    }
}
```

`awaitClosed` does the same without blocking a thread, so you can call it from a main thread. In a
cancelled coroutine it throws at once, with the close asked for but not waited for. So call it in a `finally` like this:

```kotlin
try {
    serve()
} finally {
    withContext(NonCancellable) { Log.awaitClosed() }
}
```

`close` and `flush` block their thread and run nothing else on it meanwhile. Called inside `runBlocking`, they leave its
other coroutines waiting until they return.

The sinks stay configured and take the next entry, so call `close` to shut down, not to stop logging. To stop logging
to a sink, remove it with `configure`.

On the JVM, Android and native, the sinks' workers never keep a process alive, and they do not wait for a thread your
app holds. Node.js goes on running [while a sink that suspends gathers or sends](#on-js-and-wasm) and
[while it holds console lines](#console-lines-on-nodejs).

### From inside a sink

A `flush` or `close` that a sink calls would wait for itself. So it returns `CalledFromSink` at once, with the name of
that sink, and does nothing: no sink is flushed or closed. That goes for all forms, `close()` on an `InstalledSink`
included, when they are called:

- from a sink's `write`, `close()` or `send`, or from [its function](sinks.md#a-function-for-a-sinks-entries),
- from `onReport` for a report about that sink,
- from a collector of that sink's `state` or `health` that its worker
  [resumes in place](failures.md#watching-a-sinks-health).

The logger tells it by the thread. When a `write` hands the call to another thread and waits for that, both wait until
the call's timeout is over. So do not flush or close in any code a sink waits for.

A sink that a `configure` removes from inside its own `write` is removed at once. It is closed once that write returns.

## Flushing

A flush waits for the queues without closing anything. Use it to check that entries were written.

`flush(timeout)` waits the same way, five seconds by default, for configured and removed sinks alike. It drops nothing
when its time is over: every entry stays queued. It succeeds with one of two `Flushed` values:

- `FullyWritten` when every sink wrote everything queued before the call, never lost an entry since it was added, and
  had no log call that found [the stack or the memory full](full-memory.md#a-log-call).
- `StillQueued(pending)` when some sinks still hold entries and nothing is lost. Each name has a `Pending`. The sink
  writes those entries as its `onFailure` says.

Otherwise it returns a `FlushError`:

- `FlushError.Lost(lost, stillQueued)` once a sink has lost entries. `lost` maps the name of each such sink to its
  `SinkError.Lost(count, lastError, hadNoRoom)`, as [`close`](#closing) reports it. `stillQueued` maps each sink name
  still holding entries to its `Pending`. It is empty when every sink wrote everything.
- `FlushError.CalledFromSink(sink)` when it was [called from inside a sink](#from-inside-a-sink). Nothing was flushed.
- `FlushError.NoRoom` when [the stack or the memory is full](full-memory.md#flush-close-and-configure). What is queued
  stays queued.

```kotlin
Log.flush().onError { error ->
    when (error) {
        is FlushError.Lost -> error.lost.forEach { (val name = key, val lost = value) ->
            System.err.println("$name lost ${lost.count}")
        }
        is FlushError.CalledFromSink, FlushError.NoRoom -> System.err.println("not flushed: $error")
    }
}
```

**`count` is all the sink lost since it was added**, not since the last flush. So once a sink has lost an entry, every
later flush and close returns an error and tells the whole count again. To learn what was lost in between, compare the
counts of two calls. A `count` that is null stays so.

Both maps are keyed by sink name, and each name is one entry. A removed sink that is not done yet adds into the entry of
its name.

A `Pending` is one of two:

- `GaveUp(count, error)` for a `Retry` sink whose write began after the call and failed. That ends the wait for that
  sink at once. A write that was already running when you called is tried again first.
- `TimedOut(count)` for a sink still writing when the time ran out.

When a removed sink that is not done yet shares the name, the counts add up. The entry is then a `GaveUp` if any of them
gave up, with the configured sink's error before a removed one's.

A test or an audit that needs every entry written compares with `Ok(Flushed.FullyWritten)`. `isError()` is not that
check. It is false for `StillQueued`, where nothing is lost but some entries are not written yet.

```kotlin
val everythingWritten = Log.flush() == Ok(Flushed.FullyWritten)
```

## On JS and Wasm

A thread cannot wait there, so `flush()` and `close()` write the queues themselves on the calling thread, before they
return. Your `main` can end with `Log.close()` as it does on the JVM.

- A `Retry` write that fails is tried once more at once, without its backoff. When that fails too, `flush` reports
  `GaveUp` and keeps the entries for the sink's next retry. `close` drops them and reports `TimedOut`.
- Once `timeout` has passed no further entry of yours is written. `Duration.ZERO` writes none. Only the warning that
  says how many entries the sink dropped is still written before its `close()`.
- The sinks' own code runs on the calling thread there, so a `write` or `close()` that never returns cannot be cut off.
  On Node.js that includes a sink of yours that writes through [`kern:terminal`](../../terminal/README.md): at a full
  pipe that nobody reads the program waits in that write, `close` or not. `PlatformSink` does not wait there, as
  [below](#console-lines-on-nodejs).
- Your page or server does nothing else meanwhile. `awaitFlushed` and `awaitClosed` let other coroutines run.
- A [`SuspendingSink`](your-own-sink.md#a-sink-that-suspends) cannot be waited for, so neither call starts a send.
  `flush` reports its entries as `StillQueued`, `close` as `TimedOut`. They still go out while the page or program
  lives. After a `close` they do so until its `timeout` is over. Then what is left is dropped and counted, and with
  `Duration.ZERO` that is at once. `awaitFlushed` and `awaitClosed` wait for the sends.

End a Node.js program with `Log.awaitClosed()`, or with `Log.close()` when `main` then returns. `awaitClosed` waits
for what a sink that suspends still sends. After `close` such a sink goes on sending, retries included, for up to
`timeout`.

Without either, the program can lose what a sink failed to write: the backoff of a `Retry` sink does not keep it
running, so the failed entries and those queued behind them go with it, without a report. Entries a `SuspendingSink`
still gathers and a send under way do keep it running.

### A web page that closes

Nothing in a page runs once it is closed, so a request that waits for its answer may never leave. A
[`SuspendingSink`](your-own-sink.md#a-sink-that-suspends) loses what it still holds then. Send the entries that must get
out through `navigator.sendBeacon` instead, which takes the data at once and sends it after the page is gone. It does
not suspend, so a plain `LogSink` can call it, and `flush()` has it called for all that is queued before it returns:

```kotlin
val beacons = LogSink("beacons", onFailure = SinkFailure.Retry()) { entry, _ ->
    when {
        beacon(entry) -> Ok(Unit)
        isTooLarge(entry) -> Err(SinkError.Rejected(BeaconFull))   // never: go on with the next
        else -> Err(SinkError.Dropped(BeaconFull))                 // maybe later: try again
    }
}
Log.configure { config ->
    config.copy(
        sinks = config.sinks +
            ConfiguredSink(beacons, SinkConfig(level = LogLevel.WARN)) +
            ConfiguredSink(remote) { entry -> entry.takeIf { it.level < LogLevel.WARN } },
    )
}.onError { error -> log.w(error) { "no remote log" } }

// from the page's visibilitychange event, when document.visibilityState is "hidden"
fun onHidden() {
    val _ = Log.flush()
}
```

- `beacon` is your call to `navigator.sendBeacon`, which returns false when it takes no more.
- **All beacons under way together take 64 KiB.** So send only what matters that way, here `WARN` and above. The rest
  goes to `remote`, your `SuspendingSink`.
- Under `Retry` an entry that a beacon had no room for stays queued and is tried again, as long as the page lives.
- An entry that alone takes more than 64 KiB never fits. `isTooLarge` is your check for that, on the bytes you send.
  Such an entry is lost and counted. Without the check it would hold up every entry behind it. To keep it, send a
  shortened one.
- `BeaconFull` is a `ResultError` of your own.

### Console lines on Node.js

`PlatformSink` writes with `console.log` and its siblings. On Linux and macOS, Node takes such a line at once and writes
it to a pipe later. `process.exit()` loses every line Node still holds. So end with `awaitClosed` before an exit, here
with [`kern:process`](../../process/README.md#ending-the-process)'s `exit`:

```kotlin
suspend fun main() {
    val status = run()
    val closed = Log.awaitClosed()
    exit(if (closed.isError()) maxOf(status, 1) else status)
}
```

- `awaitFlushed` and `awaitClosed` wait until Node has written the lines, within their `timeout`. After their `Ok` an
  exit loses nothing.
- When the reader is too slow, or nobody reads, they end at the `timeout`. The lines Node still holds are then in the
  count of `TimedOut`. They are not dropped, and Node writes them if the pipe is read before the program ends.
- When the reader has gone, the lines Node could not write count as dropped. The calls report them as `Lost`, and
  `health.lastError` says why.
- `flush` and `close` cannot wait for Node and count its lines as written. After them, let `main` return instead of
  calling `process.exit()`: Node then goes on until its lines are written. It goes on for ever if nobody reads the pipe
  and nobody closes it.
- An app or a test tool may replace `process.stdout.write` to capture the output. Lines that such a function keeps count
  as written, and those it passes on are waited for.
- Only the lines of the logger's own sinks are waited for, standard output and standard error alike, those of a sink you
  removed included. A sink that wraps a `PlatformSink` counts too. What a sink of yours writes with `println` or
  `process.stdout` counts as written once its `write` returns `Ok`. To have it waited for, use a
  [`SuspendingSink`](your-own-sink.md#a-sink-that-suspends) that returns once Node has called back.
- In a browser there is nothing to wait for. On Windows, Node writes to a pipe at once, so there the program waits in
  the write itself when the pipe is full.

## On an interrupted thread

On the JVM, `flush()` and `close()` wait up to their `timeout` on an interrupted thread too, so a worker stopped by
`shutdownNow` still gets its last lines out. An interrupt while they wait does not end the wait either. The thread is
interrupted again once they return.

A sink never sees that interrupt, since its `write` and `close()` run on its own worker. So it can still write a footer
or wait for its own threads.

## What flush and close count

- `health.dropped` counts each dropped entry once, as it is dropped, whatever dropped it. That includes a close that ran
  out of time. Only the entries of log calls that found the stack or the memory full are
  [not counted](full-memory.md#a-log-call), and `hadNoRoom` says that there may be some.
- A `TimedOut(pending)` also counts a write still running, which is dropped only if it then fails, so `pending` can be
  one more than what that close added to `health.dropped`.
