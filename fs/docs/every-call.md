# Every call

Every public call of the module, by signature. The [pages](../README.md#pages) explain what each one does.

Part of [`fs`](../README.md).

All of these are extensions on kern's own `Path` unless they say otherwise. Joining, splitting and comparing a path
are [`kern:path`](../../path/README.md)'s.

```kotlin
fun Path.expandTilde(home: Path): Path
fun String.nameProblem(staged: Boolean = false): NameProblem?
fun OsString.nameProblem(staged: Boolean = false): NameProblem?
fun String.relativePathProblem(staged: Boolean = false): RelativePathProblem?
fun OsString.relativePathProblem(staged: Boolean = false): RelativePathProblem?

fun Path.exists(): Boolean
fun Path.readText(
    maxBytes: Long? = null,
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<String, FileError.ReadFileError>
fun Path.readBytes(
    maxBytes: Long? = null,
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<ByteArray, FileError.ReadFileError>
fun Path.readPrefix(
    maxBytes: Long,
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<ByteArray, FileError.ReadFileError>
fun Path.openRead(
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<ReadFile, FileError.ReadFileError>
fun Path.fileType(followLinks: Boolean = true): Result<FileType, FileError>
fun Path.fileSize(): Result<Long, FileError>
fun Path.modifiedAt(): Result<Instant, FileError>
fun Path.permissions(): Result<Permissions?, FileError>
fun Path.info(): Result<FileInfo, FileError.LookupError>
fun Path.mayExecute(): Result<Boolean, FileError.LookupError>
fun currentUserId(): Long?
fun Path.isSymlink(): Result<Boolean, FileError>
fun Path.realPath(): Result<Path, FileError.LookupError>
fun Path.canonicalPath(): Result<Path, FileError.LookupError>
fun Path.readSymlink(): Result<Path, FileError>
fun Path.list(): Result<List<Path>, FileError>
fun Path.walkTopDown(
    symlinks: Symlinks = Symlinks.Inside,
    exclude: Set<Path> = emptySet(),
    enter: (WalkEntry.Folder) -> Boolean = { true },
): Result<Sequence<Result<WalkEntry, WalkFailure>>, FileError>
fun Path.mirrorTo(
    dst: Writer,
    symlinks: Symlinks = Symlinks.AsLinks,
    exclude: Set<Path> = emptySet(),
    enter: (WalkEntry.Folder) -> Boolean = { true },
    keep: (relative: Path) -> Boolean = { false },
    approveRemovals: (plan: RemovalPlan) -> List<Removal> = { it.defaultApproved() },
    outputOf: (relative: Path) -> OsString = { /* its names joined by `/` */ },
    isCurrent: (source: WalkEntry.File, existing: FileInfo) -> Boolean = { source, existing ->
        /* size and modification time match, and the copy was made at least 2 s after the source changed */
    },
    copy: (source: WalkEntry.File, out: Writer, name: OsString) -> EmptyResult<FileError> = { source, out, name ->
        out.copyFrom(source, name, keepAttributes = true).map { }
    },
): Result<MirrorReport, FileError>
inline fun <S, E : FileError> Result<S, E>.orIfNotFound(value: () -> S): Result<S, E>
fun <S, E : FileError> Result<S, E>.orNullIfNotFound(): Result<S?, E>

fun Path.writeText(
    text: String,
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
): Result<Written, FileError.WriteFileError>
fun Path.writeBytes(
    bytes: ByteArray,
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
): Result<Written, FileError.WriteFileError>
fun Path.copyTo(
    target: Path,
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    keepAttributes: Boolean = false,
    modifiedAt: Instant? = null,
): Result<Copied, FileError>
inline fun Path.writeStreamed(
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
    fill: (out: FileOut) -> Unit,
): Result<Written, FileError.WriteFileError>
fun FileOut.writeText(text: String): EmptyResult<FileError>
fun FileOut.writeLine(text: String): EmptyResult<FileError>
fun Path.stamp(): Result<FileStamp, FileError.LookupError>
fun Path.openAppend(
    reopen: Reopen = Reopen.Never,
    ownerOnly: Boolean = false,
): Result<AppendFile, FileError>
fun AppendFile.appendLine(text: String): EmptyResult<FileError>
fun Path.leftovers(): Result<List<Leftover>, FileError>
fun Path.leftoversIn(depth: Int = 0): Result<LeftoverScan, FileError>
fun AppDirs.leftovers(): Result<LeftoverScan, FileError>

fun Path.createDirectories(ownerOnly: Boolean = false): EmptyResult<FileError>
inline fun <T> Path.createDirectoryAtomically(build: (stage: Path) -> T): Result<T, FileError>
fun Path.delete(): EmptyResult<FileError>
fun Path.deleteRecursively(): EmptyResult<FileError>
fun Path.moveTo(target: Path): EmptyResult<FileError>
fun Path.createSymlink(target: Path): EmptyResult<FileError>
fun Path.switchSymlinkTo(target: Path): EmptyResult<FileError>
const val MAX_STAGED_NAME_BYTES: Int

val DEFAULT_LOCK_WAIT: Duration
inline fun <T> Path.withLock(
    wait: Duration = DEFAULT_LOCK_WAIT,
    block: () -> T,
): Result<T, FileError>
fun Path.tryLock(): Result<FileLock, FileError>
fun AppDirs.singleInstance(name: String): Result<InstanceLock, FileError>
fun AppDirs.singleInstance(key: Path): Result<InstanceLock, FileError>
fun currentProcessIdOrNull(): Long?
object FileLocks {
    var onReleaseFailed: (lockFile: Path, failure: IOException) -> Unit
}

inline fun <T> AppDirs.withRunTemp(block: (temp: Writer) -> T): Result<T, FileError>
fun AppDirs.staleTempRuns(): Result<StaleRuns, FileError>
fun AppDirs.clearStaleTempRuns(): Result<StaleCleanup, FileError>

fun Path.writer(create: Boolean = true): Result<Writer, FileError>
fun Path.privateWriter(create: Boolean = true): Result<Writer, FileError>
fun Path.reader(): Result<Reader, FileError>
fun Path.privateReader(): Result<Reader, FileError>
interface Reader : AutoCloseable {
    val root: Path
    fun readText(
        name: String,
        maxBytes: Long? = null,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<String, FileError>
    fun readBytes(
        name: String,
        maxBytes: Long? = null,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<ByteArray, FileError>
    fun readPrefix(
        name: String,
        maxBytes: Long,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<ByteArray, FileError>
    fun openRead(name: String, trusted: Boolean = false, streams: Boolean = false): Result<ReadFile, FileError>
    fun info(name: String, followLinks: Boolean = true): Result<FileInfo, FileError>
    fun readSymlink(name: String): Result<Path, FileError>
    fun realName(name: String): Result<OsString?, FileError>
    fun list(folder: String? = null): Result<List<OsString>, FileError>
    fun list(folder: OsString): Result<List<OsString>, FileError>
}
class Writer : Reader {
    val isPrivate: Boolean
    val reader: Reader
    fun writeText(
        name: String,
        text: String,
        inPlace: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError>
    fun writeBytes(
        name: String,
        bytes: ByteArray,
        inPlace: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError>
    fun copyFrom(
        source: Path,
        name: String,
        keepAttributes: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError>
    fun copyFrom(
        source: WalkEntry.File,
        name: OsString,
        keepAttributes: Boolean = false,
        executable: Boolean = false,
        replaceLink: Boolean = false,
        modifiedAt: Instant? = null,
    ): Result<Written, FileError>
    fun openAppend(
        name: String,
        reopen: Reopen = Reopen.Never,
        replaceLink: Boolean = false,
    ): Result<AppendFile, FileError>
    fun delete(name: String): EmptyResult<FileError>
    fun deleteRecursively(name: String): EmptyResult<FileError>
    fun move(name: String, toName: String): EmptyResult<FileError>
    fun createDirectories(name: String): EmptyResult<FileError>
    fun switchSymlink(name: String, target: Path): EmptyResult<FileError>
    fun tryLock(name: String): Result<FileLock, FileError>
    inline fun <T> withLock(name: String, wait: Duration = DEFAULT_LOCK_WAIT, block: () -> T): Result<T, FileError>
    fun writer(name: String): Result<Writer, FileError>
    fun privateWriter(name: String): Result<Writer, FileError>
}
inline fun <T> Writer.createDirectoryAtomically(name: String, build: (stage: Writer) -> T): Result<T, FileError>
inline fun Writer.writeStreamed(
    name: String,
    inPlace: Boolean = false,
    executable: Boolean = false,
    replaceLink: Boolean = false,
    modifiedAt: Instant? = null,
    fill: (out: FileOut) -> Unit,
): Result<Written, FileError>
fun Writer.leftovers(depth: Int = 0): Result<LeftoverScan, FileError>
fun Writer.discard(leftover: Leftover, throughLinks: Boolean = false): EmptyResult<FileError>
fun Writer.restore(backup: Leftover.Backup, throughLinks: Boolean = false): EmptyResult<FileError>
```

Every call of `Reader` and `Writer` that takes a `name: String`, and the `Writer.createDirectoryAtomically` and
`Writer.writeStreamed` extensions, has a twin that takes `name: OsString` in its place, for a name `list()` gave, which
may not be text; `move` takes both names as `OsString`. Only `list` is shown with its twin, whose folder is not
optional.

The five `Writer.` calls after the class are extensions. Each needs its import, such as
`com.fromwau.kern.fs.restore`, or the star import `com.fromwau.kern.fs.*`.

## On Node.js, under WASI and in a browser

Every call runs on Node.js, for js and wasmJs alike. These answer differently there, as
[Known limits](known-limits.md#nodejs) explains:

- A call that takes a lock or a claim answers `Unsupported` where Node.js has no `node:ffi`, refuses it, runs on a CPU
  other than x64 or arm64, runs on Windows, or runs on a system but Linux, macOS and Windows, such as Android
  (Termux): `withLock`, `tryLock`, `singleInstance`, a `Writer`'s `tryLock` and `withLock`,
  `createDirectoryAtomically` on a path or a `Writer`, `withRunTemp`, `staleTempRuns` and `clearStaleTempRuns`.
- A write's `modifiedAt` is exact only with `node:ffi` on Linux and macOS on x64 or arm64.
- A write by rename keeps the replaced file's ACL and extended attributes only with `node:ffi` on Linux on x64 or
  arm64.

Every call runs under WASI too, on the folders the host pre-opened, and answers there as
[Known limits](known-limits.md#wasi) explains. The calls above that take a lock or a claim answer `Unsupported` with
`why` `Wasi`, as does every call when the host pre-opened no folder; `mayExecute()` answers false, and
`currentProcessIdOrNull()` null.

In a browser every call with a `Result` answers `Unsupported`. `exists()` answers false there, and
`currentProcessIdOrNull()` null.
