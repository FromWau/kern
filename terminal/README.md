# terminal

Terminal IO for Kotlin Multiplatform: where text goes, how wide it is, and whether it may be coloured.

Writing to a console is the easy part. The hard part is knowing whether the other end is a terminal at all and what
the user has said about colour. This module answers that once, the same way, on every target.

Standard input is read whole as bytes, or line by line: see [Reading standard input](#reading-standard-input).
Exiting the process is outside this module. Environment variables are read with [`kern:env`](../env/README.md), as
this module reads them. `outIsTerminal` and `errIsTerminal` say whether each output stream is a terminal. They come
from the same probe that decides its colour.

**Targets:** JVM, Android, linuxX64, js, wasmJs and wasmWasi. A release also has
linuxArm64, mingwX64, macosArm64, and iOS, tvOS and watchOS with their simulators.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:terminal:$kernVersion")
}
```

`defaultTerminal()` is the process's standard output and error. Style text once, and each stream decides for itself
whether the colour goes out:

```kotlin
import com.fromwau.kern.terminal.*

fun main() {
    report(defaultTerminal(), saved = listOf("notes.txt", "my photo.jpg"), missing = "old.txt")
}

fun report(terminal: Terminal, saved: List<String>, missing: String) {
    for (name in saved) terminal.out(green("saved ") + name.shellQuoted() + "\n")
    terminal.err(red("error: ", bold(missing.shellQuoted()), " is missing\n"))
}
```

- At a terminal the names are green and the error red. Piped, or with `NO_COLOR` set, the same calls print plain text.
- `shellQuoted()` turns `my photo.jpg` into `'my photo.jpg'`, so a name with a space or an escape code reads as
  one name.

The rest of the page covers the build setup, writing, colour, width, failed writes, reading standard input and
testing. Detailed reference is on the [pages](#pages) linked at the end.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:terminal:$kernVersion")
    testImplementation("com.fromwau.kern:terminal-test:$kernVersion")  // RecordingTerminal, for your tests
}
```

- KMP consumers put it in `commonMain`, and `terminal-test` in `commonTest`.
- Everything is in the package `com.fromwau.kern.terminal`. The snippets below start from
  `import com.fromwau.kern.terminal.*`.
- Needs what [every kern module needs](../README.md#requirements).
- On a Mac the JVM asks the C library whether a stream is a terminal, which needs JDK 22 or newer and
  `--enable-native-access=ALL-UNNAMED`. In a GraalVM Native Image, GraalVM 25 or newer, pass that flag to `native-image`;
  the jar carries the metadata for the call. Linux needs neither, as `/proc` answers.

## Writing

```kotlin
import com.fromwau.kern.terminal.*

val terminal = defaultTerminal()

terminal.out("hello\n")
terminal.err("something went wrong\n")
```

`defaultTerminal()` is the real process stdout and stderr, with the colour and width policy already applied.

Ask for it once and keep it. In a Windows native (mingwX64) build it turns on virtual-terminal processing for each
stream that is a console and writes a console as UTF-16, so any text shows whatever the console's code page, which it
leaves alone. A stream redirected to a pipe or file gets UTF-8 bytes, and `\n` as a lone LF. On the JVM on Windows it
leaves the console's modes as they are: it turns on no virtual-terminal processing, so colour and non-ASCII text show as
that console is set up to show them.

Each `out` and `err` call is one write to the stream, with no buffering in between. When you write many small
pieces and speed matters, join them into one string first.

`out` and `err` return nothing, even when the write fails: [Failed writes](#failed-writes) says when to ask.

A write to a full pipe waits until its reader takes something, for ever if nobody reads. On the JVM, Android and native
such a write on another thread does not keep your program from ending. A write on the thread that is to end it does, and
so does text of your own that C's `printf` still holds for that pipe, which a native program writes out as it exits. On
Node.js and WASI there is only that one thread, so there the program waits.

On native, what C's `printf` holds is written out before each `out` and `err`, so the order stays. Another thread's
`printf` can land in the middle of a line longer than a pipe takes at once.

### Writing bytes

`out` and `err` also take a `ByteArray` or an `OsString` from `kern:path`, and write its bytes exactly as they are, as
Rust's `write_all` does: no encoding, so a NUL or bytes that are not UTF-8 reach a pipe or a file unchanged. Text and
bytes go out in the order written, through the same stream, and fail as text does. A name read with `readInRecords`
goes back out byte for byte, so a program can sit between `find -print0` and `xargs -0`:

```kotlin
// find . -print0 | app | xargs -0 ls -ld, where app sorts the names byte by byte as `LC_ALL=C sort -z` does
fun sortNames(terminal: Terminal): Int {
    val names = mutableListOf<OsString>()
    for (record in terminal.readInRecords(separator = 0)) {
        names += record.getOrElse { error ->
            terminal.err("error: cannot read standard input: ${describe(error)}\n")
            return 1
        }
    }
    for (name in names.sorted()) {
        terminal.out(name)
        terminal.out(byteArrayOf(0))
    }
    return 0
}
```

A Windows console takes text, not bytes, so there each call's bytes are read as UTF-8 and each part that is no UTF-8
shows as U+FFFD; a pipe or a file gets the bytes unchanged on Windows too.

### Text you do not control

`out` and `err` write text as it is, and so does `Styled`. A file name or a value read from input can hold an escape
sequence that recolours the terminal, or a line break that starts a line reading like your own output. Quote it as
GNU coreutils does first:

```kotlin
val name = "evil\u001B[31m.txt"
terminal.out("${name.shellQuoted()}: OK\n")        // 'evil'$'\033''[31m.txt': OK
```

[Printing text you do not control](docs/quoting.md) covers the other quoting styles and `escapeControls()` for
running text.

## Colour

Colour helps a person read output, and garbles a log file or a pipe. Style your text once. The terminal decides per
stream whether the codes go out.

```kotlin
terminal.err(red("error: ", bold(path), " is missing\n"))
```

Invoking a style gives `Styled` text. It turns into escape codes only when a `Terminal` writes it, and only when that
stream takes colour:

- `terminal.out` asks `terminal.ansi`, and `terminal.err` asks `terminal.errAnsi`.
- A piped run prints plain text on its own.
- `2>errors.log` stays plain while standard output is a terminal.

`out(Styled)` and `err(Styled)` are extension functions. If you import names one by one instead of
`com.fromwau.kern.terminal.*`, also import `com.fromwau.kern.terminal.out` and `com.fromwau.kern.terminal.err`.
Without them the call fails with "actual type is 'Styled', but 'String' was expected".

A `Style` is called like a function: `red("x")` gives `Styled`. A `Style.invoke(String)` extension of your own is
shadowed by this member, since a member wins. Rename it, or build `Styled` text and let a `Terminal` render it.

### Overriding the decision

For a `--color=always|never` option, wrap the terminal:

```kotlin
val terminal = when (colorOption) {
    "always" -> defaultTerminal().withAnsi(out = true, err = true)
    "never" -> defaultTerminal().withAnsi(out = false, err = false)
    else -> defaultTerminal()
}
```

`withAnsi` changes `ansi` and `errAnsi` only. Writes, width and failures still come from the terminal it wraps.

[Colour](docs/colour.md) lists the palette and the rules that decide `ansi`, and where styled text behaves
differently from a `String`.

## Width

`terminal.columns` is the usable width. It is the `COLUMNS` environment variable if set, else the detected terminal
size, else `80`. It is read once, the first time you ask, and does not follow a later resize of the window.

How the size is detected:

- Linux native: `ioctl(TIOCGWINSZ)`. It falls back to stderr when stdout is redirected.
- The JVM and Android cannot detect it. There only `COLUMNS` sets it.

Because of that fallback, a piped stdout still reports stderr's width, so `columns` is no evidence that stdout is a
terminal. To wrap only for a person reading, ask `outIsTerminal`:

```kotlin
val width = if (terminal.outIsTerminal) terminal.columns else 0  // 0: do not wrap
```

`outIsTerminal` comes from the probe that decides `ansi`, and `errIsTerminal` from the one that decides `errAnsi`.
On the JVM on Windows and mostly on macOS, `outIsTerminal` is false whenever stdin is redirected, and `errIsTerminal` is
always false: [how each stream is asked](docs/colour.md#sharp-edges-of-colour).

Text takes as many columns as glibc's `wcwidth` says per character, not one per character: `displayColumns()` counts
them, two for a character East Asian scripts write wide, emoji among them, none for a combining mark. An emoji built
from several characters counts as Unicode's emoji rules (UTS #51) draw it, as Rust's unicode-width does: 👍🏽 and
👨‍👩‍👧 take two, not four and six. Pad by it to line a caret up under a character, or to align and wrap text that may
hold such characters:

```kotlin
val caret = " ".repeat(line.take(column).displayColumns()) + "^"
```

## The Linux console

Linux's own text console, as on `/dev/tty1`, is a terminal too, but has few colours and a small font. Icons and rounded
borders often show as boxes there. `isLinuxConsole` tells it from a terminal emulator:

```kotlin
val border = if (terminal.isLinuxConsole) "+--+" else "╭──╮"
```

It is true when `TERM` is `linux` or starts with `linux-`, so it holds over ssh too, but not inside tmux or screen, which
set a `TERM` of their own. The colours of `terminal` itself show on both.

## Failed writes

`yourtool | head -1` closes the pipe while you are still writing. `yourtool > /dev/full` runs out of space. Neither
throws, so a program that never asks can exit 0 having written nothing. Each stream keeps its first failure instead:

- After a failed write the stream writes nothing more. Later calls return normally.
- `writeResult()` keeps answering that first failure, however many writes come after it.

So ask at two points:

1. **Once at the end**, for the exit code. Ask `writeResult()` before exiting and turn it into the code.
2. **Between steps**, when more work follows a write: see [Stopping between steps](#stopping-between-steps).

`afterWrites` hands `writeResult()` to your block once every write so far has landed, so it makes the check at the
end:

```kotlin
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Result
import com.fromwau.kern.terminal.*

fun main() {
    val terminal = defaultTerminal()
    terminal.out("done\n")
    terminal.afterWrites { written -> exit(exitCode(terminal, written)) }
}

fun exitCode(terminal: Terminal, written: EmptyResult<WriteError>): Int =
    when (written) {
        is Result.Success -> 0
        is Result.Error -> when (val error = written.error) {
            is WriteError.BrokenPipe -> BROKEN_PIPE_EXIT
            is WriteError.Refused -> cannotWrite(terminal, error.stream, describe(error.cause, error.errno))
            is WriteError.Unknown -> cannotWrite(terminal, error.stream, error.cause?.message ?: "unknown failure")
        }
    }

fun cannotWrite(terminal: Terminal, stream: Stream, why: String): Int {
    val name = if (stream == Stream.Out) "standard output" else "standard error"
    terminal.err("error: cannot write to $name: $why\n")
    return 1
}

fun describe(cause: SystemCause, errno: Int?): String = when (cause) {
    SystemCause.NoSpace -> "no space left on the device"
    SystemCause.BadDescriptor -> "it is closed"
    SystemCause.FileTooLarge -> "the file is too large"
    SystemCause.InputOutput -> "an input/output error"
    else -> "the system refused ($cause, errno $errno)"
}
```

- `BROKEN_PIPE_EXIT` is the shell's 128+SIGPIPE convention for reporting a pipe the reader closed.
- Import kern's `Result`. Without it, `Result` is Kotlin's own and the `when` does not compile.
- `Refused` names its `cause` as kern's one `SystemCause`, read from the error number, which it keeps as `errno`.
  kern prints nothing: the words are yours, chosen where the error is shown, so they can be translated.

`exit` is yours, since ending the process is outside this module.
[Ending the process](docs/failed-writes.md#ending-the-process) shows it for each platform.

[Failed writes](docs/failed-writes.md) also covers when the block runs, which stream failed, what each platform
reports, and acting after a closed pipe.

### Stopping between steps

A failed write does not stop your program. An export piped into `head -1` would go on rendering every table for a
reader that is gone. Ask `writeResult(Stream.Out)` before each expensive step:

```kotlin
fun export(terminal: Terminal, tables: List<String>, render: (String) -> String) {
    for (table in tables) {
        if (terminal.writeResult(Stream.Out) is Result.Error) return
        terminal.out(render(table))
    }
}
```

- `writeResult(Stream.Out)` answers for standard output alone, so a failed standard error does not stop the export.
  Ask `writeResult(Stream.Err)` for work that writes there.
- End `main` with `afterWrites` as above, so the exit code still reports the failure.
- For output that is one long run of pieces, `outEach` makes this check for you: see below.

### Writing a long output

A tool that prints millions of lines should not write them all into a closed pipe. `outEach` writes a sequence of
pieces, each as given, and stops soon after the reader goes away:

```kotlin
fun main() {
    val terminal = defaultTerminal()
    val lines = (1..10_000_000).asSequence().map { "line $it\n" }
    terminal.outEach(lines) { written -> exit(exitCode(terminal, written)) }
}
```

- It joins the pieces into writes of about 64 K characters. A longer piece is written alone, never split.
- After each write it waits as `afterWrites` does.
- It takes no more pieces once a write to standard output has failed.
- A failed standard error does not stop the output. It is reported at the end.

Your block gets what `afterWrites` would pass: success, or standard output's failure before standard error's. On
the JVM a closed pipe arrives as `Unknown`, so `exitCode` prints the error and exits 1.

Code that suspends can write a `Flow` the same way, with `outEach` from
[`kern:terminal-coroutines`](../terminal-coroutines/README.md).

`afterWrites` called from inside a block waits for that block to return:
[Calling `afterWrites` from a block](docs/failed-writes.md#calling-afterwrites-from-a-block).

## Reading standard input

`readIn()` reads every byte of standard input up to its end, for a program fed through a pipe or `< file`:

```kotlin
fun readConfig(terminal: Terminal): String? {
    if (terminal.inIsTerminal) {
        terminal.err("error: pipe the config in, as in: app < config.txt\n")
        return null
    }
    val bytes = terminal.readIn(maxBytes = 1_048_576).getOrElse { error ->
        terminal.err("error: cannot read standard input: ${describe(error)}\n")
        return null
    }
    return bytes.decodeToString()
}

fun describe(error: ReadError): String = when (error) {
    ReadError.IsADirectory -> "it is a directory"
    is ReadError.TooLarge -> "it holds more than ${error.limitBytes} bytes"
    ReadError.Unavailable -> "there is none here"
    is ReadError.Refused -> describe(error.cause, error.errno)
    is ReadError.Unknown -> error.cause?.message ?: "unknown failure"
}
```

[Reading standard input](docs/reading-input.md) covers what the bytes hold, when the read blocks, `maxBytes`, and
what each platform reads.

### Line by line

`readInLines()` hands out standard input a line at a time, reading as you take the lines. A program can take the
first line of an input that never ends and stop, as `head -n 1` does, so `yes | app` prints one `y`:

```kotlin
fun firstLine(terminal: Terminal): Int {
    val first = terminal.readInLines().firstOrNull() ?: return 0
    val line = first.getOrElse { error ->
        terminal.err("error: cannot read standard input: ${describe(error)}\n")
        return 1
    }
    terminal.out("$line\n")
    return 0
}
```

### Record by record

`readInRecords(separator)` hands out the bytes between separators, as Rust's `BufRead::split` does, never decoded, each
as an `OsString` from `kern:path`. With a NUL separator, `find . -print0 | app` reads each name whole, a newline or
bytes that are not UTF-8 in it included:

```kotlin
fun listNames(terminal: Terminal): Int {
    for (record in terminal.readInRecords(separator = 0, maxRecordBytes = 4096)) {
        val name = record.getOrElse { error ->
            terminal.err("error: cannot read standard input: ${describe(error)}\n")
            return 1
        }
        terminal.out(name.toEscapedString() + "\n")
    }
    return 0
}
```

`readInRecordsWithSeparator(separator)` hands out each record with its separator, as Rust's `BufRead::read_until`
does: only a last record the input ended without one comes without one. Written back with `out`, the records are the
input byte for byte, so a program that copies names keeps whether the last one ended with a NUL, as `head -z` does:

```kotlin
// head -z -n 10: the first ten names, each exactly as it came
fun firstNames(terminal: Terminal): Int {
    for (record in terminal.readInRecordsWithSeparator(separator = 0).take(10)) {
        val name = record.getOrElse { error ->
            terminal.err("error: cannot read standard input: ${describe(error)}\n")
            return 1
        }
        terminal.out(name)
    }
    return 0
}
```

`maxRecordBytes` counts a record's bytes without its separator in both, so the same records pass the same limit.

## Testing

`RecordingTerminal`, from `kern:terminal-test`, keeps what each stream was sent. It fails a stream's writes when you
tell it to, with the error you build:

```kotlin
import com.fromwau.kern.terminal.test.RecordingTerminal

val terminal = RecordingTerminal()
terminal.failWith(WriteError.BrokenPipe(Stream.Out))
terminal.failWith(WriteError.Refused(Stream.Err, SystemCause.NoSpace, errno = 28))
```

`WriteError.Unknown(Stream.Out)` builds the third kind. Its `cause` is optional, since it is null outside the JVM and
Android.

Its standard input holds the bytes you build it with, and its read fails when you tell it to:

```kotlin
val piped = RecordingTerminal(input = "name = \"kern\"\n".encodeToByteArray())
val broken = RecordingTerminal()
broken.failWith(ReadError.IsADirectory)
```

See the [terminal-test README](../terminal-test/README.md).

`Terminal` is an interface, so a terminal of your own works too. It implements `out` and `err` for bytes, which text
reaches as UTF-8 and an `OsString` as its bytes:

```kotlin
class Recorder : Terminal {
    val written = StringBuilder()
    override fun out(bytes: ByteArray) { written.append(bytes.decodeToString()) }
    override fun err(bytes: ByteArray) = Unit
}
```

One that implements only those two has these defaults:

- `columns` is `0`.
- `ansi`, `errAnsi`, `outIsTerminal`, `errIsTerminal`, `inIsTerminal` and `isLinuxConsole` are false.
- Every write succeeds.
- `readIn()` reads no bytes, as from `/dev/null`, and `readInLines()`, `readInRecords()` and
  `readInRecordsWithSeparator()` have none.

So there is no wrapping and there are no escape codes. To report failures, override `writeResult()`.
`writeResult(stream)`, `afterWrites` and `awaitWriteResult()` read it, so overriding only `writeResult(stream)`
leaves `writeResult()` answering success.

## Pages

- [Printing text you do not control](docs/quoting.md): quoting a name as GNU does, escaping running text.
  `shellQuoted`, `escapeControls`.
- [Colour](docs/colour.md): the palette, the rules behind `ansi` and `errAnsi`, padding and other sharp edges.
  `red`, `joinToStyled`, `ansiEnabled`, `resolveColumns`.
- [Failed writes](docs/failed-writes.md): ending the process, when the block runs, which stream failed, what each
  platform reports, a closed pipe. `afterWrites`, `awaitWriteResult`, `writeResult`.
- [Reading standard input](docs/reading-input.md): what the bytes hold, blocking, limits, line endings, reading
  ahead, records, what each platform reads. `readIn`, `readInLines`, `readInRecords`, `readInRecordsWithSeparator`.

## License

[Apache-2.0](../LICENSE).
