# Platform notes

Colour, the console, time zones, Android and iOS: what differs from one platform to the next.

Part of [`logger`](../README.md).

**Colour.** `StdoutSink` and `StderrSink` take a `ColorMode`, and `PlatformSink` uses `AUTO`. `AUTO` colours a line when
the stream is a terminal, unless `NO_COLOR`, `FORCE_COLOR` and the rest say otherwise. The rules are
[`kern:terminal`'s colour rules](../../terminal/README.md#colour), so a CLI and its logger agree.

`ALWAYS` colours a pipe too, which CI logs usually want, and colours under `NO_COLOR` as well. `NEVER` never colours.
Each stream is asked on its own, so `app 2>err.log` stays plain while standard output is a terminal. `TEXT` is coloured,
`JSON` is not, and [a format of your own](../README.md#a-format-of-your-own) is as you style it. A log file never is.

**The JVM** asks each stream on its own on Linux, and on macOS with JDK 22 or newer and native access. Elsewhere it can
only ask whether stdin and stdout are both terminals, so there standard output is coloured only when stdin is a terminal
too, and standard error only under `FORCE_COLOR`.

Console lines go to the process's own file descriptors, so `System.setOut` does not capture them. Test what you log with
a [`TestSink`](../../logger-test/README.md).

`logger` itself needs no flag for native access. [`logger-file`](../../logger-file/README.md#platform-notes) does.

**Windows.** On the JVM on Windows the console is switched to neither virtual-terminal processing nor UTF-8.

**A closed pipe ends a native process.** On Linux, the reader of a pipe can go away (`app | head -1`). The
next console line then ends the process with `SIGPIPE`. To keep running, call
[kern:process](../../process/README.md#writes-to-a-closed-pipe)'s `handleWriteSignals()` at the start of `main`. The
console sink then fails with `SinkError.Dropped`, carrying a `WriteError`, and the other sinks keep every entry.

Each console sink holds its own handle on its stream. Once a write to it fails, that sink drops every entry until it is
closed. It writes the next entry after the close to the stream again.

**Signal handlers on native.** Do not log from one: it can hang the program. The handler interrupts whatever its thread
was doing, and where that was a log call, it waits for a lock that only the interrupted call can give back. Set a flag
in the handler, and log from ordinary code that looks at it.

**Time zone.** Each sink looks up the local zone once, on its first entry, whatever its format. A
`LogFormat.TEXT.render(entry)` you call yourself looks it up once for the whole process.

- On Linux the C library supplies it, so `TZ` means what it means to `date`, daylight saving rules included.
- The JVM reads `TZ` its own way.
- A zone that cannot be named gives UTC.

**Android.** Logcat stamps its own time and level, so `PlatformSink` gives it the message, fields and error, and ignores
`Timestamp`. `WTF` is logged at `ASSERT`, without calling `Log.wtf`, which can end the process. Logcat cuts an entry off
after about 4,000 bytes, so a longer one is written as several with the same tag and level, split at line breaks where
possible. Add a [`FileSink`](../../logger-file/README.md) to get JSON on Android.

**iOS.** `PlatformSink` writes to the unified log, which Xcode and Console.app show. An entry has your app's bundle
identifier as its subsystem and the tag as its category. The system stamps the time itself, so `Timestamp` changes
nothing. The unified log cuts an entry off after about 1,000 bytes, so a longer one is written as several, as on Android.

| `LogLevel`         | in the unified log |
|--------------------|--------------------|
| `VERBOSE`, `DEBUG` | debug              |
| `INFO`             | info               |
| `WARN`             | default            |
| `ERROR`            | error              |
| `WTF`              | fault              |

- The text is marked public, so a release build shows it too instead of `<private>`. Mask
  [personal data](../README.md#changing-or-skipping-entries) yourself.
- `StdoutSink` and `StderrSink` do not exist there, so common code that names one does not compile for iOS.
- [`FileSink`](../../logger-file/README.md), [`SentrySink`](../../logger-sentry/README.md) and sinks of your own do.
  `SentrySink` sends from there once your app
  [links Sentry's Apple framework](../../logger-sentry/README.md#where-it-sends).

A macOS app logs the same way. A macOS command line tool has standard output as its `PlatformSink`, and both console
sinks.

**Logs that keep entries apart.** Logcat, and the unified log in an Apple app, store each entry on its own with its tag
and level. So `PlatformSink` hands them the text as it was logged, with nothing indented or escaped. Everywhere else,
the browser's console included, it writes a [text line](../README.md#line-formats).
