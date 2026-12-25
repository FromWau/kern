# Module check: `fs` and `fs-test`

Read at 7a8abbff plus the working tree of 2026-12-25. No Gradle was run. Grounding is given per finding in section 7.

**In short.** Every Kotlin target is built. The one large gap is the JVM on macOS and Windows. Close it with
`java.lang.foreign` on both: the POSIX calls with macOS's numbers, and Win32 calls that mirror kern's mingw code.
java.nio is the wrong base for both, as it loses guarantees kern documents. Four small gaps and one durability bug on
native Apple came up on the way.

## 1. State per target

The table holds for both modules. `fs-test` differs only in `mkfifo`, noted below it.

| Target | Today | Possible | Verdict |
|---|---|---|---|
| jvm, Linux x64 | works (FFM and java.nio, folders held through `/proc/self/fd`); CI on JDK 22, 25 and newest | also: a rename that refuses a taken name, and the pid of a lock's holder | done, 2 small gaps |
| jvm, Linux arm64 | works, CI job `jvm-arm64` | same | done |
| jvm, Linux musl x64 | works, CI libc matrix entry `musl` (`fs`, not `fs-test`) | same | done |
| jvm, Linux musl arm64 | same code, no job runs it | a job: Temurin has arm64 Alpine builds | test gap, small |
| jvm, macOS arm64 | `Unsupported(NotLinux)` for every call | everything native macOS does | **gap, large** |
| jvm, macOS x64 | same | same, with `$INODE64` symbol names | **gap**, small once arm64 works |
| jvm, Windows x64 | same | everything mingwX64 does | **gap, large** |
| jvm, Windows arm64 | same | same code: checked struct offsets are equal | **gap**, small once x64 works |
| android | works, emulator in CI | no rename that refuses a taken name in `android.system.Os` | done |
| linuxX64, linuxArm64 | works | | done |
| mingwX64 | works | | done |
| macosArm64, iosArm64, iosSimulatorArm64 | works; sync is weaker than documented (section 3.5) | | done, 1 bug |
| tvosArm64, tvosSimulatorArm64, 3 watchOS targets | built in 7a8abbff; their CI has not run yet (todo 176, Q6 step 1) | | done once CI is green |
| js, wasmJs on Node.js | works on Linux, macOS, Windows; locks need `node:ffi` | a folder rename that refuses a taken name | done, 1 small gap |
| js, wasmJs in a browser | `Unsupported(Browser)` | nothing through this blocking API (section 4) | leave as is |
| wasmWasi | works in pre-opened folders; locks and permission bits `Unsupported(Wasi)` | preview1 has neither call | done |

`fs-test`: the JVM on macOS works as soon as `fs` does, since macOS has the `mkfifo` command. On Windows `mkfifo` must
answer `WriteFailed(Unsupported)`, as mingw and Node do. It has to check `hostOs` first: a Git Bash `mkfifo.exe` on the
`PATH` would otherwise be run.

## 2. Which way for the JVM on macOS and Windows

The path design of 2026-12-14 said "No fs on the JVM off Linux". Todo 176 Q6 replaces it: "This replaces the path
design's 'No fs on the JVM off Linux'."

### macOS

| Guarantee | FFM, same calls as native macOS | java.nio |
|---|---|---|
| Typed cause of a failure | errno for each call | only denied, missing, exists; the rest is text, which kern may not read |
| Names as bytes | passed as they are | passed through java.nio's path |
| `Writer` and `deleteRecursively` hold folders open | yes, `openat` and the other `*at` calls | not through the calls `fs` uses today: macOS has no `/proc/self/fd` |
| `AppendState.Deleted` for a deleted log | yes, `fstat` link count | the entry in todo.md "answers Unknown for a deleted open file" |
| Pid of a lock's holder | yes, `F_GETLK` | no |
| Lock contends with native kern and other JVMs | yes, `fcntl(F_SETLK)` | yes |
| Rename that refuses a taken name | yes, `renameatx_np` | no |

**Pick FFM.** `/proc/self/fd` is what the Linux JVM code leans on (`FileReach.kt`, `ProcLevel.kt`), so that code cannot
be reused. macOS needs the descriptor way of `posixMain`: `Levels.posix.kt`, `FileOpens.posix.kt`, `Appending.posix.kt`,
`FileLocks.posix.kt`, `WalkFolders.posix.kt`.

### Windows

| Guarantee | FFM, Win32 as mingw does | java.nio |
|---|---|---|
| `fileKeyOrNull`, append rotation, lock identity | yes, `FileIdInfo` | no: `WindowsFileAttributes.fileKey()` returns null |
| Hard links kept by a write (`links`) | yes | no link count in any view |
| `changedAt` | yes, `FILE_BASIC_INFO.ChangeTime` | not offered |
| Rename over a file somebody holds open | yes, POSIX rename (`FileRenameInfoEx`) | no, plain `MoveFileExW` |
| Typed cause | `GetLastError`, kern's `WindowsError` table | three exception types cover 7 codes, the rest is text |
| DACL kept by a rename write | yes | possible through the ACL view, by hand |
| Junctions read as links | yes, reparse data | symlinks only (by reading) |

**Pick FFM.** `captureCallState("GetLastError")` reads the error inside the call, which is what `win32.def` is written
for. Two things differ from Linux:
- `Linker.defaultLookup()` finds only the C runtime on Windows. `kernel32` and `advapi32` need
  `SymbolLookup.libraryLookup`, a restricted method, so its helper must be `inline` as `libcHandle` is.
- `SetSecurityInfo` answers its error itself.

What FFM costs on both: the JVM must allow native access, as on Linux (`NativeAccessDenied` already says so). Speed is
no argument: a 200 byte write took 200 to 446 ns by FFM and 222 to 446 ns by `FileChannel` here, on a busy machine.

## 3. How to add it

### 3.1 Groundwork (`host`, `ffm`)

- `host/Errno.kt`: add macOS's numbers. **`Errno.valueHere()` answers Linux's number on every JVM today**
  (`Errno.jvmAndroid.kt`), so `ELOOP`, `ENAMETOOLONG`, `EAGAIN` and others would be typed wrongly on macOS.
  `FfmFiles.kt:204,499` read `.linux` directly and must use `valueHere()`.
- `host/LinuxFfm.kt`: `nativeUnavailable` also gates `exec`, `socket` and `fs-coroutines`. Give `fs` a check of its own
  and leave that one until those modules move. `NotLinux` then means a system such as FreeBSD; rename it last.
- `host/UserId.jvm.kt`: without `/proc` it answers the real uid. Native macOS uses the effective one; call `geteuid`.
- `ffm`: a macOS column for `OpenFlag`, `AT_FDCWD` (-2) and the `fcntl` commands; a `libraryHandle(library, name, ...)`
  for Windows; `CapturedErrno` beside a captured `GetLastError`. The numbers were read from xnu:
  `O_NONBLOCK 4, O_APPEND 8, O_NOFOLLOW 0x100, O_CREAT 0x200, O_TRUNC 0x400, O_EXCL 0x800, O_DIRECTORY 0x100000,
  O_CLOEXEC 0x1000000, O_EXEC 0x40000000`; `F_GETLK 7, F_SETLK 8, F_FULLFSYNC 51, F_DUPFD_CLOEXEC 67,
  F_GETPATH_NOFIRMLINK 102, F_WRLCK 3, F_UNLCK 2`; `AT_SYMLINK_NOFOLLOW 0x20, AT_REMOVEDIR 0x80, AT_EACCESS 0x10`.

### 3.2 One dispatch point in `fs`

One jar runs on every OS, so `jvmMain` picks the system at run time. Of 51 `expect`s, `jvmMain` has 31 actuals and
`jvmAndroidMain` 26. Move the 26 to plain functions that `androidMain`'s actuals and the JVM's Linux side call, and let
`jvmMain` hold one internal interface with a Linux, a macOS and a Windows side. No behaviour changes in this step.

### 3.3 Sharing: calls behind an interface, logic in `commonMain`

`fs-coroutines` already does this: `InotifyCalls` is common, with an FFM and a native implementation. Do the same twice:

- **`PosixCalls`**: about 30 calls with plain Kotlin types (`openat`, `fstatat`, `fstat`, `read`, `pread`, `write`,
  `ftruncate`, `fsync`, `fchmod`, `fchown`, `futimens`, `renameat`, `unlinkat`, `mkdirat`, `symlinkat`, `readlinkat`,
  `faccessat`, `fcntl`, folder reading), a failure as its errno. The logic of `posixMain` moves over it.
- **`Win32Calls`**: the 30 or so wrappers of `win32.def`, a handle as a `Long`, a failure as its code. The logic of
  `mingwMain` moves over it. `WindowsRules.kt` and `ReparseData.kt` are common already.

The JVM gets the FFM side first; native moves to the same logic in a commit of its own, so a fault shows alone. Copying
the logic into `jvmMain` instead is less work now, but keeps about 2,000 lines twice, against kern's rule that a rule
written once per backend becomes one common decision.

### 3.4 Layouts

- macOS `struct stat`, 144 bytes: dev 0 (int), mode 4 (short), nlink 6 (short), ino 8, uid 16, gid 20, mtime 48,
  ctime 64, size 96. `struct flock`, 24 bytes: start 0, len 8, pid 16, type 20, whence 22. Name in `dirent` at 21, its
  length at 18, as in `NodeMacFolders.kt`.
- **macOS x64 only**: `fstatat`, `fstat`, `fdopendir` and `readdir` need the suffix `$INODE64`. The plain names take the
  old layout and read as garbage. `NodeMacFolders.kt` does this for Node, but no job runs it on x64.
- Windows: `WIN32_FIND_DATAW` 592 bytes, name at 44; `BY_HANDLE_FILE_INFORMATION` 52, links at 40, index at 44;
  `FILE_STANDARD_INFO` 24, links at 16, delete pending at 20; `FILE_BASIC_INFO` 40, change time at 24; `FILE_ID_INFO`
  24, id at 8; rename info: root at 8, length at 16, name at 20. All of these are equal on x64 and arm64.

What still answers `Unsupported`: `UnsupportedCpu` off x64 and arm64, `NativeAccessDenied`, and `mkfifo` on Windows.

### 3.5 Small gaps found on the way

1. **Native Apple syncs with `fsync`, which does not flush the drive** (`FileOpens.posix.kt:318`,
   `Appending.posix.kt:119`, `Levels.posix.kt:169`, `RenameProbes.posix.kt:24`). Apple's manual says data can be lost or
   reordered on power loss. Rust, the JDK and libuv use `fcntl(F_FULLFSYNC)`; the JDK and libuv fall back to `fsync`
   where it is refused. `known-limits.md` promises "forces the temp file and then the folder". Rust settles it: use
   `F_FULLFSYNC`, with the fallback. It makes rename writes slower on a Mac; not measured.
2. **`createDirectoryAtomically` on the JVM on Linux** can replace an empty folder, documented as "java.nio has no rename
   that refuses one". The C library has: `renameat2` by `syscall`, 316 on x64 and 276 on arm64, with the fallback native
   has. macOS and Windows get it with their FFM side.
3. **The same on Node.js**: `renameat2`, `renameatx_np` or `MoveFileExW` through `node:ffi`, for folders and links.
4. **`LockBusy` on the JVM names no holder**, as "java.nio exposes no F_GETLK". `fcntl` through FFM does.

## 4. The browser

Leave it `Unsupported(Browser)`. The owner's decision W1 (2026-12-12) says: "Node (JS and wasmJs). Browser and WASI
answer `Unsupported`." The facts agree. The browser's private file system (OPFS) has blocking reads and writes only in a
dedicated worker, and even there opening a file or folder, listing and removing return a Promise. `fs` answers at once,
so it cannot wait for one. The standard has no rename, links, permissions or settable times, so a write by rename, a lock
file and a stamp would lose their meaning. A blocking bridge needs a second worker, shared memory and special server
headers. If wanted, OPFS fits a small `suspend` API of its own (question 1).

## 5. CI and tests

- **`ci-macos.yml` `jvm` and `ci-windows.yml` `jvm`**: drop the `-x` lines and `--tests '*.LinuxOnlyJvmTest'` for `fs` and
  `fs-test`, then for `fs-coroutines`, `logger-file` and `permissions`. Delete the five `LinuxOnlyJvmTest`s.
- **New jobs**: JVM on `macos-26-intel`, JVM on `windows-11-arm`, and the libc matrix's `musl` row on `ubuntu-24.04-arm`.
  The labels are on GitHub's list for public repositories. For Windows arm64 Temurin has no build of 22, 25, 26 or 27;
  Azul Zulu has 25, not 22. So that job runs `jvmTest` on 25 and not `jvmTestOnTarget`, and `setup-build` needs the
  other distribution there.
- **Tests that come for free**: `commonTest`, 127 files and 28,505 lines, already runs on native macOS and Windows.
- **Tests to share**: `mingwTest` (18 files) into a set shared by `mingwTest` and `jvmTest`, skipped off Windows;
  `posixTest` (7 files) likewise. `fifoTest` in `fs-test` shows the shape. Files that call Win32 directly stay.
- **`jvmTest`** (42 files) is partly Linux only: `/proc`, attributes, access lists, leases, bind mounts, old glibc. Give
  those one name suffix and filter it by host in the build file, as `fs-test` does for `MkfifoTest`.
- Nothing off Linux can be proved on the owner's machine; expect several CI rounds, most for Windows.

## 6. Size and order

Line counts are estimates.

| Step, each a commit or a few | Lines | Size |
|---|---|---|
| 1. `F_FULLFSYNC` on Apple, with the docs | 40 | small |
| 2. JVM on Linux: `renameat2`, lock holder | 120 | small |
| 3. `host` and `ffm`: macOS numbers, effective uid, library lookup | 200 | small |
| 4. Dispatch point in `jvmMain`, no behaviour change | 300, mostly moved | medium |
| 5. `PosixCalls` and its logic in `commonMain`, FFM side for macOS, `fs-test`, CI job on | 1,500, mostly moved | large |
| 6. Native Linux and Apple onto the same logic | 600 changed | medium |
| 7. `Win32Calls` and its logic, FFM side for Windows, `mkfifo`, CI job on | 1,700, mostly moved | large |
| 8. mingw onto the same logic | 500 changed | medium |
| 9. Jobs for macOS x64, Windows arm64, musl arm64 | 120 | small |
| 10. Node: rename that refuses a taken folder | 80 | small |
| 11. `NotLinux` renamed once `exec` and `socket` moved; docs (`known-limits.md`, `types.md`, READMEs) | 60 | small |

`fs-coroutines`, `logger-file` and `permissions` lose the `NotLinux` answer they inherit after 5 and 7. Whether the
watcher of `fs-coroutines` needs its own macOS and Windows side on the JVM is that module's check.

## 7. Grounding

| Finding | Grounding |
|---|---|
| FFM supports macOS and Windows on x64 and arm64 | 1 source (JDK source, `CABI.java`), not runnable here |
| `GetLastError` can be captured; the default lookup is the C runtime | 2 sources (JDK source, Java 25 API docs) for the first, 1 (JDK source) for the second; not runnable here |
| java.nio on Windows: null file key, `MoveFileEx`, three exception types | 1 source (JDK source), not runnable here |
| macOS flags and layouts | 2 sources (xnu headers, `NodeMacFolders.kt`, green in CI on arm64); offsets compiled here, the calls not run |
| `$INODE64` on macOS x64 | 1 source (kern's own comment in `NodeMacFolders.kt`), run nowhere |
| Windows layouts, x64 and arm64 | compiled here with static asserts against the mingw-w64 headers; the calls not run |
| `fsync` on Apple | 4 sources (Apple's manual, Rust, JDK, libuv); not runnable here |
| `renameat2` refuses an empty folder where java.nio replaces it | run here through FFM on JDK 27, x64 |
| `F_GETLK` names a JVM holder's pid | run here, two JVMs |
| Descriptor-only open, append and nanosecond time from the JVM | run here on Linux |
| Runner labels | 1 source (GitHub docs) |
| JDK builds for Windows arm64 | release lists of Temurin and Azul |
| OPFS | 2 sources (WHATWG standard, MDN) |

The probes are in `<scratch>/probe`: `P.java`, `win.c`, `mac.c`. Wine was not
used, by kern's rule that it proves nothing.

## 8. Questions for the owner

1. Should kern get a separate `suspend` API for files in the browser (OPFS), limited to reading, writing, listing and
   deleting? Recommended: not now. `fs` itself stays `Unsupported(Browser)` either way.
