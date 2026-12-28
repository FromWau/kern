# Coming from Logback

What takes the place of appenders, levels, patterns and the `MDC` when you move from Logback to kern, and what kern
does not have.

Part of [`logger`](../README.md).

## What takes the place of what

| in Logback                                   | in kern                                                                        |
|----------------------------------------------|--------------------------------------------------------------------------------|
| `LoggerFactory.getLogger(Checkout::class.java)` | `Log.tag("Checkout")`                                                       |
| `log.info("paid {}", id)`                    | `log.i("order" to id) { "paid" }`: the value is [a field](../README.md#fields) |
| `log.isDebugEnabled`                         | [`log.takes(LogLevel.DEBUG)`](../README.md#logging)                            |
| `TRACE` to `ERROR`                           | `v`, `d`, `i`, `w`, `e`, and `wtf` above them                                  |
| `logback.xml`                                | [`Log.configure`](sinks.md), in code                                           |
| an appender                                  | a sink                                                                         |
| the root level, `<logger name="..." level="...">` | `level` and [`tags`](../README.md#a-level-per-tag), for each sink on its own |
| a layout or an encoder                       | [`LogFormat.TEXT`, `JSON`](../README.md#line-formats) or [your own](../README.md#a-format-of-your-own) |
| `RollingFileAppender`, by size               | [`FileSink` with `rolling`](../../logger-file/README.md#rolling-by-size)       |
| `AsyncAppender`                              | nothing: every sink has [its own queue](failures.md#a-full-queue) and worker   |
| a filter, or a converter that masks data     | [the function of a `ConfiguredSink`](../README.md#changing-or-skipping-entries) |
| the `MDC`                                    | [`fields { }`](fields.md)                                                      |
| a shutdown hook, `LoggerContext.stop()`      | [`Log.close()`](shutdown.md#before-you-close), in a hook of yours              |
| `ListAppender` in a test                     | [`TestSink`](../../logger-test/README.md)                                      |

## The configuration

A console, a rolling file, and two packages with levels of their own:

```kotlin
val file = FileSink(logs, "app.log", rolling = Rolling(maxBytes = 10_000_000, keep = 5))
val levels = SinkConfig(
    level = LogLevel.INFO,
    tags = mapOf("com.example.db" to LogLevel.DEBUG, "org.apache.http" to LogLevel.WARN),
)
Log.configure { LoggerConfig(listOf(ConfiguredSink(PlatformSink(), levels), ConfiguredSink(file, levels))) }
    .onError { error -> System.err.println("keeping the console alone: $error") }
```

`logs` is a [`Writer`](../../fs/docs/writer.md) on the folder of your logs. Tags are split at dots and the longest that
covers a name counts, as with Logback's logger names. Unlike there, a level belongs to one sink, so the file can take
more than the console.

For an appender that gets one logger alone, with `additivity="false"`, turn the tag on in one sink and off in the other:

```kotlin
Log.configure {
    LoggerConfig(
        listOf(
            ConfiguredSink(app, SinkConfig(tags = mapOf("audit" to LogLevel.OFF))),
            ConfiguredSink(audit, SinkConfig(level = LogLevel.OFF, tags = mapOf("audit" to LogLevel.INFO))),
        ),
    )
}.onError { error -> System.err.println("keeping the old sinks: $error") }
```

To change levels while the program runs, call `configure` again.

## Libraries that log through SLF4J

Replace `logback-classic` with [`logger-slf4j`](../../logger-slf4j/README.md). What your libraries log then reaches the
same sinks, under the logger's name as the tag. Your own code can move over one class at a time, since what it still
logs through SLF4J arrives too. Each of these entries names its thread in the field `thread`, as `%thread` did.

A text line cuts a tag after 35 characters, which can cost a long class name its end. JSON has the whole tag.

## Lines can be dropped

A Logback appender without an `AsyncAppender` makes the log call wait until the line is written. Here every sink has a
queue, and by default a full one drops its least severe entries rather than hold up your app. A burst can cost you lines
that Logback would have written. Give a sink that must have them all a `DropPolicy.Wait`:

```kotlin
val audit = FileSink(Path("audit.log"), drop = DropPolicy.Wait(10.seconds))
```

[A full queue](failures.md#a-full-queue) has the details. A filter or converter runs behind the queue too, so entries it
would skip take up room there.

## The MDC

kern keeps no hidden context. Values that Logback took from the `MDC` you pass in the call or give to a logger with
`fields { }`, so the code shows where they come from. For the values of a request, a
[context parameter](fields.md#fields-of-a-request) saves you from passing a logger around. While a framework still fills
the `MDC`, [read it in the block](fields.md#fields-from-the-mdc).

## A pattern as code

There is no pattern language. A `LogFormat` builds the line instead. For `%highlight`, put the piece in
`entry.level.style(...)`, as [a format of your own](../README.md#a-format-of-your-own) shows.

```kotlin
import com.fromwau.kern.terminal.escapeControls

val line = LogFormat { entry ->
    val fields = entry.fields.entries.joinToString("") { (val key, val value) -> " $key=$value" }
    val error = entry.error?.let { " error=$it" }.orEmpty()
    val start = "${entry.timestamp} [${entry.level}] ${entry.tag}"
    val first = "$start: ${entry.message}$fields$error".escapeControls()
    val trace = entry.throwable?.stackTraceToString()?.trimEnd()?.escapeControls(keepLayout = true)
    if (trace == null) first else "$first\n${trace.prependIndent("    ")}"
}
```

- Logback adds the stack trace by itself. Here nothing you leave out is written, so keep `throwable` and `error`.
- Keep `escapeControls()` too. It stops a line break in a message or an exception from starting a line that looks like
  another entry. It also writes each backslash as two, so `C:\logs` is logged as `C:\\logs`: change the searches and
  alerts that look for a backslash.

It runs on the sink's worker, so it cannot ask for the thread that logged. Entries that come through
`logger-slf4j` have it as a field already. Add it to your own where you need it:

```kotlin
val log = Log.tag("Checkout").fields { "thread" to Thread.currentThread().name }
```

## What kern does not have

- **Compressed log files.** Let [logrotate](../../logger-file/README.md#rotation-and-deletion) do both the rotation and
  the compression.
- **Rolling by day or hour.** `rolling` goes by size alone. logrotate rolls by time.
- **A pattern language** such as `%d %-5level %logger - %msg%n`.
- **A configuration file**, and with it a reload when that file changes. Read your own file and call `configure`.
- **The caller's class, method and line** in an entry. The thread's name is only in entries that come through
  `logger-slf4j`.
- **Markers.** `logger-slf4j` keeps those of a library as the field `marker`: a name, or a list of names when the call
  has several. Of nested markers it keeps the outer one. So a filter for one marker has to look into a list too.
  Give audit lines a tag of their own instead, as in [the configuration](#the-configuration): a sink's `tags` keep other
  lines out of its queue, while a `transform` runs behind it, so lines it skips can crowd out the ones you want. Where
  you cannot change the old calls, give that sink `drop = DropPolicy.Wait(max)`, and a log call may wait for up to `max`.
- **A root logger whose level the others inherit.** The tag `ROOT` is one like any other. Set the sink's `level`.
- **Sinks for mail, syslog, sockets or a database.** [Write one](../README.md#a-sink-of-your-own).
