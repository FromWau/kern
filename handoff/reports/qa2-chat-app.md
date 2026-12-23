My chat tests, about 17 break probes, a few Node-only probes and one JVM Sentry test pass on JVM, linuxX64, Node JS and Node wasmJs. Not tested: a real browser, Android, iOS, real HTTP, a full stack on Wasm.

## 0. Round 1 findings
| finding | now |
|---|---|
| Quick start lost on JS | **Fixed**, both lines print on JS and Wasm |
| No suspending sink, accounting blind | **Fixed**, `awaitClosed` now says `collector=[Lost(count=81)]` |
| Flood drops the error | **Fixed**, it survived 50,000 infos on all targets |
| Masking breaks Sentry grouping | **Fixed for typed errors** (`[Login, LoginError.Locked]`), if you keep the error's class. **Not for exceptions**: they still need a stand-in class |
| `logError` level and fields | **Fixed** |
| `TaggedLogger` unnamed, no `render` | **Fixed** |
| `it.sink is SentrySink` false when masked | **Fixed** |
| `awaitFlushed` in a cancelled scope | Still throws, `NonCancellable` now documented |
| `pagehide` cannot reach the queue | **Half fixed**: plain sinks yes, `SuspendingSink` no (see 2.1) |
| iOS | **Not fixed**, the logger page still omits it |
| Mutable fields, hold not ended by `configure` | Unchanged, documented |
| Logged `CancellationException` | Not retested |

## 1. What I built
```kotlin
SuspendingSink("collector", onFailure = Retry(10.seconds), capacity = 500, batch = 50, timeout = 15.seconds)
    { entries, _ -> api.post(entries).mapError { SinkError.Dropped(it) } }
ConfiguredSink(sink, SinkConfig(level = ERROR), ::redact)
api(phone).logError(log, "phone" to personal(phone), level = { it.logLevel }) { "login failed" }
```
Gone: my queue, eviction, retry loop, `awaitSent`, `RedactingSink` and the three-branch `when`. The collector shrank from 76 to 12 lines, shared code from 231 to 144.

**Closing at each moment** (3 entries, 500 ms timeout):

| collector | JVM, native, `awaitClosed` on JS | `close()` on JS and Wasm |
|---|---|---|
| fine | `Ok` | `TimedOut(3)`, yet all arrive |
| hangs, or fails under Retry | `TimedOut(3)`, next close `Lost(3)` | same, returns at once |
| fails or throws under Drop | `Lost(3)` | `TimedOut(3)` if nothing was sent yet, then `Lost(3)` |

No loss went unreported in these cases.

## 2. Friction, most important first
1. **`flush()` on JS does not start the send before it returns.** The docs say both calls "send at once". Measured on Node: `at flush return=0 in next microtask=1`. A `pagehide` handler that relies on `sendBeacon` or a keepalive fetch inside the lambda is unsafe. I could not test a browser.
2. **Entries go out after consent is withdrawn.** Offline, I revoked, then the network returned: `sent after revoke=[m0, m1, m2]`. That was even after I first swapped in a function returning null, because it skips entries already tried. A removed Retry sink keeps trying for 5 s. Draining is documented, but there is no way to discard.
3. **One refused batch blocks the sink forever.** Under `Retry`, a batch the server always rejects gave `calls=21 server=[] queued=4 dropped=0` in about a second. Good entries behind it never leave. A write cannot say "do not retry this". Returning `Ok` hides the loss.
4. **Duplicates cannot be recognised.** A late answer gave `server=[m0, m0, m1]`. Documented, but entries carry no id to dedupe on.
5. **Retry backoff is fixed**, so every offline phone polls at the same rate.

## 3. What felt good
- The masking function: three lines, per sink, local console untouched. When it throws, nothing goes to that sink.
- `LeastSevere` as default, and `awaitFlushed` returns at once when offline (`GaveUp`).
- Revoking mid-batch online delivered all 25 entries and none logged afterwards.
- On a full JS stack, logging recovered in 15 of 15 rounds. Losses were counted, sometimes one short. One earlier run showed 9 more writes than calls. I could not reproduce or explain it.

## 4. Traps
- **A throwing mask can leak through another remote sink.** `error("cannot mask ${e.message}")` in sink A reached sink B as `kern.logger: ... cannot mask secret text`. B's rule for the `chat` tag did not apply, since the tag is now `kern.logger`. The docs warn about the text, but a parser's exception is not yours to word.
- **`class W(i: LogSink) : LogSink by i` around a `SuspendingSink`** passes `configure`, then every write fails: `sink "s" sends only from a logger`. Documented, but `configure` should refuse it.
- **`health.lastError` stays null** while a throwing mask drops entries.
- **`timeout` is not a hard limit.** A send in `NonCancellable` returned `Ok` after 300 ms with a 200 ms timeout and counted as success. The docs say it fails.

## 5. Doc fixes
- "On JS the send starts after `flush()` returns, so do not rely on it in `pagehide`."
- "After a revoke, a Retry sink may still send for five seconds. To stop it, check consent inside your lambda."
- "Under Retry, return `Ok` for a batch the server will never accept, or it blocks the queue."
- Masking: show an exception and a typed error that keeps its class for Sentry.
- `failures.md` is too long. The full-memory section buries what an app developer needs.
- The docs say "function", the runtime says "transform". Pick one.

## 6. Tier: A (was B)
| | round 1 | now |
|---|---|---|
| discoverability | 6 | 8 |
| docs | 7 | 8 |
| naming | 8 | 8 |
| safety | 6 | 8 |
| overall | 6.5 | 8 |

## 7. Why not S
1. **Discard on removal (must for S)**
```kotlin
// today: a consent flag inside the send lambda
installed.discard()   // drops the queue, cancels the send, counts it
```
2. **Permanent failure (must for S)**
```kotlin
// today: Ok(Unit), a hidden loss
Err(SinkError.Rejected(reason))   // dropped and counted, even under Retry
```
3. **Start the send inside `flush()` on JS (must for S)**, up to its first suspension.
4. **State iOS support on the logger page (must for S)** for a mobile app.
5. **Growing backoff (nice-to-have)**: `Retry(1.seconds, max = 60.seconds)`.
6. **Entry or batch id (nice-to-have)**.
7. **`configure` refuses a wrapped `SuspendingSink` (nice-to-have)**.
