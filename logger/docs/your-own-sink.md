# Writing a sink

A sink of your own that talks to a disk or a network, holds a connection open, or logs itself. The
[README](../README.md#a-sink-of-your-own) shows the lambda form and its parameters.

Part of [`logger`](../README.md).

## A write that hangs

A sink that talks to a disk or a network can get stuck in one call.

The logger never interrupts a write. While the sink is configured, it never times one out either. A call that hangs
holds up that sink's queue. Every flush or close waits for it until its own timeout.

A sink you removed with `configure` gets five seconds per call: a `write`, its `close()`, or one run of
[the function for its entries](sinks.md#a-function-for-a-sinks-entries). A [`SuspendingSink`](#a-sink-that-suspends)
with a longer `timeout` gets more. Once one call has run that long without returning, the sink is `Abandoned`. That
holds whether the call started before or after the removal. Then:

- The entries in that call and those still queued count as lost under its name.
- No flush or close waits for it from then on. A flush or close already waiting stops waiting for it at that moment.
- The sink leaves `Log.draining`. It is listed in `Log.abandoned` until its stuck call returns.

If a write returns later, its result is ignored and the sink's `close()` runs. Entries it wrote then still count in
`Lost`, since they were counted when it was abandoned. A removed sink whose writes keep returning, however slowly,
writes its whole queue.

On the JVM and native, a call that hangs holds its own thread until it returns. That is never a thread that other sinks
or your app need, so other sinks go on writing, and your own `Dispatchers.IO` work goes on running.

A client that suspends goes into a [`SuspendingSink`](#a-sink-that-suspends), which has a timeout. For one that blocks,
set the client's own timeout. When a call fails, return `Err(SinkError.Dropped(reason))`. Use your own
`ResultError` as the reason, or `Thrown(e)` for the exception:

```kotlin
val remote = LogSink("remote", onFailure = SinkFailure.Drop(backoff = 30.seconds)) { entry, _ ->
    try {
        httpClient.send(entry)   // with the client's own timeout set
        Ok(Unit)
    } catch (e: IOException) {
        Err(SinkError.Dropped(Thrown(e)))
    }
}
```

Say you add an abandoned sink back while its stuck call still runs. The same object gets a new handle at once. That
handle makes no call into it until the abandoned call and its `close()` have returned. Until then its queue fills and
drops as its `drop` says.

So when the old sink may be stuck, build a new sink instance on reload. Do not add the same object back.

## A sink that suspends

`SuspendingSink(name, onFailure, capacity, drop, batch, gather, timeout) { entries, config -> }` sends entries through
code that suspends. [The README](../README.md#sending-entries-over-a-network) has an example. The first four parameters
are those of `LogSink`. The others are:

| parameter | default      | what it sets                                                                          |
|-----------|--------------|---------------------------------------------------------------------------------------|
| `batch`   | `256`        | the most entries one call gets, the warning about dropped entries included            |
| `gather`  | `1.seconds`  | how long an entry waits for more to go with it; `Duration.ZERO` does not wait         |
| `timeout` | `10.seconds` | how long one call may take                                                            |

`configure` returns `ConfigError.Invalid` for a `batch` below one, a `gather` that is negative or infinite, and a
`timeout` that is not positive or is infinite.

**When entries go out.** Once `gather` is over, once a batch is full, or once the queue is. A flush, a close and the
removal of the sink send everything queued at once. One call runs at a time, so entries keep their order.

**When a call fails.** An `Err` or a throw fails all its entries, and `onFailure` drops or retries them together. A call
that takes longer than `timeout` is cancelled and fails with `SinkError.Dropped(SendTimedOut(timeout))`. The server may
have taken the entries all the same, so under `Retry` it can get them twice. `atMost` lets the pauses between tries
[grow while the server is down](failures.md#a-server-that-is-down).

- A call that goes on past its `timeout` all the same, as code in `withContext(NonCancellable)` does, counts by what it
  returns in the end. After a late `Ok` its entries count as written.
- Code that blocks its thread cannot be cancelled. It holds up this sink, as [a write that hangs](#a-write-that-hangs)
  does, but no close past its own timeout.
- A removed sink is let go of once one call has run for five seconds, or a second longer than `timeout` if that is more.
  So a call that can be cancelled is cancelled first.

A server that refuses a batch for good needs [`Rejected`](#what-a-server-refuses), or `Retry` sends it for ever.

**Do not wrap it** in a sink of your own, as `class Tagging(inner: LogSink) : LogSink by inner` does. Such a sink cannot
suspend, so `configure` refuses it with `ConfigError.Invalid`. It cannot see through a wrapper that calls `write` itself
without `by`: there every write fails. To change the entries, give the `ConfiguredSink`
[a function](../README.md#changing-or-skipping-entries). Any other sink can be wrapped.

**When the client logs** through a dispatcher of its own, see [A sink that logs](#a-sink-that-logs).

**On JS and Wasm** `Log.flush()` and `Log.close()` cannot wait for a call that suspends. They start it on your thread
and return once it first suspends, so a request it makes before that is on its way.

- While a call is under way already, they start no second one.
- When the sink has dropped entries and a full batch is waiting, or it has rejected a call before, the call they start
  brings only the logger's warning about that. The entries follow in the next calls, while the program runs.
- They report the entries not sent by then as not written: `flush` as `StillQueued`, `close` as `TimedOut`. A call that
  ends without suspending counts as it ended, and the next one follows it at once.
- Those entries still go out while the page or program lives, after a `close` only until its timeout is over.
- `Log.awaitFlushed()` and `Log.awaitClosed()` wait for them.

## What a server refuses

Under `Retry` a failed call is tried again until it succeeds. An entry the server will never accept would then hold up
every entry behind it. So say which failure it is:

- `SinkError.Rejected(reason)` when the server will never take these entries, such as for a 400 or a 413. They are lost
  and counted, and the next ones go out at once.
- `SinkError.Dropped(reason)` when it may take them later, such as after a timeout, a 429 or a 503. `onFailure` decides,
  so `Retry` tries them again.

```kotlin
val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(atMost = 60.seconds)) { entries, _ ->
    when (val status = client.post(entries.map { it.message })) {
        in 200..299 -> Ok(Unit)
        400, 413 -> Err(SinkError.Rejected(UploadError.Status(status)))   // never: go on with the next
        else -> Err(SinkError.Dropped(UploadError.Status(status)))        // maybe later: try again
    }
}
```

Return `Rejected` only for what is wrong with the entries. A 401 for an expired token is no such case: with `Rejected`
every entry until the next login would be lost.

**It holds for the whole call unless you name entries.** One bad entry in a batch of 256 costs all 256. To lose only the
bad one, send a refused batch again one by one, and name what the server refused in `entries`. Here `post` is the `when`
above in a function of its own:

```kotlin
val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(atMost = 60.seconds)) { entries, _ ->
    val batch = post(entries)
    val rejection = batch.errorOrNull() as? SinkError.Rejected
    if (rejection == null || entries.size == 1) return@SuspendingSink batch
    val refused = mutableListOf<LogEntry>()
    entries.forEach { entry ->
        when (val error = post(listOf(entry)).errorOrNull()) {
            null -> Unit
            is SinkError.Rejected -> refused += entry
            else -> return@SuspendingSink Err(error)
        }
    }
    if (refused.isEmpty()) Ok(Unit) else Err(rejection.copy(entries = refused))
}
```

- The entries you name are lost and counted, in `dropped` and in `Lost`. The others count as written. Name the very
  entries your sink was given, not copies: one that was not in the call does not count.
- When the connection fails halfway, the whole batch is tried again. The server then gets some entries twice, as it can
  after a timeout. To let the server tell, give each entry an id in
  [the sink's function](sinks.md#a-function-for-a-sinks-entries). It runs once per entry, so a retry sends the same id:
  `ConfiguredSink(remote) { it.copy(fields = it.fields + ("id" to Uuid.random())) }`.
- All of it is one call, so it has to fit into the sink's `timeout`. Where that is too short, use `batch = 1`: each
  entry is then a call of its own.

The logger's warning about dropped entries reaches your sink as an entry too. A server that refuses it costs you no
entry: when you reject a whole call that has the warning in it, its entries come once more without it. From the first
rejection on, the warning comes in a call of its own.

A `LogSink` that takes one entry at a time returns `Rejected` from `write` in the same way. From `close()` it is a
failed close like any other error.

## A sink that holds something open

Implement the `LogSink` interface instead when your sink holds something open, such as a connection.

- Its `close()` is called when the logger closes the sink, never during a `write`.
- On the JVM, Android and native it runs on the sink's own worker, never on the thread that called `Log.close()`. So it
  must not need that thread.
- A `close()` that hangs does not hold up `Log.close()` past its timeout. While it hangs, the sink writes nothing, so
  give it a limit of its own.
- The next entry after a close must reopen what it needs.
- A `close()` that returns an error, or throws, is a failure of the sink, like a failed write.

The interface's members:

| member                 | default             | what it does                                                         |
|------------------------|---------------------|----------------------------------------------------------------------|
| `name`                 | none, required      | as for the lambda form                                               |
| `onFailure`            | `SinkFailure.Drop()`| as above                                                             |
| `capacity`             | `10_000`            | as above                                                             |
| `drop`                 | `DropPolicy.LeastSevere` | as above                                                        |
| `write(entry, config)` | none, required      | writes one entry; returns `Ok(Unit)` or `Err(SinkError)`             |
| `close()`              | returns `Ok(Unit)`  | releases what the sink holds open; returns `Ok(Unit)` or an `Err`    |

```kotlin
class UploadSink(private val client: UploadClient) : LogSink {
    override val name = "upload"
    override val onFailure = SinkFailure.Retry(atMost = 60.seconds)

    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> =
        if (client.send(entry.message)) Ok(Unit) else Err(SinkError.Dropped(UploadError.Refused))

    override fun close(): EmptyResult<SinkError> {
        client.disconnect()
        return Ok(Unit)
    }
}
```

## A sink that logs

An entry a sink logs from inside its `write`, on the thread of that call, goes to the other sinks and never back to
itself. The same goes for the [function for its entries](sinks.md#a-function-for-a-sinks-entries). The logger cannot
tell that for a client that logs from threads or a dispatcher of its own, nor for two sinks that log into each other,
in their calls or in their functions. Each entry then makes a new one, without end. Set the level of the tag they log
under to `OFF` in the `tags` of one of the sinks, as
[`logger-slf4j`](../../logger-slf4j/README.md#sinks-that-send-over-the-network) shows for a client.
