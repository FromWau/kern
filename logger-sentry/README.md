# logger-sentry

## Quick start

Sentry shows you the errors your users hit, with the trail of what led up to them. `SentrySink` gets your
[`kern:logger`](../logger/README.md) entries there without a second logging API. It sends each entry to Sentry as an
event, a breadcrumb and a log, each from a level of its own. It goes through the
[Sentry Kotlin Multiplatform SDK](https://docs.sentry.io/platforms/kotlin-multiplatform/) your app initialises.

```kotlin
implementation("com.fromwau.kern:logger-sentry:$kernVersion")
implementation("io.sentry:sentry-kotlin-multiplatform:0.30.0")
```

```kotlin
import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.sentry.SentrySink
import com.fromwau.kern.result.*
import io.sentry.kotlin.multiplatform.Sentry

fun main() {
    Sentry.init { options ->
        options.dsn = "https://<key>@<org>.ingest.sentry.io/<project>"
        options.logs.enabled = true
    }
    Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(SentrySink())) }
        .onError { error -> Log.tag("App").w(error) { "not logging to Sentry" } }

    Log.tag("Checkout").e("order" to 1042) { "payment failed" }   // an issue in Sentry, a breadcrumb and a log

    Log.close().onError { error -> println("log entries lost: $error") }
    Sentry.close()
}
```

`onError` comes from [`kern:result`](../result/README.md#consuming-one).

**Targets:** JVM, Android, linuxX64, js, wasmJs. A release also has linuxArm64, mingwX64, macosArm64,
and iOS, tvOS and watchOS with their simulators, but not watchosDeviceArm64, which Sentry's own library lacks. Sentry
only sends from Android, the JVM and Apple's platforms. See [where it sends](#where-it-sends).

The rest of this page covers where Sentry sends, the three destinations, grouping into issues, consent and
testing.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:logger-sentry:$kernVersion")
    implementation("io.sentry:sentry-kotlin-multiplatform:0.30.0")
}
```

- kern is built and tested against the Sentry version shown.
- KMP consumers put both in `commonMain`.
- `kern:logger` comes along as `api`.
- The Sentry SDK comes along at runtime only, so declare it yourself to call `Sentry.init`. Gradle uses the newer of
  your version and kern's.
- Needs what [every kern module needs](../README.md#requirements).

## Where it sends

Sentry's SDK sends from Android, the JVM and Apple's platforms. On Linux and Windows native, js and wasmJs it does nothing.
`SentrySink.sendsHere` says whether it sends on this target.

On Apple's platforms the SDK calls Sentry's Apple framework, which your app must link. kern does not bring it:
[Sentry's guide](https://docs.sentry.io/platforms/kotlin-multiplatform/) says how to add it. kern compiles this module
for Apple but runs none of its tests there.

Add the sink only while Sentry runs, as [consent](#consent) shows. Then nothing fails.

Otherwise every write of an entry that reaches a destination fails, carrying `SentryError.NotEnabled`:

- Until `Sentry.init` has run and after `Sentry.close()` with `SinkError.Dropped`, so `Retry` waits for Sentry to start.
- On a target where Sentry does nothing with `SinkError.Rejected`, which `Retry` does not wait for.

With the default `onFailure`, and on such a target with any:

- Those entries are dropped and counted in `health.dropped`, so a flush or close reports them as lost.
- If entries were dropped, the logger's own `WARN` entry comes before the sink's first write after Sentry starts:
  `dropped N entries this sink did not take, logged ...`. By default it goes out as a breadcrumb and a log.

## The three destinations

Not every log line deserves an issue in Sentry, so each destination has a level of its own.
`SentrySink(name, events, breadcrumbs, logs, tags, user, onFailure, capacity, drop)` sends an entry to every
destination whose level it reaches.

Nothing is required. The defaults:

- `name` is `sentry`, `tags` is empty and `user` is null.
- `capacity` is 10,000 and `drop` is `DropPolicy.LeastSevere`.
- `onFailure` is `SinkFailure.Drop(backoff = Duration.ZERO)`, so the first entry after `Sentry.init` goes out.

| destination   | default | an entry becomes                                                       |
|---------------|---------|------------------------------------------------------------------------|
| `events`      | `ERROR` | an issue: its throwable as the exception, or without one its message   |
| `breadcrumbs` | `INFO`  | a breadcrumb, part of the trail Sentry attaches to the next event      |
| `logs`        | `INFO`  | an entry in Sentry Logs                                                |

- `OFF` sends none.
- So by default an `ERROR` entry is an event, a breadcrumb and a log. An `INFO` entry is a breadcrumb and a log.
- Logs reach Sentry only when your app sets `options.logs.enabled = true`. Without it, the log is skipped without an
  error.
- The sink's `SinkConfig` comes first. An entry that its `level` and `tags` do not let in reaches none of the three.
- An entry below all three levels is written without sending anything, whether Sentry runs or not.

A [level per tag](../logger/README.md#a-level-per-tag) in the `SinkConfig` lets entries in to the sink, and the three
levels then apply to every tag alike. So for `DEBUG` breadcrumbs from one tag alone, lower both:

```kotlin
val sentry = SentrySink(breadcrumbs = LogLevel.DEBUG)
val config = SinkConfig(level = LogLevel.INFO, tags = mapOf("Checkout" to LogLevel.DEBUG))
Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(sentry, config)) }
    .onError { error -> Log.tag("App").w(error) { "not logging to Sentry" } }
```

The `tags` of `SentrySink` are something else: the [fields an event carries as Sentry tags](#on-a-server).

To keep personal data out of Sentry, see [masking](#masking-personal-data).

[What an entry becomes](docs/what-an-entry-becomes.md) says where each part of an entry lands on each destination.

## Masking personal data

An entry is masked in two places, so that Sentry still gets its exception. The sink's
[function](../logger/README.md#changing-or-skipping-entries) masks what you logged, and leaves the throwable alone:

```kotlin
private val email = Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+")

private fun String.masked(): String = replace(email, "<email>")

val sentry = ConfiguredSink(SentrySink()) { entry ->
    entry.copy(
        message = entry.message.masked(),
        fields = entry.fields.mapValues { (val value) ->
            if (value == null || value is Number || value is Boolean) value else value.toString().masked()
        },
    )
}
```

On Android and the JVM, Sentry's own hooks then mask the text of each exception and its causes:

```kotlin
Sentry.initWithPlatformOptions { options ->
    options.dsn = "https://<key>@<org>.ingest.sentry.io/<project>"
    options.logs.isEnabled = true
    options.setBeforeSend { event, _ ->
        event.exceptions?.forEach { it.value = it.value?.masked() }
        event
    }
    options.logs.setBeforeSend { log ->
        val text = log.attributes?.get("exception.message")?.value as? String
        if (text != null) {
            log.setAttribute("exception.message", SentryLogEventAttributeValue("string", text.masked()))
        }
        log
    }
}
```

- The exception keeps its type, causes and stack trace, so Sentry still groups by its stack.
- The first hook also masks what never passes through kern, such as a crash that Sentry reports by itself.
- A typed error can hold personal data too. The function in
  [the logger's README](../logger/README.md#changing-or-skipping-entries) shows how to mask one.
- **On Apple** the multiplatform SDK ignores what its `beforeSend` changes on an exception. Use the whole function from
  the logger's README there: it moves the trace into the message as masked text, and Sentry gets no exception.

## Grouping into issues

Sentry groups events into issues. On Android and the JVM the sink sets each event's fingerprint, so Sentry groups it
into the right issue:

| the entry has     | fingerprint                   |
|-------------------|-------------------------------|
| a throwable       | none, Sentry groups by its stack |
| a `ResultError`   | `[tag, error.type]`, whatever the message |
| neither           | `[tag, message]`              |

Without a fingerprint, an event with no throwable carries a thread dump with no frames of your app. Sentry then
merges unrelated errors into one issue.

On Apple the multiplatform SDK has no way for the sink to set a fingerprint, so set it in your own options:

```kotlin
Sentry.init { options ->
    options.dsn = "https://<key>@<org>.ingest.sentry.io/<project>"
    options.beforeSend = { event ->
        val tag = event.getTag("tag")
        val group = event.getTag("error.type") ?: event.message?.formatted
        if (tag != null && group != null && event.exceptions.isEmpty()) {
            event.fingerprint = mutableListOf(tag, group)
        }
        event
    }
}
```

The message is the issue's title.

- For a typed error, name the failure in the message, such as "payment declined". Or search by the `error.type` tag.
- Without a typed error the message also names the issue, so keep it constant and put the values in fields:

```kotlin
Log.tag("Sync").e("fileId" to id) { "sync of $id failed" }   // one issue per file
Log.tag("Sync").e("fileId" to id) { "sync failed" }          // one issue; the id is a field
```

`error.type` names the error by its class, below its package: `PaymentError.Declined` for
`com.example.PaymentError.Declined("51")`. So cases of the same name in two hierarchies land in separate issues.

- The package is the leading names that start with a lowercase letter, as Kotlin's naming conventions have it.
- A local class is named by its simple name, and an anonymous object is `ResultError`.
- On JS, where Kotlin keeps no package or enclosing class at run time, the name is the simple name, `Declined`.
- Renaming a class or moving it into another class renames its issue. Moving it to another package does not.

On Android, R8 renames classes, so without a rule `error.type` becomes a name like `c`. This rule keeps the name of
every class that implements `ResultError`, directly or through a sealed interface:

```
-keepnames class * implements com.fromwau.kern.result.ResultError
```

R8 may still remove an enclosing class that nothing else uses, `PaymentError` for instance. The nested name stays
`PaymentError.Declined`. A local class or an anonymous object is then named by where it is declared, such as
`CheckoutKt.pay.1`.

[Size limits](docs/size-limits.md) says how much of an entry each destination keeps and what is cut first.

## Breadcrumbs and your own events

Breadcrumbs show what led up to an event. A breadcrumb exists once the sink has written its entry,
on the sink's own worker. An error logged through kern carries every earlier breadcrumb.

Before your own `Sentry.capture*`, flush so the trail is complete:

```kotlin
Log.flush(1.seconds).onError { error -> Log.tag("App").w(error) { "breadcrumbs lost" } }
Sentry.captureException(e)
```

Sentry's own uncaught-exception handler does not flush the logger, so the event it sends may miss the last lines
still queued. Set a handler of your own after `Sentry.init`. It flushes, then lets Sentry's report the crash:

```kotlin
val sentrys = Thread.getDefaultUncaughtExceptionHandler()
Thread.setDefaultUncaughtExceptionHandler { thread, thrown ->
    Log.flush(2.seconds).onError { error -> System.err.println("log entries lost: $error") }
    sentrys?.uncaughtException(thread, thrown)
}
```

Do not log the exception there while a `SentrySink` is configured. The sink would send it as a handled error, and Sentry
then discards its own crash event as a duplicate.

Removing or closing the sink leaves the trail as it is, so a reload that replaces the sink with a new instance
keeps it. `SentrySink.clearBreadcrumbs()` clears it:

| platform     | the sink's breadcrumbs go to | `clearBreadcrumbs()` clears                                       |
|--------------|------------------------------|-------------------------------------------------------------------|
| JVM, Android | Sentry's global scope        | only that scope. Breadcrumbs your app adds with Sentry's API stay |

Two `SentrySink`s that both take a level add each breadcrumb twice.

Keep the same `SentrySink` object across a reload. It keeps its queue and takes its new `SinkConfig`, as
[kern:logger](../logger/docs/sinks.md#what-configure-changes) describes.

A new instance instead brings a queue of its own, up to `capacity` entries, and a removed one drains beside it. The
trail keeps the order breadcrumbs were added in, so while a removed sink still writes its backlog, its lines and the
new sink's interleave.

## On a server

A server handles many users at once, so it matters which scope an event takes its user and tags from.

On the JVM Sentry gives each thread its own scope. The sink captures each event and log on a fresh copy of Sentry's
root scope instead, so what your app set there reaches the sink's events and logs. What your app set on another
thread, such as the scope of a request, does not.

On a sentry-java without the API this needs, the sink uses the scope of its own thread instead. It says so once on
stderr:

```
kern.logger.sentry: this sentry-java has no Sentry.forkedRootScopes (NoSuchMethodError); events and logs now use the current thread's scope
```

To give the sink's events one user for the whole app:

| platform       | set the user                                                                               |
|----------------|--------------------------------------------------------------------------------------------|
| JVM            | on Sentry's global scope, with sentry-java's own API, or with `Sentry.setUser` on the thread that called `Sentry.init` |
| Android        | with `Sentry.setUser` from any thread: Sentry keeps one scope for the whole app there      |

```kotlin
io.sentry.Sentry.configureScope(ScopeType.GLOBAL) { scope ->
    scope.user = io.sentry.protocol.User().apply { id = userId }
}
```

That snippet is sentry-java's API, so it compiles only in JVM and Android code. Shared code needs your app's own
`expect`/`actual`. Here is a sketch of such app code:

```kotlin
expect fun setAppUser(id: String?)                        // commonMain
actual fun setAppUser(id: String?) = io.sentry.Sentry.configureScope(ScopeType.GLOBAL) { scope ->
    scope.user = id?.let { io.sentry.protocol.User().apply { this.id = it } }
}                                                          // jvmMain
actual fun setAppUser(id: String?) = Sentry.setUser(id?.let { User(id = it) })  // androidMain, appleMain
```

On the JVM, `Sentry.setUser` on any other thread reaches only what that thread captures itself. For a user or other
values per request, pass them as fields. Then name the ones an event should carry:

```kotlin
SentrySink(tags = setOf("tenant"), user = "userId")

Log.tag("Checkout").e(failure, "tenant" to tenant, "userId" to userId) { "checkout failed" }
```

- The event then carries the tag `tenant` and the user id.
- The log carries the same id as its `user.id`, so both name the same user.
- The fields still go to the extras, the breadcrumb and the log.

On the JVM the breadcrumb trail is in the global scope, shared by every request, so a multi-tenant server should set
`breadcrumbs = LogLevel.OFF`, or accept that every event carries other requests' lines.

### Details: promoted fields

- The user id is the field's text as logged, never cut.
- A promoted tag reads as the event's extra does. Then it is cut to Sentry's 200-character limit for a tag value,
  ending in `…`.
- A field whose value is null adds neither.
- Without the field, the event and the log keep the user Sentry's scope gives them.

## Consent

Many apps may send crash reports only after the user agrees. With kern, consent is adding and removing the sink,
not a setting on it:

```kotlin
fun grantConsent(dsn: String) {
    if (!SentrySink.sendsHere || crashReporting) return
    Sentry.init {
        it.dsn = dsn
        it.logs.enabled = true
    }
    Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(SentrySink())) }
        .onError { error -> Log.tag("App").w(error) { "not logging to Sentry" } }
}

fun revokeConsent() {
    Log.configure { c -> c.copy(sinks = c.sinks.filterNot { it.sink is SentrySink }) }
        .onError { error -> Log.tag("App").w(error) { "still logging to Sentry" } }
    val flushed = Log.flush(5.seconds)
    if (flushed != Ok(Flushed.FullyWritten)) Log.tag("App").w { "revoke left $flushed" }
    SentrySink.clearBreadcrumbs()
    io.sentry.Sentry.configureScope(ScopeType.GLOBAL) { it.user = null }   // JVM and Android: sentry-java API
    Sentry.close()
}

val crashReporting: Boolean get() = Log.sinks.value.any { it.sink is SentrySink }
```

With the sink present only while Sentry runs, nothing fails before consent. A second grant changes nothing.

Lines logged before consent are not sent. An app that wants them calls
[`Log.holdUntilConfigured()`](../logger/README.md#holding-startup-entries) at startup. It ends the hold with
`Log.flush()` once the user has decided.

**What the revoke does.**

- A removed sink takes no new entries, but still writes what it had queued. The flush waits for that, so what was
  logged under consent goes out before `Sentry.close()`, and no later flush or close reports it as lost.
- So entries logged before the revoke are still sent after it. When not even those may leave, drop them as
  [Stopping a sink at once](../logger/docs/sinks.md#stopping-a-sink-at-once) shows for a sink whose code is not yours.
- After the flush, `SentrySink.clearBreadcrumbs()` clears the trail, so after a new grant, events carry none from
  before the revoke.
- On the JVM a user your app set on Sentry's global scope outlives `Sentry.close()`. Without the line that clears
  it, every event after a new grant still carries the old user.
- That line is sentry-java's API. In shared code, put it behind your app's own `expect`/`actual`, as
  [On a server](#on-a-server) sketches.

### Details: a flush that does not finish

A flush that runs out of time returns `Ok(Flushed.StillQueued(...))`, not an error. What it still held is dropped
when Sentry closes. The logger reports that once, as the removed sink is done, so pick a timeout that fits what your
app logs. More than five seconds gain nothing: that is
[all the time a removed sink has](../logger/docs/sinks.md#removing-a-sink) to write.

Once a sink has lost an entry, such as in a flood that filled its queue, the flush can return
`Err(FlushError.Lost(...))` instead, also when that was long before the revoke. The recipe's check warns in both cases.

A close may then also list `Dropped(NotEnabled)`. That is the logger's own warning about those entries, which
reached the sink after Sentry had closed.

### Sharp edges: what survives a revoke

- On Android, `Sentry.init` builds fresh root scopes, so a user set with `Sentry.setUser` is gone after a new grant.
  One on the global scope stays, as on the JVM.
- Android also saves the scope to disk. It fills an ANR or a native crash from an earlier run, reported after a
  restart, with the user saved there. Whether a revoke clears that file is not verified.

## At exit

The sink never inits or closes Sentry. That is your app's job. Close the logger first, then Sentry:

```kotlin
Log.close(5.seconds).onError { error -> System.err.println("log entries lost: $error") }
Sentry.close()
```

Closed the other way round, Sentry is gone before the sink has written its last entries. They then fail with
`NotEnabled`.

## Testing what reaches Sentry

A test should check what Sentry would receive without sending anything. On the JVM, init with
`Sentry.initWithPlatformOptions` to get sentry-java's `SentryOptions`, whose events carry their extras. Then record
what the sink sends:

```kotlin
io.sentry.Sentry.getGlobalScope().clearBreadcrumbs()
io.sentry.Sentry.getGlobalScope().user = null
Sentry.initWithPlatformOptions { options ->
    options.dsn = "https://key@127.0.0.1/1"
    options.logs.isEnabled = true
    options.setBeforeSend { event, _ ->
        events += event
        null
    }
    options.setBeforeBreadcrumb { breadcrumb, _ ->
        breadcrumbs += breadcrumb
        breadcrumb
    }
    options.logs.setBeforeSend { log ->
        logs += log
        null
    }
}
```

- Returning `null` keeps an event or a log from being sent.
- Return the breadcrumb, or the events captured after it lose it from their trail.
- `Sentry.close()` keeps the global scope's breadcrumbs and user, and the next `init` replays the breadcrumbs, so
  clear both before each init, as the first two lines do.
- Sentry is one global per process, so these tests must not run in parallel, and each closes Sentry before the next
  starts.

## Pages

| page | what it covers |
|---|---|
| [What an entry becomes](docs/what-an-entry-becomes.md) | where each part of an entry lands, levels, field values |
| [Size limits](docs/size-limits.md) | each destination's budget, what is cut first, the keys the sink sets |

## License

[Apache-2.0](../LICENSE).
