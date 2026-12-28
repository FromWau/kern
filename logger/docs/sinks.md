# Managing sinks

What `configure` does to the sinks it swaps, how to find the sink you added, how to watch one you removed drain, and
what each built-in sink is built with.

Part of [`logger`](../README.md).

## What configure changes

`configure` swaps the whole list in one step. Every entry logged before the change goes to the old list's sinks, by
their old levels. Every entry after it goes to the new list's sinks, by their new ones.

It returns a `Result<Unit, ConfigError>`. On an error nothing changes:

- `ConfigError.NameTaken`: two sinks in the new list share a name, or one sink is listed twice.
- `ConfigError.Invalid`: a new sink's capacity is below one, its backoff is negative, its `DropPolicy.Wait` is
  negative or infinite, a `FileSink`'s `rolling` has a value below one, a `SuspendingSink`'s
  [`batch`, `gather` or `timeout`](your-own-sink.md#a-sink-that-suspends) makes no sense, a new sink wraps a
  `SuspendingSink` with `by`, or any sink's `tags` hold a tag with an empty part, such as `net.`.

Your lambda runs once, on your thread, and one `configure` at a time. So two calls from different threads never undo
each other's change, and only another `configure` waits for a lambda that takes long. Until it returns, logging goes on
to the old sinks, and a `flush` or `close` covers only those. The change then applies as if made after that `close`: its
new sinks are open and take entries.

If the lambda throws, nothing changes and the exception reaches you. So does a throw from a new sink's `name`,
`onFailure`, `capacity` or `drop`, which `configure` reads on your thread: a broken sink fails where it is set up, not
later in the logging.

A sink in both lists, as the same object, keeps its queue and health. It takes the `config` of its `ConfiguredSink` in
the new list, and its function for entries.

A removed sink takes no further entries. It writes what it had queued and is then closed in the background, so
`configure` returns at once.

- A removed sink that keeps failing under `Retry` gives up after five seconds. It counts what it had left as dropped.
  One that writes again within that time writes its whole queue, as long as no write fails after the five seconds.
- On the JVM and Android a removed sink takes the entries of log calls under way for five seconds at most. A call that
  stands still for longer before its entry is queued, such as on a thread that a debugger holds, loses it to that sink.
  It is counted as lost.
- A removed sink is abandoned when one call into it, a `write` or its `close()`, runs for five seconds without
  returning, or longer for a [`SuspendingSink`](your-own-sink.md#a-sink-that-suspends) with a longer `timeout`.
  [A write that hangs](your-own-sink.md#a-write-that-hangs) explains this.
- A sink added back takes the `config` it is given then. That holds while it still drains, and after it was closed or
  abandoned.

## Stopping a sink at once

Entries queued before you remove a sink still go out after it. When nothing may leave any more, such as once the user
withdraws consent to send logs, ask for that inside the sink:

```kotlin
val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(atMost = 60.seconds)) { entries, _ ->
    when {
        !consent.isGiven -> Ok(Unit)   // sends nothing, and leaves nothing to try again
        client.upload(entries.map { it.message }) -> Ok(Unit)
        else -> Err(SinkError.Dropped(UploadError.Refused))
    }
}
```

- The entries it skips count as written, so no flush or close reports them as lost.
- A call already under way goes on. The next one asks again, a retry included.
- When the user may agree again later, make a new `consent` and a new sink with it for each grant, and never set the old
  one back to given. Otherwise what was logged in between, or was still queued, goes out after the next grant.
- Do not ask in the [function for the sink's entries](#a-function-for-a-sinks-entries): that does not see an entry
  again which the sink failed to write and tries once more.

For a sink whose code is not yours, close it with no time before you remove it:

```kotlin
val installed = Log.sinks.value.single { it.sink === remote }
val _ = installed.close(Duration.ZERO)   // drops what it has queued
Log.configure { it.copy(sinks = it.sinks.filterNot { each -> each.sink === remote }) }
```

- No write of a queued entry begins any more. A write or send already under way goes on.
- The dropped entries count as lost, so later closes report them.
- An entry logged between the two calls still goes out, and so does one whose log call is waiting for room under
  `DropPolicy.Wait`. When not even those may leave, ask inside the sink.
- The logger's own warning about them may still go out. It holds how many were dropped and when they were logged, and
  nothing of what they said.
- On JS and Wasm this still starts one send of a `SuspendingSink`, unless one is under way. Use
  `Log.awaitClosed(Duration.ZERO)` there, which starts none but closes every sink, or ask inside the sink.

## Finding a sink

`Log.config` holds the `LoggerConfig` in force. `Log.sinks` holds an `InstalledSink` for each of its sinks, in the same
order. That is also the order in which each entry reaches them.

An `InstalledSink` is your handle to one sink's `name`, `config`, `health`, `queued` count, `busyFor`, `state` and
`close()`. Find the one for a sink you added by comparing `sink`:

```kotlin
val installed: InstalledSink? = Log.sinks.value.firstOrNull { it.sink === file }
```

## A function for a sink's entries

The function a `ConfiguredSink` holds, as [the README](../README.md#changing-or-skipping-entries) shows, belongs to the
config, not to the sink:

- `it.copy(config = ...)` keeps it. Building a new `ConfiguredSink` for the same sink without it removes it.
- A change applies to the entries already queued as well, but not to one the sink has failed to write and tries again.
- It is not asked about the warning that the sink dropped entries, which holds only a count and two times.
- An entry that was dropped before the function saw it, by a full queue or while the sink's backoff runs, counts as
  dropped, also when the function would have skipped it.
- A function that hangs is a call into the sink that hangs, see
  [A write that hangs](your-own-sink.md#a-write-that-hangs).

## Watching a removed sink drain

A removed sink leaves `Log.sinks` at once, while it still writes what it had queued. Keep its `InstalledSink` from
before the change to watch it drain:

- `queued` counts down as the sink writes.
- `health` goes on counting its failures and drops.
- `config` keeps the settings it had when it was removed.

Its `state` is a `StateFlow<SinkState>`:

- `Active` while the sink is configured. It stays `Active` after you call its `close()`.
- `Draining` from the `configure` that removed it until it has written its queue, given up on it under `Retry`, or
  been abandoned. Added back now, it keeps its handle and is `Active` again, unless its last close has begun: then
  the sink gets a new handle.
- `Closed` once it is closed for good. Its `close()` then returns `ClosedAlready`. Adding the sink back gives it a new
  handle.
- `Abandoned` when, once it was removed, one call into it, a `write` or its `close()`, had run for five seconds or more
  without returning. That call may have started before or after the removal. The entries in that call and those still
  queued count as lost. No flush or close waits for the sink again. Its `close()` and adding it back behave as after
  `Closed`.

`Closed` and `Abandoned` are both `SinkState.Done`, so `old.state.first { it is SinkState.Done }` waits until a removed
sink is done either way.

Say you want to wait until a removed sink is closed, before you delete the file it wrote:

```kotlin
val old = Log.sinks.value.single { it.sink === file }
Log.configure { config -> config.copy(sinks = config.sinks.filter { it.sink !== file }) }
    .onError { error -> System.err.println("still logging to the file: $error") }
withTimeoutOrNull(10.seconds) { old.state.first { it == SinkState.Done.Closed } }
```

This waits for `Closed` alone, because an `Abandoned` sink may still be inside the call it hung in.

Three flows list the sinks:

- `Log.sinks` lists what the config says, in config order.
- `Log.draining` lists the removed sinks still `Draining`, oldest removal first. A sink leaves it once it is closed or
  abandoned, or added back.
- `Log.abandoned` lists the `Abandoned` sinks, oldest abandonment first. A sink leaves it once its stuck call has
  returned and its `close()` has run.

Only a removed sink with one call that has run for five seconds or more reaches `Log.abandoned`. It joins
`Log.abandoned` before it leaves `Log.draining`, so a panel never loses it. For a moment it may show in both. That order
has a price: a collector of one of the two that blocks its thread also holds up the collectors of the other.

To show every sink in a panel:

```kotlin
scope.launch {
    combine(Log.sinks, Log.draining, Log.abandoned) { sinks, draining, abandoned ->
        sinks.map { "${it.name}: active" } +
            draining.map { "${it.name}: ${it.queued} left to write" } +
            abandoned.map { "${it.name}: stuck in a call, its entries lost" }
    }.collect { lines -> panel.show(lines) }
}
```

An `InstalledSink` prints as `InstalledSink(name=file:app.log, state=Draining, queued=4)`.

## Built-in sinks

Each of these is a class, so you can read back what it was built with. Every parameter has a default except
`FileSink`'s `path`:

| sink          | parameters, with their defaults                                                                       |
|---------------|-------------------------------------------------------------------------------------------------------|
| `PlatformSink`| `name = "platform"`, `onFailure = SinkFailure.Drop()`, `capacity = 10_000`, `drop = DropPolicy.LeastSevere` |
| `StdoutSink`  | `format = LogFormat.TEXT`, `color = ColorMode.AUTO`, `name = "stdout"`, then `onFailure`, `capacity`, `drop` as above |
| `StderrSink`  | the same as `StdoutSink`, with `name = "stderr"`                                                      |
| `FileSink`    | `path`, `format = LogFormat.TEXT`, `name = "file:<path>"`, `onFailure = SinkFailure.Retry()`, then `capacity`, `drop` as above, `rolling = null` |

[`FileSink`](../../logger-file/README.md) and [`SentrySink`](../../logger-sentry/README.md) are in modules of their
own. `format` is [`TEXT`, `JSON`](../README.md#line-formats) or
[one of your own](../README.md#a-format-of-your-own).

Pass `name` to add two of one kind. A name is free again in the same change that removes its sink.

`FileSink` writes the lines waiting in its queue together, up to 256 in one append. A lone entry it writes at once. A
[`SuspendingSink`](your-own-sink.md#a-sink-that-suspends) gathers entries and gets them in batches. Every other sink
gets one `write` per entry.
