# A full memory or stack

What logging does in a program that runs out of memory or stack. You need this page only when that happens to yours.

Part of [`logger`](../README.md).

**Use `Log` once as your program starts**, such as to configure it, and write a line to each sink. The JVM loads a class
at its first use, and a class whose loading finds the stack or the memory full can stay broken until the process ends.
That holds for the classes of the logger, of its sinks and of every library. What has worked once is loaded.

It helps on JS too, with a `flush` after that first line: Node.js and Chromium need much more stack for the first call
of a function than for later ones, as they [compile it then](#where-the-logger-cannot-help).

## A log call

A log call that finds the stack or the memory full drops its entry and returns, but for the rare cases further down:

- Every sink that takes the level of the entry says that it may have lost some, with `hadNoRoom` in its
  [`health`](failures.md#watching-a-sinks-health). `flush` and `close` report that sink in their `Lost`, also where it
  has nothing else to report. How many entries it was is not counted.
- A later write of such a sink begins with a warning that it may have lost entries. A sink gets
  [at most one such warning a second](failures.md#the-warning-in-the-log).
- The next call that has room works as usual.

A call can also have room to queue its entry and none to wake the sink. The entry is not lost then. It can stay queued
until the next log call that this sink takes, or the next `flush` or `close`, that has room.

What a sink says has its limits:

- `hadNoRoom` can be true though the sink lost nothing. It is true as well for a sink that takes the level for other
  tags only or only since a later `configure`, for one that got the entry before the call ran out of room, for the sink
  whose own write logged it, and for a removed sink that is not done yet.
- `hadNoRoom` stays true for as long as the sink is configured, and so does every later `Lost`.
- The number of entries that a full queue dropped is exact, and so are all others in `droppedBy`, but for a
  [call that was cut off](failures.md#watching-a-sinks-health), whose entries count as failed. On a full heap the
  JVM can end the logger in the middle of counting, without its `catch`. Nobody can say then what was missed, so
  `droppedBy`, `dropped` and the `count` of a `Lost` are null from then on. They are null too when that ends a write of
  which the logger does not learn whether the sink took the entries. That holds under `Retry` too, which writes them
  again and may lose none.
- An entry of a hold can be written twice, when the JVM ends the method that queues it in that way.

In these cases an error can reach you, and no sink may say that it lost the entry:

- Your line of code makes the fields and the message block before it calls the logger. On a full heap it can throw an
  `OutOfMemoryError` there.
- The call itself needs a piece of the stack. Where not even that is left, the platform throws its own error at you, as
  for any call of yours: a `StackOverflowError` on the JVM and Android, on JS a `RangeError`, or an
  `InternalError` in Firefox.
- On a full heap the JVM can end a method that it has compiled without running its `catch` and `finally`. In rare cases
  that hits a log call, which then throws an `OutOfMemoryError` from inside the logger, and its entry may be neither
  written nor noted as lost. The logger goes on, and the next call that has room works as usual. Only an entry logged
  within a second of that can stay queued until a further log call, `flush` or `close`.

## flush, close and configure

- `flush` returns `FlushError.NoRoom`. What is queued stays queued. A hold may go on.
- `close`, of the logger or of one sink, returns `CloseError.NoRoom`. Some sinks may be closed by then, and what is
  queued may stay queued.
- On JS `flush` and `close` make sure of some stack before each call into a sink, and return `NoRoom` where there is too
  little. How much is a measured reserve, which is enough for most sinks and no promise. A sink that needs far more can
  still run out of it halfway. That is a failed write, and `onFailure` decides about the entries. `flush` can answer
  `NoRoom` for it, and the next `flush` then reports an entry that this lost, with the engine's error.
- `configure` returns `ConfigError.NoRoom`, and nothing has changed. Or it returns `Ok`, and the change is in force.
  What it had no room to do for a removed sink is then done by the next `flush` or `close`, or by the next log call that
  some sink takes.
- Making a `Logger` throws, and so does the first use of `Log`. The next use of `Log` tries again.

**An error of your own can look the same.** `configure` returns `ConfigError.NoRoom` too when your block, or a property
of a new sink, throws one of these itself:

- a `VirtualMachineError` on the JVM and Android, which `StackOverflowError` and `OutOfMemoryError` are,
- an `OutOfMemoryError` on Kotlin/Native,
- a `RangeError` on JS, or Firefox's `InternalError`. `ByteArray(-1)` throws a `RangeError` as well, so a plain mistake
  in the block can end as `NoRoom`.

## Where the logger cannot help

**The JVM and Android, a full heap.** Prefer `flush` and `close` there, which block their thread and return by their
timeout. `awaitFlushed` and `awaitClosed` suspend your coroutine, and on a full heap the coroutine library can fail to
resume it.

In the same way it can lose a `send` of a [`SuspendingSink`](your-own-sink.md#a-sink-that-suspends):

- Before your code in it runs, that is a failed write with the JVM's error. `onFailure` decides about the entries, and
  the sink goes on at once, or with the next log call, `flush` or `close` that has room. If what was lost is the
  warning about dropped entries right before the sink closes, it closes without that warning. `health` still counts
  those entries.
- Once your code in it has begun, the sink can stay silent, with its entries in `queued`. Every `flush` and `close` says
  so in time. The logger does not send them again by itself, as the destination may have them. Remove the sink and add a
  new one.

**Kotlin/Native.** On a full stack the system ends the process, and no code of the program runs any more, the logger's
neither. So give a thread that logs 128 KB of stack or more. Where the system gives the program no more memory, Kotlin's
runtime ends it as well. The logger can only handle what the runtime throws as an `OutOfMemoryError`.

**Wasm, a full stack.** Kotlin code cannot catch the engine's error. A log call, `flush` or `close` can end with it, and
then no sink says that it lost the entry.

**Node.js, a full heap.** The engine ends the process, and no `catch` runs.

**JS, a full stack.** `flush` and `close` return `NoRoom` once they have begun. `awaitFlushed` and `awaitClosed` can
throw the engine's error, a `RangeError` or Firefox's `InternalError`, also after that, from the code that Kotlin makes
of a suspending function.

On Node.js and in Chromium the first call of a function needs much more stack than later ones, as the engine compiles it
then. So a first log call, `flush` or `close` that you make on a nearly full stack throws the engine's `RangeError` at
you, and `flush` and `close` do not return `NoRoom`. The next call that has room works as usual.

How often the engine refused a call before any code of the logger ran was measured on Node.js 24.22.1. Each call was
made on a full stack, from one of the innermost 40 frames, where hardly anything has room. Each kind of call had run
three times before with room. On Node.js 26.2.0 the engine refused a first `close()` made there every time. These
numbers are measurements and no promise. Other versions and browsers were not measured.

| call                                           | made | done |   noted, or `NoRoom` | thrown by the engine |
|------------------------------------------------|-----:|-----:|---------------------:|---------------------:|
| `log.i { }`                                    | 1892 |  934 |                  820 |                  138 |
| `log.e(throwable) { }`                         | 1886 |  537 |                 1206 |                  143 |
| `logError(log) { }`                            | 1891 |  637 |                 1135 |                  119 |
| `logError(log, level = LogLevel.WARN) { }`     | 1892 |  598 |                 1176 |                  118 |
| `logError(log, level = { LogLevel.WARN }) { }` | 1890 |  596 |                 1126 |                  168 |
| `Log.log(tag, level) { }`                      | 1893 |  693 |                 1086 |                  114 |
| `flush()`                                      | 7632 |    0 |                 7426 |                  206 |
| `flush()` that ends a hold                     | 3792 |   54 |                 3629 |                  109 |
| `close()`                                      | 1890 |    0 |                 1836 |                   54 |
| `close()` that ends a hold                     | 1896 |    0 |                 1806 |                   90 |
| `close()` of one sink                          | 1890 |    0 |                 1836 |                   54 |
| `configure { }`                                | 1890 | 1008 |                  840 |                   42 |

No call threw from the inside of the logger, and no entry of a call that began was lost without a sink that says so.
