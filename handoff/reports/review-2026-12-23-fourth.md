# Review 4: `logger`, b0e46f78..3fc8b195

No Critical finding. 4 Important, 7 Minor. Probes were temporary and are deleted; the worktree is clean.
Tests run on the unchanged main code: jsNodeTest 460, jsNodeChildProcessTest 19, wasmJsNodeTest 479, all green. jvmTest
(725) came from the build cache. linuxX64 and Android were not run.

Paths below are under `logger/src/commonMain/kotlin/com/fromwau/kern/logger/` unless another is given.

## Important

### I1. Node: a `process.stdout.write` that never calls back makes `awaitClosed` end the program early, or time out
`webMain/.../WebConsole.kt:61` (`askNode`), `NodeLines.kt:48` (`awaitNode`). Proved on Node 26, Kotlin/JS.

- What happens: programs and test tools that capture output replace `process.stdout.write` with a function that ignores
  the callback. kern then never gets its answer, though nothing is held.
  - With nothing else to keep Node alive, the program ends inside `awaitClosed`. The code after it never runs.
    Probe: log one line, `awaitClosed()`, then `exit(3)`. It printed "before awaitClosed", nothing after it, exit code 0.
    An app that sets its exit status after `awaitClosed`, as `shutdown.md` shows, reports success.
  - With something else alive, each call takes its whole timeout. `awaitFlushed(1.seconds)` gave
    `StillQueued(platform=TimedOut(1))`, `awaitClosed(1.seconds)` gave `TimedOut(1)`, though the line was written.
- Before this range both calls returned `Ok` at once. `NodePipeWebTest`, "a wait that Node never answers keeps no
  program running", pins the early end as wanted.
- Fix: do not trust the callback alone. When the stream says `writableLength === 0` after one turn, count the lines as
  answered. Look once before the wait and once more at its limit. Then a hooked stream costs one turn.

### I2. Node: a removed sink stays in `Log.draining` while Node holds its lines
`Logger.kt:1065` (`pruneRetiring`). Proved.

- What happens: a removed `PlatformSink` that is `Closed` stays listed until the pipe is read. Probe, 2 s after the
  removal: `state Closed, draining [InstalledSink(name=platform, state=Closed, queued=0)]`. It left once Node answered.
- An app that waits for `Log.draining` to be empty waits as long as nobody reads the pipe, or for ever in the case of
  I1. The KDoc of `draining` and `sinks.md` say a sink leaves it once closed or abandoned.
- Cause: the list is published only when a sink is pruned, and one with held lines is not.
- Fix: publish `draining` whenever a sink is done. Keep the ones with held lines in `retiring` only.

### I3. The first refused warning costs up to a whole batch of good entries
`InstalledSink.kt:1562` and `:1608`. Proved.

- What happens: a server that refuses the logger's warning about dropped entries (its tag or fields do not fit) also
  loses the app's entries sent in the same call, the first time. Probe: a `SuspendingSink` with one earlier loss, a
  server that refuses only the warning, 20 good entries: 0 of 20 arrived, `dropped` was 21. A plain `LogSink` got all 20.
- It happens once per `InstalledSink`, because the warning only goes alone after the first rejection. It costs up to
  `batch - 1` entries, or 256 of a `BatchSink`.
- `failures.md:75` says "When the sink rejects the warning itself, no entry is lost with it", which is false here.
- Fix: when a call that carried a warning is rejected, send the entries once more without it before counting them lost.
  Or always send the warning in a call of its own.

### I4. JVM: a process that was stopped or frozen makes the first use on a small stack throw
`jvmAndroidMain/.../StackRoom.jvmAndroid.kt:171` (`isStuck`). Proved, 5 of 5 runs.

- What happens: `isStuck` compares wall time since the last look. After SIGSTOP, a frozen container or a long stall, the
  caller can wake before the watch has looked, and gives up although the loading goes on. Probe: a loading of 6.9 s
  that succeeds alone; stopped for 7 s in the middle, `Log` threw `StackOverflowError` at 9.5 s. A later use worked.
- The old code failed here too, but the new one promises to wait as long as the loading goes on. `Logger.endLater`
  already guards against exactly this case by waiting in several steps.
- Rare: it needs a small stack, the first use, and a stop. It is the lowest of the four.
- Fix: count the caller's own waits that passed without a new look, and give up after several, not by elapsed time.

## Minor

- **M1. An abandoned sink is listed several times in `Log.abandoned`.** `Logger.kt:1070`, proved. `stalled += sink` runs at
  every flush, close or configure while Node holds lines of an abandoned sink. Probe: a `SuspendingSink` that writes
  through a `PlatformSink` and hangs; after four flushes `abandoned` held it 5 times. Until then it was in neither list
  correctly: `draining` showed it as Abandoned, `abandoned` was empty. Fix: add it only when it is pruned, with I2.
- **M2. A lost warning counts as a lost entry for a sink that suspends or batches.** `InstalledSink.kt:772`, proved.
  `gapBeingWritten` is set only for a warning written by `writeGapEntry`. A `SuspendingSink` around `PlatformSink` with 2
  losses and 1 entry, both lines failed by Node: `dropped` was 4, it should be 3. Fix: find the warning by the
  identity of its entry in `givenToNode`.
- **M3. A warning rejected at a close is reported in two ways.** `InstalledSink.kt:1999`, proved for `LogSink`. It prints
  "failed: Rejected(...)" and `close` returns `[Rejected, Lost]`. For a `SuspendingSink`, `close` returned `[Lost]` alone.
  `failures.md:193` says a rejected call has no failure line. Fix: use `rejected` there for a warning, in both kinds.
- **M4. The reason of a rejection can stay unsaid on standard error.** `InstalledSink.kt:1805`, proved in the probe of I3:
  after "lost 1 entry it had taken", 20 rejected entries printed no line. Any earlier drop report hides it, a full
  queue too. `health.lastError` has it. Fix: report rejections under a key of their own.
- **M5. The watch gives up more easily than it needs to.** `StackRoom.jvmAndroid.kt:100` and `:166`.
  - If the watch thread cannot start, the call throws `OutOfMemoryError` although the loading thread runs. Shown with a
    class loader that throws once for `StandstillWatch`: `Log` threw after 9 ms, a later use worked. On a large stack the
    error is caught, but the call then no longer waits for the loading.
  - By reading: one failed look on a full heap ends the watch for good, so callers give up 5 s later.
  - Fix: go on without a watch, with the old 5 s limit, and catch inside the loop.
- **M6. A test that proves nothing on Windows.** `webTest/.../NodePipeWebTest.kt:111`, by reading. "awaitFlushed and
  awaitClosed end at their limit when nobody reads the pipe" checks nothing there, which hides the gap the project's
  rule wants visible. Fix: assert what Windows does do: only "begins" is reported and the child had to be ended.
- **M7. `InstalledSink.close` does not say what Node still holds.** By reading. `Logger.close` and `flush` got the sentence,
  the KDoc of `sink.close()` did not, though it has the same limit.

## Worth knowing, not a finding

- **Memory with a pipe nobody reads** grows without end, as before: Node takes every line, so `capacity` bounds nothing.
  Measured at 100,000 lines of 100 characters: 1.5 kB of heap a line through kern, 2.9 kB with plain `console.log`. So the
  new callbacks are not what drives it. kern now knows the count (`heldByNode`) and could bound it; that is a decision.
- **Cost:** the empty write adds about 0.65 microseconds a line to a file and 0.5 to a pipe, in plain Node.

## Checked and found right

**Piece 1, Node**
- Late, absent and closed readers behave as documented (the child process tests, JS and Wasm).
- The wait shares the call's deadline, and a timeout of zero or infinity is handled.
- A wait covers the lines taken before it, so a program that goes on logging cannot prolong it.
- Lines lost after a sink was removed are kept once, and held lines are not also dropped.
- Bun and Deno: both calls return `Ok` at once.
- Refuted: an empty write ending the reader's input on Windows. libuv does pass a write of 0 bytes to `WriteFile`, but
  under Wine the readers got every line, and the ReactOS pipe driver ignores it for byte pipes. Not run on real Windows.

**Piece 2, Rejected: nothing big apart from I3**
- By reading and its tests: each entry is counted once, also with a close that gave up, a removal or a retry before it.
- A rejection starts no backoff under `Drop`, ends no flush early, and cannot loop: each call takes entries off the
  queue, and a rejected warning waits a second.

**Piece 3, StackRoom: nothing big apart from I4**
- A slow loading is waited for (6.9 s in the probe).
- By reading: the watch needs only classes of the JDK once it runs, so it works while the caller holds the class loader's
  lock. The test for a held lock covers it.
- Refuted: many loading threads started by a stack that overflows level by level. 20 to 27 JVM threads in 12 runs, 27 in a
  normal start.

**Tests:** no child can start another (`childOf` is checked in both starters). `SlowLoaderProgram` says so when the
loading was too fast to prove anything. No tight time margin found.
