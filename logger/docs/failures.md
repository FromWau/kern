# Failures

What a failed write leads to, how a full queue drops entries, how to watch a sink's health and what each
`SinkError` means. The [README](../README.md#failures) has the `onFailure` table.

Part of [`logger`](../README.md).

## Drop and Retry

- Under `Drop` the sink is not called while the backoff runs, so a sink that times out on every call cannot slow
  anything down.
- Under `Retry` later entries wait in line behind the failed one. A flush or close makes the sink try again at once.

## A full queue

Each sink queues up to `capacity` entries, 10,000 by default. When the queue is full, `drop` decides which entry gives
way:

- `DropPolicy.LeastSevere`, the default, gives up the oldest of the least severe entries waiting, so an `ERROR`
  outlives a flood of `DEBUG`. An arriving entry less severe than every waiting one is itself dropped.
- `DropPolicy.Oldest` gives up the oldest entry whatever its level. It keeps the most recent context.
- `DropPolicy.Newest` gives up the arriving entry. It keeps the lead-up to the failure.
- `DropPolicy.Wait(max)` makes the log call wait for room, for at most `max`. Then it drops as `LeastSevere` does.

The entries that stay are written in the order they were logged.

### Waiting for room

Choose `Wait` where a slower app is better than a missing line, such as an audit log or a batch job:

```kotlin
val audit = LogSink("audit", drop = DropPolicy.Wait(max = 200.milliseconds)) { entry, _ ->
    store.append(entry.message)
    Ok(Unit)
}
```

The log call then blocks its thread, so do not use `Wait` for a sink your main thread logs to. `configure` refuses a
`max` that is negative or infinite.

A call first queues the entry for every sink that has room, and then waits for the full ones all at once. So it blocks
for the longest `max` among them at most, and no other sink gets the entry late.

A sink that hangs does not cost a wait per line. Once a call has waited `max` in which the sink took nothing, later
calls drop at once, until the sink takes an entry again. Each thread already waiting by then still waits out its own
`max`, so with many threads logging, each can wait once.

Some calls never wait, since the sink could be waiting for them. They drop as `LeastSevere` does at once:

- a log call from inside a sink's `write` or `close`,
- the replay that ends a hold,
- any call on JS and Wasm, where a thread cannot wait,
- a call on an interrupted JVM thread, or one interrupted while it waits. The thread keeps its interrupt.

The logger cannot see every way back to itself. When a sink's `write` needs a lock your code holds while it logs, the
call waits its whole `max`.

### The warning in the log

Once the sink takes a write again after dropping entries, a warning in their place says how many and when:

```
2026-08-11T14:05:40.112+02:00 WARN    kern.logger - dropped 312 entries this sink did not take, logged between 2026-08-11T12:02:11.034Z and 2026-08-11T12:05:40.101Z dropped=312
```

The warning is logged at `WARN` with the tag `kern.logger`. It carries the count in its field `dropped`, a `Long`.

- It reaches the sink that dropped the entries whatever that sink's level and `tags`, so a crash reporter at `ERROR`
  sees it too.
- A sink gets at most one such warning a second. Drops in between add to the next warning's count.
- A close writes a warning that is still pending.

## Watching a sink's health

Each sink keeps a running count of what it lost and how often it failed, so a screen can warn the user when
logging breaks.

```kotlin
Log.sinks.value.forEach { sink ->
    scope.launch {
        var known = 0L
        sink.health.collect { health ->
            val since = health.failingSince
            if (since != null) {
                showBanner("${sink.name} has failed since $since: ${health.lastError}")
            } else if (health.dropped > known) {
                showBanner("${sink.name} lost ${health.dropped - known} entries")
            }
            known = health.dropped
        }
    }
}
```

Look at `dropped` as well as `failingSince`: a sink that is only too slow drops entries from its full queue, and never
fails.

| field          | what it holds                                                                 |
|----------------|-------------------------------------------------------------------------------|
| `dropped`      | entries the sink never got, for any of the reasons below                      |
| `failures`     | writes that failed, retries included, and closes that failed                  |
| `failingSince` | when the current run of failures began; null once a write succeeds again      |
| `lastError`    | the most recent `SinkError`, kept after the sink recovers                     |

While the logger cannot start what writes to a sink, as where no thread can be had, `failingSince` is set too and
`lastError` is a `Dropped` with a `Thrown` that says why. The entries wait, and once it runs both go back to what they
were.

An entry counts as `dropped` when one of these loses it:

- a full queue,
- a `Drop` failure or its backoff,
- a close that gave up,
- a removed sink that was [abandoned](your-own-sink.md#a-write-that-hangs), or gave up under `Retry`,
- a [function for the sink's entries](../README.md#changing-or-skipping-entries) that threw,
- a log call that found the stack or the memory full before it queued the entry,
- a sink's worker that failed between two calls into the sink, for want of memory for example, which costs it the
  entries it had just taken,
- a `FileSink` that could not write a line of a deleted log file again.

`health` belongs to one `InstalledSink` and starts at zero for a new one, so a reload that builds its sinks anew
starts a fresh count. A flush and a close sum every sink of a name, removed ones included, as
[Flushing and closing](shutdown.md) explains.

A collector may block or call the logger, `flush` and `close` included. The logger resumes it on a thread of its own, so
no sink, log call, flush or close waits for it. Reading `health.value` gives the newest count at once, so after a flush
returned it includes what that flush found. A collector gets the same a moment later. One that blocks its thread holds
up only the other collectors of the same flow. `Log.draining` and `Log.abandoned` count as one flow here.

`health` changes only when something is dropped, fails or recovers, so collecting it costs nothing while all is well.

`queued`, on the `InstalledSink`, is an `Int`. It says how many entries are waiting at the moment you read it, those
being written included. It is not a flow, so read it again to see it change.

A `SinkError` is one of four cases:

- `Dropped(error)` is a sink that could not take the entry, with its own typed reason. The reason is one of:
  - a console stream's `WriteError` from [`kern:terminal`](../../terminal/README.md#failed-writes), saying which stream
    and why,
  - a `FileSink`'s `FileError` from [`kern:fs`](../../fs/docs/types.md),
  - `SendTimedOut(timeout)` for a call of a [`SuspendingSink`](your-own-sink.md#a-sink-that-suspends) that took too
    long,
  - `Thrown(throwable)` for anything the sink's write or close threw, passed through as it is.
- `TimedOut(pending)` is a close whose time ran out with `pending` entries not yet written.
- `Lost(count)` is a close finding `count` entries lost under a sink's name since it was first added. That includes a
  sink removed and added back.
- `ClosedAlready` comes in the `CloseError` that `close()` on an `InstalledSink` returns, once its sink was removed and
  has been closed for good. `Log.close()` never reports it.

```kotlin
when (val error = health.lastError) {
    is SinkError.Dropped -> showBanner("Logging failed: ${error.error}")
    is SinkError.TimedOut, is SinkError.Lost, SinkError.ClosedAlready, null -> Unit
}
```

The first failure under each sink name is also reported in one line on standard error, whatever the levels say. In an
Android app standard error goes nowhere.

```
kern.logger: sink "file:/var/log/app.log" failed: Dropped(error=WriteFailed(path=/var/log/app.log, cause=Denied, exception=/var/log/app.log: Permission denied, at=null))
```

What these lines quote, such as the message of an exception or the name of a sink, is escaped and indented as in a
[text entry](../README.md#line-formats). So it cannot look like a line of its own or steer the terminal, and a
backslash comes out as two. When the stack or the memory is too full for that, only the start of the line is written.

When the sink threw, the line says `sink "name" threw` and the stack trace follows it. The same goes to every other
sink as an `ERROR` entry tagged `kern.logger`, with the throw as its exception.

Later failures under that name only count in `health`, until a sink of that name writes successfully, or none of that
name is left. Its next failure is reported again. A reload that builds a failing sink anew under the same name in one
`configure` does not repeat the line. If standard error itself throws, that one line is lost and the logger goes on.

The first entry a sink drops is reported in one line too, since an entry lost to a full queue is no failed write:

```
kern.logger: sink "file:/var/log/app.log" drops entries: its queue of 10000 is full
```

The line also comes for entries a sink lost by itself, for those of an [abandoned](your-own-sink.md#a-write-that-hangs)
sink, and for those a close gave up on. A failed write that costs its entry has its failure line and gets no second one.

Later drops under that name add no line. The next one is reported again once a sink of that name has written an entry
after a minute without any drop, or once no sink of that name is left. So a sink that drops in bursts gets one line, not
one per burst. The count is in `health`, and in the warning above.

## Details

- Entries a full queue drops show in `health` once the sink takes its next entry or a flush or close starts. Reading
  `health` counts them at once.
- Any sink can hold its `capacity` plus the entry being written. A `FileSink` can hold its `capacity` plus up to 256,
  which it writes at once, and a `SuspendingSink` its `capacity` plus its `batch`.
- An entry that a built-in sink cannot render, such as one whose map of fields throws, is written with the first 1,000
  characters of its message and the class of the throw, which is also reported. In a JSON log that is still one object
  on one line, with the throw in `error`. When the stack or the memory is too full for that, it holds only the `level`
  and a `message` that says so. The entries behind it are not affected.
- A sink of your own that cannot take an entry once closed may return `ClosedAlready` from `write`. It then shows in
  `health.lastError`. No built-in sink does, since each reopens what it needs.
- Like console lines, the failure line goes to the process's own standard error, so `System.setErr` does not capture
  it.

## A full memory or stack

This is rare, and a log call that finds either of them full does not throw. Two habits spare you most of what follows:
use `Log` once as your program starts, such as to configure it, and end the program with `Log.close()`.

**What a log call or a sink loses:**

- An entry the call could not queue counts as dropped for every sink that would have taken it, and one line on standard
  error says why. That line can be missing where there is no room to print it either, so go by what `flush`, `close` and
  `health` say. A call that fails before it looks at its tag also counts for a sink that takes its level for other tags
  only. The count needs no memory. Where the stack has no room even to count exactly, calls on several threads that fail
  in the very same moment may count as one.
- Only a call that cannot even begin, for want of stack or of memory for its own arguments, throws that error to you as
  any other call does, and then nothing is counted.
- On the JVM a full heap can also end a method halfway once the JIT has compiled it, without its `catch` and `finally`.
  When that hits a log call, the call can throw an `OutOfMemoryError` at you though its entry was queued, one entry can
  be counted twice or not at all, and an entry under `DropPolicy.Wait` can be passed by the next of its thread. No lock
  of the logger stays taken, and the logger goes on.
- An entry such a call did queue may stay queued until the next log call, `flush` or `close`, so an app that ends
  without any of them loses it.
- A `configure` that throws has changed nothing. One that returns `Ok` is in force, even where the memory was too full
  to start or close one of its sinks: the next log call that a sink takes, `flush` or `close` does that.
- A sink whose worker fails on a full memory goes on by itself within a moment of there being room again, or at the next
  log call, `flush` or `close`. The entries the worker had taken are lost and counted. `flush`, `close` and `health` do
  not throw what broke there. An entry in a send that was cut off this way counts as lost, though it may have arrived.
- On Kotlin/Native a full memory or a full stack ends the process, in the logger as anywhere. Give a thread that logs
  128 KB of stack or more.

**The first use** of a logger, of `Log`, of a built-in sink, of a format or of `SinkFailure.Drop()` or `Retry()` without
a backoff looks for room before it loads anything, since a class that first loads without room can stay broken until the
process ends. Where there is too little, the first use of `Log` throws, the first entry is counted as lost, and a later
use works:

- On the JVM and Android it needs 8 MB of free memory for a moment, or it throws an `OutOfMemoryError`. A thread of the
  logger's then loads all that a logger and its sinks need, except a `FileSink`, so that a memory which fills up later
  breaks none of it. The call waits for that, as a rule two or three tenths of a second and at most 5 seconds.
- If that makes your app start too slowly, touch `Log` once on a background thread as the app starts. Your main thread
  then waits only if it logs before that is done.
- Where the stack is small or nearly full there, it throws a `StackOverflowError` with less than about 25 KB left, or
  while the caller holds a lock that the loading needs. Making a `Logger` of your own throws it with less than about
  45 KB left, and not only the first time.
- The JVM keeps part of each thread's stack to itself, so give a thread that may be the first to use `Log`, or that
  makes a `Logger`, a stack of 256 KB or more. On Windows a thread made with 64 KB or less always throws when it is the
  first to use `Log`. Once another thread has used `Log`, it can log.
- On JS and Wasm it throws with less than about 100 KB of stack left, a tenth of what Node.js gives. `flush` and `close`
  write on your stack there. With less left than that, they leave the queue to the sinks' own workers, which write it
  once your code returns, and report it as pending.
- On Wasm no Kotlin code can catch the engine's own error for a full stack. With less than about 60 KB left, a first log
  call, `flush` or `close` can throw it at you, and then nothing is counted.

**What can break for good,** until the process ends:

- `Log` itself on the JVM and Android, in rare cases, when hardly more than those 8 MB are free at its very first use or
  other threads keep filling the memory during it. Each use of it then throws.
- Any class of a jar that the JVM first opens on a full stack, whether the logger or your own code needs it: the JDK may
  not look into that jar again. When it is one the logger needs, each use of `Log` throws.
- `LogFormat`, and with it every logger, when code names it on a full stack before the program has made any logger.
- A class of `kotlin.time` that your program first used on a full stack or memory before it made any logger. On the JVM
  and Android entries then carry the year 1970, or no logger can be made and each use of `Log` throws. On JS, where a
  logger loads nothing ahead, nothing can be logged any more.
- A class of a sink, of your message block, of a library or of the JDK that first loads just then, which the logger
  cannot mend. A sink that needs it fails on every entry and says so in `health.lastError`.
  A `FileSink` loads all it needs as it is made, which takes a few tenths of a second for the first of a program. So it
  can break this way only where it was made without 8 MB of free memory, or on a system without `/proc`.
- The thread of the coroutine library that ends every `delay` and `withTimeout` of a program on the JVM or Android.
  `flush`, `close`, `awaitFlushed` and `awaitClosed` still return by their timeout. A failed write under `Retry`, and a
  `SuspendingSink` that waits for more entries, then go on only at the next `flush` or `close`. A `send` that hangs is
  no longer cancelled, and a removed sink that hangs is not let go of.
- A `send` under way that the full memory stopped halfway inside your code or a library, as the logger cannot tell it
  from one that takes its time. Its sink then stays silent, with its entries in `queued`, and `flush` and `close` say
  so, until you remove the sink and add a new one.
