# Reading standard input

What `readIn()`, `readInLines()`, `readInRecords()` and `readInRecordsWithSeparator()` hand back, when they block,
how much they read ahead, and what each platform reads.

Part of [`terminal`](../README.md).

```kotlin
interface Terminal {
    fun readIn(maxBytes: Long? = null): Result<ByteArray, ReadError>
    fun readInLines(maxLineBytes: Int? = null): Sequence<Result<String, ReadError>>
    fun readInRecords(separator: Byte, maxRecordBytes: Int? = null): Sequence<Result<OsString, ReadError>>
    fun readInRecordsWithSeparator(separator: Byte, maxRecordBytes: Int? = null): Sequence<Result<OsString, ReadError>>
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
  on every platform, and the line still comes. The three bytes of half a surrogate pair, as `out(text)` writes one,
  come as that half.
- A failed read is the last item, the same `ReadError` as `readIn()` gives.
- `maxLineBytes` limits one line, not counting its ending. A longer line is `ReadError.TooLarge`, the last item. Leave
  it out to allow any line one array can hold, up to about 2 GiB.
- Each read takes what the system hands over, up to 64 KiB, so it may take more than the line. What it took past the
  last line you took is kept: a later `readInLines()` or `readIn()`, of any terminal `defaultTerminal()` gives, goes on
  from there. A program you start afterwards does not see it, as with `head` or any other program that reads ahead.

## Record by record

- A record is the bytes up to the next `separator`, which it leaves out, as Rust's `BufRead::split` reads them. The
  last record comes even without a separator after it, an empty input has no record, and two separators in a row hold
  an empty one. With `separator = 0` it reads the format `find -print0` and `sort -z` write and `xargs -0` reads.
- A record is never decoded: each comes as an `OsString` holding the bytes as they were written, so a name with a
  newline or bytes that are not UTF-8 comes back exactly, and `toEscapedString()` prints it without losing a byte.
- On Windows the bytes are taken as the name's WTF-8. A record in UTF-8, as what is typed at the console always is,
  is the name it spells; one that is not WTF-8 keeps its bytes, which every kern fs call refuses with
  `NameProblem.NotWtf8`.
- `maxRecordBytes`, a failed read and reading ahead are as for lines, and records, lines and `readIn()` mix: each goes
  on where the last stopped.
- `readInRecordsWithSeparator()` reads the same records with their separator kept, as Rust's `BufRead::read_until`
  reads them: each ends with it, except a last record the input ended without one, so joined they are the input byte
  for byte. An empty input has no record, and a separator right after another is a record of its own.
  `maxRecordBytes` does not count the separator there either, so the same records pass the same limit, and both
  kinds of records mix with lines and `readIn()`.
- `out(name)` writes a record back byte for byte. A record read with its separator goes back exactly as it came, as
  `head -z` copies it; one read without needs `out(byteArrayOf(0))` after it, which also ends a last name that came
  without a NUL, as `sort -z` does: see [Writing bytes](../README.md#writing-bytes).

## What each platform reads

- **JVM and Android** read `System.in`. Every failure, a directory too, is `Unknown`, with the `IOException` as
  its `cause`. On Linux and Android `inIsTerminal` asks for standard input alone. On Windows, and
  mostly on macOS, it asks for standard input and output together, so a redirected standard output makes it false:
  [how each stream is asked](colour.md#sharp-edges-of-colour).
- **Linux native** reads descriptor 0. A directory is `IsADirectory`, a descriptor 0 that is closed or not open for
  reading `Unavailable`, and any other failure `Refused` with its `cause` and `errno`. A descriptor someone made
  non-blocking, such as a parent sharing it, that has nothing yet is `Refused(WouldBlock)`, as POSIX `read` reports
  it. `inIsTerminal` is `isatty(0)`.
- **Node** reads descriptor 0 with `fs.readSync`, without turning standard input into a stream. A directory is
  `IsADirectory`, a closed descriptor `Unavailable`, any other failure `Refused` with its `cause` and `errno`, and one
  Node reports with no error number `Unknown`. A non-blocking descriptor with nothing yet, which Node itself often
  leaves behind, is `Refused(WouldBlock)` as on Linux native, not waited on. `inIsTerminal` is `tty.isatty(0)`.
