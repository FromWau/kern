# A full memory or stack

What logging does in a program that runs out of memory or stack. You need this page only when that happens to yours.

Part of [`logger`](../README.md).

This is rare. Two habits spare you most of what follows: use `Log` once as your program starts, such as to configure it,
and end the program with `Log.close()`.

## What a log call or a sink loses

- An entry the call could not queue counts as dropped for every sink that would have taken it, and one line on standard
  error says why. That line can be missing where there is no room to print it either, so go by what `flush`, `close` and
  `health` say. The count needs no memory. Where the stack is that full, a call whose tag cannot be looked at any more
  also counts for a sink that takes its level for other tags only, and from JDK 22 on, calls on several threads that
  fail in the very same moment may count as one.
- A call that cannot even begin, for want of stack or of memory for its message block or its fields, throws that error
  to you as any other call does, and then nothing is counted.
- On the JVM a full heap can also end a method halfway once the JIT has compiled it, without its `catch` and `finally`.
  When that hits a log call, the call can, in rare cases, throw an `OutOfMemoryError` at you, whether its entry was
  queued or not. That one entry may then be neither written nor counted, and an entry under `DropPolicy.Wait` can be
  passed by the next of its thread. No lock of the logger stays taken, and the logger goes on: retries, `flush` and
  `close` work as before.
- `awaitFlushed` and `awaitClosed` suspend your coroutine, and on a full heap the coroutine library can fail to resume
  it, whatever it waits for. Such a call never returns. The logger cannot mend that, so where your program may be out of
  memory, end it with `flush` or `close`, which block their thread and return by their timeout.
- On the JVM and Android a removed sink takes the entries of log calls under way for five seconds at most. A call that
  stands still longer than that before its entry is queued loses it to the removed sink, and that is counted.
- An entry such a call did queue may stay queued until the next log call, `flush` or `close`, so an app that ends
  without any of them loses it.
- Collectors of `health` and the logger's other flows may miss a change made around such a call until the next change.
  Where the memory was full, that can take a change more than a second later.
  On the JVM a heap that is full again and again can, in rare cases, end their updates for good. Reading `value` is right
  at once, always.
- A `configure` that throws has changed nothing. One that returns `Ok` is in force, even where the memory was too full
  to start or close one of its sinks: the next log call that a sink takes, `flush` or `close` does that.
- A sink whose worker fails on a full memory goes on by itself within a moment of there being room again, or at the next
  log call, `flush` or `close`. The entries the worker had taken are lost and counted. `flush`, `close` and `health` do
  not throw what broke there. An entry in a send that was cut off this way counts as lost, though it may have arrived.
- On the JVM and Android `flush` and `close` change nothing with less than about 35 KB of stack left, or 65 KB until the
  JVM has compiled the check. They report what is queued or held as pending and leave it to the sinks' own workers,
  which do not cut a backoff short for it. `close` leaves the sinks open, and a hold goes on. A loss is reported by the
  next call that has room. With almost none left they throw a `StackOverflowError`, and have changed nothing either.
- On Kotlin/Native a full memory or a full stack ends the process, in the logger as anywhere. Give a thread that logs
  128 KB of stack or more.

## The first use

The first use of a logger, of `Log`, of a built-in sink, of a format or of `SinkFailure.Drop()` or `Retry()` without
a backoff looks for room before it loads anything, since a class that first loads without room can stay broken until the
process ends. Where there is too little, the first use of `Log` throws, the first entry is counted as lost, and a later
use works:

- On the JVM and Android it needs 8 MB of free memory for a moment, or it throws an `OutOfMemoryError`. A thread of the
  logger's then loads all that a logger and its sinks need, except a `FileSink`, so that a memory which fills up later
  breaks none of it. The call waits for that, as a rule two or three tenths of a second and at most 5 seconds.
  A thread with too little stack to load it by itself waits longer on a very slow machine, as long as the loading goes
  on.
- If that makes your app start too slowly, touch `Log` once on a background thread as the app starts. Your main thread
  then waits only if it logs before that is done.
- Where the stack is small or nearly full there, it throws a `StackOverflowError` with less than about 25 KB left, or
  while the caller holds a lock that the loading needs. It notices such a lock after 5 to 7 seconds.
  Making a `Logger` of your own throws it with less than about 45 KB left, and not only the first time.
- The JVM keeps part of each thread's stack to itself, so give a thread that may be the first to use `Log`, or that
  makes a `Logger`, a stack of 256 KB or more. On Windows a thread made with 64 KB or less always throws when it is the
  first to use `Log`. Once another thread has used `Log`, it can log.
- On JS and Wasm it throws with less than about 100 KB of stack left, a tenth of what Node.js gives. `flush` and `close`
  write on your stack there. With less left than that, they leave the queue to the sinks' own workers, which write it
  once your code returns, and report it as pending. A `close` drops what is not written once its time is up, or at
  once without time. With less than about 60 KB left they change nothing at all, as on the JVM. On JS, a `flush` or
  `close` throws the engine's `RangeError` at you where it has no room to compile what the call runs.
- On Wasm no Kotlin code can catch the engine's own error for a full stack. With less than about 60 KB left, a first log
  call, `flush` or `close` can throw it at you, and then nothing is counted.

## What can break for good

Each of these lasts until the process ends:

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
  `flush`, `close`, `awaitFlushed` and `awaitClosed` do not need it to return by their timeout. A failed write under
  `Retry`, and a `SuspendingSink` that waits for more entries, then go on only at the next `flush` or `close`. A `send`
  that hangs is no longer cancelled, and a removed sink that hangs is not let go of.
- A `send` under way that the full memory stopped halfway inside your code or a library, as the logger cannot tell it
  from one that takes its time. Its sink then stays silent, with its entries in `queued`, and `flush` and `close` say
  so, until you remove the sink and add a new one.
