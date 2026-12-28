# logger-slf4j

## Quick start

Many JVM libraries log through [SLF4J](https://www.slf4j.org). Add this module, and what they log reaches the sinks of
your [`kern:logger`](../logger/README.md) `Log`, next to your own entries. There is nothing to call.

**Targets:** JVM, Android.

```kotlin
runtimeOnly("com.fromwau.kern:logger-slf4j:$kernVersion")
```

A library then logs as it always did:

```kotlin
val log = LoggerFactory.getLogger("com.example.db.Pool")   // in the library
log.info("{} started with {} connections", "main", 10)
```

```
2026-08-11T14:34:56.789+02:00 INFO    com.example.db.Pool - main started with 10 connections thread=main
```

The rest of this page covers the setup, what an entry holds, levels, the `MDC`, SLF4J's warnings and R8.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    runtimeOnly("com.fromwau.kern:logger-slf4j:$kernVersion")
}
```

- In a multiplatform project, put it in the dependencies of `jvmMain` and `androidMain`.
- `runtimeOnly` is enough. SLF4J finds the module by itself, and the module has no API.
- It is a provider for SLF4J 2.0 and brings `slf4j-api` 2.0 along at runtime. A library built against SLF4J 1.7 works
  with that too.
- An app that runs on the module path needs the JVM flag `--add-modules ALL-MODULE-PATH`. Without it the first
  `LoggerFactory.getLogger` throws `NoClassDefFoundError`.
- It logs to the global `Log`, not to a `Logger()` of your own.
- Needs what [every kern module needs](../README.md#requirements).

## What an entry holds

```kotlin
MDC.put("request", "r1")
log.atWarn().addMarker(MarkerFactory.getMarker("SLOW")).addKeyValue("ms", 1200).log("query took long")
```

```
2026-08-11T14:34:56.789+02:00 WARN    com.example.db.Pool - query took long request=r1 marker=SLOW ms=1200 thread=http-7
```

| SLF4J                             | in the `LogEntry`                                                               |
|-----------------------------------|---------------------------------------------------------------------------------|
| the logger's name                 | `tag`, as given: for a class its full name, `com.example.db.Pool`               |
| the message and its `{}` arguments | `message`, formatted by SLF4J on the thread that logs; `null` for a null message |
| a throwable as the last argument  | `throwable`                                                                     |
| `addKeyValue`                     | a field for each, with its value as passed                                      |
| a marker                          | the field `marker`: its name, or a list when the call has several               |
| the `MDC` of the thread           | a field for each value                                                          |
| the thread's name                 | the field `thread`; none for a thread without a name                            |

- **The field `thread` can be left out for a sink** by the sink's
  [`transform`](../logger/README.md#changing-or-skipping-entries): `{ it.copy(fields = it.fields - "thread") }`.
- **Of nested markers only the outer one's name is kept.** Markers added to it with `add` are left out.

When two of them have the same key, a key-value pair wins over the marker, and the marker over the `MDC`. The name of the
thread gives way to a `thread` from any of them.

An argument whose `toString()` throws is written as `[FAILED toString()]`, and SLF4J prints the stack trace to standard
error. A marker whose `getName()` throws costs the entry its fields: it has `fields=<fields threw ...>` instead, and
the throw is reported [as the logger reports any](../logger/README.md#logging).

A key-value pair is turned into text when a sink writes the entry, as [any field](../logger/README.md#fields) is.

## Levels

| SLF4J   | kern      |
|---------|-----------|
| `TRACE` | `VERBOSE` |
| `DEBUG` | `DEBUG`   |
| `INFO`  | `INFO`    |
| `WARN`  | `WARN`    |
| `ERROR` | `ERROR`   |

Nothing arrives as `WTF`, so a sink at `WTF` gets no entry from SLF4J.

Your sinks decide what is logged, by their [levels and tags](../logger/README.md#a-level-per-tag). A tag covers the
packages and classes below it:

```kotlin
val config = SinkConfig(
    level = LogLevel.INFO,
    tags = mapOf("com.example.db" to LogLevel.DEBUG, "com.example.http" to LogLevel.WARN),
)
Log.configure { it.copy(sinks = listOf(ConfiguredSink(PlatformSink(), config))) }
    .onError { error -> Log.tag("App").w(error) { "keeping the old levels" } }
```

- `isDebugEnabled` and its siblings say whether some sink takes that level for that name right now. A message that no
  sink takes is not formatted.
- A change through `Log.configure` applies to every SLF4J logger at once, those made earlier included.
- A nested class has a `$` in its name, `com.example.db.Pool$Worker`. The tag of its package covers it, but
  `com.example.db.Pool` does not, since tags are split at dots.
- SLF4J's root logger is an ordinary logger with the tag `ROOT`. For all other tags, set the sink's `level`.
- During a [hold](../logger/README.md#holding-startup-entries) every level counts as enabled. Libraries then log their
  `TRACE` and `DEBUG` lines too, and these take up room among the 1024 entries a hold keeps.

## The MDC

This module holds the values of SLF4J's `MDC`, for each thread on its own. It adds them to what is logged through SLF4J.
To have them on your own entries too, [read them in `fields { }`](../logger/docs/fields.md#fields-from-the-mdc).

- A new thread starts with an empty `MDC`. Hand values over with `MDC.getCopyOfContextMap()` and `MDC.setContextMap()`.
- `MDC.getCopyOfContextMap()` returns null when no value is set.
- A value may be null.
- Values from `MDC.pushByKey` become a field with the list, the last pushed first. A value `put` under the same key
  replaces that field.
- `MDC.clear()` removes the values pushed by key too.

**Start SLF4J before your threads do.** SLF4J starts at its first use. While one thread starts it, the `MDC` of the
others is a temporary one, and what they put there is gone once the start is over. So when a server's first requests
come all at once, their entries can lack the request's id to the end. That is SLF4J's own doing, and Logback has it too.
Use SLF4J once at the start of `main`, with `org.slf4j:slf4j-api` among your `implementation` dependencies:

```kotlin
LoggerFactory.getILoggerFactory()
```

## Sinks that send over the network

A sink may use a library that logs through SLF4J, such as an HTTP client. What the library logs on the thread of the
sink's `write` goes to the other sinks and never back to that sink. Two cases go round in circles, since each entry
sent makes a new one:

- The library logs on a thread of its own.
- Two sinks each use such a library, so each gets what the other's logs.

Turn the library's tag off for the sink that uses it. The other sinks still get those entries:

```kotlin
val config = SinkConfig(tags = mapOf("com.example.http" to LogLevel.OFF))
Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(uploads, config)) }
    .onError { error -> Log.tag("App").w(error) { "not uploading logs" } }
```

## What SLF4J prints

SLF4J writes notes of its own to standard error:

| it prints                                          | what it means and what to do                                              |
|----------------------------------------------------|---------------------------------------------------------------------------|
| `No SLF4J providers were found.`                   | This module is not on the runtime classpath, and SLF4J drops every line. Add it to the module that builds your app. |
| `Class path contains multiple SLF4J providers.`    | Another one, such as `logback-classic` or `slf4j-simple`, is there too. SLF4J takes the first it finds, which may be either. Exclude the other. |
| `A number (3) of logging calls during the initialization phase have been intercepted and are now being replayed.` | Several threads used SLF4J first at the same moment. These entries arrive with the time they were logged, but without the `MDC`. Nothing to do. |
| `Temporary mdcAdapter given by SubstituteServiceProvider.` | A thread used the `MDC` while another was starting SLF4J. What it put there can be missing from all its entries until it is put again. [Start SLF4J first](#the-mdc). |
| `Attempting to load provider "..." specified via "slf4j.provider" system property` | You named the provider with `-Dslf4j.provider`, and SLF4J takes that one. Nothing to do. |

To find who brings the other provider, run `./gradlew dependencies --configuration runtimeClasspath`. Then exclude it:

```kotlin
configurations.runtimeClasspath {
    exclude(group = "ch.qos.logback", module = "logback-classic")
}
```

If you cannot exclude it, name this one when you start the JVM:
`-Dslf4j.provider=com.fromwau.kern.logger.slf4j.KernServiceProvider`.

## Android and R8

The library brings the one keep rule it needs. R8 renames the classes of libraries, though, and a logger named by its
class then has the new name as its tag, such as `j.a`. To keep the names your `tags` rely on, add a rule to your app:

```
-keepnames class com.example.db.**
```

## License

[Apache-2.0](../LICENSE).
