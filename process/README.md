# process

When someone presses Ctrl-C, runs `kill`, or closes the terminal, your program gets a shutdown request. This module
gives you one handler for all three in Kotlin Multiplatform. It runs on an ordinary thread. When it returns, the
process exits with the code a shell expects.

A signal handler is a hard place to run code. Almost nothing is safe to call in one, and each platform delivers
signals differently. This module takes the request out of the signal handler. It gives it to your code on a thread of
its own (on Node, on its event loop), the same way on every target that has signals.

**Targets:** JVM, Android, js, wasmJs, wasmWasi, linuxX64, linuxArm64, mingwX64, androidNativeArm64,
androidNativeX64, androidNativeArm32, androidNativeX86. macOS and iOS are not built yet: their C part needs a Mac
to compile.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:process:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- Everything is in the package `com.fromwau.kern.process`.
- Needs what [every kern module needs](../README.md#requirements).

## Stopping a server

A server already has a way to stop. You only need to call it when a request comes.

```kotlin
import com.fromwau.kern.process.onShutdownRequest
import com.fromwau.kern.result.onError

fun main() {
    val server = startServer()
    onShutdownRequest { server.stop() }
        .onError { println("shutdown requests are not handled: $it") }
    server.awaitTermination()
}
```

- The handler is a plain `(ShutdownRequest) -> Unit`, not a `suspend` function.
- It runs once, for the first request.
- It runs on a thread of its own (on Node, on its event loop).
- It gets which request it was.

When it returns, the process exits with the `exitCode` you passed. Without one, it exits with that request's
`ShutdownRequest.exitCode`:

| request | `ShutdownRequest` | `exitCode` |
|---|---|---|
| Ctrl-C (`SIGINT`) | `Interrupt` | 130 |
| `kill` (`SIGTERM`) | `Terminate` | 143 |
| the terminal closes (`SIGHUP`) | `Hangup` | 129 |

These are the shell's 128+N codes for a process ended by signal N, so a script sees the same code as when no handler
was installed. The exit is the platform's normal one: shutdown hooks run on the JVM, and `atexit` handlers natively.

**Your own exit code:** pass it as `exitCode`, as in `onShutdownRequest(exitCode = 0) { server.stop() }`.

- The process exits with it once the handler returns.
- Shutdown hooks and `atexit` handlers still run.
- It must be in 0..255. Anything else throws `IllegalArgumentException` and installs nothing.
- Validate a code read from configuration before starting other threads. That exception ends only the thread that
  calls `onShutdownRequest`.
- A systemd service counts exit 143 as a failure, so either pass `exitCode = 0` or set `SuccessExitStatus=143` in its
  unit (add 129 and 130 as needed).

**A handler that throws** does not stop the exit. kern does not catch the throw: it is reported as an uncaught
exception, to the thread's uncaught exception handler on the JVM, to your `setUnhandledExceptionHook` natively, or
printed to standard error without one. The process exits with the request's code, since `exitCode` is used only when
the handler returns.

## Stopping a worker loop

A loop that takes one job after another can stop itself between jobs. `stopOnShutdownRequest` installs no handler.
It records the first request. Your loop polls it and stops on its own:

```kotlin
import com.fromwau.kern.process.stopOnShutdownRequest
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.onError

fun main() {
    val stop = stopOnShutdownRequest()
        .onError { println("shutdown requests are not handled: $it") }
        .getOrNull()
    try {
        while (stop?.requested != true) processNextJob()
    } finally {
        deleteTempFiles()
    }
}
```

- Before a request, the process ends as usual.
- After a request, the process ends when `main` returns or anything exits. Any exit counts.
- It ends with the `exitCode` you passed. Without one, it ends with the request's code.
- `stop.request` says which request it was.
- It shares `onShutdownRequest`'s one install per process, its errors and its 0..255 rule.
- A second request ends the process at once, as for a handler.

**A crash counts as an exit too** on the JVM, so with `exitCode = 0` a cleanup that crashes exits 0. Leave `exitCode`
null if a crash must not look like success. Natively a throw escaping `main` ends the process as Kotlin/Native does, at
once.

### Details per platform

**JVM:**

- A jlink or jpackage image needs the `jdk.unsupported` module, where the JDK's signal API lives. Without it,
  installing answers `ShutdownError.MissingModule("jdk.unsupported")` and changes nothing.
- Your shutdown hooks finish first. Then the process ends with the stop's code.
- A hook marked daemon may be cut off, unless kern itself starts the exit.
- In a program started by the `java` launcher, once `main` has returned, a request ends the process even while
  another non-daemon thread runs. It would do the same without kern.
- A custom launcher may not allow kern to see that `main` returned.
- When `main` returns after a stop, app shutdown hooks finish and other threads are cut off, as under a plain SIGTERM,
  so join the workers that must finish before `main` returns.
- When a thread calls `exitProcess` after a stop, kern also waits for non-daemon threads started after the request,
  so one that never ends keeps the process alive until a second request.
- A shutdown hook that never returns keeps the process alive too, as it would in a plain JVM shutdown.
- Do not call `exitProcess` from a shutdown hook. The JVM blocks there, and only a second request ends it.
- The exit is a `Runtime.halt`, so files marked with `File.deleteOnExit` are not deleted.

**Linux, androidNative:**

- `atexit` handlers you registered after the call run first.
- An exception escaping `main` ends the process as Kotlin/Native does, at once, without the stop's code.

**Node:**

- Requests arrive on the event loop, so a loop that never yields never sees one.
- Poll from asynchronous code, such as a coroutine that suspends between jobs.

### On the JVM, with a handler instead

Here the handler asks main's loop to stop. Then it waits until the loop has finished its last job:

```kotlin
import com.fromwau.kern.process.onShutdownRequest
import com.fromwau.kern.result.onError
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

fun main() {
    val stopping = AtomicBoolean(false)
    val stopped = CountDownLatch(1)
    onShutdownRequest {
        stopping.set(true)
        stopped.await()
    }.onError { println("shutdown requests are not handled: $it") }
    try {
        while (!stopping.get()) processNextJob()
    } finally {
        stopped.countDown()
    }
}
```

- The process exits once the handler returns, after the loop's last job.
- A job that blocks, such as `queue.take()`, never sees `stopping`. Poll with a timeout instead, or interrupt the
  worker from the handler.
- Leave the loop by returning or throwing. Never call `exitProcess` inside it. That skips the `finally`, and the
  handler then waits for `stopped` forever.

## While a request is handled

Your handler runs while the rest of the program keeps going. These are the rules for what can happen meanwhile.

**A second request ends the process at once**, with its own code. This holds whether your handler is still running or
the process is already exiting.

- So `SIGTERM` and then `SIGHUP` exits 129.
- A user whose first Ctrl-C hangs can press it again.
- Nothing else runs then: no rest of your handler, no `finally` blocks, no shutdown hooks and no `atexit` handlers.
- Under Node, only the process's `'exit'` listeners run.
- So in your cleanup, delete partial files first.

**Bound a slow handler yourself.** kern has no timeout of its own. Docker and systemd do not send a second request
when the handler takes too long. After their own stop timeout they send `SIGKILL`, which ends the process without
warning. Give your drain a deadline shorter than theirs.

**Do not call `exitProcess` in the handler.**

- Natively, when `main` has returned or is exiting, that call blocks forever. The C library's exit already under way
  holds the lock it needs.
- On the JVM, an `exitProcess` in the handler while `main` is exiting at the same time leaves `main`'s code.

**Main may return or exit while the handler runs.** On the JVM, Linux and androidNative the process then still waits
for the handler. It exits with the handler's code, whether `main` returned or a thread called `exitProcess`. On the
JVM this holds when `main` throws too, after its stack trace is printed. Natively a throw escaping `main` ends the
process as Kotlin/Native does, at once.

- Natively, `atexit` handlers you registered before calling `onShutdownRequest` do not run in that case. Those
  registered after it run before the wait.
- On the JVM such an exit starts your shutdown hooks at once, alongside the handler. JVM hooks always run concurrently.
  A hook still running when the handler finishes is cut off.
- Windows native does not wait yet.

**A main thread reading standard input**, as `readlnOrNull()` does, keeps a native program from exiting after your
handler returns. It waits until that read returns, because the C library's exit waits for that stream. A second
request ends it at once.

## Requests that never reach your code

Some signals never reach your handler. Check these when a stop does nothing.

**A request ignored at startup stays ignored.**

- `nohup app` starts it with `SIGHUP` ignored, so the program keeps running when the terminal closes.
- A shell script's `app &` starts it with `SIGINT` ignored.
- Those stay ignored. The other requests are still handled.
- Under Node a program cannot see this, so there all three are handled.
- Windows has no such check yet.

A test harness that starts your program with `&` from a non-interactive shell therefore cannot reach it with Ctrl-C's
`SIGINT`. Send `SIGTERM` instead. Running the program under `script` or another pty from such a backgrounded job does
not reset it.

**Signals that are not requests:**

- `SIGKILL` and `SIGSTOP` cannot be caught on any platform, so `kill -9` ends the process without running anything.
- `SIGQUIT` (Ctrl-\\) is not a shutdown request. Natively it ends the process, with a core dump where the core size
  limit allows one; the JVM prints a thread dump and keeps running.
- Natively, a write to a closed pipe ends the process by `SIGPIPE` (a shell shows 141) and runs no handler. To act on
  it instead, see [Writes to a closed pipe](#writes-to-a-closed-pipe).

## Writes to a closed pipe

On Linux a write to a pipe or socket whose reader is gone ends the process by `SIGPIPE` before the write can fail,
and a write past the file size limit (`ulimit -f`) ends it by `SIGXFSZ`. `yourtool | head -1` then stops quietly,
which is usually right, but nothing runs after it: no `finally`, no temporary file removed, no last message.

`handleWriteSignals()` makes such a write fail instead, with `EPIPE` or `EFBIG`, which kern:terminal reports as
`WriteError.BrokenPipe` and `WriteError.Refused`. Once your cleanup is done, `endByBrokenPipe()` ends the process by
`SIGPIPE` after all, so the program that started yours sees what it sees from GNU tools:

```kotlin
import com.fromwau.kern.process.endByBrokenPipe
import com.fromwau.kern.process.handleWriteSignals
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.isSuccess
import com.fromwau.kern.result.onError
import com.fromwau.kern.terminal.BROKEN_PIPE_EXIT
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.terminal.defaultTerminal
import kotlin.system.exitProcess

fun main() {
    val terminal = defaultTerminal()
    handleWriteSignals().onError { terminal.err("a closed pipe still ends this program: $it\n") }
    printReport(terminal)
    terminal.afterWrites { written ->
        removeTemporaryFiles()
        if (written.errorOrNull() is WriteError.BrokenPipe) {
            endByBrokenPipe()
            exitProcess(BROKEN_PIPE_EXIT)
        }
        exitProcess(if (written.isSuccess()) 0 else 1)
    }
}
```

- Call `handleWriteSignals()` first thing in `main`. It changes the whole process, every thread and library in it.
- It gives each signal a handler that does nothing. A handler your program set stays, except a three-argument
  (`SA_SIGINFO`) one on Android native: Android 5 and 6 install their crash reporter there before `main`, which reports
  a crash and ends the process anyway.
- It replaces an ignore too, which your program usually inherited: Python's `os.system` starts programs with both
  signals ignored. Your program's own writes fail either way.
- Programs your program starts still get both signals at their default, so `yes` started from yours still stops quietly
  in `yes | head -1`. A handler is reset when a program starts; an ignore (`SIG_IGN`) would not be, which is why this is
  not `signal(SIGPIPE, SIG_IGN)`. kern:exec also resets both in the children it starts.
- **Kotlin/Native's `println` drops write errors.** Under this call a loop that only prints never learns its reader is
  gone, where `SIGPIPE` used to end it. Output past `ulimit -f` is lost while the program exits 0, where `SIGXFSZ` used
  to end it loudly. Write through kern:terminal, which reports both.
- On the JVM, `println` and `System.out` drop write errors as well. Check `System.out.checkError()`, or write through
  kern:terminal.
- A `kill -PIPE` from outside no longer ends the process either, so `timeout -s PIPE` stops working on it. It does
  interrupt a thread waiting in `poll`, `epoll_wait` or a sleep, which then returns early with `EINTR`.
- `endByBrokenPipe()` does not return on Linux and androidNative unless the system refuses, which answers
  `System(code)`. Once a shutdown request has arrived it exits instead, as any exit does then: after an
  `onShutdownRequest` handler and with its code, or with the stop's. Called from that handler itself, it still raises
  `SIGPIPE`. Elsewhere it answers `Unsupported`, and the `exitProcess` after it ends the process with 141, the code a
  shell shows for `SIGPIPE`.
- The sample's `BrokenPipe` branch runs where kern:terminal can tell a closed pipe: Linux, androidNative and Windows
  native. The JVM reports it as `Unknown`, so the sample exits 1 there. Node and WASI report `BrokenPipe` too, but have
  no `exitProcess`: end the process there as your platform does.

| platform | `handleWriteSignals()` | `endByBrokenPipe()` |
|---|---|---|
| Linux, androidNative | installs the handler: `Ok` | dies by `SIGPIPE` |
| JVM | nothing to do, the JVM catches both signals itself: `Ok` | `Unsupported` |
| Android app | nothing to do, the runtime blocks `SIGPIPE`: `Ok` | `Unsupported` |
| Node (js, wasmJs) | nothing to do, Node ignores `SIGPIPE`: `Ok` | `Unsupported` |
| Windows native, WASI, browser | nothing to do, no such signals: `Ok` | `Unsupported` |

macOS and iOS are not built yet (see Targets). There `signal(SIGPIPE, SIG_IGN)` is the way, with the cost named
above: programs started from yours inherit the ignore.

## In a library

Leave the call to the application. A process has one handler, and the application picks the exit code. Expose a stop
function, or take a `ShutdownSource`, whose members are

```kotlin
fun onShutdownRequest(exitCode: Int? = null, handler: (ShutdownRequest) -> Unit): Result<Unit, ShutdownError>
fun stopOnShutdownRequest(exitCode: Int? = null): Result<ShutdownStop, ShutdownError>
```

and call them without an `exitCode`. The application passes `systemShutdownSource()`, or wraps it to choose a code:

```kotlin
class WithExitCode(private val source: ShutdownSource, private val code: Int) : ShutdownSource {
    override fun onShutdownRequest(
        exitCode: Int?,
        handler: (ShutdownRequest) -> Unit,
    ): Result<Unit, ShutdownError> = source.onShutdownRequest(exitCode ?: code, handler)

    override fun stopOnShutdownRequest(exitCode: Int?): Result<ShutdownStop, ShutdownError> =
        source.stopOnShutdownRequest(exitCode ?: code)
}

val server = LibraryServer(WithExitCode(systemShutdownSource(), code = 0))
```

A wrapper with a code outside 0..255 makes the library's install call throw `IllegalArgumentException`.

## Errors

`onShutdownRequest` returns a `Result<Unit, ShutdownError>`. `stopOnShutdownRequest` returns a
`Result<ShutdownStop, ShutdownError>`. Installing is all or nothing: on an error nothing stays installed.

| `ShutdownError` | when |
|---|---|
| `AlreadyInstalled` | a handler or a stop is already installed in this process |
| `Unsupported` | no requests reach this platform: a browser, WASI, or an Android app |
| `Reserved(requests)` | the JVM keeps the requests in `requests` for itself |
| `OutOfResources` | the system ran out of file descriptors, threads or memory |
| `System(code)` | the system refused for another reason |

- For `AlreadyInstalled`, a call that failed does not count as installed.
- The JVM keeps all three requests for itself with `-Xrs`.
- The `code` of `System` is the system's `errno`, or `GetLastError` on Windows.

```kotlin
import com.fromwau.kern.process.ShutdownError
import com.fromwau.kern.result.Result

when (val installed = onShutdownRequest { server.stop() }) {
    is Result.Success -> Unit
    is Result.Error -> when (val error = installed.error) {
        ShutdownError.AlreadyInstalled -> println("another part of the program already handles shutdown requests")
        ShutdownError.Unsupported -> println("this platform sends no shutdown requests")
        is ShutdownError.MissingModule -> println("add ${error.module} to the JVM image")
        is ShutdownError.Reserved -> println("the JVM keeps ${error.requests} for itself")
        ShutdownError.OutOfResources -> println("out of resources")
        is ShutdownError.System -> println("the system refused: ${error.code}")
    }
}
```

Import kern's `Result`. Without it, `Result` is Kotlin's own and the `when` does not compile.

`handleWriteSignals()` and `endByBrokenPipe()` return a `Result<Unit, WriteSignalError>`:

| `WriteSignalError` | when |
|---|---|
| `Unsupported` | `endByBrokenPipe()` only: no process here can end by `SIGPIPE` |
| `System(code)` | the system refused, with its `errno`; `handleWriteSignals()` then changed nothing |

## Platforms

| platform | requests | how |
|---|---|---|
| Linux, androidNative | `SIGINT`, `SIGTERM`, `SIGHUP` | a C signal handler wakes a thread of the module's own |
| JVM on Linux and macOS | `SIGINT`, `SIGTERM`, `SIGHUP` | `sun.misc.Signal` |
| JVM on Windows | `SIGINT`, `SIGTERM` | the JVM there has no `SIGHUP` |
| Windows native (mingwX64) | Ctrl-C and Ctrl-Break as `Interrupt`, closing the console as `Hangup` | `SetConsoleCtrlHandler` |
| Node (js, wasmJs) | `SIGINT`, `SIGTERM`, `SIGHUP` | `process.on` |
| browser, WASI, Android app | none | `Unsupported` |

- On Linux and androidNative, the module's own thread runs your handler.
- On the JVM on Linux and macOS, your handler runs on a thread of its own.
- On Windows native, a launcher that started your program in a process group of its own can stop it only by
  Ctrl-Break, since Ctrl-C cannot be sent to one group, so Ctrl-Break runs your handler too.

**Closing a Windows console** gives your handler about 5 seconds. With a stop, it gives `main` the same. Windows
ends the process then, however far it got.

**Node runs your handler on its event loop**, the program's only thread.

- A handler that blocks without returning keeps a second request from ever arriving.
- The process exits as soon as the handler returns, so asynchronous work it starts does not finish.
- The exit is `process.exit`, also for a second request, so the process's `'exit'` listeners still run.

**An Android app** is ended by the system with `SIGKILL`, which no handler sees, so there the answer is
`Unsupported`. Use the activity and service lifecycle instead.

## Testing

Code that takes a `ShutdownSource` can be tested with `FakeShutdownSource` from `kern:process-test`. It sends a
request to your handler on the test's thread without ending the process. See the
[process-test README](../process-test/README.md).

## License

[Apache-2.0](../LICENSE).
