`ingest` runs on the new version, and tests pass on JVM and linuxX64. No process of mine is left. I deleted nothing after the blocked `rm` in round 1; 130 MB remains in `qa-logger2/service/t`.

## 0. Round 1 findings
| finding | now |
|---|---|
| no bound fields | **fixed**: `fields { }` |
| no level per tag | **fixed**: DEBUG for one tag, none for the other |
| default burst loses about 95% | **still loses 86% (JVM), 69% (native)**; `Wait` loses 0 |
| drops silent on stderr | **fixed**: `drops entries: its queue of 10000 is full` |
| `TaggedLogger` unnamed in docs | **fixed** |
| forged TEXT lines, raw ESC | **fixed**: indented, `\033` |
| copytruncate, `gzip` at once | documented. `gzip` still duplicated 12,095 and 16,372 of 200,000 lines; copytruncate not rerun |
| mutable fields read late | **not fixed**, documented: 1,655 and 1,666 of 2,000 wrong |
| two sinks that log into each other | **not fixed**, documented: 84,205 calls in 300 ms |
| new `FileSink` on same path reorders | **not fixed**, undocumented: 358 and 698 of 40,000 |
| caller's field wins over bound one | now documented as intended |
| bad path costs 5 s at close | unchanged, documented |
| call cost | **worse on native**, see below |

**Burst, 200,000 lines, 16 threads** (load average about 10; round 1's load unknown)

| setting | avg call JVM / native | slowest | lost |
|---|---|---|---|
| default | 22 / 87 µs | 9 / 27 ms | 172,018 / 138,931 |
| `Wait(1s)` | 47 / 222 µs | 17 / 25 ms | 0 |
| capacity 250,000 | 21 / 85 µs | 38 / 100 ms | 0 |

## 1. Built
```kotlin
fun TaggedLogger.forJob(job: String, worker: Int): TaggedLogger {
    val bound = mapOf("job" to job, "worker" to worker)
    return fields { bound }
}
FileSink(path, format = LogFormat.JSON, drop = DropPolicy.Wait(1.seconds), rolling = rolling)
change { it.copy(tags = it.tags + (tag to LogLevel.DEBUG)) } // later: it.tags - tag
```
Gone: the `JobLog` wrapper with its copied level functions, the second filtering sink, the health watcher, the guessed capacity.

## 2. Friction
1. **Native calls got slow under contention.** Round 1 averaged 8.4 µs at 16 threads. Now, with fields passed in the call as then: 53 to 56 µs, and 70 to 76 µs through `fields { }`. One thread costs 0.8 to 0.9 µs, a filtered call under 0.5 µs, so the queueing path is the suspect. Warm JVM at 16 threads: 3 to 9 µs.
2. **`fields { }` is heavy for constants.** Uncontended, native goes from about 0.9 to 2.7 µs. A block brings a lock, a 100 ms rule and a page of hazards. My values never change.
3. **`SinkConfig(LogLevel.OFF, mapOf(...))`** fails: `actual type is 'Map<String, LogLevel>', but 'Timestamp' was expected`. The docs always name `tags`, but never say you must.

## 3. What felt good
- **Chaos run**, four times (both platforms, default and `Wait(100ms)`): rolling on a full 6 MB disk grown later, a hung sink, bad `fields` blocks, about 3,000 `configure` calls, then SIGTERM. No torn, duplicated or reordered line, every loss counted, exit 0, close in 5.0 s.
- 200,000 of 200,000 lines through `mv` rotation. SIGTERM and SIGINT without a hung sink: close in about 1 ms, nothing lost.
- `Wait` with a hung sink: one call waited 300 ms, all later ones 0 ms.
- Two loggers rolling one file: 24,000 of 24,000.
- A throwing or self-logging block never lost an entry.

## 4. Unsafe or surprising
- **A hung block delays others.** `fields { runBlocking { delay(3.seconds) } }` cost its own call 3.0 s and the next three 100 ms each. The entries stay but lose their job id. Documented.
- **Mutable collections:** `log.i("size" to list.size, "list" to list)` still writes wrong data, mostly silently.
- **A misspelt tag** (`"nte"` for `"net"`) is accepted, and the operator sees nothing.
- **`rolling` with two writers** overshoots: `Rolling(100_000, 60)` left one file of 1,675,048 bytes. Documented, but not how far.
- **`Wait` stalls all threads once on a full disk:** slowest call 1.00 s with `Wait(1s)`. As documented.

## 5. Doc fixes
- `sinks.md`: "A new `FileSink` on the same path writes beside the old one while that drains, so lines can be out of order. Keep the same object to keep the order."
- Failures: "At the default capacity, a burst of 200,000 lines loses most of them. A service that must not lose lines sets `Wait`." Show it on a `FileSink`; the example is an audit sink.
- `fields.md`: "For values that do not change, build the map outside the block."
- Rolling: "With several processes, a file can pass `maxBytes` many times over under load."
- README, tags: "Pass `tags` by name. A tag no logger uses is not reported."

## 6. Scores
**Tier A** (was B).

| | round 1 | now |
|---|---|---|
| discoverability | 7 | 8 |
| docs | 8 | 8 |
| naming | 8 | 8 |
| safety | 7 | 9 |
| overall | 7 | 8 |

Docs stay at 8: complete and honest, but the rare hazards (full stack, hung blocks) bury the advice a service needs.

## 7. Why not S
1. **Must for S: native contention.** No API change; get 16 threads back to about 8 µs.
2. **Must for S: constant fields without a block**
```kotlin
val bound = mapOf("job" to id); log.fields { bound }  // today
log.with("job" to id)                                 // wanted: no lock, no 100 ms rule
```
3. **Nice-to-have: collections copied at the call**
```kotlin
log.i("list" to list.toList()) { "x" }  // today
log.i("list" to list) { "x" }           // wanted: safe
```
4. **Nice-to-have: a lossless preset**
```kotlin
FileSink(path, drop = DropPolicy.Wait(1.seconds))  // today, once you know
FileSink.forService(path)                          // wanted
```
5. **Nice-to-have:** order kept when a sink is replaced on the same path.

**Would I pick it?** For a service that ships native: yes. On the JVM I would now pick it for new code too, unless I needed time based rolling or a config file. That comparison is from knowledge; I ran no other library.
