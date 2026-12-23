**Round 2: tier A, up from C. My 236 lines of infrastructure are now one 59 line file.** The main blocker left: lines from SLF4J libraries lose their thread name.

Workspace: `/tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/migration`. All 7 tests pass, including the interrupt test that was red. My processes have ended and run output is deleted.

## 0. Round 1 findings

| Finding | Now | Evidence |
|---|---|---|
| No SLF4J bridge | fixed | HikariCP, HttpClient and unchanged `LegacyOrders` run through it |
| No levels per name, no `isEnabled` | fixed | `tags`, `takes`; runtime change tested |
| No context | fixed by `fields { }` | 50 coroutines kept their ids |
| Closed layout | fixed | `LogFormat { }` |
| No blocking queue | fixed | `Wait`: 0 of 800,000 missing |
| No level-as-value on `TaggedLogger` | not retested | docs still use `Logger.log` |
| Interrupted close | fixed | flush `FullyWritten`, close `Ok`, interrupt kept |
| Quiet overflow | fixed | stderr: `drops entries: its queue of 10000 is full` |
| Intake after close | unchanged, now documented | 156 file lines missing in the naive hook |
| `close` on caller's thread | fixed per docs | interrupted close no longer reaches the sink |
| Forged TEXT lines | fixed | continuation lines indented, `\033` escaped |
| `fields` map not copied | documented as fixed | not rerun |
| Native access warning | documented | flag works |

## 1. Features

| Feature | Status |
|---|---|
| Patterns | there, as code |
| Thread name | own lines: a field. **SLF4J lines: missing** |
| MDC, coroutines | there, one line plus `MDCContext` |
| Markers | a field; child markers are lost (`marker=P`) |
| Separate audit log | there, by `tags` |
| Runtime levels | there, in code; `scan="true"` not ported |
| Rolling by size, with cap | there; 14 days and gzip are left to logrotate |
| Async without loss | there, `Wait` |
| Shutdown | own hook, one line |
| SLF4J libraries | there |

**What is left:** two patterns, `%logger{36}` shortening, sink setup and the MDC block. That is configuration, not infrastructure.

**Side by side:** 5,685 console, 5,685 file and 4,248 audit records match the old service. Ignored: timestamps, connection ids, `Date` headers, stack frames, trace indentation, doubled backslashes, and the missing thread on 150 library lines per output.

## 2. Friction
1. **Thread name on bridged lines.** Old: `[main] INFO com.zaxxer...`. New: `[] INFO com.zaxxer...`. A `LogFormat` runs on the worker, so it cannot recover it. I found no supported fix.
2. **`fields { }` needs care in SLF4J code.** My own lines and bridged lines get the MDC by two mechanisms.
3. **Backslashes double** when you follow the `escapeControls()` advice: `[\r][\n]` became `[\\r][\\n]`. Existing greps may break.
4. The bridge logs only to the global `Log`, so it is harder to isolate in tests.

The port compiled first time. Failed attempts were mine: a script parenthesis, a null overload in a marker test, and a heap test whose own lambda ran out of memory.

## 3. What felt good
- "Coming from Logback" answered nearly every question, including what is absent.
- Audit routing with `OFF` and `tags` is clearer than `additivity`.
- `LeastSevere`: a flood lost 127,791 lines but kept 200 of 200 errors.
- Rolling: 16 threads, 109 files, 200,000 of 200,000 lines, none over the limit. Two loggers rolling one file: 400,000 of 400,000.
- A hung sink: `close(2.seconds)` returned in 2.00 s.
- 16 threads starting SLF4J and `Log` together lost nothing.

## 4. Traps
1. **`fields { }` runs one thread at a time and can drop the context.** With `Thread.sleep(10)` in the block and 32 threads, 110 of 160 entries had no `requestId`. A plain MDC block lost none in 1,280,000 entries from 64 threads. Documented, but surprising for an audit id.
2. **`Wait` does not wait on an interrupted thread:** 189 of 200 lines lost. Documented; bad for audit.
3. **Two loggers on one rolling file overshoot:** 6.08 MB with `maxBytes = 1_000_000`. Documented as possible.
4. **"Never throws" has an edge.** On a full heap, `log.i { msg }` threw 50 of 50 times and nothing was counted, because the lambda itself needs memory. With a prebuilt lambda, 0 threw and all 50 were counted. The README says only that such a call "returns too".

## 5. Measurements
Hand-written harness, not JMH: JDK 25, 1 GB heap, tmpfs, two runs averaged. **Load was 8 to 15 on 24 threads; ignore gaps under 40%.**

| ns per call | off 1 / 16 | on 1 / 16 | flood 1 / 16 | missing |
|---|---|---|---|---|
| Logback sync | 0.9 / 1.8 | 680 / 31,000 | 730 / 25,000 | 0 |
| Logback async, 256, keep all | 1.0 / 1.9 | 750 / 12,700 | 800 / 14,400 | 0 |
| Logback async, 10k, keep all | 1.0 / 2.0 | 230 / 5,300 | 860 / 11,300 | 0 |
| kern default | 0.9 / 1.6 | 154 / 1,830 | 224 / 3,300 | 82 to 83% |
| kern `Wait` | 1.0 / 1.6 | 164 / 1,890 | 1,080 / 17,400 | 0 |
| My port (`Wait`, MDC, thread) | 1.0 / 1.7 | 1,650 / 4,600 | 1,500 / 12,000 | 0 |
| SLF4J bridge, `Wait` | 2.3 / 3.1 | 1,460 / 3,450 | 970 / 8,700 | 0 |

Lossless throughput: Logback async 1.0 to 1.6M lines/s, kern `Wait` 0.8 to 1.0M, port 0.6 to 1.65M, bridge 1.0 to 1.9M.

The port's `on 1` looks slow. Passing the same map by hand took about 890 ns (one run), against 1,300 to 2,300 with `fields { }`. I did not find the cause.

**Kills, file lines missing:**

| | old | new |
|---|---|---|
| SIGTERM flat out | 134,900 (discards, no hook) | 156 (producer still running) |
| SIGTERM, producers stopped | 0 and 0 (keep-all config) | 0 and 0 |
| SIGKILL flat out | 283,130 | 964 |
| SIGKILL, about 14,000 lines/s | 0 | 0 |

The new console lost 4,722 lines on flat-out SIGTERM and 9,954 on SIGKILL. The new service also logged fewer lines in the same time (0.81 to 0.91M against 1.1 to 1.9M).

## 6. Doc fixes
- `logger-slf4j`: "Entries do not carry the name of the thread that logged."
- README: "On a full heap, building the message lambda can itself throw, before the logger is called."
- `escapeControls()` example: "Backslashes are doubled, so searches for `\` change."
- `logger-slf4j`: "Of nested markers only the outer name is kept."
- Fields: put "one thread at a time, 100 ms" in the README, not only the subpage.
- `failures.md`: move "What can break for good" to its own page. It frightens a first reader.

## 7. Scores (round 1 in brackets)
**Tier A (C).** Discoverability 9 (7), docs 8 (7), naming 8 (8), safety 9 (6), overall 8 (5).

## 8. Why not S
1. **Thread name, must for S.** Today: `[]` on every library line. Wanted: `entry.thread`, or a `thread` field from `logger-slf4j`.
2. **`fields { }` without a lock, must for S.** Today: a slow block costs others their request id. Wanted: concurrent blocks, or `fields(concurrent = true) { ... }`.
3. **A blocking policy that holds when interrupted, nice-to-have.** Wanted: `DropPolicy.Wait(max, evenInterrupted = true)`.
4. **Level reload from a file, nice-to-have.** Today: write your own watcher.
5. **Nested marker names, nice-to-have.**

**Would I move the service now?** Yes, once bridged lines carry the thread name, with logrotate handling the 14 days and gzip. If your team never searches library lines by thread, move today.
