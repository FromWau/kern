# Third review: logger, 9fdb8f62..e49a3db1

Reviewed at e49a3db1. `dev` moved on to d6a41e2c meanwhile (a test only), which I did not review.

**Verdict: nothing big found.** No Critical and no Important finding, no problem in the public surface. One real bug is
left, in `Waiter`. It needs a full heap and an unusual caller, so I rank it Minor. On a healthy heap I found no bug, only
a sentence in the docs that promises slightly too much.

Probes and logs are in `rv3/` beside this file. All are removed from the worktree, and no process of mine is left.

## Critical

None.

## Important

None.

## Minor

### 1. A wait whose caller is resumed in place can still be lost for good. REPRODUCED, full heap only
`Waiter.kt:213-223` (`end`) and `:183-185` (`serveOnce`).

- For a caller that runs in place, `end` hands `resume(wait)` to another thread. `serveOnce` then removes the wait at
  once, whether or not it was ended. If a full heap ends that other thread first, no run knows the wait any more, and
  no later wait finds it. This is the one spot where the class breaks its own rule that no wait relies on a single thread.
- Trap (`Rv3Trap u e`, JDK 25, `-Xmx96m`, the frame that ends the wait is dropped), three batches of 12 runs:

  | | frame dropped | caller hangs | its `over` completed |
  |---|---|---|---|
  | this range | 30 of 36 | 30 | never |

- Without the JVM trap, a fuzz that loses threads at random (`ZzWaiterTest`) left only `Unconfined` callers stuck, on JVM
  and linuxX64. Callers with a dispatcher of their own were never stuck.
- **`full-memory.md:24-27` is partly wrong.** It blames the coroutine library alone and says the logger cannot mend it.
  Here `over` was never completed, so the waiter lost the wait. The library's part is real too: with the trial fix below,
  5 of 12 runs still hung with `over` completed. The advice there, to end with `flush` or `close`, stays right.
- **How likely:** very rare. It needs a full heap, a thread ended in this very step, and a caller on
  `Dispatchers.Unconfined` or on `Main.immediate` while on the main thread. By reading, it also needs the library's delay
  thread dead, since otherwise the drain ends by itself and ends the wait. The second review ranked its waiter finding
  Important under the same conditions, but that one hit every caller.
- The old code had the same step, so this is a leftover and not a regression.
- **Fix, tried here** (`rv3/trial-fix.patch`): remove a due wait only once `over.isCompleted`, and look again after
  `FAILED_PAUSE` while one is not. No run then left `over` open (0 of 12), and the Waiter tests and both fuzz tests pass
  on the JVM. Handing the resume over twice on one dispatcher, as `add` does, is not enough: 7 of 12 still hung.
  That also makes the second dispatch in `add` doubtful as a safeguard on a real full heap.
- Test: a dispatcher that forgets the first hand-over of an `Unconfined` caller.

### 2. With dropped entries and a full batch, `flush` and `close` on JS and Wasm start only the warning. REPRODUCED, healthy heap
`InstalledSink.kt`, `attemptToSend`. The docs that promise more: `your-own-sink.md` ("They start it on your thread"),
`shutdown.md` ("Both calls start its send before they return"), KDoc of `flush`, `close` and `SuspendingSink`.

- Capacity 4, batch 4, 6 entries, a send that suspends: at `close` the only call holds `dropped 2 entries this sink did
  not take`. None of the four queued entries is handed over. Same on JS and Wasm.
- The authors name this in their report, but the docs do not. A queue that overflowed holds a full batch by default, so
  a page that closes after a long burst sends the warning and no entry.
- **How likely:** seldom. It needs more than `capacity` (10,000) entries waiting and a page that ends right then.
- Fix: one sentence in `your-own-sink.md`. Or send the batch first when a flush or close waits.

### 3. Two small ones, by reading only
- `InstalledSink.kt`, `closeHere` with `endBrokenClose`: on JS and Wasm, if making the answer fails both in
  `closeIfRequested` and again in `recover`, `runningClose` stays set and no worker clears it. Every later close of that
  sink then says `TimedOut`. It needs the stack to run out twice after `hasRoomToWrite` found room, so in practice
  hardly possible. New with a29a93d1. Fix: clear `runningClose` in `closeHere` when `recover` throws.
- `Logger.kt`, `logOrCount`: a call made from inside a sink's own write that fails is also counted as lost for that sink,
  which would never have been given the entry. Full heap or stack only, and older than this range.

## Checked and found sound

**Waiter.** Take-over, hand-over, `lastServed`, a wake lost between two runs, cancel, a refused dispatcher: no gap but
finding 1. Fuzz on JVM and linuxX64, 12 rounds of 400 waits each with failing ends and wake-ups: none ended early, the
latest 107 ms late. With threads lost at random, every caller that dispatches ended once a later wait came. `R2Dead` at 0
and 500 ms returns. JS and Wasm never use the thread.

**Sends started by flush and close.** Random fuzz on real Node, 445 rounds on JS and 469 on Wasm: one to three sinks,
Drop and Retry with and without backoff, sends that end at once, suspend, fail, log, flush and close from inside.
- Never two sends of one sink at once, never an entry twice or out of order.
- Every entry was sent or counted, no queue was left, `currentWriter` was always reset, and nothing looped.
- A last log and flush was sent in place each time, except inside a `Drop` backoff, where it was reported as `Lost`.
- By hand: a flush from an ordinary sink's write, a send that removes, closes and adds its own sink, an `Unconfined` caller.
- On JVM and native `next` is never set, so nothing changes there but one field write per worker start.

**Counts of failed calls.** The list and levels used are right for each point of failure, also for a config changed in the
message block and for held lines. `R2Over`: the sink that never takes the entry lost 0 in 3 of 3. `R2Stale`: `Lost(b=1)`
in 3 of 3. No loss is silent any more.

**`refusalOf`.** Plain sinks, `by` wrappers, wrappers of wrappers and `RecordingSink` in and around them compile without an
opt-in and behave as documented on JVM, linuxX64, JS and Wasm. The wrapped `SuspendingSink` is refused in each shape.
Nothing of `CheckedSink` is left.

**Small commits and docs.** The watch of a retired list, the broken close on threaded targets, the Sentry version and
targets, the five seconds, `to` inside a list, the `DropPolicy.Wait` link: each matches the code.

**Seams.** `endBrokenClose`, the refusal in `configure` and its docs fit together. Finding 3 is the only place where the
two pieces of work meet badly.

**Test runs.** All jvmTest of `logger`, and the Waiter and FailedLogCall classes on linuxX64: only my own probe failed, by
finding 1. The full gate on dev (`gate4.log`) ended with `exit 0`.

## Not checked

- A real browser, and whether a request started in `pagehide` survives it.
- mingw, Apple and Android were not run. For Android only `logger-test` was compiled.
- The trap with a caller that has a dispatcher: the JVM never dropped the frame there (28 runs), so for those callers the
  evidence is the fuzz and reading. The same goes for the trap in the waiter's call of its dispatcher.
- The speed figures and thread counts in the authors' reports.
