# process-test

You cannot press Ctrl-C inside a unit test, and a real shutdown request would end the test run. This module gives
you a fake instead. `FakeShutdownSource` is a test `ShutdownSource` for [`kern:process`](../process/README.md).

- It runs your shutdown handler when the test sends a request, on the test's own thread.
- It records the exit code the process would have ended with.
- Nothing exits.

**Targets:** the same as [`kern:process`](../process/README.md).

## Quick start

```kotlin
dependencies {
    testImplementation("com.fromwau.kern:process-test:$kernVersion")
}
```

A loop that polls a stop, tested by sending it a Ctrl-C between two jobs:

```kotlin
import com.fromwau.kern.process.*
import com.fromwau.kern.process.test.FakeShutdownSource
import com.fromwau.kern.result.getOrNull
import kotlin.test.*

fun runJobs(source: ShutdownSource, jobs: List<() -> Unit>): Int {
    val stop = source.stopOnShutdownRequest().getOrNull() ?: return 0
    var done = 0
    for (job in jobs) {
        if (stop.requested) break
        job()
        done++
    }
    return done
}

@Test
fun `an interrupt stops the loop before the next job`() {
    val source = FakeShutdownSource()

    val done = runJobs(source, listOf({ source.request(ShutdownRequest.Interrupt) }, {}))

    assertEquals(1, done)
    assertEquals(130, source.exitCode)
}
```

The rest of the page covers the build setup, sending a request to a handler, and the fake's sharp edges.

## Add to your build

```kotlin
dependencies {
    testImplementation("com.fromwau.kern:process-test:$kernVersion")
}
```

- KMP consumers put it in `commonTest`.
- `kern:process` comes along as `api`.
- `FakeShutdownSource` is in the package `com.fromwau.kern.process.test`.
- Needs what [every kern module needs](../README.md#requirements).

## Sending a request

Write the code under test against `ShutdownSource`. Pass it `systemShutdownSource()` in the program and a
`FakeShutdownSource` in the test:

```kotlin
import com.fromwau.kern.process.*
import com.fromwau.kern.process.test.FakeShutdownSource
import com.fromwau.kern.result.onError
import kotlin.test.*

class Server(source: ShutdownSource) {
    var stopped = false
        private set

    init {
        source.onShutdownRequest { stopped = true }
            .onError { println("shutdown requests are not handled: $it") }
    }
}

@Test
fun `a terminate request stops the server`() {
    val source = FakeShutdownSource()
    val server = Server(source)

    source.request(ShutdownRequest.Terminate)

    assertTrue(server.stopped)
    assertEquals(143, source.exitCode)
}
```

| member | what it does |
|---|---|
| `installed` | whether a handler or a stop is installed |
| `stopOnShutdownRequest(exitCode)` | returns a `ShutdownStop` that the first request sets |
| `exitOnShutdownRequest(handler)` | installs a handler whose result becomes `exitCode` |
| `request(request)` | the first request runs the handler or sets the stop; what the handler throws reaches you |
| `exitCode` | null until a request arrives, then the code the process would end with |
| `failWith(error)` | makes the next install return `error` |

- `request`: a later request only records its code, as the process would end at once.
- `exitCode` is the `exitCode` given at install or returned by the handler, or the request's own. It is the request's own when the handler
  throws. A later request replaces it with its own code.
- `failWith(error)` applies to the next install that is not `AlreadyInstalled`. That call returns `error` and installs nothing. The call after it installs as usual.

The fake follows the real rules:

- A second install, of either kind, after a successful one answers `ShutdownError.AlreadyInstalled`.
- An `exitCode` outside 0..255 answers `ShutdownError.ExitCodeOutOfRange` and installs nothing.

## Sharp edges

**Install before sending requests.** A request with no handler installed counts as the process ending. It records its
code and runs nothing. So a handler installed after it never runs.

**The handler runs on the thread calling `request`**, before `request` returns.

- A handler that waits for something that same thread must do deadlocks. A worker loop the test drives is one example.
  Send the request from another thread instead.
- With `stopOnShutdownRequest` there is nothing to deadlock, since `request` only sets the stop.

**The fake cannot end a handler early.** A second request sent while the handler runs records its code. That holds
whether it comes from the handler itself or another thread. But the rest of the handler still runs. Only `exitCode`
shows that a real process would have ended there.

**A handler that calls `exitProcess` still ends the process.** In a test, that is the test run itself.

## License

[Apache-2.0](../LICENSE).
