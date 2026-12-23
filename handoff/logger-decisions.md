# Open decisions of kern's logger (2026-12-23)

Nine questions, in order of how much they matter to an app. Send one at a time and wait for the letter.
After them: what is settled already, what to do without asking, and how it was measured.

Probes ran on 2aba27ee (Node 26.15.1, JDK 25, linuxX64 release). The docs were compared with `dev` at 555f9149, where
the fixed form of `fields` and the docs of the QA round are in. "Seen here" means run through kern on this machine.
In an "after" example, names such as `Rejected`, `discard` and `onReport` are proposals: they do not exist yet.

---

## Questions

**W2: on Node.js, `awaitClosed` says every line is written while Node still holds most of them**

On Linux and macOS, Node hands `console.log` text to a pipe later, in the background. kern counts a line as written as
soon as Node has it. So a program that ends with `process.exit()` loses lines, and nothing says so.

Before: 3,000 lines of 100 characters, and a reader that starts to read after one second.
```kotlin
repeat(3_000) { log.e { line } }
Log.awaitClosed(3.seconds)     // Ok(Unit): "everything written"
processExit(0)                 // the reader gets 448 of the 3,000 lines
```

Change: what `awaitFlushed` and `awaitClosed` wait for on Node.
- **Why:** on every other platform `Ok` means the lines have left the program. Here it does not.
- **Evidence:** seen here, on JS and Wasm alike: 448 of 3,000 lines arrived, after `awaitClosed` as after `close`. With
  a wait for Node's own "written" callback before the exit, all 3,000 did, 0.9 s later. With no reader at all, that
  wait ended at its limit of 3 s and the program ended.
- **Precedent:** `kern:terminal` has this wait already, `Terminal.afterWrites` and `awaitWriteResult`.
- **This corrects the item in `todo.md`:** kern's own console sink does not freeze on a pipe nobody reads. On Node it
  uses `console.log`, not `terminal`; timers went on and `close(300 ms)` returned `Ok` after 91 ms.

After (option A):
```kotlin
Log.awaitClosed(3.seconds)     // waits until the pipe took the lines; a full pipe nobody reads: TimedOut after 3 s
processExit(0)                 // the reader gets 3,000 of 3,000
```

- **A (Recommended):** `awaitFlushed` and `awaitClosed` wait for Node to hand the lines over, up to their timeout, and
  report `TimedOut` if it does not. `flush` and `close` cannot wait there, so their docs say: end with `awaitClosed`,
  or let `main` return instead of calling `process.exit()`.
- **B:** write each line at once and wait for the pipe, as `terminal` does. Nothing is lost at exit, but one pipe nobody
  reads freezes the whole program for good (seen here with a sink that writes through `terminal`).
- **C:** docs only: "never call `process.exit()` after logging". Lines are still lost without a word when someone does.

Sources: [Node, process I/O](https://nodejs.org/api/process.html#a-note-on-process-io) (pipes are asynchronous on POSIX)
and [`process.exit`](https://nodejs.org/api/process.html#processexitcode) (output can be truncated and lost);
[sonic-boom](https://github.com/pinojs/sonic-boom/blob/master/index.js), which pino writes through, retries a full pipe
every 100 ms and lets the caller stop that with `retryEAGAIN`.

---

**W3: a batch the server will never accept**

Under `Retry` a sink can only say "failed". One entry the server refuses for good then blocks all behind it.

Before: the server refuses "bad" every time.
```kotlin
SuspendingSink("server", onFailure = SinkFailure.Retry(50.milliseconds), batch = 1) { entries, _ ->
    val status = client.post(entries)
    if (status == 400) Err(SinkError.Dropped(BadRequest)) else Ok(Unit)
}
// logged: good 1, bad, good 2, good 3
// after 1 s: 21 calls, the server has only [good 1], 3 entries wait, 0 count as dropped
```

Change: a failure that says "do not try this again".
- **Why:** today the only way out is to return `Ok`, which hides the loss.
- **Evidence:** seen here on JVM, linuxX64 and JS with the same numbers; `awaitClosed(1.seconds)` then gave
  `TimedOut(pending=3)`.

After (option A):
```kotlin
if (status == 400) Err(SinkError.Rejected(BadRequest)) else Ok(Unit)
// the server gets good 1, good 2, good 3; "bad" counts as dropped, and close reports Lost(count=1)
```

- **A (Recommended):** `SinkError.Rejected(error: ResultError)`: the entries of that call are dropped and counted, also
  under `Retry`, and the next go out at once. With a batch of 256 it drops all 256, so the sink sends them one by one
  first if it wants to save the good ones.
- **B:** a limit on `Retry`, such as `Retry(backoff, giveUpAfter = 1.minutes)`. No new error, but a bad batch still
  blocks for a minute, and a long time offline loses good entries.
- **C:** leave it, and document "return `Ok` for a batch the server will never take". The loss stays hidden.

Sources: [OTLP](https://github.com/open-telemetry/opentelemetry-proto/blob/main/docs/specification.md#failures) splits
errors the same way: for a non-retryable one the client "MUST drop the telemetry data" and should count it;
[OpenTelemetry's exporters](https://github.com/open-telemetry/opentelemetry-specification/blob/main/specification/protocol/exporter.md#retry)
retry only a fixed set of status codes.

---

**W4: the user withdraws consent, and queued lines still go out**

A sink you remove first writes what it has queued. For withdrawn consent that is the wrong thing.

Before: the phone is offline, three lines wait, the user says no.
```kotlin
Log.configure { it.copy(sinks = it.sinks.filter { each -> each.sink !== remote }) }   // consent withdrawn
// 300 ms later the network is back
// the server gets [m0, m1, m2]
```

Change: a way to throw the queue away.
- **Why:** a removed `Retry` sink goes on trying for 5 seconds, and nothing in the API stops it.
- **Evidence:** seen here on JVM, linuxX64 and JS: nothing sent before the removal, all three after it.

After (option A):
```kotlin
val installed = Log.sinks.value.first { it.sink === remote }
Log.configure { it.copy(sinks = it.sinks.filter { each -> each.sink !== remote }) }
installed.discard()            // the queue is gone and a send under way is cancelled; the server gets nothing more
```

- **A (Recommended):** `InstalledSink.discard()`. You asked for it, so it counts as no loss, as an entry a transform
  skips does not. What a request has already carried to the server cannot be taken back.
- **B:** docs only: check a consent flag inside your send block and return `Ok` when it is off. Works today, but each
  app has to know it, and a send already waiting is not stopped.
- **C:** a removed sink always drops its queue. Simple, but a plain change of sinks then loses lines.

Sources: Datadog's [`TrackingConsent.NOT_GRANTED`](https://github.com/DataDog/dd-sdk-android/blob/develop/dd-sdk-android-core/src/main/kotlin/com/datadog/android/privacy/TrackingConsent.kt)
deletes the stored data that is still pending; Firebase Crashlytics has
[`deleteUnsentReports()`](https://firebase.google.com/docs/crashlytics/android/customize-crash-reports).

---

**W5: `DropPolicy.Wait` does not wait on an interrupted thread**

`shutdownNow()` interrupts the threads of a pool. The last lines of such a thread are the ones it logs while it stops.

Before: an audit sink with room for 10 lines, and a thread that logs 200.
```kotlin
LogSink("audit", capacity = 10, drop = DropPolicy.Wait(5.seconds)) { entry, _ -> store(entry) }
// a normal thread:         200 of 200 written
// an interrupted thread:    11 of 200 written, 189 counted as lost
```

Change: an interrupted thread waits for room too, and keeps its interrupt.
- **Why:** you decided the same for `close` and `flush` (L7: an interrupted close still waits). `Wait` does the
  opposite today, on purpose and documented.
- **Evidence:** seen here on the JVM. The wait stays bounded: once one call waited its whole `max` in vain, later calls
  drop at once, so a stuck sink delays such a thread by `max` once.

After (option A):
```kotlin
// an interrupted thread:   200 of 200 written; Thread.isInterrupted is still true afterwards
```

- **A (Recommended):** wait as on any thread, up to `max`, then set the interrupt again. A stopping pool can take up to
  `max` longer.
- **B:** a switch, `DropPolicy.Wait(5.seconds, evenInterrupted = true)`. Nobody is surprised, but the default still loses
  audit lines.
- **C:** leave it: an interrupt means "stop now", and 189 lost lines are counted and documented.

Sources: Logback waits,
[`putUninterruptibly`](https://github.com/qos-ch/logback/blob/master/logback-core/src/main/java/ch/qos/logback/core/AsyncAppenderBase.java),
and sets the interrupt again; Log4j 2 does what kern does, one more try and then it gives up
([`handleInterruptedException`](https://github.com/apache/logging-log4j2/blob/2.x/log4j-core/src/main/java/org/apache/logging/log4j/core/appender/AsyncAppender.java)).

---

**W6: the app words the logger's own failures**

A command line tool wants to say "cannot write log.txt" in its own words. kern prints its own line first, always.

Before: `mytool` with a log file it cannot open.
```
kern.logger: sink "log file" failed: Dropped(error=WriteFailed(path=/proc/nope, cause=NotFound, exception=No such file or directory, at=null))
```

Change: a function that gets the report in place of standard error.
- **Why:** the typed error is there, in `health` and in what `close` returns, but the line cannot be turned off.
- **Evidence:** seen here on JVM and linuxX64. Inside, the logger already sends every such line through one function
  (`Logger.kt:82`), which only kern's own tests may replace.

After (option A):
```kotlin
Log.configure { LoggerConfig(sinks, onReport = { report ->
    if (report is LoggerReport.SinkFailed) System.err.println("mytool: cannot write ${report.sink}")
}) }
// mytool: cannot write log file
```

- **A (Recommended):** `LoggerConfig(sinks, onReport = ...)` with typed reports (a sink failed, a sink drops entries,
  something threw). Without it, standard error as now. If the function itself throws, the logger prints both itself.
- **B:** `FileSink.open(path): Result<FileSink, FileError>`: a bad path is known before the sink is added. Clear at the
  start, but a disk that fills up later still prints kern's line.
- **C:** both. More to learn and to keep.
- **D:** leave it. Tools go on probing the file themselves first, as the tester did.

Sources: Logback has [status listeners](https://logback.qos.ch/manual/configuration.html), one that prints nothing
included; Log4j 2 has [`StatusListener`](https://logging.apache.org/log4j/2.x/manual/status-logger.html). For B:
[tracing-appender](https://github.com/tokio-rs/tracing/blob/main/tracing-appender/src/rolling.rs) has a builder that
returns an error when the log file cannot be opened.

---

**W7: the thread's name on lines that come through SLF4J**

The one thing the Logback tester would not migrate without.

Before: HikariCP logs on the thread `http-7`.
```
2026-08-11T14:34:56.789+02:00 INFO    com.zaxxer.hikari - pool started
```

Change: `logger-slf4j` adds the name as a field.
- **Why:** you cannot add it yourself: a format or a transform runs on the logger's thread (seen here: the sink ran on
  `DefaultDispatcher-worker-11`). The docs offer `MDC.put("thread", ...)`, which works only on threads you start.
- **Evidence:** seen here on the JVM: the entry arrives with `fields={}`.
- **An earlier decision:** L2 says no hidden context. This concerns only lines from SLF4J, where the `MDC` and markers
  become fields already (L13). Your own `Log` lines stay as they are.

After (option A):
```
2026-08-11T14:34:56.789+02:00 INFO    com.zaxxer.hikari - pool started thread=http-7
```

- **A (Recommended):** always, as the field `thread`. A value of the same name from the `MDC` or the call wins. Every
  library line gets longer; a transform can take the field out again.
- **B:** only when asked for, by a system property such as `kern.slf4j.threadName=true`. Shorter lines, but one more
  switch in a module that has none.
- **C:** `LogEntry.thread` on every entry of every platform. Also right for your own lines, but each log call pays for
  it, and JS has no thread to name.
- **D:** leave it; the docs already say so.

Sources: SLF4J's own [SimpleLogger](https://www.slf4j.org/api/org/slf4j/simple/SimpleLogger.html) prints the thread's
name by default, and its [`LoggingEvent`](https://github.com/qos-ch/slf4j/blob/master/slf4j-api/src/main/java/org/slf4j/event/LoggingEvent.java)
carries it; Logback has [`%thread`](https://logback.qos.ch/manual/layouts.html).

---

**W8: retries that grow apart**

With a server down, every phone asks again at the same pace until it is back.

Before:
```kotlin
SinkFailure.Retry(100.milliseconds)
// tries at 0, 101, 201, 301, 401, 502, 602, 702, 802, 902, 1002 ms, and so on for ever
```

Change: an upper limit that the pause grows to.
- **Evidence:** seen here on linuxX64; the same on JVM and JS.

After (option A):
```kotlin
SinkFailure.Retry(1.seconds, max = 60.seconds)
// pauses of about 1, 2, 4, 8, 16, 32, 60, 60 s, each a little random; back to 1 s after a success
SinkFailure.Retry(1.seconds)                     // as today: 1, 1, 1
```

- **A (Recommended):** an optional `max`; without it nothing changes, so a log file still retries each second.
- **B:** always growing, for `SuspendingSink` only. Right for servers without asking, but two rules for one name.
- **C:** leave it: an app can pause inside its send block, within the sink's `timeout`.

Sources: [OpenTelemetry](https://github.com/open-telemetry/opentelemetry-specification/blob/main/specification/protocol/exporter.md#retry):
the retry "MUST implement an exponential back-off with jitter"; Python's
[`SocketHandler`](https://github.com/python/cpython/blob/main/Lib/logging/handlers.py) multiplies its pause up to a
maximum.

---

**W9: colour for a format of your own**

A tool wants short lines, `WARN disk is slow`, in colour. Only kern's own `TEXT` format is coloured.

Before: the same entry to two sinks, both with `ColorMode.ALWAYS`.
```kotlin
StderrSink(format = LogFormat { "${it.level} ${it.message.escapeControls()}" }, color = ColorMode.ALWAYS)
// WARN disk is slow                    no colour, and ColorMode.ALWAYS is ignored without a word
StdoutSink(color = ColorMode.ALWAYS)
// ESC[33m2026-12-23T15:09:54.918+01:00 WARN    a - disk is slow ESC[0m      yellow
```

Change: `color` also counts for your own formats.
- **Evidence:** seen here on JVM and linuxX64. "Never coloured" is an agent's ruling (`handoff/ledger.md:449`), not a
  decision of yours.

After (option A):
```kotlin
StderrSink(format = short)                       // on a terminal: ESC[33mWARN disk is slow ESC[0m
StderrSink(format = short)                       // into a pipe or a file: WARN disk is slow
```

- **A (Recommended):** colour the whole line for its level, by the same rules as `TEXT`. `JSON` never. A format that
  colours itself, or writes JSON of its own, sets `ColorMode.NEVER`.
- **B:** a ready-made `LogFormat.SHORT`. Nothing to write, but the next tool wants another short form.
- **C:** leave it: use `kern:terminal` and colour inside the format, as the tester did in three lines.

Sources: Logback colours any pattern with [`%highlight`](https://logback.qos.ch/manual/layouts.html), as does
[Log4j 2](https://logging.apache.org/log4j/2.x/manual/pattern-layout.html).

---

**W10: `log.child("walk")`**

A class gets a `TaggedLogger` and wants a tag below it.

Before:
```kotlin
class Scanner(log: TaggedLogger) {
    private val walk = log.child("walk")         // Unresolved reference 'child'
}
class Scanner(logger: Logger) {
    private val walk = logger.tag("scan.walk")   // works, but loses the fields the caller had bound
}
```

Change: a tag below the one a logger has.
- **Why:** levels per tag go by dots already, and a logger with `fields("job" to 7)` cannot change its tag today.

After (option A):
```kotlin
val job = Log.tag("scan").fields("job" to 7)
job.child("walk").i { "done" }                   // INFO scan.walk - done job=7
```

- **A (Recommended):** add `TaggedLogger.child(name)`: tag `scan.walk`, same fields.
- **B:** leave it: the README now shows a class that takes a `Logger` for several tags, and one tester of four asked.

Sources: Python's [`getChild`](https://docs.python.org/3/library/logging.html#logging.Logger.getChild) does the same with
dots; [pino's `child`](https://github.com/pinojs/pino/blob/main/docs/api.md) keeps the fields, though it adds fields
rather than a name.

---

## Settled already, not questions

- **`FileSink` loses most of a burst by default.** Settled by your L4 ("the default never waits") and L5 (least severe
  goes first), `handoff/ledger.md:295-296`. They were made knowing it: a loss of about 95 % stood in the ledger before
  (line 289). The alternative the item names, a recipe with `Wait(10.seconds)`, is in `logger/README.md:495-500` on `dev`.
  Measured here, 100,000 lines from 8 threads, three runs each, load average 10 to 16 on 32 threads, tmpfs:

  | setting | platform | lost | time of the log calls | with `close` |
  |---|---|---|---|---|
  | default | JVM | 82 to 87 % | 71 to 115 ms | 105 to 152 ms |
  | default | linuxX64 | 80 to 85 % | 47 to 83 ms | 113 to 144 ms |
  | `Wait(10.seconds)` | JVM | 0 | 254 to 285 ms | 266 to 297 ms |
  | `Wait(10.seconds)` | linuxX64 | 0 | 616 to 651 ms | 679 to 721 ms |

  The slowest single call under `Wait` took 6 to 13 ms. On the btrfs disk one run each gave the same picture. With
  `capacity = 100_000` and no `Wait` nothing was lost either. The todo's 58 % for native was not seen here; it was more.
  For comparison: Logback's
  [`AsyncAppenderBase`](https://github.com/qos-ch/logback/blob/master/logback-core/src/main/java/ch/qos/logback/core/AsyncAppenderBase.java)
  waits, but drops INFO and below once its queue is 80 % full; Log4j 2's
  [async appender](https://logging.apache.org/log4j/2.x/manual/appenders/delegating.html) waits;
  [tracing-appender](https://github.com/tokio-rs/tracing/blob/main/tracing-appender/src/non_blocking.rs) drops, past
  128,000 lines.
- **`fields { }` runs on one thread at a time.** Settled by W1 and L1c. The fixed form `fields("a" to 1)` is on `dev`: read
  once, no block, no waiting. The block keeps one thread at a time and 100 ms, for values that change. Seen here, before
  the fixed form: a block that sleeps 10 ms, 32 threads, 110 of 160 lines without the field.
- **U+202E and other bidi controls are not escaped.** Settled by L8 ("terminal's own `escapeControls()` rule, no second
  rule in logger") and pinned in `terminal/src/commonTest/kotlin/com/fromwau/kern/terminal/EscapeControlsTest.kt:44`:
  the rule is GNU's. `ls --quoting-style=escape` printed U+202E, U+2066 and U+200F unescaped here too.
- **`terminal` on Node waits for ever on a pipe nobody reads.** Reproduced through kern on JS and Wasm: 3,000 lines through
  `terminal.err`, no timer ran, killed after 5 s. A sink of your own that writes through it freezes `close` as well.
  `terminal/README.md:88-92` documents it, and the item itself keeps it. kern's own sinks do not write that way (W2).

## Do without asking

1. **`flush()` and `close()` on JS and Wasm start a `SuspendingSink`'s send before they return**, up to its first
   suspension. The docs promise it (`shutdown.md`: "Both calls have it send at once"; `your-own-sink.md`: "They start it"),
   and so does L10. Seen here on JS and Wasm: 0 entries handed over when either call returned; on linuxX64 1. It matters in a
   page's `pagehide` handler. Failing test first.
2. **`configure` refuses a wrapped `SuspendingSink`** with `ConfigError.Invalid`. Seen here: `configure` answers `Ok`, then
   every entry is lost. Fix: a hidden member of `LogSink` that a `by` wrapper passes on. A wrapper that answers "I suspend"
   but is no `SuspendingSink` is refused. The passing on was tried on JVM, JS and linuxX64. A wrapper that calls `write` by
   hand, without `by`, still fails only at its first entry.
3. **`shutdown.md`, "On JS and Wasm":** the sentence that a console line to a full pipe makes the program wait in it is
   wrong for kern's console sink. The program goes on, but does not end by itself until someone reads or it calls
   `process.exit()`. It is true for a sink that writes through `terminal`. Do it with W2, whose answer changes the text.
4. **`logger-file/README.md`** does not name `DropPolicy.Wait` at all: one sentence and a link to the README's recipe.

## Not verified

- The Node runs are on 26.15.1 only, on Linux. macOS and Windows were not run; Node documents pipes on Windows as
  synchronous, so W2 should not show there.
- No browser: that a send started inside `flush()` survives `pagehide` is not tested.
- Wasm ran the Node pipe cases and the `flush` case, not the others.
- No "after" example is built. For W2 only the wait for Node's callback was tried, in the probe, not in the logger.
- The time a burst takes comes from a busy machine: trust the ratio, not the digits.
