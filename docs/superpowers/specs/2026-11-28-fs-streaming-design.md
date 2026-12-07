# fs: streaming reads and writes (decided 2026-11-29)

## Decisions

| ID | Decision |
|---|---|
| D1 | `openRead()` on `Path` and `Reader` answers a `ReadFile` handle with `AppendFile`'s rules; `read(into)` and `lines(maxLineBytes)` on one buffer; the checks of `readBytes` at the open. |
| R2 | `StandardInput`'s loop moves into `text` as one `@InternalKernApi` class generic over the error, a too-long factory passed in; terminal's `StandardInput` and fs's `ReadFile` use it. |
| D2 | The write is an inline block. Begin returns an internal `OpenWrite` holding the Writer's session and the temp; `finish()` or `abandon()` closes both. `inSession` is not held across `fill` (it is plain `internal`). |
| S | Changes D2's exits: `fill` returns `Unit`, the call answers `Written` as `writeBytes` does. A throw or a `return` out of the enclosing function removes the temp and places nothing. |
| D3 | `WriteMode` means what it means for `writeBytes`, `Auto`'s fallback to in place included; the KDoc says readers may see an in-place file partial while `fill` runs. |
| D4 | A failed `out.write` is sticky: later writes answer that first error, the call answers it and places nothing. |
| D5 | The whole-write leftover rule for its temp; a test that a write whose temp was deleted answers `WriteFailed` and places nothing. |
| N | The name is `writeStreamed`; `writeEach(flow)` stays free for fs-coroutines. |
| R1 | `WritePlan.byRename` and `inPlace` split into begin and finish; `writeBytes`, `writeText`, `copyTo`, `copyFrom` run through it. |
| R3 | `FileError.Closed` names any handle: `AppendFile`, `ReadFile`, a `FileOut` used after its block. |
| R4 | `readPrefix` gains `trusted`, `streams` and (on a `Path`) `accept`, built on `openRead` plus one read; `Path.readPrefix` answers `ReadFileError`. |

The public surface, fixed. Read and write mirror `readBytes` / `writeBytes` parameter for parameter, and the handles
mirror `AppendFile` (`append(bytes): EmptyResult<FileError>`, `Closed` after close, a second close does nothing):

```kotlin
// reads
public fun Path.openRead(
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<ReadFile, FileError.ReadFileError>
public fun openRead(name: String, trusted: Boolean = false, streams: Boolean = false): Result<ReadFile, FileError> // Reader member

public interface ReadFile : AutoCloseable {
    public val path: Path
    public fun read(into: ByteArray): Result<Int, FileError>                              // Ok(0) at the end
    public fun lines(maxLineBytes: Int? = null): Sequence<Result<String, FileError>>      // ends after the first error
}

public fun Path.readPrefix(
    maxBytes: Long,
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<ByteArray, FileError.ReadFileError>
public fun readPrefix(name: String, maxBytes: Long, trusted: Boolean = false, streams: Boolean = false): Result<ByteArray, FileError> // Reader member

// writes
public inline fun Path.writeStreamed(
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
    fill: (out: FileOut) -> Unit,
): Result<Written, FileError.WriteFileError>

public inline fun Writer.writeStreamed(
    name: String,
    inPlace: Boolean = false,
    executable: Boolean = false,
    replaceLink: Boolean = false,
    modifiedAt: Instant? = null,
    fill: (out: FileOut) -> Unit,
): Result<Written, FileError>

public interface FileOut {
    public fun write(bytes: ByteArray): EmptyResult<FileError>
}
public fun FileOut.writeText(text: String): EmptyResult<FileError>
public fun FileOut.writeLine(text: String): EmptyResult<FileError>   // as AppendFile.appendLine
```
