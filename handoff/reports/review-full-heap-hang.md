**Verdict**
- **`4939a712..fe757b06` may go in.** I found no regression in the four commits.
- **The logger is not finished.** The runs without a result line are a real, permanent hang (Critical). The code at fault, `QueueLock.jvmAndroid.kt`, is older than this range and already in `dev` (301bd790). I would fix it before calling the full heap done.

## Critical: the queue lock stays taken for ever on a full heap (JVM)

**What happened:** my full-heap program at `fe757b06` with `Wait(20 ms)`, capacity 200, `-Xmx128m`, JDK 25: 2 of 100 runs never ended (30 s limit each).
- **State of the threads:** I took two `jstack` dumps 2 s apart. All four logging threads wait in `QueueLock.waitForIt` (`QueueLock.jvmAndroid.kt:31`), called from `EntryQueue.offer` or `awaitRoom`. The sink's worker waits for the same lock in `EntryQueue.take`.
- **No thread's stack is inside the lock.** It was taken and never given back.
- **`main` is alive:** it waits in `join` for those threads. It did not die of an `OutOfMemoryError`.

**Cause:** HotSpot can skip `finally`. The C2 compiler leaves out the allocation of objects that don't escape. If it has to create such an object after all while it deoptimises, and the heap is full, it throws `OutOfMemoryError: Java heap space: failed reallocation of scalar replaced objects`. It then drops the whole compiled frame without running that frame's `finally` or `catch`. Java monitors are still released.

**Evidence:**

| Test | Result |
|---|---|
| Small Java program: CAS lock with `finally`, JDK 25 | lock still held in 3 of 3 runs |
| Same on JDK 11, 17 and 21 | still held, 1 of 1 run each |
| Same with a monitor (`synchronized`) | always free afterwards |
| Same with `-XX:-EliminateAllocations`, `-XX:-DoEscapeAnalysis` or `-XX:TieredStopAtLevel=1` | lock given back, 3 of 3 each |
| Logger, unchanged code | 2 of 100 runs hang |
| Logger with `-XX:-EliminateAllocations` | 0 of 100 |
| Logger, `QueueLock` as a monitor (in my clone, with counters added) | 0 of 100 |

- At 2%, 0 of 100 alone would be weak evidence. The Java program is the strong part.
- I did not catch the exception in a hanging run itself. I did see its exact text once inside the logger, in another run.

**Fix:** make the JVM `QueueLock` a monitor, `synchronized(this, block)`. Its KDoc says it was chosen for speed with many threads, so measure that. I did not. Android (ART) is not tested.

The Java program is kept at `/tmp/claude-1000/s/723638907577/scratchpad/Leak.java`. Run it with `java -Xmx64m Leak.java`-style settings after `javac`.

**Same weakness elsewhere (only read):** `Logger.leave` relies on `finally` too. If it is skipped, `senders` never reaches zero and `isCountOff` is not set, so a removed sink's list may never end. I saw no hang from that.

## Minor: lines out of order under `Wait` (b4f10f91 does not cure it)
18 of 100 runs wrote an older line after a newer one of the same thread, for example line 140 after line 2659. My earlier explanation was incomplete.
- **Cause:** the call is in the queue's waiting line, but its wait never happens for want of memory. Either `WaitsForRoom.await` throws and `Logger.buildAndSend` swallows it, or `WaitsForRoom()`/`add` throws in `InstalledSink.offer`.
- **Effect:** the entry stays in line without its call. The thread's next calls get past it, because of `isStuck` or at their own limit.
- **Evidence:** with counters added, all 14 out-of-order runs of 45 showed a later call getting past an earlier one. The entry itself is not lost.
- **Not fully traced:** in some of these runs neither throw was counted. A skipped `catch`, as above, would fit.
- **Possible fix:** where the wait fails, take the caller out of line and count it, or make what the wait needs before getting in line.

## One line too many counted as lost
9 of 100 runs, never one too few. I did not find the whole cause.
- **One proven case:** a line that was already queued was then also counted as failed, with the "scalar replaced objects" text above.
- **Not the main cause:** with `-XX:-EliminateAllocations` it still happened in 3 of 100 runs.
- **Ruled out as the main cause:** the logger's own dropped lines (2 of 44 runs), and written batches counted as lost (0 in 30 runs, 2 of which were one too many).
- The rate depends strongly on timing. My counters alone moved it between 7% and 90%.

## The four commits
- **ee409834, fe757b06:** I made the logger fail at 14 steps, with single and batch sinks and, for single sinks, also with refused writes. 672 rounds, a fault fired in 280. Nothing was written twice, and `health.dropped` always equalled `lostInAll`.
  - **One unexplained round:** `OFFERING`, refusing sink: written 11, lost 48, sent 60, so one too few. It did not come back in 500 repeats, nor in 9000 under CPU load. I can't say whether it was a late write or a real loss.
  - **Cancelled or replaced worker between write and settle:** `recover` handles it correctly. Only read: `abandonIfRunning` calls `loseAll(unsettledBatch)` without looking at `isWritten`, so a sink abandoned in exactly that gap could count a written batch as lost.
- **b4f10f91:** giving up at the limit ran on the full heap. I only read the interrupted caller and the ended queue, and found nothing.
- **c17b2825:** my JS case now gives `failingSince=null` and `lastError=refused` after the restart, as it should.
- `FailingCountTest`, `FailingTurnTest`, and the `EntryQueue`, `DropPolicy` and `StackOverflow` tests pass on the JVM. I did not run the full suite, native or Windows.

My clone and logs are removed, and no process of mine is left.
