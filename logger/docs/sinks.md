# Managing sinks

What `configure` does to the sinks it swaps, how to find the sink you added, how to wait for one you removed, and what
each built-in sink is built with.

Part of [`logger`](../README.md).

## What configure changes

`configure` swaps the whole list in one step. Every entry logged before the change goes to the old list's sinks, by
their old levels. Every entry after it goes to the new list's sinks, by their new ones.

It returns a `Result<Unit, ConfigError>`. On an error nothing changes:

- `ConfigError.NameTaken`: two sinks in the new list share a name, or one sink is listed twice.
- `ConfigError.StillInUse`: a new sink is one you removed before, the same object, and it is
  [still in use](#adding-a-sink-back).
- `ConfigError.Invalid`: a sink asks for something impossible, and `reason` says what:
  - a capacity below one, a negative backoff or `atMost`, or a `DropPolicy.Wait` that is negative or infinite,
  - a value below one in a `FileSink`'s `rolling`,
  - a [`batch`, `gather` or `timeout`](your-own-sink.md#a-sink-that-suspends) of a `SuspendingSink` that makes no
    sense or throws,
  - a wrapper made with `by` around a `SuspendingSink`,
  - a tag with an empty part, such as `net.`, in any sink's `tags`.
- `ConfigError.NoRoom`: [the stack or the memory is full](full-memory.md#flush-close-and-configure).

Your lambda runs once, on your thread, and one `configure` at a time. So two calls from different threads never undo
each other's change, and only another `configure` waits for a lambda that takes long. Until it returns, logging goes on
to the old sinks, and a `flush` or `close` covers only those. The change then applies as if made after that `close`: its
new sinks are open and take entries.

If the lambda throws, nothing changes and the exception reaches you. So does a throw from a new sink's `name`,
`onFailure`, `capacity` or `drop`, which `configure` reads on your thread: a broken sink fails where it is set up, not
later in the logging. The one exception is an error that a full stack or memory throws, or
[one of your own that looks the same](full-memory.md#flush-close-and-configure). It becomes `ConfigError.NoRoom`.

A sink in both lists, as the same object, keeps its queue and health. It takes the `config` of its `ConfiguredSink` in
the new list, and its function for entries.

## Removing a sink

`configure` returns at once, on every platform. The removed sink takes no further entries, writes what it had queued and
is then closed, all in the background. **It has five seconds for that in all**, counted from the removal. A
[`SuspendingSink`](your-own-sink.md#a-sink-that-suspends) has a second longer than its `timeout` if that is more, so
eleven seconds by default. A `close()` that begins only when that time is over may take one second more.

- A failed write under `Retry` is tried again at once, and then after its backoff.
- What is not written when the time is over is lost and counted. The sink is still closed.
- A call into the sink that is still running then cannot be stopped. The logger lets go of the sink: its state is
  `Abandoned`, and the entries in that call count as lost too. [A write that hangs](your-own-sink.md#a-write-that-hangs)
  says what follows.
- When there is no memory or stack to call its `close()`, the logger tries again, at the latest when the time is over and
  with each `flush` or `close` after that. A sink that is not closed in time is `Abandoned` as well.
- When the sink lost entries, from when it was added, their number is reported once as it ends, in a line on standard
  error or to [`onReport`](failures.md#in-your-own-words). A sink that the logger let go of is reported in any case,
  also with 0 entries lost. Where [the stack or the memory was full](full-memory.md#a-log-call), it says that there may
  be more. No later `flush` or `close` tells of it again.
- A `flush` or `close` in the meantime waits for the sink too, and counts what it lost under its name. A `close` with a
  shorter timeout does not shorten the sink's own time.
- `close()` on its `InstalledSink` is refused from the removal on, with `SinkError.ClosedAlready`.
- A log call under way during the change still reaches the sink. One that stands still for longer than five seconds,
  such as on a thread that a debugger holds, loses its entry to that sink, which counts it. That holds for a
  `SuspendingSink` with a longer `timeout` too.

### Adding a sink back

You can add the same object again once nothing calls it any more. It gets a new `InstalledSink` with an empty queue and
a `health` that starts at zero. Until then `configure` returns `ConfigError.StillInUse`, since a sink gets one call at a
time. The object is free again:

- once the state of its old `InstalledSink` is `Closed`. On Node.js, Node may still hold
  [console lines](shutdown.md#console-lines-on-nodejs) of it for a pipe then. In that case the object is free once Node
  has written them, or failed to.
- once the call that hung has returned, for one that is `Abandoned`. When that was not its `close()`, the logger calls
  `close()` next, and the object is free once that has returned too. One whose `close()` could not be called in time,
  for want of memory or stack, is closed as soon as there is room, at the latest by the next `flush` or `close`.

A new object is never refused, also under the name of the removed one. So build your sinks anew on a reload.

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
- The dropped entries count as lost. This `close` returns them, and the sink's removal reports its whole loss.
- An entry logged between the two calls still goes out, and so does one whose log call is waiting for room under
  `DropPolicy.Wait`. When not even those may leave, ask inside the sink.
- The logger's own warning about them may still go out. It holds how many were dropped and when they were logged, and
  nothing of what they said.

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

## Waiting for a removed sink

A removed sink leaves `Log.sinks` at once, while it still writes what it had queued. Keep its `InstalledSink` from
before the change to follow it:

- `queued` counts down as the sink writes.
- `health` goes on counting its failures and drops.
- `config` keeps the settings it had when it was removed.

Its `state` is a `StateFlow<SinkState>`:

- `Active` while the sink is configured. It stays `Active` after you call its `close()`.
- `Draining` once a `configure` removed it, until it is done.
- `Closed` once it has ended and its `close()` has run.
- `Abandoned` when a call into it did not return within [the time a removed sink has](#removing-a-sink). That call may
  have started before or after the removal. Also when its `close()` could not be called for want of memory or stack.

`Closed` and `Abandoned` are both `SinkState.Done`, so `old.state.first { it is SinkState.Done }` waits until a removed
sink is done either way.

Say you want to wait until a removed sink is closed, before you delete the file it wrote:

```kotlin
val old = Log.sinks.value.single { it.sink === file }
Log.configure { config -> config.copy(sinks = config.sinks.filter { it.sink !== file }) }
    .onError { error -> System.err.println("still logging to the file: $error") }
withTimeoutOrNull(10.seconds) { old.state.first { it == SinkState.Done.Closed } }
```

This waits for `Closed` alone, because an `Abandoned` sink may still be inside the call it hung in, or
was never closed.

Collect `state`, and every other flow of the logger, [on a dispatcher of your own](failures.md#watching-a-sinks-health).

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
