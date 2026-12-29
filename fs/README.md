# fs

Files fail in ordinary ways. A file is missing, a name is too long, a write is cut short when the app is killed.
`fs` gives you `Path` helpers for Kotlin Multiplatform that hand those failures back as typed errors. Nothing throws,
so you deal with a failure where it happens.

**Targets:** JVM, Android, linuxX64, js and wasmJs on Node.js, and wasmWasi on the folders the host pre-opened. In a
browser every call with a `Result` answers `Unsupported`. [Known limits](docs/known-limits.md#nodejs) says what
differs on Node.js and [under WASI](docs/known-limits.md#wasi), which takes no lock and has no permission bits.
A release also has linuxArm64, mingwX64, macosArm64, and iOS, tvOS and watchOS with their simulators. tvOS and watchOS
behave as these pages say of iOS.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:fs:$kernVersion")
}
```

This program reads its settings, falls back to defaults when the file is missing, and writes the result back.

```kotlin
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.DirsError
import com.fromwau.kern.dirs.current
import com.fromwau.kern.fs.*
import com.fromwau.kern.result.*

sealed interface AppError : ResultError {
    data class Dirs(val error: DirsError) : AppError
    data class File(val error: FileError) : AppError
}

fun saveSettings(): EmptyResult<AppError> = result {
    val dirs = BaseDirs.current().flatMap { it.forApp("myapp") }.bind(AppError::Dirs)
    val settings = dirs.config / "settings.toml"
    // A missing file reads as the defaults. Checking exists() first would race a file that goes away in between.
    val text = settings.readText(maxBytes = 1_048_576).orIfNotFound { "theme = \"light\"" }.bind(AppError::File)
    settings.writeText(text).bind(AppError::File)
}

fun main() {
    saveSettings().onError { println("settings not saved: $it") }
}
```

- `BaseDirs.current()` works in the common code of an app with no Android target. An app with one keeps its own
  factory, as the [dirs README](../dirs/README.md#make-a-factory-per-platform) shows.
- `current` is an extension. It takes an import of its own unless you import `com.fromwau.kern.dirs.*`.
- Every write creates the folders it needs.

The rest of this page covers the build setup, which call fits your job, the rules every call follows, and the
pages that cover each job in depth.

## Three habits that cover most code

- Write your app's own folders through a `Writer`. `dirs.data.writer()` gives you one for the data folder. Every
  name you pass it stays below that folder, and no symlink in it leads a write outside. Close it once done, best
  with `use { }`. [Writer](docs/writer.md) covers it.
- Use the plain `Path` calls for a path the user picked, and for a config that may be a link into a dotfiles folder.
- Read with `trusted = true` when a file must be yours alone, such as a config that runs commands. The read then
  refuses a file someone else owns, or one the group or others may write, and the same of its folder.
  [Read a config only you may change](docs/reading.md#read-a-config-only-you-may-change) shows it.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:fs:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- [`dirs`](../dirs/README.md), [`path`](../path/README.md), kern's `result` and kotlinx-io come along as `api`.
- `Path` is kern's own `com.fromwau.kern.path.Path`, from [`kern:path`](../path/README.md). A file that names it
  imports it from there. `toKotlinxPathOrNull()` turns one into kotlinx-io's `Path` for a kotlinx-io call, or null
  for a path with no exact text.
- Needs what [every kern module needs](../README.md#requirements), with JDK 22 or newer on the JVM. On Node.js, a call
  that takes a lock or a claim needs Node 26.9 or newer for `node:ffi` (or 26.1 to 26.8 with `--experimental-ffi`),
  and works on Linux and macOS on x64 or arm64 only; on a Windows host, any other system or any other CPU it answers
  `Unsupported`. Node prints an `ExperimentalWarning` the first time kern loads `node:ffi`;
  `--disable-warning=ExperimentalWarning` silences it, as [Known limits](docs/known-limits.md#nodejs) explains.
- On the JVM, run your app with `--enable-native-access=ALL-UNNAMED`, or put `Enable-Native-Access: ALL-UNNAMED` in
  an executable jar's manifest. Without it the JDK prints a warning on first use. On a JDK that denies native access,
  or a glibc older than 2.28, every call answers `FileError.Unsupported` naming why.
- In a [GraalVM Native Image](https://www.graalvm.org/latest/reference-manual/native-image/), GraalVM 25 or newer,
  file calls work without a list of your own: the jar carries the metadata for the C functions `fs` calls. Pass
  `--enable-native-access=ALL-UNNAMED` to `native-image`, or build with `-jar` from a jar with the manifest line above.
  Without either, the image prints the same warning on first use.
  GraalVM lists Linux and Macs with an Apple chip for such calls, not an Intel Mac.
- For tests, [`fs-test`](../fs-test/README.md) makes a scratch folder and the links, modes and FIFOs a test sets up.

## Which do I use?

Start from what you want to do. Each row names the calls to reach for and the page that explains them.

| you want to | use | page |
|---|---|---|
| build a whole app: a command-line tool, a daemon, a site builder | `BaseDirs`, `singleInstance`, `withRunTemp`, `mirrorTo` | [Whole apps](docs/apps.md) |
| write, read, move or lock files in your app's own folders | `dirs.data.writer()`, `privateWriter()` for secrets | [Writer](docs/writer.md) |
| write a file at a path the user picked | `path.writeText(text)`, `writeStreamed` for a large one, `copyTo` | [Writing](docs/writing.md) |
| read a file | `path.readText(maxBytes)`, `trusted = true`, `openRead()` for a large one, `records(0)` for `find -print0` names | [Reading](docs/reading.md) |
| visit or copy a tree | `walkTopDown`, `mirrorTo` | [Walking](docs/walking.md) |
| clean up after a crash | `leftovers`, `restore`, `discard` | [Leftovers](docs/leftovers.md) |
| keep two runs apart | `withLock`, `singleInstance` | [Locking](docs/locking.md) |

The second and third rows split on who owns the folder, as the [three habits](#three-habits-that-cover-most-code)
say.

## Rules

These hold for every call in the module.

- Nothing throws. A failure is a `FileError` in the `Result`. Every case names the path it is about.
- Every path a call takes is checked before the system sees it, a `target` included:
  - An empty path names nothing. Every call answers `NotFound`, and `exists()` answers `false`.
  - A NUL character is `InvalidName(path, NameProblem.Nul)`, since the system would read only up to it.
  - On Windows, a path whose units are not WTF-8, as a record read from a byte stream may hold, is
    `InvalidName(path, NameProblem.NotWtf8)`, since the UTF-16 a Windows call takes would spell it as another path.
    Elsewhere any bytes are a name.
  - A name over `LONGEST_NAME_BYTES`, 255 bytes in UTF-8 (WTF-8 on Windows), is
    `NameTooLong(path, LongName.Path, bytes)`. That goes for the last name and for a folder's. `bytes` is the longest
    name's length.
  - `exists()` answers `false` for any of these.
- No other name is refused. The system gets the bytes the path holds, so a name that is not UTF-8 opens, lists and
  deletes like any other. A file system that holds only UTF-8 names, as APFS and wasmtime do, answers
  `InvalidName(path, NameProblem.NotUtf8)`, as [Known limits](docs/known-limits.md#names-that-are-not-utf-8) says.
  A `Writer` call given a `name: String` holding half of a surrogate pair answers `InvalidRelativePath` with
  `BadName(UnpairedSurrogate)`, since such text cannot be one name; its `OsString` twin takes the name.
- The target `createSymlink` writes into a link is not `NotFound` when empty, since a link may hold an empty target.
  It gets the NUL, `NotWtf8` and length checks, and on Windows `DriveRelative`.
- A name the system gave comes back as the system holds it: `list()` and a walk give `Path`s, and a `Reader`'s
  `list()` and `realName()` give `OsString`s. Each `Reader` and `Writer` call that takes a `name: String` has a twin
  that takes an `OsString`, so a listed name goes back exactly, whether or not it is text.
- Path names are computed from the path alone and never touch the filesystem. The two exceptions are `realPath()`
  and `canonicalPath()`.

## Tasks

### Build a path

```kotlin
val settings = dirs.config / "settings.toml"
(dirs.config / "drafts" / "../app.toml").canonicalPath()   // the real config folder / app.toml, existing or not
```

[`kern:path`](../path/README.md#rules) has the rules a path follows, and [Path names](docs/path-names.md) the
edge cases where it meets the system.

### Check a name someone typed

```kotlin
name.nameProblem()?.let { problem -> return println("$name is not a file name: $problem") }
(dirs.data / name).writeText(text).onError { return report(it) }
```

`nameProblem()` tells you what keeps a string from being one name in a folder, or null when nothing does. It answers
the first problem that applies, in this order:

- `Nul`, then on Windows `NotWtf8` for units that are not WTF-8, then `Empty` for the empty name, `Dot`, `DotDot`.
  A name of spaces is a name, as POSIX has it.
- `Separator` for a `/`, and on Windows for a `\` too: elsewhere `\` is a character a name may hold.
- `UnpairedSurrogate` for half of a surrogate pair on its own, which a `String` cannot hold as one name. A `Path` or
  an `OsString` holding one is a legal name, kept as its WTF-8 bytes on POSIX hosts.
- `TooLong` past 255 bytes.
- On Windows, `DriveRelative` for a name that reads as a drive, such as `c:` or `c:y`: `dir / "c:y"` is `c:y`, outside
  `dir`. Elsewhere it is one plain name.
- With `staged = true`, `TooLongToStage` for a name too long to stage, which comes before `LeftoverName`.
- Last, `LeftoverName` for a name shaped like a copy a write leaves, such as `.notes.md.<id>.tmp`.

`OsString.nameProblem()` judges a name a listing gave, by its bytes, and never answers `UnpairedSurrogate`.
On Windows it answers `NotWtf8` for bytes that are not WTF-8, as a record read from a byte stream may hold.

### Check a relative path from a manifest

```kotlin
for ((val entry = key, val bytes = value) in manifest) {
    entry.relativePathProblem()?.let { problem ->
        return println("$entry is not a path in the package: $problem")
    }
    stage.writeBytes(entry, bytes).onError { return report(it) }
}
```

`relativePathProblem()` answers one of two problems:

- `Absolute` for a path that starts at a root: `/`, or on Windows also `\` or a drive such as `C:`.
- `BadName(index, name, problem)` for the first name `nameProblem()` refuses. `index` counts from zero.

It reads only the string, so write through a [Writer](docs/writer.md), which also refuses a link on the way that leads
out.

## Pages

Each page covers one job in depth.

| page | what it covers | main calls |
|---|---|---|
| [Writer](docs/writer.md) | an app folder no name and no symlink reaches outside; private folders | `writer`, `privateWriter`, `reader` |
| [Reading](docs/reading.md) | looking a path up, reading a file, a large file line by line, NUL-separated names, a file only you may change, a config that reloads | `readText`, `openRead`, `records`, `info`, `orIfNotFound` |
| [Writing](docs/writing.md) | replacing a file by rename or in place, `WriteMode`, `ownerOnly`, a large file a piece at a time, a file changed since read, secrets, copying | `writeText`, `writeStreamed`, `stamp`, `copyTo` |
| [Appending](docs/appending.md) | adding to the end of a file, logs another tool rotates | `openAppend`, `Reopen.WhenMoved` |
| [Folders and moves](docs/folders-and-moves.md) | creating folders, building one whole, moving, removing, listing, symlinks | `createDirectories`, `createDirectoryAtomically`, `moveTo`, `switchSymlinkTo` |
| [Walking](docs/walking.md) | every entry under a folder, which links to follow, mirroring a tree | `walkTopDown`, `mirrorTo` |
| [Leftovers](docs/leftovers.md) | what a killed write or folder build left, restoring and discarding it | `leftoversIn`, `AppDirs.leftovers` |
| [Locking](docs/locking.md) | a lock for a block or a run, a lost lock, per-key locks, one instance of an app | `withLock`, `tryLock`, `singleInstance` |
| [A run's temp folder](docs/run-temp.md) | this run's scratch folder, clearing what crashed runs left | `withRunTemp`, `clearStaleTempRuns` |
| [Whole apps](docs/apps.md) | a command-line tool, a daemon and a site builder, each from `main` to its exit code | `forApp`, `singleInstance`, `withRunTemp`, `mirrorTo` |
| [Types](docs/types.md) | `FileError` and its causes, `FileType`, every other type | `FileError`, `SystemCause`, `FileType` |
| [Path names](docs/path-names.md) | how a trailing separator, `expandTilde`, `realPath()`, `canonicalPath()` and the name checks treat edge cases | `expandTilde`, `canonicalPath` |
| [Every call](docs/every-call.md) | every public call, by signature | all of them |
| [Known limits](docs/known-limits.md) | what the library cannot promise: a full disk, durability, concurrent writes, a killed write, names a system cannot hold, Windows, Node.js, WASI | `writeText`, `createDirectoryAtomically`, `Writer` |

## License

[Apache-2.0](../LICENSE).
