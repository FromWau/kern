# Writing a sink

A sink of your own that talks to a disk or a network, or holds a connection open. The
[README](../README.md#a-sink-of-your-own) shows the lambda form and its parameters.

Part of [`logger`](../README.md).

## A write that hangs

A sink that talks to a disk or a network can get stuck in one call.

The logger never interrupts a write. While the sink is configured, it never times one out either. A call that hangs
holds up that sink's queue. Every flush or close waits for it until its own timeout.

A sink you removed with `configure` gets five seconds per call, a `write` or its `close()`. Once one call has run for
five seconds without returning, the sink is `Abandoned`. That holds whether the call started before or after the
removal. Then:

- The entries in that call and those still queued count as lost under its name.
- No flush or close waits for it from then on. A flush or close already waiting stops waiting for it at that moment.
- The sink leaves `Log.draining`. It is listed in `Log.abandoned` until its stuck call returns.

If a write returns later, its result is ignored and the sink's `close()` runs. Entries it wrote then still count in
`Lost`, since they were counted when it was abandoned. A removed sink whose writes keep returning, however slowly,
writes its whole queue.

On the JVM and native, a call that hangs holds its own thread until it returns. That is never a thread that other sinks
or your app need, so other sinks go on writing, and your own `Dispatchers.IO` work goes on running.

So give a network call its client's own timeout. When it fails, return `Err(SinkError.Dropped(reason))`. Use your own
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
    override val onFailure = SinkFailure.Retry(backoff = 5.seconds)

    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> =
        if (client.send(entry.message)) Ok(Unit) else Err(SinkError.Dropped(UploadError.Refused))

    override fun close(): EmptyResult<SinkError> {
        client.disconnect()
        return Ok(Unit)
    }
}
```
