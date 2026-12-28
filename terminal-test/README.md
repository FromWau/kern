# terminal-test

A test `Terminal` for [`kern:terminal`](../terminal/README.md).

Code that prints is worth testing: the right text, on the right stream, coloured or not, and the right exit code when
a pipe closes. `RecordingTerminal` keeps what each stream was sent. It answers the width, colour and tty questions
with what you built it with, and standard input holds the bytes you give it. And it fails a stream's writes, or the
read, when you tell it to.

**Targets:** the same as [`kern:terminal`](../terminal/README.md).

## Quick start

```kotlin
dependencies {
    testImplementation("com.fromwau.kern:terminal-test:$kernVersion")
}
```

Write the code under test against `Terminal`, and hand it a `RecordingTerminal` in the test:

```kotlin
import com.fromwau.kern.terminal.*
import com.fromwau.kern.terminal.test.RecordingTerminal
import kotlin.test.Test
import kotlin.test.assertEquals

fun sayHello(terminal: Terminal, name: String) {
    terminal.out("hello, ${name.shellQuoted()}\n")
}

class SayHelloTest {
    @Test
    fun `a name with a space is quoted`() {
        val terminal = RecordingTerminal()

        sayHello(terminal, "Ada Lovelace")

        assertEquals("hello, 'Ada Lovelace'\n", terminal.out)
        assertEquals("", terminal.err)
    }
}
```

The rest of the page covers the build setup, checking what your code writes and in which order, failing a stream,
and feeding standard input.

## Add to your build

```kotlin
dependencies {
    testImplementation("com.fromwau.kern:terminal-test:$kernVersion")
}
```

- KMP consumers put it in `commonTest`.
- `kern:terminal` comes along as `api`.
- `RecordingTerminal` is in the package `com.fromwau.kern.terminal.test`.
- Needs what [every kern module needs](../README.md#requirements).

## Checking what your code writes

Hand a `RecordingTerminal` to the code under test. Then read `out` and `err`, each the text that stream was sent:

```kotlin
import com.fromwau.kern.terminal.*
import com.fromwau.kern.terminal.test.RecordingTerminal
import kotlin.test.*

@Test
fun `a missing file is reported in red`() {
    val terminal = RecordingTerminal(errAnsi = true)

    report(terminal, missing = "notes.txt")

    assertEquals("", terminal.out)
    assertEquals("${Char(27)}[31mnotes.txt is missing${Char(27)}[0m\n", terminal.err)
}
```

Each parameter is what the property of the same name answers. Each defaults to what a test that captures output
should claim:

| parameter        | default | what it answers                        |
|------------------|---------|----------------------------------------|
| `columns`        | `0`     | the width, `0` meaning "do not wrap"   |
| `ansi`           | `false` | whether standard output takes colour   |
| `errAnsi`        | `false` | whether standard error takes colour    |
| `outIsTerminal`  | `false` | whether standard output is a terminal  |
| `errIsTerminal`  | `false` | whether standard error is a terminal   |
| `inIsTerminal`   | `false` | whether standard input is a terminal   |
| `isLinuxConsole` | `false` | whether it is Linux's own text console |

Writes from several threads are kept in the order they were made. So a logger writing from its own thread can use
one too.

### Bytes and names

Code that writes bytes or an `OsString`, as `out(bytes)` and `out(name)` do, is checked through `outBytes` and
`errBytes`: every byte each stream was sent, text as its UTF-8 and bytes as they were given.

```kotlin
@Test
fun `names go back out each with its NUL`() {
    val terminal = RecordingTerminal(input = byteArrayOf(0x62, 0, 0x61, 0))

    sortNames(terminal)

    assertContentEquals(byteArrayOf(0x61, 0, 0x62, 0), terminal.outBytes)
}
```

- `sortNames` here is the code under test: it writes each name of its NUL-separated input back, sorted, each with a
  NUL after it.
- `out` and `err` read the same bytes as UTF-8 text, so bytes that are not UTF-8 show as U+FFFD there, half of a
  surrogate pair as that half, and a character whose bytes came in two writes shows whole.
- A `Write` holds bytes too: `Write(stream, bytes)` builds one, `bytes` reads them, and `text` reads them as UTF-8. A
  write of text equals the write of its UTF-8 bytes.

## Checking the order of both streams

`out` and `err` lose how the two streams interleave. `writes` keeps it: every write to either stream, in the order it
was made, as `2>&1` shows them. Each is a `Write(stream, text)`:

```kotlin
@Test
fun `an error shows between the progress lines around it`() {
    val terminal = RecordingTerminal()

    copy(terminal, listOf("a.txt", "missing.txt", "b.txt"))

    assertEquals(
        listOf(
            Write(Stream.Out, "copied a.txt\n"),
            Write(Stream.Err, "error: missing.txt is missing\n"),
            Write(Stream.Out, "copied b.txt\n"),
        ),
        terminal.writes,
    )
}
```

- `copy` here is the code under test: it prints `copied <file>` to `out` and the error to `err`.
- `Write` is in the package `com.fromwau.kern.terminal.test`, next to `RecordingTerminal`.
- Each read of `writes` is a copy, so a later write does not change a list you already hold.

## Failing a stream

`failWith(error)` fails every later write to `error.stream`:

- Nothing more reaches `out`, `err` or `writes` for that stream. Those writes go to `lostWrites` instead.
- `writeResult()`, `writeResult(stream)`, `afterWrites` and `awaitWriteResult()` report the error from then on.
- What was written before stays in `out` or `err`.

```kotlin
import kotlinx.coroutines.test.runTest

@Test
fun `a closed pipe exits with the broken pipe code`() = runTest {
    val terminal = RecordingTerminal()
    terminal.failWith(WriteError.BrokenPipe(Stream.Out))

    terminal.out("lost\n")

    assertEquals(BROKEN_PIPE_EXIT, finish(terminal))
    assertEquals("", terminal.out)
}
```

`finish` here is the suspending failure handling from kern:terminal's
[Failed writes](../terminal/docs/failed-writes.md#when-the-block-runs) page.
So the test runs in `runTest`, from `org.jetbrains.kotlinx:kotlinx-coroutines-test` at the version matching your
kotlinx-coroutines.

`lostWrites` pins what your code tried to write to a broken stream. A CLI whose standard error fails still writes its
message about the failure there, and the message is lost:

```kotlin
@Test
fun `a full standard error still exits 1 and tries to say why`() = runTest {
    val terminal = RecordingTerminal()
    terminal.failWith(WriteError.Refused(Stream.Err, SystemCause.NoSpace, errno = 28))

    assertEquals(1, finish(terminal))
    assertEquals("", terminal.err)
    assertEquals(
        listOf(Write(Stream.Err, "error: cannot write to standard error: no space left on the device\n")),
        terminal.lostWrites,
    )
}
```

Each `Write` in `lostWrites` is in the order it was made, and each read is a copy, as with `writes`.

### Details

- `writeResult()` reports standard output's failure before standard error's, as a real terminal does.
- A second `failWith` for the same stream replaces the first.
- `afterWrites` runs its block at once, since a `RecordingTerminal` has no writes to wait for.
- A call to `afterWrites` from inside a block runs once that block returns, as on the real terminal.

## Feeding standard input

`input` is what `readIn()` reads, byte for byte, the first time. A second read finds nothing more, as with a pipe:

```kotlin
@Test
fun `the piped name is greeted`() {
    val terminal = RecordingTerminal(input = "kern\n".encodeToByteArray())

    greet(terminal)

    assertEquals("hello, kern\n", terminal.out)
}
```

- `greet` here is the code under test: it reads standard input and greets the name it holds.
- The input is read through the same code as a real standard input, so `readIn()`, `readInLines()`,
  `readInRecords()` and `readInRecordsWithSeparator()` answer as in a real run. `readIn(maxBytes)` on an input longer
  than `maxBytes` is `ReadError.TooLarge` with one byte past the limit as `atLeastBytes`, and the bytes it read are
  gone, as from a pipe.
- `inputPieces` hands the input out one piece per read, so a test can put the end of a line, or the bytes of one
  character, across two reads: `RecordingTerminal(inputPieces = listOf(first, second))`.
- `failWith(ReadError)` fails every later read of the input with that error, as `failWith(WriteError)` fails a stream.
  As from a real standard input, lines an earlier `readInLines()` already read ahead still come first:

```kotlin
@Test
fun `a directory as standard input is reported`() {
    val terminal = RecordingTerminal()
    terminal.failWith(ReadError.IsADirectory)

    greet(terminal)

    assertEquals("error: standard input is a directory\n", terminal.err)
}
```

## License

[Apache-2.0](../LICENSE).
