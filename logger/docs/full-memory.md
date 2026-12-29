# A full memory or stack

What logging does in a program that runs out of memory or stack. You need this page only when that happens to yours.

Part of [`logger`](../README.md).

**Use `Log` once as your program starts**, such as to configure it, and write a line to each sink. The JVM loads a class
at its first use, and a class whose loading finds the stack or the memory full can stay broken until the process ends.
That holds for the classes of the logger, of its sinks and of every library. What has worked once is loaded.

## A log call

A log call that finds the stack or the memory full drops its entry and returns:

- The entry counts for every sink that would have taken it, as `DropCause.NO_ROOM` in
  [`health`](failures.md#watching-a-sinks-health). `flush` and `close` report it as lost.
- The next write of such a sink begins with a warning that says how many it lost.
- The next call that has room works as usual.

Two limits of the count:

- When the stack is so full that the call cannot look at its tag, the entry also counts for a sink that takes its level
  for other tags only.
- Two threads that drop an entry in the same moment can count as one.

The logger can catch only what happens inside its call. Two things come before that, and nothing is counted when they
fail:

- Your line of code makes the fields and the message block first. On a full heap it can throw an `OutOfMemoryError`
  there.
- The call itself needs a piece of the stack. Where not even that is left, the platform throws its own error at you, as
  for any call of yours: a `StackOverflowError` on the JVM and Android, a `RangeError` on JS.

## flush, close and configure

- `flush` returns `FlushError.NoRoom`. What is queued stays queued. A hold may go on.
- `close`, of the logger or of one sink, returns `CloseError.NoRoom`. Some sinks may be closed by then, and what is
  queued may stay queued.
- `configure` returns `ConfigError.NoRoom`, and nothing has changed. Or it returns `Ok`, and the change is in force.
  What it had no room to do for a removed sink is then done by the next `flush` or `close`, or by the next log call that
  some sink takes.
- Making a `Logger` throws, and so does the first use of `Log`. The next use of `Log` tries again.

**An error of your own can look the same.** `configure` returns `ConfigError.NoRoom` too when your block, or a property
of a new sink, throws one of these itself:

- a `VirtualMachineError` on the JVM and Android, which `StackOverflowError` and `OutOfMemoryError` are,
- an `OutOfMemoryError` on Kotlin/Native,
- a `RangeError` on JS. `"x".repeat(-1)` throws one as well, so a plain mistake in the block can end as `NoRoom`.

## Where the logger cannot help

**The JVM and Android, a full heap.** Prefer `flush` and `close` there, which block their thread and return by their
timeout. `awaitFlushed` and `awaitClosed` suspend your coroutine, and on a full heap the coroutine library can fail to
resume it. In the same way it can lose a `send` of a [`SuspendingSink`](your-own-sink.md#a-sink-that-suspends) halfway.
That sink then stays silent, with its entries in `queued`, and every `flush` and `close` says so in time. Remove it and
add a new one.

**Kotlin/Native.** On a full stack the system ends the process, and no code of the program runs any more, the logger's
neither. Where the system gives the program no more memory, Kotlin's runtime ends it as well. The logger can only handle
what the runtime throws as an `OutOfMemoryError`.

**Wasm, a full stack.** Kotlin code cannot catch the engine's error. A log call, `flush` or `close` can end with it, and
then nothing is counted.

**Node.js, a full heap.** The engine ends the process, and no `catch` runs.

**JS, a full stack.** `flush` and `close` return `NoRoom` once they have begun. `awaitFlushed` and `awaitClosed` can
throw the engine's `RangeError` also after that, from the code that Kotlin makes of a suspending function.

How often the engine refused a call before any code of the logger ran was measured on Node.js 26.2.0. Each call was
made on a full stack, from one of the innermost 40 frames, where hardly anything has room. These numbers are
measurements and no promise. Other versions and browsers were not measured.

| call                                           | made | done | counted, or `NoRoom` | thrown by the engine |
|------------------------------------------------|-----:|-----:|---------------------:|---------------------:|
| `log.i { }`                                    | 1888 | 1159 |                  399 |                  330 |
| `log.e(throwable) { }`                         | 1897 |  821 |                  957 |                  119 |
| `logError(log) { }`                            | 1900 |  884 |                  889 |                  127 |
| `logError(log, level = LogLevel.WARN) { }`     | 1897 |  850 |                  897 |                  150 |
| `logError(log, level = { LogLevel.WARN }) { }` | 1896 |  846 |                  875 |                  175 |
| `Log.log(tag, level) { }`                      | 1896 |  880 |                  894 |                  122 |
| `flush()`                                      | 5528 | 2710 |                 2810 |                    8 |
| `flush()` that ends a hold                     | 3754 | 1728 |                 2008 |                   18 |
| `close()`                                      | 1896 |  340 |                 1503 |                   53 |
| `close()` that ends a hold                     | 1890 |  510 |                 1334 |                   46 |
| `close()` of one sink                          | 1894 |  455 |                 1392 |                   47 |
| `configure { }`                                | 1902 |  966 |                  804 |                  132 |

No call threw from the inside of the logger, and no entry of a call that began was lost without being counted.
