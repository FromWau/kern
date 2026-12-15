# kern's own Path (todo 122, designed 2026-12-14)

A folder entry whose name is not UTF-8 lists as U+FFFD and then reads as NotFound, on the JVM, linuxX64 and Node
alike. The cause is the type: kotlinx-io 0.9.2's `kotlinx.io.files.Path` is a `String` on native, Node and WASI and a
`java.io.File` on the JVM, so no listing can hand back the bytes the system gave. The owner wants it fixed "the rust
way", and since "path acts on every platform a bit differently", the same change irons out those differences: one
set of path rules on every target, decided here.

Research behind this spec, all in the session scratchpad `path122/` (probes and raw outputs beside each report):

| report | what it holds |
|---|---|
| `inventory.md` | every kern use of kotlinx-io's Path: 404 files in 12 modules, 194 public signatures, the funnels, the 7 listing sites |
| `platform-differences.md` | name, parent, isAbsolute, toString, equality and joins per target, 37 inputs, and 25 differences that need a rule |
| `raw-names.md` | how each target holds, lists, opens and builds a name that is not text, and the hard limits |
| `prior-art.md` | Rust `std::path`, Okio, Python `pathlib`, `java.nio.file`, kotlinx-io, compared and probed |

Grounding labels below are the reports' own: **run here**, **port run** (the platform's code copied and run on
Linux), **source** (read, not run), **not runnable here** (needs macOS, Windows or a device).

Decisions P1 to P6 are the owner's (2026-12-14, all A, on the decisions page for 122). Points this spec settles that
P1 to P6 do not cover are marked **S1** to **S8**: the spec's own calls, S4 aside, which became P6.

## Goals

- A path read from the system goes back to the system byte for byte: a listed `caf\xE9.txt` opens, stats, renames and
  deletes on every target whose file system holds such a name.
- One set of path rules on every target: name, parent, joins, equality, hashing, absolute or not. Only what the
  system itself decides differs per host: which characters separate names, Windows prefixes, and the storage unit.
- Both rule sets (POSIX and Windows) tested on every target, so Windows path rules run in the Linux gate.
- Every path-to-system conversion in one place per platform, replacing today's `toString()` at about 270 call sites.
- Every place the system refuses a name it cannot hold (APFS, wasmtime) answers a typed error; kern never throws.
- kern stops calling kotlinx-io's `SystemFileSystem` in main sources, since its calls take kotlinx-io's Path.

## Non-goals

- **No Unicode normalisation**, on read, on write or in equality (P5). APFS compares NFC and NFD alike; kern keeps the
  bytes it is given, as Rust does.
- **No `canonicalize` or `absolute` on Path.** Both read the disk or the working directory, so they stay in `fs`
  (`realPath`, `canonicalPath`) and `env` (`workingDirectory()`), returning a kern `Result`, as Rust keeps them in
  `fs::canonicalize` and `path::absolute` returning `io::Result`.
- **No public POSIX or Windows path classes** (P5, flavours internal). Python's `PurePosixPath`/`PureWindowsPath`
  shape stays possible later: the parser takes the flavour as an argument anyway, so exposing it is additive.
- **No `OsString` for environment variables and program arguments here** (P2). `env` and `process` moving to it is a
  separate, later todo item; this item only builds the type they will use.
- **No fs on the JVM off Linux.** fs on JVM-macOS and JVM-Windows answers `FileError.Unsupported` today
  (`host/.../LinuxFfm.kt:27-34`, `fs/.../Unsupported.jvm.kt`) and keeps doing so. The JVM-macOS and JVM-Windows rows
  below only cover what `Path`, `env.workingDirectory()` and `dirs` need on those hosts, not file calls.
- **No walk-up relativize** (`../c/d`): it is only right without symlinks; Rust has none.
- **No Windows-invalid-name check in Path** (S3): `<>:"|?*` and trailing spaces or dots reach the system call, which
  answers as today.

## Anti-goals (things this design refuses to do)

- Guess the flavour from the string, as Okio does: Okio splits `a\b` at `\` on Linux, where `\` is a legal name byte
  (prior-art, run here).
- Resolve `..` without being asked: Okio drops `..` at the root, so `/../a` and `/a` become one value.
- Fold case in `equals`: case sensitivity belongs to the volume (per folder on Windows, per volume on macOS), not to
  the path; doing it in `equals` would make kern differ by host.
- Let a lossy `String` flow back into a system call anywhere: `toString()` is for people, never for the system.
- Throw: every failure is a typed error in kern's `Result`, and a query with one way to miss is `xOrNull`.

## Approaches

| | A: own units, convert at each call (**pick**) | B: hold the platform's own path object | C: wrap kotlinx-io's Path |
|---|---|---|---|
| storage | `ByteArray`: the system's bytes on POSIX hosts, WTF-8 of the UTF-16 name on Windows hosts | `java.nio.file.Path` on JVM and Android, `Buffer` on Node, `ByteArray` on POSIX native and WASI, `String` on mingw | kotlinx-io's Path plus raw bytes beside it when the name is not text |
| non-UTF-8 names | exact everywhere | exact, but a JVM path built from bytes needs the `file:` URI route anyway | two sources of truth; kotlinx-io's half is lossy, so every call must prefer the bytes |
| one rule set | yes: one parser in commonMain | no: four rule sets come back (`java.nio`, Node `path`, native strings, mingw), the drift this item removes | no: kotlinx-io's per-platform rules stay (platform-differences sections 2 to 4) |
| Windows rules testable on Linux | yes: the parser takes the flavour as an argument | no | no |
| cost | every system call converts (a copy plus a NUL on native, a URI on the JVM for non-text names) | no conversion on the hot path, but `expect class` with a different API per platform | least code now, most code later |
| prior art | Rust (`OsString`: bytes on Unix, WTF-8 on Windows, `rust/sys/os_str/bytes.rs:20`, `wtf8.rs:17`) | `raw-names.md` recommendation 1 | none found |

**Pick A (P1).** The owner said "we can delegate to path inside"; A delegates at each call instead of
holding the delegate, because neither `java.nio.file.Path` (bytes reachable only through a listing or a `file:` URI)
nor kotlinx-io's Path (a `String` or `File`) can be built from arbitrary bytes, and holding them would keep the
per-platform rules this item is meant to iron out. B stays the right model for one thing: on the JVM, a `java.nio`
Path obtained from the system is the exact form, and A's conversion reads its bytes back through `toUri()` (below).

## Module and storage

**New module `kern:path` (P2)**, low in the graph beside `text` and `host`: `api(project(":host"))` for
the host's OS (`hostOs`, which also gives Node's `process.platform`), `api(project(":text"))`, every target
(`kernAllTargets()`, as `host`). Package `com.fromwau.kern.path`. Public: `Path`, `OsString`, `Component`,
`WindowsPrefix`, the kotlinx-io bridges (P4). `fs`, `fs-coroutines`, `fs-test`, `dirs`, `env`, `exec`, `socket`,
`logger-file` and `permissions` depend on it with `api`, since their signatures carry `Path`.

The bridges need kotlinx-io's Path in a signature, so `kern:path` takes `api(libs.kotlinx.io.core)` (S6). Every module
that uses Path already exposes kotlinx-io with `api`, so nothing new reaches a user; the alternative is the bridges in
`fs`, which leaves `dirs`/`env`/`exec` users without them.

**Storage (P1).** `Path` and `OsString` each hold one immutable `ByteArray` of units, copied on the way in
and out:

- POSIX hosts (Linux, Android, Apple, the JVM and Node on Unix, WASI): the bytes the system uses, exactly.
- Windows hosts (mingwX64, the JVM and Node on Windows): WTF-8 of the UTF-16 name, so an unpaired surrogate, which
  NTFS allows, survives (Rust `wtf8.rs:17`; https://simonsapin.github.io/wtf-8/). Node's own Windows Buffers are WTF-8
  since libuv 1.46.0 (raw-names section 8, source), so on Node the units are the Buffer on both hosts.
- `/`, `\`, `:`, `.` and `?` are ASCII in both encodings, so one byte parser in commonMain serves every target.

**The flavour** is internal: `Flavour.Posix` or `Flavour.Windows`, read once from the host (`hostOs` is Windows) at
first use, because a JVM or Node binary does not know its host at compile time, unlike Rust, where it is per target.
Every parsing function takes the flavour as a parameter internally, defaulting to the host's, which is how the
Windows rules run in the Linux tests.

**String to units** (S1, the encoder): one encoder for both flavours, a `String` encoded as generalised UTF-8 in which
a lone surrogate becomes its 3-byte form (`ED A0 80` for U+D800) and a valid pair the 4-byte UTF-8 form. On Windows
this is WTF-8; on POSIX it gives a lone surrogate a distinct, legal Linux name (P5, "lone surrogate in a String stored
as WTF-8 bytes"). Total and injective; Kotlin's `encodeToByteArray()` would map every lone surrogate to U+FFFD and
make two strings one name (prior-art D3).

**Units to String:** `toStringOrNull()` is exact text or null (bytes not valid UTF-8, or a lone surrogate in WTF-8),
as Rust `to_str`. `toString()` is lossy, one U+FFFD per bad sequence, as Rust `Display`/`to_string_lossy`, so call
sites that only print keep working: kotlinx-io's `toString()` already printed such names that way.

## The API

All of it in `kern:path`'s commonMain. "Follows" names the prior art each choice copies; Rust references are to
`library/std/src/path.rs` at rust-lang/rust a27f10be2667 (run here on rustc 1.100.0 unless marked).

### Construction

| kern | follows | behaviour |
|---|---|---|
| `fun Path(text: String): Path` | Rust `Path::new(&str)` | Total. Text kept as written, encoded as above. NUL allowed; the system call answers `InvalidName(path, NameProblem.Nul)`, as kern's `refusedName` does today and Rust refuses at the call. Keeps every `Path("...")` call site. |
| `fun Path(name: OsString): Path` | Rust `Path::new(&OsStr)` | Total, exact: the route from a listing or a link target back into a path. |
| `fun Path(base: Path, vararg parts: String): Path` and `fun Path(base: String, vararg parts: String): Path` | kotlinx-io's same-named functions, Java `Path.of(first, more)` | `parts` folded with `/` (below), so an absolute part replaces: kotlinx-io appends it instead. Kept for the 1472 test and 245 main `Path(` call sites. `Path("a")` resolves to the non-vararg function. |
| `Path("")` | Rust | The empty path: no components, relative. System calls on it answer `NotFound`, as `pathError()` does today. |

### Queries (no file system access)

| kern | follows | behaviour |
|---|---|---|
| `val isAbsolute: Boolean` | Rust `is_absolute` | POSIX: starts with `/`. Windows: a prefix and a root both, so `\a` and `/` are not absolute, `C:\a` and `\\server\share\x` are. |
| `val hasRoot: Boolean` | Rust `has_root` | Windows `\a`: true, though not absolute. |
| `val hasTrailingSeparator: Boolean` | Rust `has_trailing_sep` (path.rs:2981, unstable) | Tells `a/` from `a`, which equality does not. |
| `fun nameOrNull(): OsString?` | Rust `file_name` | Last `Normal` component; null for `""`, `.`, `..`, `a/..`, a root. `a/b/` and `a/b/.` give `b`. |
| `fun parentOrNull(): Path?` | Rust `parent` | Lexical. `a` gives `Path("")` (P5), `/` and `""` give null, `a/..` gives `a`. So `parent / name == this` holds whenever both exist. |
| `fun ancestors(): Sequence<Path>` | Rust `ancestors` | This path, then each parent: `a/b`, `a`, `""` (run here). Replaces the `generateSequence(this) { it.parent }` idiom. |
| `fun stemOrNull(): OsString?`, `fun extensionOrNull(): OsString?` | Rust `file_stem`, `extension` | `a.tar.gz`: `a.tar`, `gz`. `.bashrc`: `.bashrc`, null. `foo.`: `foo`, `""` (P5; run here). |
| `fun components(): List<Component>` | Rust `components` (path.rs:3242) | Repeated and trailing separators skipped, `.` dropped except first, `..` kept. |
| `fun startsWith(base: Path): Boolean`, `fun endsWith(child: Path): Boolean` | Rust `starts_with`, Java | Whole components: `/ab` does not start with `/a`. |
| `fun toOsString(): OsString` | Rust `as_os_str` | Exact, as written: `a/./b` stays `a/./b`. |
| `fun toStringOrNull(): String?`, `override fun toString(): String` | Rust `to_str`, `Display` | Exact or null; lossy. |

Names are functions with `OrNull`, kern's rule for a query with one way to miss (P6, the owner's pick over nullable
properties such as `name: OsString?`, which hide the miss at the call site).

### Joins and derived paths

| kern | follows | behaviour |
|---|---|---|
| `operator fun div(child: Path): Path`, `div(child: String)`, `div(child: OsString)` | Rust `push`/`join` (path.rs:1300-1390) | A relative child is appended, with a separator unless this path is empty or already ends in one (Windows: or is a bare drive, `C:` + `y` is `C:y`). An absolute child replaces this path (P5). Windows: a child with a root and no prefix (`\y`) keeps this path's prefix (`C:\y`); a child with a prefix (`D:y`) replaces. `a / ""` is `a/` (P5; run here). Bytes kept as written, no `..` resolved. |
| `fun withName(name: OsString): Path` (and `String`) | Rust `with_file_name` | Replaces the last name, or appends when there is none. |
| `fun withExtension(extension: OsString): Path` (and `String`) | Rust `with_extension` | `""` removes it. |
| `fun relativeToOrNull(base: Path): Path?` | Rust `strip_prefix` | The rest below `base`, component by component, never adding `..`; null when `base` is not a prefix (also absolute against relative). No extra refusal of a rest holding `..` (P5): Rust gives `../b` for `/a/../b` below `/a` (run here). |
| `fun normalizedOrNull(): Path?` | Rust `normalize_lexically` (path.rs:3430, unstable) | Drops `.`, folds `name/..`; null when a `..` would climb above the start (`../a`, `/..`, `a/../..`). Documented as lexical, wrong across a symlink. |

Untrusted input is checked before a join with the existing `String.relativePathProblem()` (P5), which already refuses
absolute paths and `..`; every `Writer` call does so today.

**Separator written by a join (S2):** `/` on the POSIX flavour, `\` on the Windows flavour, as Rust's `push`; text the
caller wrote is kept as written. kotlinx-io joins with `/` on mingw but `\` on JVM-Windows and Node-Windows, giving
`C:\x/y` and `/\b` (platform-differences section 4, run under Wine and port run).

### Equality, order, hash

| kern | follows | behaviour |
|---|---|---|
| `equals`, `hashCode` | Rust (path.rs:3754, Hash :3795) | By components: `a/b == a//b == a/b/ == a/./b`, `./a != a`, `a/b/.. != a`, `//a == /a` (P5; run here). Case-sensitive except the Windows drive letter, stored upper-case for comparing (`c:\x == C:\x`). On Windows `a/b == a\b` and `C:/x == C:\x`. `\\?\C:\x != C:\x`. |
| `compareTo` | Rust `compare_components` | Component by component, unit order. |

The hash is computed once per instance and cached: Path is a `Map` and `Set` key in fs-coroutines (Changes.kt,
SharedInotify.kt, FolderWaker.apple.kt) and in fs's Mirror and Walk.

### OsString, Component, WindowsPrefix

```kotlin
public class OsString : Comparable<OsString> {
    public fun toStringOrNull(): String?           // Rust to_str
    override fun toString(): String               // Rust to_string_lossy
    public fun isEmpty(): Boolean
    public fun encodedBytes(): ByteArray          // Rust as_encoded_bytes (os_str.rs:1129): bytes, or WTF-8 on Windows
    public operator fun plus(other: OsString): OsString
    public operator fun plus(text: String): OsString
    public companion object {
        // Rust from_encoded_bytes_unchecked, checked: null on a Windows host when not well-formed WTF-8.
        public fun fromEncodedBytesOrNull(bytes: ByteArray): OsString?
    }
}
public fun OsString(text: String): OsString

public sealed interface Component {                // Rust Component
    public data class Prefix(val prefix: WindowsPrefix) : Component
    public data object Root : Component
    public data object CurrentDir : Component
    public data object ParentDir : Component
    public data class Normal(val name: OsString) : Component
}

public sealed interface WindowsPrefix {            // Rust Prefix
    public data class Disk(val letter: Char) : WindowsPrefix
    public data class Unc(val server: OsString, val share: OsString) : WindowsPrefix
    public data class DeviceNs(val name: OsString) : WindowsPrefix
    public data class Verbatim(val name: OsString) : WindowsPrefix
    public data class VerbatimDisk(val letter: Char) : WindowsPrefix
    public data class VerbatimUnc(val server: OsString, val share: OsString) : WindowsPrefix
}
```

`OsString` is general, not path-only (P2), so `env` and `process` can take it later as Rust's `var_os`/`args_os`.
Prefix and suffix tests on names (leftover names, `.tmp`, `.lock`) stay internal byte helpers in kern; they become
public only when a user asks.

### Bridges (P4)

| kern | total or OrNull | why |
|---|---|---|
| `fun Path.toKotlinxPathOrNull(): kotlinx.io.files.Path?` | OrNull: null when `toStringOrNull()` is null | kotlinx-io holds a `String`/`File`, so a name that is not text cannot cross; one way to fail. |
| `fun kotlinx.io.files.Path.toKernPath(): Path` | total | It is a `String` already; any loss happened inside kotlinx-io. |

No public `java.nio` bridge: it would be a public declaration in a platform source set. The nio conversion is
`@InternalKernApi`, as `ffm`'s `cString` is; a public one is an open question below.

## Platform differences: the rule for each

The 25 differences of platform-differences section 8, each with the rule kern adopts. "Rust" means the behaviour run
here on rustc 1.100.0 (Windows rows: the windows-gnu build under Wine; parsing only).

| # | difference | rule | from |
|---|---|---|---|
| 1 | repeated separators `a//b`: JVM collapses, native, mingw, Node and WASI keep and compare unequal | keep the text, compare by components; on POSIX a leading `//` is the root, so `//a == /a` | P5, Rust |
| 2 | trailing separator: stripped, but only `/` on POSIX hosts and `\` too on Windows hosts | keep it in the text and pass it to the system as written (POSIX resolves `a/` only for a folder, XBD 4.16); ignored by components and equality; `hasTrailingSeparator` tells | Rust |
| 3 | interior `.`: kept everywhere, parent of `a/./b` is `a/.` | kept in the text, dropped by components and equality except a leading `.` | Rust |
| 4 | `..`: kept everywhere, never resolved | kept; `normalizedOrNull()` folds it lexically on request | all agree, Rust |
| 5 | the empty path: `File("", "b")` is `/b` on the JVM | allowed, no components; joins as nothing (`"" / "b"` is `b`); system calls answer `NotFound` | Rust |
| 6 | name of `.`, `..`, roots: mingw says `.` for `C:` and `/` for `C:\` | `nameOrNull()` is null for each | Rust |
| 7 | parent of `a`: null everywhere | `Path("")`; kern code that hands a parent to the system maps empty to `.` (`folderOrDot`) | P5, Rust |
| 8 | which separators split: `\` on Windows hosts only | host flavour, read at run time; on the Windows flavour both `/` and `\` separate except after `\\?\` | Rust (per target there) |
| 9 | separator a join writes: `/` on mingw, `\` on JVM- and Node-Windows | `/` on POSIX, `\` on Windows; written text kept | S2, Rust |
| 10 | `a/b` vs `a\b`, `C:/x` vs `C:\x` on Windows: equal on JVM, unequal on mingw and Node | equal by components, text kept | Rust |
| 11 | absolute on Windows: `\a` and `/` absolute on mingw and Node, relative on JVM-Windows | absolute needs prefix and root; `hasRoot` separate | Rust |
| 12 | `C:`, `C:a`: parent and join differ; `C:` + `y` becomes absolute on JVM, mingw, Node | `Prefix(Disk)` with no root, `C:` + `y` is `C:y`, parent of `C:a` is `C:`; kern keeps refusing `C:x` as a symlink target (Symlinks.kt:167-173) | Rust |
| 13 | UNC: JVM-Linux collapses `//server` to `/server`; mingw and JVM give `\\server\share` a parent `\\server` | Windows: the share is the root (`Prefix(Unc)`, parent null); POSIX: `//server/share` is `/server/share` by rule 1 | Rust, Node |
| 14 | verbatim `\\?\`: JDK 22+ strips it on construction, mingw and Node keep it | kept as written and typed; `/` is a name character after it; `\\?\C:\x != C:\x`. kern adds `\\?\` only at the call (`windowsName`), and maps the verbatim form it reads back from Windows (final paths, link targets) to the plain one, as `inKotlinxSpelling` does today, so one file has one Path | Rust; S7 for the read-back mapping |
| 15 | device `\\.\COM3`: parent `\\.` on mingw and JVM, null on Node | `Prefix(DeviceNs)`, absolute, parent null | Rust |
| 16 | join with an absolute or rooted part: kotlinx-io appends, kern's `div` appends below | replace; Windows `\y` keeps the base's prefix, `D:y` replaces | P5, Rust |
| 17 | case in equality: string compare everywhere; JVM `File.equals` on Windows ignores case | case-sensitive except the drive letter | P5, Rust |
| 18 | Unicode normalisation: JVM on macOS returns NFC, native the stored bytes | none; the bytes the system gave | P5, Rust |
| 19 | lone surrogates written: `?` (java.io), refused (nio, kern), U+FFFD (native, Node, WASI), mangled (mingw ANSI) | encoded as WTF-8 units; on Windows they reach the wide call as the surrogate; kern's `refusedName` stops refusing them | P5, Rust `OsString` |
| 20 | names not valid UTF-8 read: decoded with U+FFFD, then NotFound | the bytes, kept; every listing site fixed (below) | P1, Rust |
| 21 | mingw code page: kotlinx-io's mingw calls are ANSI (`open`, `MoveFileExA`, `GetFullPathNameA`) | wide (`W`) calls only; every kotlinx-io call on mingw goes | owner's fix list, Rust |
| 22 | JVM locale (`LANG=C`): ASCII `sun.jnu.encoding`, non-ASCII `Paths.get` throws | bypassed: FFM calls take units; nio Paths are built through the `file:` URI when the jnu charset cannot spell the units; `NameProblem.Unencodable` and `isUnencodablePath` are deleted | P1 |
| 23 | Android `//` normalised to `""` by AOSP's `File` | moot: kern parses, `java.io.File` never sees a Path | P1 |
| 24 | relative paths on WASI: kotlinx-io from the first preopen, kern and wasi-libc from `/` | kern's rule stays (Preopens.kt:28-45, 70-79): from `/`, longest matching preopen | kern today, wasi-libc |
| 25 | Windows-invalid names (`<>:"|?*`, trailing space or dot) | no check in Path; the system call answers; `nameProblem` keeps treating `\` as a separator on Windows only | S3, Rust |

Rule 8 also fixes kern's one inconsistency: `text`'s `backslashSeparates` is false on every web target
(Separators.slashOnly.kt:3) while Node on Windows splits at `\`. Its web actual reads Node's `process.platform`, as
`host`'s HostOs.web.kt does; `text` cannot depend on `host`, which depends on it, so the one-line read is repeated.

## At the system call: conversion per platform

One internal conversion per platform replaces today's funnels: `toNio()` (PathProbe.jvmAndroid.kt:16, 21 + 9 uses),
`windowsName()` (WideFiles.mingw.kt:30, 20 uses), `wasiPath()` (Preopens.kt:48, 11 uses), and the bare
`path.toString()` of posix (about 29 lines), Node (about 37) and FFM (about 15). Helpers several modules need are
`@InternalKernApi` in `kern:path` (common where they are pure: `encodedBytes`, the UTF-16 `String` of a Windows path;
per platform where they touch a platform type, as `ffm`'s `cString` does). `Path.systemName()` (an
`@InternalKernApi` expect used by FolderWaker.mingw.kt:86) becomes the mingw wide-name helper.

| platform | Path to the system | system to Path | hard limits | typed error |
|---|---|---|---|---|
| JVM on Linux, BSD | FFM calls: `cString(arena, units)` (the byte form in `ffm/.../CString.kt` exists); nio calls (FilePermissions.jvm, FileWrites.jvm, HeldFolders.jvm, Symlinks.jvmAndroid, RenameProbes): `Paths.get(text)` when the jnu charset encodes `toStringOrNull()` back to the exact units, else `Path.of(URI("file:///" + every byte %XX-escaped))` for an absolute path, and for a relative one the same from the working directory, then `cwd.relativize(...)` | FFM `getdents64`: the name bytes as they are (no `pathCharset` decode, FfmFiles.kt:222-232); nio: `toUri().rawPath`, each `%XX` back to its byte (P3, below); `readlink` bytes | no `String` reaches a non-UTF-8 name; `sun.jnu.encoding` cannot be overridden; java.io cannot reach such names at all (raw-names, run here on JDK 17, 21, 27), so `FileOutputStream(path.toString())` and `RandomAccessFile(source)` (Appending.jvmAndroid.kt:51,174) move to nio or FFM | NUL refused before the URI (`%00` is an `IllegalArgumentException` in `UnixUriUtils`): `InvalidName(path, Nul)`; the `IllegalArgumentException` and `InvalidPathException` caught as a type, never by message |
| JVM on macOS | as Linux (UnixPath bytes, same URI route); jnu is fixed UTF-8 | as Linux; JDK master normalises nothing; JDK 17 rewrote String-built paths to NFD, a reason to build from the URI when in doubt | APFS refuses to create a name not in UTF-8 (`EILSEQ`, 92) | `InvalidName(path, NameProblem.NotUtf8)` (S8). Not runnable here (needs macOS) |
| JVM on Windows | `Path.of(utf16String)`: a Java `String` is the native form, lone surrogates included (`WindowsNativeDispatcher.asNativeBuffer` copies chars raw) | `toString()` UTF-16 to WTF-8, exact | the URI route is lossy here (`WindowsUriSupport` decodes), so it is not used | none new. 1 source (JDK), not runnable here, not in CI |
| Android | nio as the JVM on Linux (libcore's UnixPath bytes, URI route at UnixUriUtils.java:94; jnu hard-coded UTF-8); `android.system.Os` calls (FilePermissions.android, FileInfo.android, FileOpens.android, FileKeys.android, FileWrites.android, HeldFolders.android, WalkFolders.android) take a `String` | `NioFileCalls.list`: from each entry's `toUri()` bytes, not `fileName.toString()` (FileCalls.android.kt:14-16) | `Os.*` take a `String` and JNI converts it, so they cannot reach a name not in UTF-8 (raw-names section 4, source); shared storage (FUSE) may refuse such names: unverified | see open question 3; 2 sources, not runnable here (no device) |
| Linux, Android native | units plus a NUL to every libc call, pinned | `readdir`'s `d_name` as `readBytes(strlen)` (FileCalls.posix.kt:48, Levels.posix.kt:241-253); `readlink` bytes (Symlinks.posix.kt:32); kern's own `realpath(3)` in place of `SystemFileSystem.resolve` (Symlinks.posix.kt:55); `getcwd` bytes (env WorkingDirectory.posix.kt:25) | none: any byte but `/` and NUL (run here, C probe) | NUL inside: `InvalidName(path, Nul)` as today |
| Apple native | as Linux | as Linux | APFS: `EILSEQ` (92) on create; HFS+ escapes bad bytes as `%XX`; other volumes (SMB, FAT, NFS) can hold any bytes | `InvalidName(path, NotUtf8)` (S8). 2+ sources, not runnable here |
| mingwX64 | units to the UTF-16 `String` (lone surrogates kept), then `windowsName()`'s `\\?\`, `\` and `GetFullPathNameW`, to the `W` call | `cFileName.toKStringFromUtf16()` to WTF-8 (WideFiles.mingw.kt:56; Symlinks.mingw.kt:322,334); `GetCurrentDirectoryW` (env) without `wellFormed()`, which would replace a lone surrogate | none in NTFS but NUL and reserved characters; every kotlinx-io call goes (ANSI: `open`, `MoveFileExA`, `GetFullPathNameA`, `PathIsRelativeA`), including the `source` of `KotlinxFileCalls` | Windows' own errors, as today. 2 sources, CI only |
| Node (JS, wasmJs) | a `Buffer` of the units for every `nodeFs` call (POSIX bytes, Windows WTF-8); `realpathSync.native`, never the JS `realpathSync` | `readdirSync(dirBuffer, {encoding: 'buffer'})` (NodeModules.kt:184-190 decodes with `toString('utf8')` today); `readlinkSync` and `realpathSync.native` with `{encoding: 'buffer'}` | `fs.watchFile`, `fs.glob*`, `file:` URLs and JS `realpath` cannot carry raw names; `mkdirSync({recursive})` returns a lossy string, so its return is ignored; a Node string path on Windows loses lone surrogates (raw-names section 8: run here on Linux; Windows 1 to 2 sources) | none new |
| WASI | units straight into linear memory; preopen names kept as bytes (Preopens.kt:92 decodes today) | `fd_readdir` names as bytes (FileCalls.wasmWasi.kt:87); link targets as bytes (Symlinks.wasmWasi.kt:86) | on wasmtime (46.0.1, run here) every path and name must be UTF-8: `path_open` of such a name answers `EILSEQ` (25), and one such entry makes `fd_readdir` of its folder fail for every entry; Node's WASI (uvwasi) passes bytes through (run here) | `path_open` and kin: `InvalidName(path, NotUtf8)`; a folder whose listing answers `EILSEQ`: `FileError.UnlistableName(folder)` (S8) |

**P3, a `java.nio` path into kern:** absolute paths through `toUri().rawPath`, every `%XX` decoded to its
byte; a relative path through `toAbsolutePath().toUri()` with the working directory's bytes stripped from the front.
Exact: the JVM's working directory cannot change while it runs. `toUri()` adds a `/` after a folder (it looks at the
disk); kern drops one trailing `/` except at the root, since a nio Path never holds one. Grounding: 2 sources (OpenJDK
and AOSP `UnixUriUtils`), run here on JDK 17, 21, 27.

**S8, the typed errors for names a system cannot hold.** `Errno` gains `EILSEQ(SystemCause.InvalidInput, linux = 84,
wasi = 25)` (macOS 92 through `valueHere`). A call naming a path that answers `EILSEQ` gives
`FileError.InvalidName(path, NameProblem.NotUtf8)`, a new `NameProblem` entry ("this file system takes only names in
UTF-8"). A listing that answers `EILSEQ` gives a new `FileError.UnlistableName(override val path: Path)`, `path` the
folder: on wasmtime nothing in that folder can be listed, and the error says which folder. The names are a pick; the
shape (typed, naming the folder) is the owner's.

## Migration inside kern

**The type swap.** Each of the 404 files that import `kotlinx.io.files.Path` (inventory section 1) imports
`com.fromwau.kern.path.Path`; the 194 public signatures keep their shape with the new type, about 45 of them
`FileError`, result and data classes holding a Path. Changes beyond the type:

| what | today | after |
|---|---|---|
| `.name` (153 main uses) | `String`, `""` for a root | `nameOrNull()`; code that compares or builds names works on `OsString` or units, never on the lossy `toString()` |
| `.parent` (40 main) | null for `a` | `parentOrNull()`, `Path("")` for `a`; every site that hands it to the system goes through `folderOrDot()` |
| `generateSequence(this) { it.parent }` (Symlinks.kt:312,319; Mirror.kt:745; FileReads.kt) | | `ancestors()` |
| `Path.list()`, Reader/Writer `list()` (Levels.kt:232, WriteFolders.kt:149 `.map { it.name }`) | names as `String` | Paths built from `OsString`; Reader/Writer `list()` answer `List<OsString>` |
| Reader/Writer calls taking `name: String` | | a `String` overload stays; an `OsString` one is added so a listed name goes back in (open question 1) |
| `FileError.InvalidRelativePath(folder, entry: String, ...)`, `RelativePathProblem.BadName.name: String` | | `entry` and `name` become `OsString` |
| `FileLock.onReleaseFailed: (lockFile: Path, failure: IOException)` | | unchanged but for the type |
| `Path.systemName()` (`@InternalKernApi` expect) | `toString()` or `windowsName()` | the mingw wide-name helper; the other actuals go |
| `instanceNameOf` (SingleInstance.kt:135) | hashes `toString().encodeUtf8()`, cleans the last name with `wellFormed()` | hashes the units, so two non-UTF-8 paths cannot share a lock name |
| `Writer.kt:700` lock gate name, `exec/CommandCheck.kt`, `dirs/BaseDirs.kt:184`, `socket/Serve.kt:57` | `toString()` | units, or `toStringOrNull()` with a typed error where a `String` API is unavoidable (socket paths: open question 4) |
| `SystemFileSystem` in main (about 30 lines, 11 files, inventory section 2) | kotlinx-io's list, delete, atomicMove, source, exists, metadataOrNull, resolve | kern's own calls on units; `FileMetadata` and `PathProbe.Present(metadata)` become kern's own probe result. kotlinx-io stays for `Buffer`, `RawSource`, `RawSink`, `IOException` |
| `refusedName` (FileReads.kt:389) | NUL, lone surrogate, unencodable, name over 255 UTF-8 bytes | NUL and name length only |
| `NameProblem.Unencodable`, `isUnencodablePath` (4 actuals), `fileNameEncoding` | | deleted: no name is unencodable once nothing passes through the jnu charset |
| `dirs` (`::Path` over env values, XdgRoots.kt:46,123; BaseDirsFactory.kt:121) | | `Path(String)`; environment values stay `String` until the `env` OsString item |
| `env.workingDirectory()` | posix decodes `getcwd` as UTF-8, mingw `wellFormed()`, JVM `user.dir` | the bytes (posix), the UTF-16 units (mingw), nio's `Paths.get("").toAbsolutePath()` through P3 on Unix JVMs and Android; on JVM-Windows its `toString()` UTF-16, which is exact there (the URI route is lossy on Windows) |

**PathNames.kt** (fs/src/commonMain/kotlin/com/fromwau/kern/fs/PathNames.kt):

| today | after |
|---|---|
| `Path.div(String)`, `Path.div(Path)`, absolute child appended below | members of `Path`; an absolute child replaces (P5). Every `dir / x` whose `x` can be absolute is read during the switch |
| `val Path.extension: String?`, null for `foo.` | `extensionOrNull(): OsString?`, `""` for `foo.` (P5) |
| `val Path.nameWithoutExtension: String` | `stemOrNull()` |
| `Path.expandTilde(home)` | stays in fs, on components: a first component `Normal("~")` becomes `home`; `~\` on Windows follows from the flavour's parse |
| `Path.relativeTo(base): Path?`, null when the rest holds `..` | `relativeToOrNull(base)`, no `..` refusal (P5) |
| `String.nameProblem`, `String.relativePathProblem`, `NameProblem`, `RelativePathProblem` | stay in fs, `OsString` forms added; `relativePathProblem` calls a rooted or prefixed path `Absolute` on the Windows flavour (`\x`, `C:x`), as today |
| internal `namedEntry()`, `byNames()` | over components; `byNames` keeps `..` at the root and leading `..` where `normalizedOrNull()` answers null, so each caller is read and keeps the rule it needs |
| internal `segments()`, `names()`, `root()`, `belowOrNull`, `isAtOrBelow` | `components()`, `startsWith` |
| internal `sibling`, `folderOrDot`, `writerName` | `withName`; `folderOrDot` maps `Path("")` to `.`; `writerName` joins `Normal` names with `/` as an `OsString` |
| internal `windowsHost` (`Path("C:\\x").isAbsolute`) | `kern:path`'s flavour, `@InternalKernApi` |
| internal `namesCutToPrint`, `cutToPrint` | `namesCutToPrint` stays internal in fs, over components; `cutToPrint` is public `@InternalKernApi` in `kern:path`, beside `printed`; a name that is not text prints escaped, `\xE9` per bad byte, as Rust's `Debug` does (`"/tmp/caf\xE9.txt"`, run here), so two such names print apart (S5) |
| `inKotlinxSpelling` (Symlinks.kt:486-505) | renamed; maps a verbatim read-back to the plain form (rule 14) |

**The 7 listing sites** (inventory section 5), each fixed to keep the system's units: JVM FFM `getdents64`
(FfmFiles.kt:222-232, also held-folder walks HeldFolders.jvm.kt:48); JVM held-folder nio (HeldFolders.jvm.kt:93);
Android `NioFileCalls.list` (FileCalls.android.kt:14-16); posix `readdir`/`fdopendir` (FileCalls.posix.kt:38-50,
Levels.posix.kt:241-253); mingw `FindNextFileW` (WideFiles.mingw.kt:49-58); Node `readdirSync` (NodeModules.kt:184-190);
WASI `fd_readdir` (FileCalls.wasmWasi.kt:84-87). `FileCalls.folderNames` (FileCalls.kt:54-66) filters `.` and `..` on
units.

## Downstream migration notes (P4)

kern changes only itself; each downstream repo gets a note with the import swap, the behaviour changes (absolute
join replaces, `parentOrNull()` of `a` is `Path("")`, `extensionOrNull()` of `foo.` is `""`, names are `OsString`) and
the bridges for code that keeps kotlinx-io's `SystemFileSystem`:

| repo | size (inventory section 6) | note covers |
|---|---|---|
| kortex | 45 main and 147 test files import kotlinx-io paths; 170 import kern.fs; `SystemFileSystem` in `dbus-test/.../Pipe.kt`, `runner-apps/.../SystemdLauncher.kt` (`resolve` x5, `list`, `source`, `atomicMove`) | the import swap; `resolve` to kern's `realPath`; `div` with absolute children |
| kotoml | 4 main, 12 test; `SystemFileSystem` in `core/.../TomlDocument.kt` (`sink`, `source`, `delete`, `exists`, `SystemTemporaryDirectory`) | `toKotlinxPathOrNull()` at the kotlinx-io calls, or kern's `readText`/`writeText`; `expandTilde`, `NameProblem` changes (`Unencodable` gone, `NotUtf8` new) |
| klap | 3 main, 7 test; `SystemFileSystem` in `example/task-manager/.../TaskStore.kt` | the import swap; `env.workingDirectory()` type |
| klafter | 1 main, 1 test | the import swap |

## Testing

All test names hold only letters, digits, spaces, `-` and `_` (kern's `checkTestNames`).

1. **Parser tests in `kern:path`'s commonTest, both flavours, every target.** The flavour is a parameter of the
   internal parser, so `WindowsPathRulesTest` runs on the JVM, linuxX64 and Node in the local gate, and on every CI
   target. Table-driven over the 37 inputs of platform-differences section 2 for `nameOrNull`, `parentOrNull`,
   `isAbsolute`, `hasRoot`, `components`, `toString`, the equality pairs of section 3 and the joins of section 4.
   Expected values are Rust's, from the Linux probe and the windows-gnu build under Wine; the probe outputs go
   beside the tests' source as the reference, not regenerated in the gate.
2. **Encoding tests:** a lone surrogate's 3-byte form, a valid pair's 4-byte form, invalid bytes give a null
   `toStringOrNull()` and one U+FFFD each in `toString()`, `fromEncodedBytesOrNull` refusing ill-formed WTF-8 on the
   Windows flavour, and injectivity over a set of strings.
3. **Equality and hash:** Path as a `Map` key across spellings (`a/b`, `a//b`, `a/b/`, `a/./b`; `C:\x`, `c:/x`).
4. **Round trips per platform**, through kern's own API only: `dir / OsString.fromEncodedBytesOrNull(bytes)`, write,
   `list()` gives back an equal Path, then `info()`, `readText()`, `moveTo`, `walkTopDown` (no `Gone`), a symlink
   whose target is such a name read back by `readSymlink`, `realPath`, `deleteRecursively`.

| target | creates a name not in UTF-8? | test | where it runs |
|---|---|---|---|
| JVM on Linux | yes (FFM, and the URI route for nio calls) | round trip, also under `LANG=C` | local gate |
| linuxX64 | yes | round trip | local gate |
| Android | yes in app-private storage (ext4, f2fs) | round trip in `androidDeviceTest` | device; not in the gate |
| JS and wasmJs on Node, Linux host | yes (Buffer) | round trip; replaces the pin in NodeBindingsTest.kt:81-91 | CI web job |
| WASI on Node | yes (uvwasi passes bytes), where the runner grants a preopen | round trip | CI; builder checks the preopen (the 2026-12-12 spec found Kotlin's Node loader passes none) |
| WASI on wasmtime | **no**: `EILSEQ` | creating such a name answers `InvalidName(path, NotUtf8)`; a poisoned listing cannot be set up from inside the guest | CI |
| Apple (macOS, iOS) on APFS | **no**: `EILSEQ` | creating such a name answers `InvalidName(path, NotUtf8)` | CI |
| mingwX64 | a lone surrogate name (`x\uD800y`), and `café`, `中` (today stored through the ANSI code page) | round trip | CI windows-2025 |
| JVM and Node on Windows | lone surrogate | none: not in CI (W3 of the 2026-12-12 spec) | source only |

5. **Every existing fs test** runs unchanged except where a rule above changes an answer; each such change is a
   decision in this spec, never a silent edit. A test that changes for another reason is a finding for
   `bug-proofing`.

## Plan

Each step ends green (`check`, `compileNativeMainKotlinMetadata`, `compileAndroidMain`, and the Windows, Apple and
Android-native compiles) and is one commit on dev.

| step | what | done when |
|---|---|---|
| 1 | `kern:path`: `Path`, `OsString`, `Component`, `WindowsPrefix`, the encoder, both flavours, the bridges | parser, encoding and equality tests pass on every local target |
| 2 | `@InternalKernApi` conversions: units plus NUL, the UTF-16 string, Buffer, the nio URI route both ways (P3) | conversion tests pass, the nio ones under `LANG=C` too |
| 3 | fs: the type swap, PathNames.kt, `FileCalls` on units, `SystemFileSystem` out of main, the 7 listing sites, `refusedName`, S8's errors | fs tests pass; the non-UTF-8 round trip passes on JVM and linuxX64 |
| 4 | fs-coroutines, fs-test, dirs, env (`workingDirectory`), exec, socket, logger-file, permissions, exec-cli, logger-benchmark | every module's tests pass |
| 5 | platform fixes: mingw wide calls only, `text`'s web `backslashSeparates`, Android `Os.*` (open question 3), Node Buffers | compiles; CI round trips per the table |
| 6 | READMEs, `known-limits.md` (wasmtime, APFS), the four downstream notes, deslop over the diff | gate, Maven local |

## Open questions for the builder

1. Reader and Writer names: `OsString` overloads beside every `name: String` call, or one `OsString` parameter with
   the `String` call sites converting. The overload count decides; either keeps `relativePathProblem` in front.
2. Name length (`NameTooLong`): today 255 UTF-8 bytes on every target. On the Windows flavour NTFS counts 255 UTF-16
   units; keep today's rule or count units per flavour.
3. Android `android.system.Os` calls take a `String`: for a path with no exact text, route the call through nio where
   nio has it, or answer a typed error. Which `Os` calls have no nio form decides; unverified on a device.
4. Unix socket paths (`socket`): `listenPrivately` passes `path.toString()` to a `String` API (Serve.kt:57); whether
   the socket layer can take bytes on each platform, or a non-text socket path is a typed error.
5. `String.nameProblem()` and `NameProblem.UnpairedSurrogate`: a lone surrogate is now a legal name on POSIX (as
   WTF-8 bytes) and on NTFS. Keep it for names a user typed, or drop it with `refusedName`'s check.
6. A public `java.nio` bridge (`toJavaPathOrNull()`, `toKernPath()`): only if a user asks; it would be the first
   public declaration of `kern:path` outside commonMain.
7. `UnixUriUtils` and `..`: whether the URI route keeps a `..` name as written (it collapses repeated `/` and drops a
   trailing `/`, run here; `..` was not probed).

## Risks

- **Size.** 404 files and 194 public signatures change; downstream about 160 test files. Mitigation: step 3 before
  step 4, the type swap first and behaviour changes in separate commits within the step.
- **Behaviour changes hidden by the type swap:** absolute join replacing (P5, kern appended below), `parentOrNull()`
  of `a` being `Path("")`, which a system call reads as NotFound where kotlinx-io's null led to `folderOrDot`'s `.`,
  and trailing separators reaching the system. Each `div`, `.parent` and `isAbsolute` site is read, not replaced
  mechanically; `isAbsolute` changes answer on Windows for `\a` and `/`.
- **Cost per call.** Equality by components is slower than string equality; the cached hash and a units fast path
  (equal units are equal paths) keep Map lookups cheap. Every native call copies the units plus a NUL; the JVM's URI
  route runs only for names the jnu charset cannot spell. wasmJs copies each Buffer through an `Int8Array`, the risk
  the 2026-12-12 spec already measured.
- **Unverified ground:** JVM and Node on Windows (source only, not in CI), Android shared storage and `Os.*` with
  non-text names (no device), Apple (CI only), WASI on Node with preopens.
- **Display.** Logs show U+FFFD for such names, as today; errors show the escaped form (S5), which differs from
  `toString()`, so a test comparing printed errors needs the escaped spelling.

## Where the research disagreed, and how this spec settles it

- **Hold the platform object or own units.** raw-names recommends a JVM Path that wraps `java.nio.file.Path`;
  prior-art recommends own units. Settled by P1: own units, nio at the call only, with raw-names' URI route as the
  conversion.
- **A raw-name factory per OS or one common type.** raw-names suggests per-OS raw factories or an `OsName`; prior-art
  a common `OsString`. Settled by P2: one `OsString` in commonMain, units per flavour.
- **kotlinx-io's own behaviour.** prior-art's kotlinx-io column (`a//b` stored as `a/b`, `//a` as `/a`) was probed on
  the JVM build, where kotlinx-io wraps `java.io.File`; platform-differences shows native, mingw, Node and WASI keep
  `a//b` and `///a`. Both are right for the platform probed; this spec cites platform-differences per platform.
- **WASI and bytes.** prior-art lists WASI's tolerance of non-UTF-8 bytes as not verified; raw-names ran both runtimes
  (Node's WASI passes bytes, wasmtime answers `EILSEQ`). The run wins.
- **Android and lone surrogates.** platform-differences says Android writes a lone surrogate as 3 bytes through JNI
  (recall, not run); raw-names finds Android's nio fixed to UTF-8. Different APIs (`Os.*` through JNI, nio through
  libcore); moot for nio once kern encodes, open for `Os.*` (open question 3).
