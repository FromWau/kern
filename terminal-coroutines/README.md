# terminal-coroutines

[`kern:terminal`](../terminal/README.md) for coroutine code.

A long output piped into `head` should stop soon after `head` goes away. `outEach` writes a `Flow` to standard
output. It stops collecting the flow at the first failed write there.

```kotlin
import com.fromwau.kern.terminal.coroutines.outEach

val written = terminal.outEach(lines.map { "$it\n" })   // EmptyResult<WriteError>
```

**Targets:** the same as [`kern:terminal`](../terminal/README.md).

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:terminal-coroutines:$kernVersion")
}
```

This program prints ten million lines and turns how the writing ended into an exit code:

```kotlin
import com.fromwau.kern.result.Result
import com.fromwau.kern.terminal.*
import com.fromwau.kern.terminal.coroutines.outEach
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

fun main() {
    exitProcess(runBlocking { printLines(defaultTerminal(), count = 10_000_000) })
}

suspend fun printLines(terminal: Terminal, count: Int): Int =
    when (val written = terminal.outEach((1..count).asFlow().map { "line $it\n" })) {
        is Result.Success -> 0
        is Result.Error -> if (written.error is WriteError.BrokenPipe) BROKEN_PIPE_EXIT else 1
    }
```

The rest of the page covers the build setup and how `outEach` behaves.

## Add to your build

```kotlin
dependencies {
    implementation("com.fromwau.kern:terminal-coroutines:$kernVersion")
}
```

- It brings `kern:terminal` and kotlinx-coroutines with it.
- Needs what [every kern module needs](../README.md#requirements).

## How it behaves

- It writes each piece as given, with no newline added.
- Pieces are joined into writes of about 64 K characters. A longer piece is written alone, never split.
- `Styled` pieces are coloured when `terminal.ansi` is true.
- After each write it waits with `awaitWriteResult()`, so a failure is seen before the next write.
- Each write runs on the optional `dispatcher`, `Dispatchers.IO` by default, so a write that blocks, such as one to a
  full pipe, never blocks the thread your coroutine runs on. On JS, Wasm and WASI, which have one thread, the default
  is `Dispatchers.Default`. The flow is collected on your coroutine's context.

It returns success after the last piece, also for an empty flow, or a failure, as `awaitWriteResult()` answers it.

- When a write to standard output fails, the flow is cancelled. The piece that did not fit in that write is the last
  one collected.
- A failed standard error does not stop the output. It is reported at the end.
- If the flow or a write throws, the exception reaches you.
- Cancelling the caller cancels the writing.

For code that does not suspend, `kern:terminal` has `outEach` for a `Sequence`. It calls a block when it is done.

## License

[Apache-2.0](../LICENSE).
