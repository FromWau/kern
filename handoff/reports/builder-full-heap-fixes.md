**Stopped as asked. The permanent hang is fixed on `logger-rolling`, but the full gate has not run on any of these commits.**

- Head is **c9667a09**. The worktree is clean, so there was nothing for a "wip:" commit. Nothing is pushed.
- It has everything from `logger-all`.
- My last probe batch is stopped, nothing of mine runs, and my scratch folder is deleted.
- `dev` still has the hang until this branch, or at least df36cb85, goes in.

## Commits on top of fe757b06
| Commit | What it does |
|---|---|
| df36cb85 | Point 1: `QueueLock` is a monitor on JVM and Android |
| 69599f30 | A lost wake-up of the worker is asked for again |
| 02f4c41f | `FileSink` had the same permanent hang; both its locks are now monitors |
| c48c7e9d | A removed sink's list ends after `retireTimeout`, even if a call never left it |
| 275f9752 | A pool thread logs to a sink again after a dropped frame in that sink's write |
| f1cc78ad | Point 5: a sink abandoned between write and settle no longer counts the written batch as lost |
| 8bc553f8 | Point 4: a call whose wait fails is taken out of line |
| 00f80b98 | Corrects 275f9752 (thread-local read moved inside the `try`), and adds a paragraph to `docs/failures.md` |
| 90b20676 | Corrects 8bc553f8, which could count a line twice or lose it uncounted |
| c9667a09 | Point 4: when a wait is over, those ahead in line go first |

Each fix had a test that failed first on JDK 25 and 17, except 00f80b98, which I found by reading and has no red test. The dropped-frame tests often end no frame on JDK 17, so the list fix is proven mainly on JDK 25.

## What passed, and on which commit
- **c9667a09:** `EntryQueue*`, `DropPolicy*`, `LateOffer*` and `QueueThreaded*` classes, 106 tests over both JDKs.
- **Code of 90b20676:** `LoggerLoadingJvm` and `DropPolicyThreaded`, 62 tests.
- **Code of 00f80b98:** `DroppedFrameJvm`, 4 tests.
- **`FileSink` tests:** run around 02f4c41f only.

**Probe** (your input: `Wait(20 ms)`, capacity 200, `-Xmx128m`, JDK 25; a run without a result counts as a hang, with a `jstack`):

| Commit | Policy | Runs | Hangs | Runs with an order error | Runs counting 1 or 2 too many |
|---|---|---|---|---|---|
| 90b20676 | `Wait` | 200 | 0 | 29 | 50 |
| 90b20676 | `LeastSevere` | 200 | 0 | 0 | 69 |
| c9667a09 | `Wait` | 200 | 0 | 6 | 39 |
| c9667a09 | `LeastSevere` | 37 of 200, stopped | 0 | 0 | 13 |

With `-XX:-EliminateAllocations`, 80 of 80 runs on 90b20676 were exact. So what is left comes from dropped frames.

## Not run
- The full gate: all jvm, linuxX64, js and wasmJs tests, plus `checkTestNames`.
- Windows, macOS and Android compiles.
- The native stress and the 300 full-heap programs.
- The last 163 `LeastSevere` runs on c9667a09.
- No review of these commits.

Start with the gate: these commits change common code, and I have not even compiled it for native, js or wasm.

## Still open
**Point 3, found by reading, none reproduced.** Fine as they are: `Lock`, `placeLock`, the console's stream locks (all monitors). A skipped `finally` could still leave these stuck:
- **Worker (`launchOn`, `Piece.run`):** it would count as running for good. Proposal: a completion handler on its job that replaces it.
- **`Waiter.serve`:** `run` would stay set, so `awaitFlushed` or `awaitClosed` could wait past its limit. Proposal: replace a run whose park time is long past. This one matters most for "closing never hangs", though the code runs rarely and is unlikely to be compiled by C2.
- **`fields { }` marks:** that block would be skipped for good. The dropped-frame program found it fine.
- **`isSignalling`:** a flush would hear of drops late, within its timeout.
- **`Published.asked`:** collectors would see no more changes.
- **`mend`:** it clears its mark first, so a repair could be left undone. Proposal: a second mark for "repair unfinished".

**Point 4, not fully cured.** The subject of c9667a09 says "never", which is too strong. My guess for the last 6 of 200 is the stuck-worker case, where new calls skip the line on purpose; I have not proven it. Ending all waits there would drop more lines, so I left it. The count of 1 too many also stays: the call is counted as failed though its line is queued.

**Point 5** is done.

## Also good to know
- **Cost of the monitor:** one thread 181 to 398 ns per call, 4 threads 36 % slower, 16 threads 25 % faster, 64 threads 47 % faster. A short spin before the monitor was equal or slower, so I left it out. The later commits are not benchmarked.
- **Ruling:** `FileSink.givenUp` now always queues what to forget until the next write or close. If that is wrong, it costs some memory until then.
- The two interrupt tests of the old `QueueLock` are gone with its code.
- **Correction:** I said an `OutOfMemoryError` can reach the app from inside a log call. The probe never saw that in 637 runs. `docs/failures.md` says it can happen, so please check that sentence.
