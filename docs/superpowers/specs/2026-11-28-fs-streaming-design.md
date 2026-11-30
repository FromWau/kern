# fs: streaming reads and writes

Item 52 in `todo.md`. Status: decided 2026-11-29 (the section below); the draft after it is kept for its reasons.
Where they differ, the decided section wins.

## Decided (2026-11-29)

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

**About this branch:** `design/52-streaming-fs` was made on 2026-11-28 while testing how a "smallest change" agent
plugin (ponytail) designs against a plain agent. The plugin was dropped; this draft is the merged best of both runs,
checked against the code on `dev` at 125a1d7, and can be used as the start of the item 52 walkthrough.

## Intent

fs reads and writes a file whole (`readBytes`, `readText`, `writeText`), `readPrefix(maxBytes)` reads the start, and
`openAppend()` is its one streaming handle. A large file today means kotlinx-io's `SystemFileSystem.source`, which
throws. Wanted: a read that hands out lines and chunks as `Result`s, and a streaming write that keeps Writer's promise
that a file lands whole or not at all.

The aim is one even API: the new calls take the same parameters and give the same answers as the whole-file calls they
stream, they reuse the shapes kern already has (`AppendFile`, `createDirectoryAtomically`, `Terminal.readInLines`), and
the whole-file calls become the streaming ones with one chunk, rather than a second code path beside them.

## Goals

- `openRead()` on a `Path` and on a `Reader`: chunks and lines as `Result`s, nothing thrown, the same `trusted`,
  `streams` and `accept` rules as `readBytes`.
- A streaming write on a `Path` and on a `Writer`, with the same modes, permissions and errors as `writeBytes`.
- A write that fails, throws or is returned out of halfway places nothing, by rename.
- Callable from a suspend function, so fs-coroutines can feed a write from a `Flow` without a second design.

## Non-goals

- Seek, random access, mmap.
- Following a growing file (`tail -f`): watching is fs-coroutines' job.
- A suspend or `Flow` variant in fs itself: fs-coroutines builds them on these calls.
- Exposing kotlinx-io `Source` or `Sink`: both throw.

## Refactors this needs (flagged, not small fixes)

Each keeps the API even instead of patching beside what exists. They are the bulk of the work.

- **R1. One write pipeline, split into begin and finish.** `WritePlan.byRename` (`FileWrites.kt:393`) and
  `WritePlan.inPlace` (`FileWrites.kt:466`) each run `content: (Sink) -> Unit` inside themselves and catch every
  exception from it (`FileWrites.kt:454`, `FileWrites.kt:520`). Split each into a begin that returns an internal
  `OpenWrite` (rename: the held temp with its group, permissions and attributes; in place: the backup and the emptied
  file), and `finish()` / `abandon(cause)` on it. `writeBytes`, `writeText`, `copyTo` and `copyFrom` then become
  begin, one write, finish: one path for whole and streamed writes, so they cannot drift apart.
- **R2. One line reader in `text`, shared by terminal and fs.** terminal's `StandardInput` (`StandardInput.kt:17`)
  already does exactly what `ReadFile` needs: a `readChunk` callback, `Lines` (`text/Lines.kt:34`) holding what was
  read past a line, lines and raw reads mixed on one buffer, a sequence that ends after its first error. Move that loop
  into `text` as an `@InternalKernApi` class generic over the error type, and make `StandardInput` and `ReadFile` thin
  users of it. `Lines` already strips `\n` and `\r\n` and has `NextLine.TooLong`, so neither needs deciding again.
- **R3. `FileError.Closed` names any handle.** Its doc names only `AppendFile` (`FileError.kt:265-266`). Widen it to
  "this handle", for `AppendFile`, `ReadFile` and a `FileOut` used after its block.
- **R4 (seen while reading, out of scope).** `Writer.readPrefix` drops `trusted` (`Writer.kt:289-293`), while
  `readBytes` and `readText` take it. `openRead` takes it; `readPrefix` should too, in its own item.

## Decisions

### D1. Read: a handle, as `AppendFile` is

```kotlin
public fun Path.openRead(
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<ReadFile, FileError.ReadFileError>

// Reader, member: ReadOnlyReader delegates it for free (Reader.kt:132).
public fun openRead(name: String, trusted: Boolean = false, streams: Boolean = false): Result<ReadFile, FileError>

public interface ReadFile : AutoCloseable {
    public val path: Path
    /** Reads up to `into.size` bytes: how many, 0 at the end. */
    public fun read(into: ByteArray): Result<Int, FileError>
    /** Each line as it is read, `\n` or `\r\n` left out, up to the end or the first error. */
    public fun lines(maxLineBytes: Int? = null): Sequence<Result<String, FileError>>
}
```

- **Why a handle:** a read left open costs a descriptor and nothing else, so there is no correctness reason for a
  block, and a handle can be passed on and read in steps. It copies `AppendFile`'s rules (`Appending.kt:113-116`): one
  thread at a time, `Closed` after close, a second close does nothing.
- **Why these two calls:** `read(into)` is `StandardInput`'s `readChunk` shape (0 at the end) and `lines` is
  `Terminal.readInLines` (`Terminal.kt:122`) word for word, so a file and standard input read alike. Both draw on one
  buffer (R2), so they mix. A `chunks()` sequence is one line on top of `read` and is left out.
- **Errors:** opening answers what `readBytes` answers (`FileReads.kt:79-93`). A failure mid-read is `Inaccessible`,
  as `readFrom` maps it (`FileReads.kt:219-220`). A line over `maxLineBytes` is `TooLarge`, as terminal reuses its own
  `TooLarge` for lines (`StandardInput.kt:61`).
- **`trusted` and Writer:** judged once, on the opened file, before anything is read: `refusalOf`
  (`FileReads.kt:158`) on a path, `Writer.read` (`Writer.kt:749-773`, `trusted || isPrivate`) through a Writer. The
  descriptor outlives its folder, so the handle keeps nothing else open. The docs say the judgement is at the open,
  not on each read.
- **Alternative:** a block only, `readLines(maxLineBytes) { lines -> T }`. Closing is guaranteed, but it is a third
  read shape where two exist.

### D2. Write: an inline block, as `createDirectoryAtomically` is

```kotlin
public inline fun <T> Path.writeStreamed(
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
    fill: (out: FileOut) -> T,
): Result<T, FileError.WriteFileError>

public inline fun <T> Writer.writeStreamed(
    name: String,
    inPlace: Boolean = false,
    executable: Boolean = false,
    replaceLink: Boolean = false,
    modifiedAt: Instant? = null,
    fill: (out: FileOut) -> T,
): Result<T, FileError>

public interface FileOut {
    public fun write(bytes: ByteArray): EmptyResult<FileError>
}
public fun FileOut.writeText(text: String): EmptyResult<FileError>
public fun FileOut.writeLine(text: String): EmptyResult<FileError>   // as AppendFile.appendLine
```

- **Why a block:** a write left open is a correctness question (what lands, when, and whose temp is it), and a block
  makes it go away: the temp lives exactly as long as the call. It copies `createDirectoryAtomically`'s rules
  (`WriterStages.kt:13-64`) word for word: `fill` returning an `Err` places nothing and answers `Ok` of that `Err`, a
  throw is not caught and is rethrown once the temp is removed, a `return` out of the block removes it too.
- **Why inline:** an inline `fill` can call suspend functions when the caller is one, so fs-coroutines can feed it
  from a `Flow` without a handle. That is what R1 is for: the begin, finish and abandon steps are `@PublishedApi
  internal`, as `makeStage`, `placeStage` and `removeStage` are.
- **The session stays open across `fill`.** On POSIX a held file renames through its folder's descriptor
  (`FileOpens.posix.kt:277-281`), and `inSession` closes the session's folders when the call returns
  (`Writer.kt:812-819`). So the Writer form runs begin, `fill` and finish inside one session, as `Writer.read` runs
  `readOpened`; no descriptor outlives its session. Before the rename, finish checks the root again and answers
  `FolderReplaced`, placing nothing, as every call does.
- **Rejected: close commits**, the todo's first wording. `use {}` closes on a throw too, so a throw halfway would place
  half a file.
- **Alternative: a handle with an explicit `commit()`**, close discarding. More flexible (it can be stored and fed
  from a callback), but it needs a folder kept open past its session (a POSIX `dup`), and a handle left open inside a
  `createDirectoryAtomically` build would carry its temp into the placed folder (`placeStage` renames the whole stage,
  `WriterStages.kt:99-127`), so stages would have to refuse to place with a write open. Worth it only if a caller
  needs a write that outlives one call.

### D3. Modes and what "whole" means

- `Path.writeStreamed` takes the same `WriteMode` as `writeBytes`, meaning the same thing: `Atomic` and `Replace` (and
  `Auto` when it renames) land whole or not at all; `InPlace` (and `Auto` falling back to it, `FileWrites.kt:348-354`)
  streams into the file, so readers may see it partial and a failure restores the backup, as `writeBytes` in place
  does today. Since R1 makes both one pipeline, this costs nothing extra.
- **Alternative:** refuse in place for a streamed write. Rejected for now: it would make `writeStreamed` and
  `writeBytes` answer the same mode differently.

### D4. A failed write is sticky

After the first failed `out.write`, every later `out.write` answers that same error, and the call answers it and places
nothing, even when `fill` returns success. This is terminal's rule (todo item 49-5a-3) and it is what keeps "whole or not
at all" when a caller ignores a write's result. A failure is `WriteFailed` at `FailedAt.Temp` for a rename and
`FailedAt.LinkTarget` in place, through the existing `writeError` (`FileOpens.kt:90`).

### D5. A write left behind

- Only a killed process can leave one: the temp `.<name>.<id>.tmp`, found as `Leftover.Temp`, as a killed whole write
  leaves it (known-limits.md, "A killed write").
- A streamed write runs longer than most whole writes, so a leftover scan may meet a live temp more often. The rule
  stays the one for whole writes (leftovers.md:249: discard a `Temp` only once no other write to that file can be
  running), because `copyFrom` already streams a large file through the same temp today. A deleted live temp makes the
  rename fail as `WriteFailed`; nothing lands silently (expected from rename-by-name, not yet tested).
- **Alternative:** a claim lock beside a streamed temp, as stages take (`WriterStages.kt:75-80`), so `discard`
  answers `LockBusy`. If chosen, whole writes should take it too, or temps become two kinds.

## Public surface

```kotlin
fun Path.openRead(trusted: Boolean = false, streams: Boolean = false, accept: ((FileInfo) -> Boolean)? = null): Result<ReadFile, FileError.ReadFileError>
fun Reader.openRead(name: String, trusted: Boolean = false, streams: Boolean = false): Result<ReadFile, FileError>
interface ReadFile : AutoCloseable { val path: Path; fun read(into: ByteArray): Result<Int, FileError>; fun lines(maxLineBytes: Int? = null): Sequence<Result<String, FileError>> }
inline fun <T> Path.writeStreamed(mode: WriteMode = WriteMode.Auto, ownerOnly: Boolean = false, executable: Boolean = false, modifiedAt: Instant? = null, unchangedSince: FileStamp? = null, fill: (out: FileOut) -> T): Result<T, FileError.WriteFileError>
inline fun <T> Writer.writeStreamed(name: String, inPlace: Boolean = false, executable: Boolean = false, replaceLink: Boolean = false, modifiedAt: Instant? = null, fill: (out: FileOut) -> T): Result<T, FileError>
interface FileOut { fun write(bytes: ByteArray): EmptyResult<FileError> }
fun FileOut.writeText(text: String): EmptyResult<FileError>
fun FileOut.writeLine(text: String): EmptyResult<FileError>
```

## Tests

- `WriterContractTest` rows for `openRead` and `writeStreamed`, as every Writer call has.
- `StreamReadsJvmTest` / `StreamReadsLinuxTest`: `lines` and `read` mixed, `\r\n`, a last line without `\n`,
  `maxLineBytes`, a FIFO with `streams`.
- `TrustedReadTest`: `openRead(trusted = true)` refuses what `readBytes(trusted = true)` refuses.
- Writes: a throw, an `Err` and a `return` out of `fill` each place nothing and leave no temp; a failed `out.write`
  is sticky; `FolderReplaced` during `fill`; in place restores the backup; a stage's writer names paths as placed.
- R1 needs no new tests of its own: every existing write test runs through the split pipeline.

## Open questions

1. D2: an inline block, or a handle with an explicit `commit()`?
2. R2: move `StandardInput`'s loop into `text` now, or copy it into fs and merge later?
3. D3: same `WriteMode` meaning as `writeBytes`, or refuse in place for a streamed write?
4. D5: same leftover rule as whole writes, or a claim lock for every write's temp?
5. Name: `writeStreamed`, or something else (`writeEach`, as terminal-coroutines has `outEach`)?
