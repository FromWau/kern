# Failures

What a failed write leads to, how a full queue drops entries, how to watch a sink's health and what each
`SinkError` means. The [README](../README.md#failures) has the `onFailure` table.

Part of [`logger`](../README.md).

## Drop and Retry

- Under `Drop` the sink is not called while the backoff runs, so a sink that times out on every call cannot slow
  anything down.
- Under `Retry` later entries wait in line behind the failed one. A flush or close makes the sink try again at once.
- A sink that returns `SinkError.Rejected` says that the entries of that call, or those it names, will never be
  accepted. They are lost and counted, under `Retry` too, and the next ones go out at once. It starts no backoff under
  `Drop` either, since the sink still works. [What a server refuses](your-own-sink.md#what-a-server-refuses) has an
  example.

### A server that is down

`Retry(backoff)` waits the same time after each failure, so every copy of your app asks a server that is down at the
same pace until it is back. Give it a limit and the pause grows:

```kotlin
SinkFailure.Retry(1.seconds, atMost = 60.seconds)   // pauses of about 1, 2, 4, 8, 16, 32, 60, 60 s
SinkFailure.Retry(1.seconds)                        // pauses of 1, 1, 1 s, as for a log file
```

- Each pause is shortened by up to a quarter at random, so apps that failed together do not come back together.
- It starts over at `backoff` once the sink has answered a call, with `Ok` or with `SinkError.Rejected`.
- A flush, a close or the sink's removal starts it over too, and it does not grow while one of them waits.
- Entries wait in the queue meanwhile. Once `capacity` of them do, `drop` decides [which one gives way](#a-full-queue).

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
- any call on JS and Wasm, where a thread cannot wait.

On the JVM, a call on an interrupted thread waits as usual, and so does one interrupted while it waits. The thread keeps
its interrupt. So a worker stopped by `shutdownNow` gets its last lines out, and a sink that hangs delays its end by up
to `max`.

The logger cannot see every way back to itself. When a sink's `write` needs a lock your code holds while it logs, the
call waits its whole `max`.

### The warning in the log

Once the sink takes a write again after dropping entries, a warning in their place says how many and when:

```
2026-08-11T14:05:40.112+02:00 WARN    kern.logger - dropped 312 entries this sink did not take, logged between 2026-08-11T12:02:11.034Z and 2026-08-11T12:05:40.101Z dropped=312
```

The warning is logged at `WARN` with the tag `kern.logger`. It carries the count in its field `dropped`, a `Long`.

When [the stack or the memory was full](full-memory.md#a-log-call), the sink may have lost more entries than the logger
can count. The warning then has the field `no_room`, which is `true`, and one of these texts:

```
dropped 312 entries this sink did not take, logged between 2026-08-11T12:02:11.034Z and 2026-08-11T12:05:40.101Z, and may have lost more, as the stack or the memory was full dropped=312 no_room=true
may have lost entries, as the stack or the memory was full no_room=true
dropped entries this sink did not take, and cannot say how many, as the stack or the memory was full no_room=true
```

The number in the first is exact for what it counts. The second comes where nothing else was lost, and the third where
the memory ran out in the middle of counting. Neither of those two has the field `dropped`.

About every one of these warnings:

- It reaches the sink that dropped the entries whatever that sink's level and `tags`, so a crash reporter at `ERROR`
  sees it too.
- A sink gets at most one such warning a second. Drops in between add to the next warning's count.
- A close writes a warning that is still pending.
- When the sink rejects the warning itself, no entry is lost with it: those of the same call are sent once more without
  it. The count goes into a later warning.

## Watching a sink's health

Each sink keeps a running count of what it lost and how often it failed, so a screen can warn the user when
logging breaks.

```kotlin
Log.sinks.value.forEach { sink ->
    scope.launch {
        var known = 0L
        sink.health.collect { health ->
            val since = health.failingSince
            val dropped = health.dropped
            if (since != null) {
                showBanner("${sink.name} has failed since $since: ${health.lastError}")
            } else if (dropped == null) {
                showBanner("${sink.name} lost entries, and nobody can say how many")
            } else if (dropped > known) {
                showBanner("${sink.name} lost ${dropped - known} entries")
            }
            known = dropped ?: known
        }
    }
}
```

Look at `dropped` as well as `failingSince`: a sink that is only too slow drops entries from its full queue, and never
fails. `dropped` is null where the count itself [broke off on a full memory](full-memory.md#a-log-call).

| field          | what it holds                                                                 |
|----------------|-------------------------------------------------------------------------------|
| `dropped`      | entries the sink never got, for any of the reasons below; null where nobody can say how many |
| `droppedBy`    | the same count split by `DropCause`; a cause that lost none is not in it; null where `dropped` is |
| `hadNoRoom`    | whether the sink may have lost more than that, as [the stack or the memory was full](full-memory.md) |
| `failures`     | writes that failed, retries included, and closes that failed                  |
| `failingSince` | when the current run of failures began; null once a write succeeds again      |
| `lastError`    | the most recent `SinkError`, kept after the sink recovers                     |

While the logger cannot start what writes to a sink, as where no thread can be had, `failingSince` is set too and
`lastError` is a `Dropped` with a `Thrown` that says why. The entries wait, and once it runs both go back to what they
were.

An entry counts as `dropped` when one of these loses it. `droppedBy` says how many each cause did:

| `DropCause`  | what lost the entry                                                                    | what helps |
|--------------|----------------------------------------------------------------------------------------|------------|
| `QUEUE_FULL` | a full queue                                                                           | more `capacity`, a faster sink or a higher level |
| `FAILED`     | a `Drop` failure or its backoff; Node.js, when it [took a console line and then could not write it](shutdown.md#console-lines-on-nodejs) | `lastError` says why; `Retry` keeps the entries |
| `REJECTED`   | a call the sink [rejected](your-own-sink.md#what-a-server-refuses)                     | other data |
| `CLOSED`     | a close that ran out of time; a removed sink that was not done [in its time](sinks.md#removing-a-sink), or a log call that came to it too late | more time for the close |
| `OTHER`      | the rare ones below                                                                    |            |

```kotlin
val full = installed.health.value.droppedBy?.get(DropCause.QUEUE_FULL) ?: 0
```

`onFailure` does not apply to a line Node.js could not write, so `Retry` does not send it again.

`FAILED` also counts the entries of a call that was cut off, such as a send of a `SuspendingSink` that
[took longer than its `timeout`](your-own-sink.md#a-sink-that-suspends) or that the coroutine library ended on a full
memory. The server may have taken them all the same, which the logger cannot know.

`OTHER` counts:

- a [function for the sink's entries](../README.md#changing-or-skipping-entries) that threw,
- a `FileSink` that could not write a line of a deleted log file again.

`health` belongs to one `InstalledSink` and starts at zero for a new one, so a reload that builds its sinks anew starts
a fresh count. [Flushing and closing](shutdown.md) says how a flush and a close add up the sinks of one name.

**Collect it on a dispatcher of your own**, as `scope.launch` does with that of your scope. A collector that is resumed
in place, as on `Dispatchers.Unconfined`, runs on the thread that makes the change, which can be the sink's worker. So
it must not block, and a `flush` or `close` it calls there
[can be refused](shutdown.md#from-inside-a-sink). The same goes for every flow of the logger, such as `state`,
`Log.sinks` and `Log.config`. Reading `health.value` gives the newest count at once, so after a flush returned it
includes what that flush found.

`health` changes only when something is dropped, fails or recovers, so collecting it costs nothing while all is well.

`queued`, on the `InstalledSink`, is an `Int`. It says how many entries are waiting at the moment you read it, those
being written included. It is not a flow, so read it again to see it change.

A sink stuck in one call has not failed yet, so `failures` and `failingSince` say nothing about it. `busyFor`, on the
`InstalledSink` too, says how long the call running now has taken, and is null while none runs:

```kotlin
val stuck = Log.sinks.value.filter { (it.busyFor ?: Duration.ZERO) > 10.seconds }
```

Choose a time longer than a slow write, or than the `timeout` of a `SuspendingSink`, takes.

A `SinkError` is one of five cases:

- `Dropped(error)` is a sink that could not take the entry, with its own typed reason. The reason is one of:
  - a console stream's `WriteError` from [`kern:terminal`](../../terminal/README.md#failed-writes), saying which stream
    and why,
  - a `FileSink`'s `FileError` from [`kern:fs`](../../fs/docs/types.md),
  - `SendTimedOut(timeout)` for a call of a [`SuspendingSink`](your-own-sink.md#a-sink-that-suspends) that took too
    long,
  - `Thrown(throwable)` for anything the sink's write or close threw, passed through as it is.
- `Rejected(error)` is a sink of your own saying that it will never accept the entries of that call, with your typed
  reason. No built-in sink returns it.
- `TimedOut(pending)` is a close whose time ran out with `pending` entries not yet written.
- `Lost(count, lastError, hadNoRoom)` comes from a flush or a close: the sink lost `count` entries since it was added,
  or an unknown number where `count` is null. `lastError` is what it failed with last, or null if it never failed.
  `hadNoRoom` says that it may have lost more, as [the stack or the memory was full](full-memory.md#a-log-call). `count`
  is 0 where that is all there is to report.
- `ClosedAlready` comes in the `CloseError` that `close()` on an `InstalledSink` returns, from the moment a `configure`
  removed its sink. `Log.close()` never reports it.

```kotlin
when (val error = health.lastError) {
    is SinkError.Dropped -> showBanner("Logging failed: ${error.error}")
    is SinkError.Rejected -> showBanner("A log entry was refused: ${error.error}")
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

The line also comes for entries a sink lost by itself and for those a close gave up on. A failed write that costs its
entry has its failure line and gets no second one. A rejected call has no failure line but one of its own, whatever else
the sink dropped before. A server that refuses every other entry gets one:

```
kern.logger: sink "remote" rejects entries: Rejected(error=Status(code=400))
```

Later drops under that name add no line, and neither do later rejections. The next one is reported again once a sink of
that name has written an entry after a minute without any, or once no sink of that name is left. So a sink that drops in
bursts gets one line, not one per burst. The count is in `health`, and in the warning above.

A sink you removed gets one more line as it ends, when it lost anything since it was added. It holds the
whole count, whatever was reported before, since no later `flush` or `close` tells of that sink:

```
kern.logger: sink "remote" was removed and closed: 3 entries lost in all
```

Where the stack or the memory was full, the line says that there may be more:

```
kern.logger: sink "remote" was removed and closed: 3 entries lost in all, and maybe more, as the stack or the memory was full
```

For a sink that [hangs](your-own-sink.md#a-write-that-hangs) the line says that the logger let go of it. That one comes
in any case, also with 0 entries lost.

### In your own words

A command line tool may want to tell its user about a log file in its own words. `onReport` gets each of these reports
in place of standard error, as a typed `LoggerReport`:

```kotlin
Log.configure { config ->
    config.copy(onReport = { report ->
        when (report) {
            is LoggerReport.SinkFailed -> System.err.println("mytool: cannot write ${report.sink}")
            else -> System.err.println(report.text)
        }
    })
}
```

| Report | When | What it has |
|---|---|---|
| `SinkFailed` | a write or close failed, threw or was rejected | `sink`, `error` |
| `EntriesLost` | a sink lost entries though no write failed, or a removed one ended that had lost some | `sink`, `loss` |
| `SinkTrouble` | a sink met an error and lost nothing, such as a file that could not roll | `sink`, `error` |
| `Threw` | a message block, a field's `toString()` or a transform threw | `sink` or null, `throwable` |

The `loss` of `EntriesLost` says why. `count` is a number of entries. In `CloseTimedOut`, `Removed` and `Abandoned` it
is null where a full memory [broke off the count](full-memory.md#a-log-call):

| `LoggerReport.Loss` | Why |
|---|---|
| `QueueFull(capacity)` | the queue is full |
| `CloseTimedOut(count)` | a close ran out of time |
| `Removed(count, hadNoRoom)` | the sink was removed and is closed; `count` is all it lost since it was added, and with `hadNoRoom` it may have lost more |
| `Abandoned(count, hadNoRoom)` | the sink was removed and the logger let go of it in a call that hangs, or had no memory or stack to call its `close()`; `count` and `hadNoRoom` as for `Removed` |
| `LostBySink(count)` | the sink lost entries it had taken, such as the lines of a deleted log file |
| `NotWritten(error)` | Node.js took console lines and could not write them |

- `text` is what the logger would have written, so printing it for the rest loses nothing. An empty function silences
  the logger; `health`, `flush` and `close` still tell what was lost.
- It is called as often as the lines are written: once for a sink that keeps failing, not once per entry.
- It runs where the trouble is met, on a sink's worker or in a log call, and possibly on several threads at once. Keep
  it short, and do not flush or close the logger in it. For a report about a sink that is
  [refused](shutdown.md#from-inside-a-sink).
- It may log. What its own log calls cause goes to standard error, so it never calls itself. When it throws, the logger
  writes both the report and the throw there.
- `configure { LoggerConfig(sinks) }` sets it back to standard error; `config.copy(sinks = ...)` keeps it.
- What your code throws also still reaches the other sinks, as an `ERROR` entry tagged `kern.logger`.
- A console or file sink you call yourself, outside a logger, writes its reports to standard error.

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
