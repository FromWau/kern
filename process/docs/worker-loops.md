# Stopping a worker loop

What `stopOnShutdownRequest` does on each platform once a request has come, and how to stop a loop with a
handler on the JVM instead.

Part of [`process`](../README.md).

## Details per platform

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

**Linux:**

- `atexit` handlers you registered after the call run first, then C stdio's buffered output is flushed. Without an
  `exitCode` the process then ends by the request's signal, as it would without kern.
- An exception escaping `main` ends the process as Kotlin/Native does, at once, without the stop's code.
- A loop blocked in a read or write without a timeout, on a pipe, a terminal or a socket, keeps waiting after a
  request and never checks `stop.requested`. Wait with a timeout, as `poll` does, and check between waits.

## On the JVM, with a handler instead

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
