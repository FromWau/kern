# logger

## Quick start

`logger` is a Kotlin Multiplatform logger that throws nothing at your code unless the stack or the memory is full, and
never makes it wait for a sink unless you ask for that. A log call queues the entry and returns, so a slow disk or a
failing network holds up only that one destination.

**Targets:** JVM, Android, linuxX64, js, wasmJs. A release also has
linuxArm64, mingwX64, macosArm64, and iOS, tvOS and watchOS with their simulators.

For Apple, use a release, which is built on a Mac. With a copy you publish from Linux or Windows yourself, `log show`
prints `<compose failure>` in place of your log lines. The live stream shows them either way.

```kotlin
implementation("com.fromwau.kern:logger:$kernVersion")
```

```kotlin
import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*

private val log = Log.tag("Scanner")

fun main() {
    log.i("files" to 412) { "scan complete" }   // printed to the platform's log, no setup needed
    log.d { "cache hit" }                        // below INFO, the level the platform's log starts at: never built
    Log.close().onError { error -> println("log entries lost: $error") }
}
```

The rest of this page covers fields and errors, adding and tuning sinks, failures, startup, shutdown and tests.

## Add to your build

Releases are published as `com.fromwau.kern:logger` to
[maven.frommhund.xyz](https://maven.frommhund.xyz/#/releases/com/fromwau/kern/logger). You need no credentials to read
from it.

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:logger:$kernVersion")
}
```

KMP consumers put it in `commonMain`. It needs what [every kern module needs](../README.md#requirements). Everything is
in one package, `com.fromwau.kern.logger`.

Your compile classpath gets [`kern:result`](../result/README.md), `kotlinx-coroutines-core` and
[`kern:terminal`](../terminal/README.md), because `Result`, `StateFlow` and the styled text of
[a format of your own](#a-format-of-your-own) are part of the API. On native, `kern:result` brings
`kotlinx-serialization-core` onto it too.

[`kern:text`](../text/README.md), `atomicfu`, `kotlinx-datetime` and `kotlinx-serialization-json` come along at runtime
only.

Two sinks live in modules of their own. The log file sink, `FileSink`, is in [`logger-file`](../logger-file/README.md).
That page covers rolling, rotation, deletion and failures. `SentrySink`, which sends entries to Sentry, is
in [`logger-sentry`](../logger-sentry/README.md).

A library that logs through SLF4J reaches your sinks once you add [`logger-slf4j`](../logger-slf4j/README.md).

## Logging

Get a logger for a tag once, then call one function per level.

```kotlin
private val log = Log.tag("Scanner")

log.v { "visiting $dir" }
log.d { "cache hit for $key" }
log.i { "scan complete" }
log.w { "disk is slow" }
log.e { "scan failed" }
log.wtf { "index went negative" }
```

`Log.tag` returns a `TaggedLogger`. Take one as a constructor parameter, so a test can hand in
[a logger of its own](#tests):

```kotlin
class Scanner(private val log: TaggedLogger = Log.tag("Scanner")) {
    fun scan() {
        log.i("count" to 412) { "scan complete" }
    }
}
```

A library takes a `Logger` instead, and so does a class that wants a logger of its own for each of its parts. It then
logs to the app's `Log` unless it is given another:

```kotlin
class Walker(logger: Logger = Log) {
    private val walk = logger.tag("walker.walk")
    private val read = logger.tag("walker.read")
}
```

In a library, leave `Log.configure` to the app. Until the app calls it, `Log` writes `INFO` and above to
[the platform's log](#sinks). On the JVM and Linux that is standard output, so an `INFO` line of your library ends up in
the data of `app | sort`. Log what only helps you at `DEBUG`.

The levels, least severe first, are `VERBOSE`, `DEBUG`, `INFO`, `WARN`, `ERROR` and `WTF`. `OFF` is a sink level that
takes nothing. An entry logged at `OFF` is discarded.

The message is a lambda. It is built only when a configured sink takes the level, so a filtered `log.d { expensive() }`
costs a level check. If the message block throws anything, an `Error` included, the entry is logged with
`<message threw IllegalStateException>` in its place, and an exception the call passed stays the entry's, unchanged. The
throw itself is reported as the next paragraph says.

Ask `takes` before work that is dear to prepare and does not fit in the message block, such as reading the values for
several fields:

```kotlin
if (log.takes(LogLevel.DEBUG)) {
    val stats = index.collectStats()
    log.d("terms" to stats.terms, "bytes" to stats.bytes) { "index read" }
}
```

It is true when some sink takes the level for this tag. During a [hold](#holding-startup-entries) it is true for every
level, since each entry is held. After `close()` it answers as before, since the sinks still take entries.

The logger is the exception to kern's rule of letting what your code throws reach you: a logger should never crash an
app, and should keep logging up to the crash. It catches loudly. A message block, a sink's `write` or `close`, the
function of a `ConfiguredSink`, a `LogFormat` of yours, a field's `toString()` or a throwable's `message` that throws is
written with its stack trace to standard error and to every other sink, as an `ERROR` entry tagged `kern.logger`.
`configure` is setup, not logging, and what you throw there reaches you. The one exception is an error that says
[the stack or the memory is full](docs/full-memory.md#flush-close-and-configure).

A log call never suspends, and it never throws, from any thread, unless the stack or the memory is full. It never waits
for a sink to write, unless you give that sink [`DropPolicy.Wait`](docs/failures.md#waiting-for-room). It may wait
briefly for a lock while it queues the entry, and while a hold is on.

A log call that finds the stack or the memory full nearly always returns too: its entry
[counts as dropped](docs/full-memory.md#a-log-call), and the next call works as usual. In a few cases an error can still
reach you, such as when your own line has no memory left to make the message block.

Use `Log` once as your program starts, such as to configure it. The JVM then loads the logger while there is room for
it.

### Fields

Add a field for a value a log tool should filter on, such as a count, a duration or a request id:

```kotlin
log.i("count" to files.size, "ms" to elapsed.inWholeMilliseconds, "cached" to true) { "scan complete" }
```

```
2026-08-11T14:34:56.789+02:00 INFO    Scanner - scan complete count=412 ms=1200 cached=true
{"timestamp":"2026-08-11T12:34:56.789000000Z","tag":"Scanner","level":"INFO","message":"scan complete","fields":{"count":412,"ms":1200,"cached":true}}
```

| value                                             | JSON                     | text         |
|---------------------------------------------------|--------------------------|--------------|
| `Int`, `Long`, `Short`, `Byte`, `Float`, `Double` | a number: `5001`         | `port=5001`  |
| `Boolean`                                         | `true` or `false`        | `tls=true`   |
| `null`                                            | `null`                   | `user=null`  |
| `NaN` or an infinity                              | a string: `"NaN"`        | `ratio=NaN`  |
| an array, a collection or a map                   | its contents: `"[1, 2]"` | `ids=[1, 2]` |
| anything else                                     | its `toString()`         | the same     |

On JS a whole number is written without its fraction, `1.0` as `1`, `-0.0` as `0` and `1.0E21` as `1e+21`, since
Kotlin/JS has one number type for them all.

A value is turned into text when the sink writes the entry, on that sink's worker, so pass values that will not change,
such as a copy of a list rather than the list itself.

- A `toString()` or an iteration that throws is written as `<toString() threw IllegalStateException>`. The throw is
  written with its stack trace to standard error and to the other sinks, naming the sink and the field, once per field
  and kind of throw for each sink. Each sink reports at most 64 of these, a throwable's stack trace that throws
  included. Past that it reports none, so one broken value logged in many shapes cannot flood the other sinks.
- A key passed twice keeps its last value.
- A null key, which a Java map can hold, is written as `null`.

To add the same fields to every entry, such as a request id, make a logger with `fields`:

```kotlin
val log = Log.tag("Checkout").fields("request" to request.id)

log.i("order" to 7) { "paid" }   // request=r1 order=7
```

For values that change, pass a block. It runs once for each entry that a sink takes, on the thread that logs, and on
several threads at the same time when they log at once:

```kotlin
val log = Log.tag("Checkout").fields {
    "user" to session.user
    if (session.isTest) "test" to true
}
```

The call's own fields win. The logger adds no other fields: it keeps no hidden context such as SLF4J's `MDC`.
[Fields on every entry](docs/fields.md) covers nesting, context parameters and SLF4J's `MDC`.

### Exceptions and errors

```kotlin
log.e(cause) { "scan failed" }                    // the stack trace goes under the message
log.w(timeout, "attempt" to 3) { "retrying" }
log.w(DbError.NotFound(id)) { "no such user" }    // a ResultError, written as error=NotFound(id=7)
```

`logError` logs a `Result`'s error, when it is one. It hands the result back unchanged:

```kotlin
val user = repository.find(id).logError(log, "id" to id) { "lookup failed" }
```

It logs at `ERROR` unless you pass a `level`, one for every error or a block that picks one by the error:

```kotlin
val cached = cache.find(id).logError(log, level = LogLevel.DEBUG) { "not cached" }

val user = repository.find(id).logError(
    log,
    level = { error -> if (error is DbError.NotFound) LogLevel.INFO else LogLevel.ERROR },
) { "lookup failed" }
```

`LogLevel.OFF` logs nothing. On a success it logs nothing either, and runs neither block. If the `level` block throws,
the throw is reported as a message block's is, and the error is logged at `ERROR`.

### Forwarding entries from elsewhere

`Logger.log` takes the level as a value. `at` keeps the time the entry happened, rather than now:

```kotlin
Log.log(remote.tag, remote.level, at = remote.time) { remote.message }
```

The entry keeps a copy of the `fields` map you pass, so you can reuse the map for the next call.

## Sinks

A sink is where entries end up. You start with one that needs no setup. You add, remove and tune sinks with one call,
`configure`, and each sink fails on its own.

Every destination is a `LogSink`, the built-in ones included. `Log` and every new `Logger()` start with one,
`PlatformSink()`, at `INFO`:

| platform                         | `PlatformSink` writes to                                                   |
|----------------------------------|----------------------------------------------------------------------------|
| JVM, Linux, Windows              | standard output, as text coloured for its level                            |
| Android                          | logcat, at the matching priority, a long entry in several pieces           |
| iOS, macOS                       | the unified log, at the matching level, a long entry in several pieces; standard output in a macOS command line tool |
| js, wasmJs                       | `console.debug`, `info`, `warn` or `error`, as text without colour         |

The sinks live in the logger's config. Each one sits in a `ConfiguredSink` with its `SinkConfig`. A `SinkConfig` holds
the least severe `level` the sink takes, `INFO` by default, its [`tags`](#a-level-per-tag) and its `timestamp`.

Add a sink with `configure`. Here it is a `FileSink` from [`logger-file`](../logger-file/README.md):

```kotlin
import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.result.*
import com.fromwau.kern.path.Path

val file = FileSink(Path(stateDir, "app.log"), format = LogFormat.JSON)
Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(file, SinkConfig(level = LogLevel.DEBUG))) }
    .onError { error -> log.w(error) { "logging to the console only" } }
```

`configure`, `flush` and `close` return a [`kern:result`](../result/README.md#consuming-one) `Result`.
`import com.fromwau.kern.result.*` brings in `Ok`, `Err`, and the `onSuccess`, `onError` and `isError()` that the
snippets here use. Without it the compiler says `Unresolved reference 'onError'`.

[Managing sinks](docs/sinks.md) says what `configure` changes, how to find a sink and what each built-in one takes.

### Console sinks

`StdoutSink()` and `StderrSink()` write text or JSON to that stream. They exist on the JVM, Linux, Windows and macOS.

A CLI usually wants its logs on standard error, so `app | jq` reads only its data. Swap the platform sink for one in a
single change:

```kotlin
Log.configure { config ->
    config.copy(sinks = config.sinks.filterNot { it.sink is PlatformSink } + ConfiguredSink(StderrSink()))
}.onError { error -> System.err.println("no log output: $error") }
```

A log line is written a moment after its log call. So flush before other code writes to standard error, or its text can
come before the lines you logged earlier:

```kotlin
log.w("file" to name) { "skipped" }
Log.flush(1.seconds).onError { error -> System.err.println("log entries lost: $error") }
System.err.println("done, with 1 file skipped")
```

When a sink fails, the logger says so in a line of its own on standard error. To word it yourself, set
[`onReport`](docs/failures.md#in-your-own-words).

A tool that works through a lot of data can log faster than a terminal or a pipe takes it, and then loses lines. Have
its log calls [wait for the sink](#more-entries-than-a-sink-can-write).

For a log file at a path the user typed on the command line, choose `SinkFailure.Drop()`. Here is why:

- Under `FileSink`'s default `Retry`, a path that cannot be opened keeps its entries queued. One example is a path in a
  folder the user may not write to. `close()` then retries them for its whole timeout before it gives up.
- Under `Drop` the entries are lost at once. `close()` returns without waiting and reports the failure.

```kotlin
val logFile = FileSink(Path(arg), onFailure = SinkFailure.Drop())
Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(logFile)) }
    .onError { error -> System.err.println("no log file: $error") }
```

### A sink of your own

Send entries anywhere by writing a lambda. Here, errors go to a crash reporter:

```kotlin
val crashes = LogSink("crashes") { entry, _ ->
    crashReporter.record(entry.message, entry.throwable)
    Ok(Unit)
}
Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(crashes, SinkConfig(level = LogLevel.ERROR))) }
    .onError { error -> log.w(error) { "no crash reports" } }
```

`LogSink(name, onFailure, capacity, drop) { entry, config -> }` takes:

| parameter   | default              | what it sets                                                                    |
|-------------|----------------------|---------------------------------------------------------------------------------|
| `name`      | none, required       | the sink's name in `Log.sinks`, errors and health; unique within a config       |
| `onFailure` | `SinkFailure.Drop()` | what a failed write leads to, see [Failures](#failures)                         |
| `capacity`  | `10_000`             | how many entries may wait for the sink                                          |
| `drop`      | `DropPolicy.LeastSevere` | which entry gives way [when the queue is full](docs/failures.md#a-full-queue) |
| the lambda  | none, required       | writes one entry, given its settings; returns `Ok(Unit)` or `Err(SinkError)`    |

Your sink is handed a `LogEntry` as data: `timestamp`, `tag`, `level`, `message`, `fields`, `throwable` and `error`. It
also gets the `SinkConfig` its `ConfiguredSink` gives it.

It runs on the sink's own worker, one entry at a time, in the order they were logged, so it may block.

Return an `Err`, or throw anything, an `Error` included. The sink's `onFailure` then decides what happens next. A throw
is the failure `SinkError.Dropped(Thrown(e))`. It never ends the sink's worker, and is written with its stack trace to
standard error and to every other sink, so a bug in a sink shows up where you look.

An entry your sink logs while writing goes to every other sink, never back to itself.

[Writing a sink](docs/your-own-sink.md) covers a write that hangs, a sink that holds a connection open and
[sinks that log themselves](docs/your-own-sink.md#a-sink-that-logs).

### Sending entries over a network

`SuspendingSink` takes a lambda that suspends, for an HTTP client such as Ktor's. It gets several entries in one call:

```kotlin
val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(atMost = 60.seconds)) { entries, _ ->
    if (client.upload(entries.map { it.message })) Ok(Unit) else Err(SinkError.Dropped(UploadError.Refused))
}
Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(remote)) }
    .onError { error -> log.w(error) { "no remote log" } }
```

An entry waits up to `gather`, one second by default, for more to go with it. A full `batch` of 256 goes at once, and so
does everything queued on a flush or a close. A call that takes longer than `timeout`, ten seconds by default, is
cancelled and counts as failed. On JS and Wasm end your program with `Log.awaitClosed()`, since `Log.close()` cannot
wait for a call there and starts none.

[A sink that suspends](docs/your-own-sink.md#a-sink-that-suspends) has every parameter and what to watch for.

### Changing or skipping entries

Give a `ConfiguredSink` a function to change what one sink gets, or to keep an entry from it. The other sinks still get
the entry as it was logged:

```kotlin
val redacted = ConfiguredSink(file) { entry ->
    if (entry.tag == "payment") null else entry.copy(fields = entry.fields - "email")
}
Log.configure { it.copy(sinks = it.sinks + redacted) }
    .onError { error -> log.w(error) { "no log file" } }
```

- Return null to skip the entry for this sink. That is no loss: it is not counted as dropped.
- When the function throws, the entry is not sent, so nothing you meant to remove gets out. It counts as dropped, and
  the throw is written with its stack trace to standard error and to the other sinks, once for each kind of exception.
  So keep what you remove out of the exception's own text.
- It runs on the sink's worker, once per entry, so it may block and your log call does not wait for it. An entry it logs
  goes to the other sinks alone.
- The sink's `level` and `tags` decide first, by the level and tag the entry was logged with.

[Managing sinks](docs/sinks.md#a-function-for-a-sinks-entries) has the details.

**Masking personal data.** It can be in every part of an entry: an exception carries text of its own, and so does a
typed error. This function hides e-mail addresses in all of them:

```kotlin
private val email = Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+")

private fun String.masked(): String = replace(email, "<email>")

private fun masked(entry: LogEntry): LogEntry {
    val trace = entry.throwable?.let { "\n" + it.stackTraceToString() }.orEmpty()
    return entry.copy(
        message = (entry.message + trace).masked(),
        fields = entry.fields.mapValues { (val value) ->
            if (value == null || value is Number || value is Boolean) value else value.toString().masked()
        },
        throwable = null,
        error = when (val error = entry.error) {
            is LoginError.Locked -> error.copy(user = error.user.masked())
            else -> error
        },
    )
}

val uploads = ConfiguredSink(remote, transform = ::masked)
```

- The stack trace moves into the message as masked text, since the text of an exception cannot be changed.
- The error keeps its class, so a tool that groups by it, such as Sentry, still does. Add a case for each error of
  yours that can hold personal data.
- A throwable does not: Sentry gets it as text in the message, and has no exception or stack trace to group by. On
  Android and the JVM [Sentry's own hooks](../logger-sentry/README.md#masking-personal-data) can mask it instead.
- A tag is not masked here, so put nothing personal in one.

### Changing levels

Change a sink's settings with `configure`, giving its `ConfiguredSink` a new `SinkConfig`. A settings screen that sets
one level for every sink maps each one:

```kotlin
fun setLogLevel(level: LogLevel): Result<Unit, ConfigError> = Log.configure { config ->
    config.copy(sinks = config.sinks.map { it.copy(config = it.config.copy(level = level)) })
}
```

To change one sink, change only its `ConfiguredSink`:

```kotlin
fun setLogLevel(sink: LogSink, level: LogLevel): Result<Unit, ConfigError> = Log.configure { config ->
    config.copy(
        sinks = config.sinks.map { each ->
            if (each.sink === sink) each.copy(config = each.config.copy(level = level)) else each
        },
    )
}
```

Both keep the sink's `tags`, so a tag with a level of its own stays at it.

A new `level` applies from the next entry logged, to every sink of the change at once, so no entry is taken by one
sink's old level and another's new one. A new `timestamp` also applies to entries already queued.

`Timestamp.Off` starts each text line at the level. Use it for a collector such as journald that stamps lines itself.
Under load an entry waits in the sink's queue before it reaches the console, so the collector's stamp is when the line
arrived, not when it was logged. Keep `Timestamp.On` where exact times matter.

Read an `InstalledSink`'s `config` to show the current setting, or collect it to react to a change.

### A level per tag

`tags` gives a sink another level for some tags, to look into one part of an app or to quieten a noisy one:

```kotlin
val config = SinkConfig(level = LogLevel.INFO, tags = mapOf("net" to LogLevel.DEBUG, "net.http" to LogLevel.WARN))
Log.configure { it.copy(sinks = listOf(ConfiguredSink(PlatformSink(), config))) }
    .onError { error -> log.w(error) { "keeping the old levels" } }

Log.tag("net.dns").d { "resolved" }     // logged, by "net"
Log.tag("net.http").i { "GET /" }       // not logged, by "net.http"
Log.tag("network").d { "up" }           // not logged, by the sink's level
```

- A tag covers itself and the names below it, split at dots. So `net` covers `net.http`, but not `network`.
- Of several tags that cover a name the longest counts. A name none covers goes by `level`.
- A tag's level may be less severe than `level` or more. `OFF` takes nothing from that tag.
- Pass `tags` by name. The second parameter of `SinkConfig` is `timestamp`, so `SinkConfig(LogLevel.OFF, mapOf(...))`
  does not compile.
- A tag that no logger uses is not reported, so a misspelt one has no effect and nothing says so.
- Tags are compared as written, case included. `configure` refuses a tag that is empty or has an empty part, such as
  `net.` or `a..b`, with `ConfigError.Invalid`. The default for all other tags is `level`.
- A logger may have such a tag. Then the names before its empty part count: `Log.tag("net.")` goes by `net`, and
  `Log.tag("")` by `level`.
- Each sink has its own `tags`. A message is built when at least one sink takes the entry.
- Like `level`, new `tags` apply from the next entry logged. `configure` copies the map.

The logger's reports of its own failures have the tag `kern.logger`. The warning about entries a sink dropped reaches
that sink whatever its `tags` say.

## Failures

A sink that fails costs that sink the entry and nothing else. The other sinks still get it, and the code that logged
never sees the failure. Each sink chooses what a failed write leads to:

| `onFailure`                    | the failed entry                                   | default for          |
|--------------------------------|----------------------------------------------------|----------------------|
| `SinkFailure.Drop(backoff)`    | lost and counted, as is every entry for `backoff`  | every sink but files |
| `SinkFailure.Retry(backoff)`   | tried again after `backoff` until it is written    | `FileSink`           |

`backoff` is one second by default. For a server, `SinkFailure.Retry(atMost = 60.seconds)`
[lets the pause grow](docs/failures.md#a-server-that-is-down) while it is down.

A sink that returns `SinkError.Rejected` says that an entry will never be accepted. It is then lost and counted under
`Retry` too, and [the next goes out at once](docs/your-own-sink.md#what-a-server-refuses).

### More entries than a sink can write

Up to 10,000 entries wait for a sink. In a longer burst the least severe of them are dropped, so that logging never
slows your app down. They are counted, and `flush` and `close` report them as lost.

A service or a batch tool that must keep every line sets `DropPolicy.Wait`, for its file and for its console:

```kotlin
val file = FileSink(Path("service.log"), drop = DropPolicy.Wait(10.seconds))
val console = StderrSink(drop = DropPolicy.Wait(1.seconds))
```

A log call then waits while the queue is full, for at most the time you give.
[Waiting for room](docs/failures.md#waiting-for-room) says when a call does not wait.

[Failures](docs/failures.md) covers full queues, dropped entries, a sink's health and each `SinkError`.

## Holding startup entries

An app that reads its log level from its own config logs before it knows that level. Hold those entries and let the
config decide what they were worth:

```kotlin
Log.holdUntilConfigured()
Log.tag("Startup").d { "looking for a config file" }       // held
val config = readConfig()
setLogLevel(config.logLevel)                               // from "Changing levels"
    .onError { error -> Log.tag("Startup").w(error) { "keeping the default level" } }
Log.flush()                                                // replayed if DEBUG is on
    .onError { error -> System.err.println("startup logs were lost: $error") }
```

`flush()`, `awaitFlushed()`, `close()` and `awaitClosed()` end the hold. The held entries then reach each sink
configured at that moment whose level takes them, with the time they were logged.

- A sink you add during the hold gets them too, and one you remove gets none.
- A held entry builds its message at once, since no level has decided against it yet.
- At most 1024 entries are held. Past that the oldest give way, and `heldDropped` counts them. The replay then starts
  with a warning saying how many.

**End the hold yourself, on every way out of your startup**, error paths included. Nothing ends it for you. Entries
still held when the process ends are lost.

In a CLI that logs to standard output, swap in `StderrSink` before you end the hold. That way a bad flag does not
replay startup lines into the data a pipe reads.

## Shutdown and tests

Entries wait in queues, so they need a moment to reach their sinks before your app exits. Close the logger where your
app exits:

```kotlin
fun main() {
    try {
        run()
    } finally {
        Log.close().onError { error -> System.err.println("log entries lost: $error") }
    }
}
```

| call                 | waits for                              | returns                                            |
|----------------------|----------------------------------------|----------------------------------------------------|
| `Log.flush()`        | every queue, blocking                  | `Flushed`, or `FlushError.Lost(lost, stillQueued)` |
| `Log.awaitFlushed()` | every queue, suspending                | `Flushed`, or `FlushError.Lost(lost, stillQueued)` |
| `Log.close()`        | every queue, blocking, then closes     | `Unit`, or `CloseError.Failed(errors)` by sink name |
| `Log.awaitClosed()`  | every queue, suspending, then closes   | `Unit`, or `CloseError.Failed(errors)` by sink name |
| `sink.close()`       | that queue, blocking, then closes it   | `Unit`, or `CloseError.Failed` with that sink alone |

Each waits up to five seconds, or up to the `timeout` you give it. What a sink lost since it was added is in every
later result too, so once an entry is lost, each `flush` and `close` returns an error. Both errors have two more cases:
`CalledFromSink`, when [a sink itself](docs/shutdown.md#from-inside-a-sink) asks for the flush or close, and `NoRoom`,
when [the stack or the memory is full](docs/full-memory.md).

On Node.js end with `Log.awaitClosed()` when your program calls `process.exit()`. `Log.close()` cannot wait there until
Node has written the console lines it took, and [an exit loses them](docs/shutdown.md#console-lines-on-nodejs).

Here `sink` is an `InstalledSink`. Its `close()` fails with `ClosedAlready` once a `configure` removed the sink.

Stop the threads that log before you close, or their last entries may be lost. The logger installs no hook, so a
program ended by `kill`, or by an exception that another thread does not catch, needs one of yours.
[Flushing and closing](docs/shutdown.md#before-you-close) shows both, has
[a recipe for command line tools](docs/shutdown.md#a-command-line-tool), and says what each call waits for and how it
counts what was lost.

### Tests

In a test, record entries with `TestSink` from [`kern:logger-test`](../logger-test/README.md). Test a sink of your own
by wrapping it in its `RecordingSink`. `assertSuccess()` comes from [`kern:result-test`](../result/README.md#testing):

```kotlin
@Test
fun `the scan logs its count`() = runTest {
    val sink = TestSink()
    val logger = Logger()
    logger.configure { LoggerConfig(listOf(ConfiguredSink(sink, SinkConfig(level = LogLevel.VERBOSE)))) }
        .assertSuccess()

    Scanner(logger.tag("Scanner")).scan()

    assertEquals(412, sink.awaitEntry().fields["count"])
}
```

`awaitEntry()` waits in real time, even under `runTest`'s virtual clock. So do `awaitFlushed()` and `awaitClosed()`. All
three suspend. A test that runs on threads instead of in `runTest` wraps them in `runBlocking { }`, as
[`kern:logger-test`](../logger-test/README.md#tests-on-threads) shows.

## Line formats

`LogFormat.TEXT`, the default, is one line for a person, with a stack trace on the lines below it:

```
<time> <LEVEL> <tag> - <message> key=value ... error=...
```

A tag longer than 35 characters is cut.

Only the first line of an entry starts at the margin. The further lines of its message and its stack trace are indented
by four spaces:

```kotlin
log.w("name" to "a.txt\nb.txt", "dir" to "C:\\logs") { "skipped a file\nits name has a line break" }
```

```
2026-08-11T14:34:56.789+02:00 WARN    Scanner - skipped a file
    its name has a line break name=a.txt\nb.txt dir=C:\\logs
```

So text from outside, such as a file name or a request header, cannot pose as an entry of its own, nor recolour or clear
the terminal that shows the log:

- In the message and the stack trace, line breaks and tabs stay, and a Windows line break `\r\n` becomes `\n`. Every
  other control character is escaped, such as `\033` for an escape.
- In a tag, a field and an error, line breaks and tabs are escaped too.
- A backslash is written as two, so `\n` in the log always stands for a line break.

The rule is `kern:terminal`'s [`escapeControls()`](../terminal/docs/quoting.md).

`LogFormat.JSON` is one object per line, whatever is in the message, so a shipper reads the file a line at a time. Its
keys are `timestamp`, `tag`, `level`, `message`, `fields`, `stackTrace` and `error`. The last three are left out when
the entry has none. Control characters are escaped, so no line steers a terminal either.

Both timestamps are ISO 8601.

- Text uses local time to the millisecond, with its offset from UTC, for reading alongside `journalctl`.
- JSON uses UTC with nine fraction digits, so its stamps sort as text.

### A format of your own

`LogFormat { entry -> line }` builds any other line. `StdoutSink`, `StderrSink` and `FileSink` take it as their
`format`:

```kotlin
import com.fromwau.kern.terminal.escapeControls

val short = LogFormat { entry -> "${entry.level} ${entry.message.escapeControls()}" }
Log.configure { it.copy(sinks = listOf(ConfiguredSink(StderrSink(format = short)))) }
    .onError { error -> println("keeping the old format: $error") }
```

For colour, return styled text from [`kern:terminal`](../terminal/README.md#colour). `level.style` is the colour kern's
own text lines have for that level:

```kotlin
val short = LogFormat { entry -> entry.level.style("${entry.level}") + " ${entry.message.escapeControls()}" }
```

- `StdoutSink` and `StderrSink` write the styles as colour where their `ColorMode` says so. A file, a pipe under `AUTO`
  and any other sink get the text without them. A plain `String` is never coloured.
- Start with the styled piece, or write `plain("text ", styled)`: a string template and a `String` before the `+` drop
  the styles.
- Return the line without its line break. The sink adds that and changes nothing else.
- Keep the call to [`escapeControls()`](../terminal/docs/quoting.md) for text you do not control. It is what stops a
  line break in that text from starting a line that looks like another entry. Line breaks of your own are up to you.
- The line holds only what you put in it. `entry.fields`, `entry.throwable` and `entry.error` are lost unless you write
  them, as [Coming from Logback](docs/coming-from-logback.md#a-pattern-as-code) shows.
- `SinkConfig.timestamp` does not change it.
- When it throws, the sink writes that entry as `TEXT` instead. The throw is written with its stack trace to standard
  error and to the other sinks, once per kind of throw for each sink.

`render(entry)` gives the line of any format, so yours can build on a built-in one: `LogFormat.JSON.render(entry)`.
`LogFormat.TEXT.render(entry)` is styled for its level; `toString()` gives the plain line.

## Pages

| page | what it covers |
|---|---|
| [Fields on every entry](docs/fields.md) | `fields`, the fields of a request, SLF4J's `MDC` |
| [Managing sinks](docs/sinks.md) | what `configure` changes, removing a sink and adding it back, finding one, a function for its entries, built-in sinks |
| [Writing a sink](docs/your-own-sink.md) | a write that hangs, a sink that suspends, one that holds something open, one that logs or closes the logger |
| [Failures](docs/failures.md) | dropped entries, a sink's health, each `SinkError`, the line on standard error |
| [A full memory or stack](docs/full-memory.md) | what a log call, `flush` and `close` do in a program that runs out of either |
| [Flushing and closing](docs/shutdown.md) | a shutdown hook, a crash hook and a command line tool, what `close` and `flush` wait for, report and count |
| [Platform notes](docs/platforms.md) | colour, the console, time zones, Android, iOS |
| [Coming from Logback](docs/coming-from-logback.md) | what takes the place of appenders, levels, patterns and the `MDC`, and what kern does not have |

## License

[Apache-2.0](../LICENSE).
