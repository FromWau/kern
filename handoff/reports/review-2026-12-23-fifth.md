# Fifth review of kern's logger: the fixes `fd5904ff..5b166c02`

Nothing Critical and nothing Important. Seven Minor findings: four in code, one in a test, two in docs.
The main promise holds: a close with no time starts no write of an entry queued before it, on every path I tried.
Paths are under `logger/`. `InstalledSink.kt` and `Logger.kt` are in `src/commonMain/kotlin/com/fromwau/kern/logger/`.

## Findings

### 1. Minor: a flush hides losses that came after a close dropped entries

- **Where:** `Logger.kt`, `takeLost`: `maxOf(taken, droppedByCloseOf(sink) - kept)`.
- **What happens:** a flush waits, another thread closes a sink with no time, and the sink loses more before the flush
  ends. The flush reports only the larger of the two numbers, but takes both. No later flush reports the rest. Later
  closes and `health` do count it.
- **Evidence (JVM probe):** the close dropped 4, the sink then lost 3. The flush said `Lost({a=4})`, the next flush
  `FullyWritten`, and `health.dropped` was 7. Before the fix the flush would have said 3 (by reading).
- **Fix:** add up the parts instead of taking the larger. That needs to know how much of the close's drop is still in
  `lostSinceReport`, so count the drops a close has already reported on their own.

### 2. Minor: a flush can report the same entries as lost and as still queued

- **Where:** `Logger.kt`, `flushResult`, with `takeLost`.
- **What happens:** under `Retry` a flush gives up on a sink early (`GaveUp`) but goes on waiting for another sink. If a
  close then drops the first sink's queue, those entries are in both maps. `shutdown.md` says that `stillQueued` holds
  the sinks "still holding entries".
- **Evidence (JVM probe):** 5 entries in all gave `Lost(lost={a=5}, stillQueued={a=GaveUp(count=5, ...)})`.
- **Fix:** as the flush result is made, leave out a sink whose wait is over by then (`wait.isOver`).

### 3. Minor: a sink is not told that a batch it was handed is given up

- **Where:** `InstalledSink.kt:1302`, `tryOnce`: `if (isRetry) giveUpInSink(batch)`.
- **What happens:** a `BatchSink` rejects a first call that carried the warning. A close runs out of time before the
  second call without it. The entries are dropped, but `givenUp` is never called for them, though the sink had them in a
  failed call. Its KDoc promises that call. A sink that remembers part of a failed batch keeps it for ever. `BatchSink`
  is behind `InternalKernApi`, and no sink of kern's was seen to hit this.
- **Evidence (JVM probe):** `givenUp` got the warning only, not the entry `one`. The count was right.
- **Fix:** note on the batch that it was handed over, and ask that instead of `isRetry`.

### 4. Minor: on a full heap a dropped send can count twice

- **Where:** `InstalledSink.kt:1689`, `loseToClose`, called inside the `try` of `send` (line 1742).
- **What happens:** `loseAll` counts and settles the batch, then signals the waiting flushes, which takes memory. If that
  throws, `isLostToClose` is never set. `send` takes the error for one the sink threw, and `beginRetryWait` or
  `loseFailed` counts the batch again. Only a `SuspendingSink` is affected.
- **Evidence (JVM probe):** the test hook `afterCloseDropCounted`, which runs at the end of `loseAll`, threw an
  `OutOfMemoryError` once. One entry gave `dropped=2` and `Lost(2)`. A plain sink gave 1. Not seen on a really full heap.
- **Fix:** set `isLostToClose` before what may fail, right after the count, or have `loseAll` skip a settled batch.

### 5. Minor: a new test depends on a margin of 500 ms

- **Where:** `src/threadedTest/.../WorkerRacesThreadedTest.kt`, "a removed sink closed with no time writes nothing it had
  left".
- **What happens:** `testLogger()` has a `retireTimeout` of 500 ms. From the removal on, the test has that long to see
  the second failure and to close. Later the sink's own deadline ends the wait instead of the close, and the test fails
  though the code is right. This can turn CI red on a slow runner.
- **Evidence:** with a pause of 600 ms before the close it failed. As written it passed 3 of 3 on two cores.
- **Fix:** give this test a logger with a long `retireTimeout`, such as a minute.
- **Related, by reading:** in `RejectedTest`, "the first refused warning costs none of the entries sent with it" expects
  one failure. A second warning is due after one second, so a pause of a second inside its 20 writes gives two.

### 6. Minor: the consent recipe does not say what can still go out

- **Where:** `docs/sinks.md`, "For a sink whose code is not yours", and `docs/shutdown.md`, "With no time".
- **What happens:** log calls that wait for room under `DropPolicy.Wait` get their place as the close empties the queue.
  Their entries are written, though they were logged before the user withdrew consent. The author names this limit in the
  report, but no page does. An entry logged between the close and the `configure` goes out too (by reading).
- **Evidence (JVM probe):** capacity 2, four blocked calls, `close(ZERO)`: 3 entries dropped, all 4 blocked ones written.
- **Fix:** one more bullet that names both. Asking inside the sink stays the strict way.
- **Also:** the KDoc of `Logger.close` says without exception that a close with no time "starts no write". The next
  paragraph says that on JS and Wasm it starts the send of a `SuspendingSink`. `InstalledSink.close` names the exception.

### 7. Minor: captured output on Node, two cases the docs get wrong

- **Where:** `docs/shutdown.md`, "An app or a test tool may replace `process.stdout.write`", and `askNode` in
  `src/webMain/.../WebConsole.kt`.
- **Passed on later:** "those it passes on are waited for" holds only if the function passes them on before it returns.
  One that collects text and writes it later has its lines counted as written, and an exit loses them (by reading).
- **Stream ended before:** after `process.stdout.end()`, a line that the app's function keeps counts as lost, since the
  empty write behind it answers `EPIPE`. The docs say it counts as written.
- **Evidence for the second:** a plain JS script with the same call as `askNode`, on Node 26.15.1. Not run through kern.
  With an open stream, or a pipe whose reader had gone, the answer was no error.
- **Fix:** say "passes on at once" in the docs. The second case is rare enough for a sentence, or for nothing.

## Checked and found right

By a probe or a test run here:

- **Counting under load:** JVM, 4 threads logging 160,000 entries, closes with 0 to 2 ms and flushes beside them, sinks
  that fail and reject now and then. Written plus dropped was exactly 160,000 for a plain, a batching and a suspending
  sink. No flush or close took more than 4 ms.
- **Nearly full stack:** 900 closes with no time, 0 to 89 calls from the top. No hang, and always 50 of 50 entries counted
  once. 592 of them threw a `StackOverflowError` at the caller. I did not compare that with the code before.
- **Existing tests:** the JVM tests for the close, rejection, races, cold stack and stopped coroutine, 3 of 3 on two
  cores. The JVM tests for full heap, dropped frames, stack overflow, late warnings and lost sends. Also `jsNodeTest`
  and `jsNodeChildProcessTest`, one run each, green.

By reading:

- **Close against worker:** the close count is taken in the same locked step as the batch, and asked again right before
  each call: plain, batch, send, and the second call after a rejection. A batch is settled in the step that counts it.
- **Deadlocks:** the drop on the calling thread runs no code of the app's under a lock. The new order, the logger's lock
  and then the sink's, was there before in `keepLoss`. A close from inside a sink still skips that sink.
- **Hot path:** a log call runs no new code. The worker takes one more uncontended lock per call into the sink.
- **Draining:** a closed or abandoned sink leaves `Log.draining` at once and is listed as abandoned once. Flush and close
  still wait for the lines Node holds.
- **Warnings:** a rejected warning keeps its count, costs no entry, and does not fail the close.
- **Loading:** a stopped process costs one look, not five. Without a watch the caller ends after five waits of its own.

## Not run

Windows, macOS, Android, Wasm and linuxX64. All probes ran on the JVM only.
