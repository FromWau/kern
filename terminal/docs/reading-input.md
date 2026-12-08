# Reading standard input

What `readIn()` and `readInLines()` hand back, when they block, how much they read ahead, and what each platform
reads.

Part of [`terminal`](../README.md).

```kotlin
interface Terminal {
    fun readIn(maxBytes: Long? = null): Result<ByteArray, ReadError>
    fun readInLines(maxLineBytes: Int? = null): Sequence<Result<String, ReadError>>
}
```

## Reading it whole

- The bytes are exactly what was written. A CRLF stays a CRLF, also on Windows, a byte order mark stays, and bytes
  that are no valid UTF-8 come through. Decoding is yours: `decodeToString()` turns invalid UTF-8 into U+FFFD.
- It blocks until the writer closes its end. At a terminal that is when the user ends the input, as Ctrl-D does on
  Linux and macOS, so check `inIsTerminal` first when nobody is meant to type.
- Read it once. The first call uses it up: a second finds nothing more in a pipe or a file, and at a terminal it
  waits for the user to type again. After `readInLines()`, it reads on from where the lines stopped.
- Past `maxBytes` the read stops with `ReadError.TooLarge`, one byte past the limit, which `atLeastBytes` holds. The
  rest is never read. Leave `maxBytes` out to read it all, but give it when standard input may never end, as
  `< /dev/zero` does: a pipe, a file, a socket or a device are all read alike.
- `getOrElse` is `com.fromwau.kern.result.getOrElse`, from `kern:result`, which comes along with this module.

## Line by line

- A line ends at `\n` or `\r\n`, which it leaves out, so a file written on Windows reads like one written on Linux. A
  lone `\r` stays in the line, and the last line comes even without a `\n` after it.
- Lines are decoded as UTF-8. Bytes that are no valid UTF-8 become `�` (U+FFFD), one for each bad sequence, the same
  on every platform, and the line still comes.
- A failed read is the last item, the same `ReadError` as `readIn()` gives.
- `maxLineBytes` limits one line, not counting its ending. A longer line is `ReadError.TooLarge`, the last item. Leave
  it out to allow any line one array can hold, up to about 2 GiB.
- Each read takes what the system hands over, up to 64 KiB, so it may take more than the line. What it took past the
  last line you took is kept: a later `readInLines()` or `readIn()`, of any terminal `defaultTerminal()` gives, goes on
  from there. A program you start afterwards does not see it, as with `head` or any other program that reads ahead.

## What each platform reads

- **JVM and Android** read `System.in`. Every failure, a directory too, is `Unknown`, with the `IOException` as
  its `cause`. `inIsTerminal` comes from the probe behind `outIsTerminal`, which answers for standard input and
  output together, so a redirected standard output makes it false.
- **Linux native** reads descriptor 0. A directory is `IsADirectory`, a descriptor 0 that is closed or not open for
  reading `Unavailable`, and any other failure `Refused` with its `cause` and `errno`. A descriptor someone made
  non-blocking, such as a parent sharing it, that has nothing yet is `Refused(WouldBlock)`, as POSIX `read` reports
  it. `inIsTerminal` is `isatty(0)`.
- **Node** reads descriptor 0 with `fs.readSync`, without turning standard input into a stream. A directory is
  `IsADirectory`, a closed descriptor `Unavailable`, any other failure `Refused` with its `cause` and `errno`, and one
  Node reports with no error number `Unknown`. A non-blocking descriptor with nothing yet, which Node itself often
  leaves behind, is `Refused(WouldBlock)` as on Linux native, not waited on. `inIsTerminal` is `tty.isatty(0)`.
