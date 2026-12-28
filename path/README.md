# path

A file system path as the system holds it. `Path` keeps the bytes the system gave, so a name that is not valid UTF-8
still lists, opens and deletes through [`fs`](../fs/README.md). `OsString` is one such name. Both follow one set of
path rules, Rust's `std::path`, on every target, so a path splits, joins and compares the same on the JVM, on Node.js
and in a native build.

`Path` only reads and builds paths; it never touches the disk. Reading, writing and listing are `fs`, and the working
directory is [`env`](../env/README.md)'s `workingDirectory()`.

**Targets:** the same as [`kern:env`](../env/README.md).

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:path:$kernVersion")
}
```

```kotlin
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

val archive = Path("a.tar.gz")
check(archive.extensionOrNull() == OsString("gz"))
```

The rest of this page covers the build setup, the rules a path follows, names that are not text, the bridges to
kotlinx-io and what each platform can hold.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:path:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- `Path`, `OsString`, `Component` and `WindowsPrefix` are in the package `com.fromwau.kern.path`.
- It brings [`host`](../host/README.md), [`text`](../text/README.md) and kotlinx-io along, kotlinx-io as an `api`
  dependency, since the bridges take its `Path`.
- Needs what [every kern module needs](../README.md#requirements).

## Building and querying a path

- `Path("a/b")` is the path as written; `Path("a", "b", "c")` and `Path(base, "b")` join each part in turn. `dir / "x"`
  joins one, from a `String`, an `OsString` or another `Path`.
- `components()` splits a path into its prefix (Windows only), root, `.`, `..` and names. `nameOrNull()`,
  `stemOrNull()`, `extensionOrNull()`, `parentOrNull()` and `ancestors()` read its parts; `isAbsolute`, `hasRoot` and
  `hasTrailingSeparator` describe it.
- `startsWith`, `endsWith` and `relativeToOrNull` compare whole components: `/a/b` starts with `/a`, not with `/ab`.
- `withName` and `withExtension` replace the last name or its extension; `withExtension("")` removes it.
- `normalizedOrNull()` drops each `.` and lets each `..` take the name before it, or answers null when a `..` would
  climb above the start. It reads only the text, so across a symlink it is wrong: `a/link/..` gives `a`.

## Rules

A path follows the rules of the system the program runs on: POSIX, or Windows with its drive and UNC prefixes and
both separators. Both rule sets are kern's own, so a Windows path splits the same in a JVM, on Node.js and in a native
build. Which one a path uses is not part of the API; a path always follows the host's.

- **An absolute child replaces the path**, as Rust's `push` does:

  ```kotlin
  check(Path("a") / "/b" == Path("/b"))
  ```

  On Windows a child with a prefix, such as `D:y`, replaces the path too, and one with only a root, such as `\y`,
  keeps the path's prefix.
- **A join writes the host's separator**, `/` on POSIX and `\` on Windows, and writes none after an empty path, a
  separator or a bare drive: `Path("a") / ""` is `a/`, and `C:` joined with `y` is `C:y`.
- **The parent of a single name is the empty path**, not null; a root or a prefix has no parent:

  ```kotlin
  check(Path("a").parentOrNull() == Path(""))
  ```

- **Two paths are equal when their components are.** Repeated and trailing separators and a `.` inside a path do not
  count; a leading `.` and every `..` do, so `./a` is not `a` and `a/b/..` is not `a`. Paths sort component by
  component the same way.

  ```kotlin
  check(Path("a//b/") == Path("a/b"))
  ```

- **Case is kept and compared**, on every system: `a` and `A` are two paths even where the file system takes them as
  one. The one exception is a Windows drive letter, so `c:\x` equals `C:\x`. On Windows `/` and `\` are equal too,
  except after a verbatim `\\?\` prefix, where only `\` separates.
- **No Unicode normalisation.** `café` written as one character and as `e` plus an accent are two paths, though APFS
  takes them as one file.
- **`toStringOrNull()` is the exact text or null**, null when the path is not valid Unicode. Hand that to anything that
  must name the same file.
- **`toString()` is for people**: it shows each part that is not text as one `�` (U+FFFD), so two different paths can
  print alike.

### Where it differs from Rust

- `normalizedOrNull()` of `/c:/x` on Windows is `\c:\x`, a folder `c:` at the root of the current drive, as the input
  names. Rust reads the `c:` it rebuilt as a drive and gives `c:x`, which names another file. For the same reason
  `x\..\c:y` normalises to `.\c:y`, and `relativeToOrNull` gives `.\c:y` for `x\c:y` below `x`.
- `relativeToOrNull` gives `\s\h` for `C:\\s\h` below `C:`, where Rust gives `\\s\h`, a network path.
- A name after a verbatim `\\?\` prefix is never split again: there only `\` separates, so `\\?\C:\a/..\b` normalises
  to itself, where Rust splits `a/..` at the `/` and gives `\\?\C:\b`.
- `withExtension` follows what Rust documents for `with_extension`, the rules of `set_extension`: `a/..y` with `md`
  gives `a/..md`, where Rust's `with_extension` gives `a/..`. An extension that holds a separator is appended as
  written, `a/b` with `x/y` gives `a/b.x/y`, where Rust panics.

## Names that are not text

A Linux file name is any bytes but `/` and NUL, so a listing can hand you a name that is not valid UTF-8, such as one
written in Latin-1. `nameOrNull()` and `components()` give such a name as an `OsString`, which keeps its bytes:

```kotlin
// café as Latin-1 writes it, its é one byte that is not UTF-8.
val name: OsString? = OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte()))
val path = Path(name!!)
check(path.toStringOrNull() == null)
check(path.toString() == "caf\uFFFD")
```

- `toStringOrNull()` is null for it and `toString()` shows `caf�`, but `fs` still opens, lists and deletes the path,
  since it hands the system the bytes it holds.
- To store a name and get it back exactly, keep `encodedBytes()` and read them back with
  `OsString.fromEncodedBytesOrNull(bytes)`. A `Path` crosses the same way through `toOsString()` and `Path(name)`.
- On a Windows host the bytes of a name are WTF-8, and `fromEncodedBytesOrNull` answers null for bytes that are not, as
  the ones above. A record read from a stream holds its bytes as they came, so there it may not be WTF-8, and `fs`
  refuses it as `NameProblem.NotWtf8`.
- `OsString(text)` keeps a lone surrogate in `text` as it is, so two different strings never make one name.
- Every kern error that holds a path, from `fs`, `socket` or `exec`, and every record of `fs` that does, such as a
  `WalkEntry` or a `Removal`, prints it escaped, `caf\xE9` for the name above. A path that is text prints as that
  text but for a character that does not show, such as a line break as `\n` or an ESC as `\u{1b}`, and for a backslash,
  which prints doubled, so a Windows path shows `C:\\a`. Two paths that differ print apart. A path prints whole, never
  cut, and so does an `OsString` that is a value, such as an argv word in an `exec` error or a variable's value in an
  `env` or `dirs` error. Only a file or folder name on its own, such as the `name` of a `BadName`, and each name in a
  `MirrorReport` line or in the path of a `NameTooLong`, is cut past 64 characters, never inside an escape such as
  `\xE9`, so two long names that differ only after the cut can print alike.
- `toEscapedString()` on an `OsString` or a `Path` gives that escaped form, for a library's own errors and logs.
  It escapes as Rust's `Debug` does: controls, format characters such as U+202E, unassigned and private characters,
  and every space but the plain one. So a file's name cannot colour your terminal or start a line of its own. Two
  things differ from Rust: combining marks up to U+FFFF stay as they are, since macOS spells `é` with one, and so do
  those past it but for the invisible variation selectors; and an unassigned character past U+FFFF may stay too. Each
  platform has its own Unicode version, so a character added lately can print escaped on one and not on another:
  compare paths, not their printed form.

## Bridges to kotlinx-io

```kotlin
import kotlinx.io.files.Path as KotlinxPath

check(Path("a").toKotlinxPathOrNull() == KotlinxPath("a"))
```

- `toKotlinxPathOrNull()` gives kotlinx-io's `Path`, or null when the path has no exact text, since kotlinx-io holds a
  path as a `String`.
- `kotlinxPath.toKernPath()` gives the kern `Path` it spells, under the host's rules.
- The bridges to `java.nio.file.Path` on the JVM and Android, `toJavaPathOrNull()` and `toKernPath()`, are marked
  `@InternalKernApi`: they compile only with an opt-in and may change in any release.

## Platforms

- **Linux, Android, Apple systems and other POSIX hosts:** a path is the bytes the system holds, on the JVM, on
  Node.js and in a native build alike.
- **Windows:** a path is the WTF-8 form of the UTF-16 the system holds, so a name with a lone surrogate survives.
- **APFS and wasmtime hold only UTF-8.** macOS and iOS on APFS refuse to create a name that is not UTF-8, and so does
  WASI under wasmtime: `fs` answers `FileError.InvalidName(path, NameProblem.NotUtf8)`. On wasmtime a folder that
  holds such a name cannot be listed at all: `FileError.UnlistableName(folder)`. See
  [`fs`'s known limits](../fs/docs/known-limits.md#names-that-are-not-utf-8).

## License

[Apache-2.0](../LICENSE).
