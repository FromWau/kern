# fs on WASI with real files: research for item 121 (draft, 2026-12-13)

Not a decided design. Prepared for the owner from todo 121 ("WASI answers Unsupported(Wasi). A port through preview1
path_open against preopens needs a runner that passes folders") and decision W1 of
[2026-12-12-fs-web-design.md](2026-12-12-fs-web-design.md). Nothing here is implemented.

## Recommended direction

Port fs to WASI preview1 the way it was ported to Node: **by path**, each path turned into (preopen fd, relative path)
and handed to the preview1 `path_*` calls, reusing the path-based shape Node, Windows and the JVM already use
(`PathLevel`, `holdFolderByPath`, a `pinFolder` that holds nothing, `NoReplaceRename` by link and unlink). Test it
on **Node's WASI with a rewritten driver that passes a preopen**, as kotlinx-io's own build does; this was run here
and works. Keep `Unsupported(Wasi)` for what preview1 has no call for (locks, permissions, owners, FIFOs, xattrs).

## Precedents in kern

| precedent | where | what it settles |
|---|---|---|
| fs on Node by path | `fs/src/webMain` (about 1,570 lines): `Levels.web.kt` (`openPathLevel`, `holdFolderByPath`, `pinFolder` holding nothing), `WalkFolders.web.kt` (`WalkHold.ByPath`), `StagedFolders.web.kt` (no-replace rename as `link` then `unlink`, `Unavailable` for folders and links) | the shape: nothing in commonMain changes; `typeBeforeOpen = true` |
| the WASI gate | `fs/src/wasmWasiMain/.../Unsupported.wasmWasi.kt`: `unsupportedHere(path)` answers `Unsupported(path, NativeUnavailable.Wasi)` for every call; 45 actuals, each `noFiles()` | the list of actuals a port fills; what stays `Unsupported` keeps this `why` |
| errno on WASI | `host/src/wasmWasiMain/.../Errno.wasmWasi.kt`: `Errno.valueHere() = wasi`, the preview1 numbers | errno typed by `Errno.hereOrNull`, no message reading. `ENOTCAPABLE` (76) is not in `Errno` yet |
| raw WASI imports | `process/.../Exit.wasmWasi.kt` (`@WasmImport("wasi_snapshot_preview1", "proc_exit")`), `env/.../Arguments.wasmWasi.kt` and `SystemVariables.wasmWasi.kt` (`withScopedMemoryAllocator`, size call then read call) | how fs calls preview1: the same imports and memory pattern |
| no working directory | `env/.../WorkingDirectory.wasmWasi.kt`: `Err(WorkingDirectoryError.Unsupported)`, "only the folders the host pre-opens" | today's answer for relative paths, see D2 |
| no pid | `currentProcessIdOrNull()` null on WASI (R4 of the web spec); `effectiveUserId` null (`host/.../UserId.wasmWasi.kt`) | stale-lock and owner logic already handle null |
| platforms with no permission bits | Windows: `permissions()` null (`assertPermissions` in `TestFiles.kt` skips there) | `permissions()` null on WASI, tests skip as on Windows |
| locks need a real lock call | Node without `node:ffi` answers `Unsupported(NodeWithoutFfi)` (`FileLocks.web.kt`) | locks stay `Unsupported(Wasi)` |
| POSIX is the standard (owner memory) | an open behaviour follows POSIX, C and Rust std | path lookup follows wasi-libc, which C and Rust use on wasip1 |

## Findings (each with two sources; "run" means checked on this machine)

1. **Kotlin/Wasm supports only WASI preview1.** kotlinlang.org/docs/wasm-wasi.html: "Kotlin/Wasm supports WASI 0.1,
   also known as Preview 1. Support for WASI 0.2 is planned". kotlinx-io 0.9.2's `wasmWasi/src/wasi/functions.kt`
   imports only `wasi_snapshot_preview1`. Preview1 itself is legacy: WebAssembly/WASI `main` keeps only 0.2 and 0.3
   specifications; `legacy/preview1/docs.md` is read from tag `v0.2.0`.

2. **Preopens are found by asking fd 3, 4, ... until `EBADF`.** kotlinx-io `PreOpens.preopens` loops
   `fd_prestat_get(fd)` from 3 and stops at `Errno.badf`, then reads the name with `fd_prestat_dir_name`.
   wasi-libc `preopens.c` does the same at start-up. Run: Node 26.15 WASI with preopen `/tmp` answered
   `preopen fd=3 type=0 name=/tmp`, then `fd=4 -> errno 8` (EBADF).

3. **Which preopen owns a path.** wasi-libc `__wasilibc_find_abspath`: the **longest** preopen prefix matching whole
   components, later preopens winning ties; a path under none is `ENOENT`. Rust std on wasip1 uses wasi-libc
   (`library/std/src/sys/fs/mod.rs` groups `target_os = "wasi"` with unix). kotlinx-io instead takes the **first**
   preopen (fd order) that is an ancestor, and throws `IOException("Path does not belong to any preopened
   directory")` for none. They differ for nested preopens (`/a` and `/a/b`): kern should follow wasi-libc (POSIX
   precedent), and a path under no preopen answers `NotFound`, as C's `ENOENT`.

4. **Relative paths.** wasi-libc keeps an emulated working directory, `__wasilibc_cwd = "/"` (`getcwd.c`), changed only
   by `chdir` inside the program, and resolves relative paths against it. kotlinx-io resolves them against the first
   preopen. kern's `workingDirectory()` answers `Unsupported` on WASI. See D2.

5. **What preview1 has, run on Node 26.15** (probe `WasiProbeTest.kt`, log `probe-run.log`, both in the scratchpad):
   `path_open` with `creat|excl` (second open `EEXIST`, 20), `fd_filestat_get` (dev, ino, filetype, nlink, size,
   atim/mtim/ctim in ns), `fd_sync` of a file and of a folder, `fd_filestat_set_times` exact to the nanosecond
   (`1796000000000000000` read back), `path_symlink` with a relative target, `path_filestat_get` without
   `symlink_follow` (type 7, symlink), `path_open` of a folder and then of names inside it (an `openat`), a
   `path_create_directory` inside that folder fd, `fd_readdir`, `path_link` (nlink 2; onto a taken name `EEXIST`),
   `path_rename` over an existing file (replaces), `path_unlink_file` of a folder `EISDIR` (31), `path_remove_directory`
   of a non-empty folder `ENOTEMPTY` (55). Same calls in the spec (`legacy/preview1/docs.md`) and in wasmtime's
   `crates/wasi/src/p1.rs`.

6. **What preview1 lacks against POSIX.** From `legacy/preview1/docs.md`: `filestat` has no mode, uid or gid; there is
   no chmod, chown, umask, lock (`fcntl`/`flock`), mkfifo, getpid, xattr call, rename that refuses a taken name, or
   `realpath`. `path_open` takes no mode: uvwasi opens with `0666` (`uvwasi.c`, `uv_fs_open(..., flags, 0666, ...)`),
   and run here a new file came out `-rw-r--r--` under umask 022. wasmtime answers `fd_allocate`,
   `fd_fdstat_set_rights` and `proc_raise` with `ENOTSUP` (`p1.rs`).

7. **Symlinks differ by runtime.**
   - Node (uvwasi): `path_open` **without** `symlink_follow` still opened a symlink's target (run: `open rel nofollow
     -> (0, 4)`); uvwasi resolves the flag in user space and then calls `uv_fs_open` with no `O_NOFOLLOW`
     (`uvwasi.c`, `path_resolver.c`). A symlink to an absolute target is refused `EPERM` (63) and one climbing out of
     the preopen `ENOTCAPABLE` (76) (run). Node's docs: "`node:wasi` does not currently provide the comprehensive
     file system security properties provided by some WASI runtimes ... do not rely on it to run untrusted code".
     `fd_readdir` is `ENOSYS` on Windows and Android (`uvwasi.c`; kotlinx-io's build skips its listing test there).
   - wasmtime: built on cap-std; `link_at` refuses `symlink_follow` (`Invalid`), every write checks the preopen's
     permissions (`crates/wasi/src/filesystem.rs`). Not run here: wasmtime is not installed.
   So a port must not rely on `symlink_follow` being honoured: it checks types first (`typeBeforeOpen = true`, as on
   Node) and treats a link as Node does.

8. **Leaving the preopen.** uvwasi refuses `../` and absolute paths with `ENOTCAPABLE` (run: `open ../ escape -> 76`,
   `open /etc abs path -> 76`); wasmtime refuses through cap-std. `ENOTCAPABLE` needs an `Errno` entry (wasi 76,
   no Linux number) typed as `Denied`.

9. **Runners and how they pass folders.**
   - Node: `new WASI({ version: 'preview1', preopens: { '/guest': '/host/dir' } })` (nodejs.org/api/wasi.html,
     Stability 1, Experimental). Kotlin 2.4.21 emits the driver `kern-fs-test.mjs` with
     `new WASI({ version: 'preview1', args: argv, env, })`, no preopens (read here in `fs/build/compileSync/...`).
   - kotlinx-io rewrites that driver in `doFirst` of `wasmWasiNodeTest` from a template with
     `preopens: { '/tmp': ..., '/var/log': ... }` ("TODO: remove once KT-65179 solved", `core/build.gradle.kts`).
     Run here with a one-line replace of `env, });`: it works. As a `doFirst` in a build script it breaks the
     configuration cache ("cannot serialize Gradle script object references"); it ran with
     `--no-configuration-cache`, so the real one belongs in a `build-logic` task or plugin.
   - wasmtime: `--dir HOST_DIR[::GUEST_DIR]` (wasmtime `src/common.rs`; the CLI docs page only shows `--dir .`).
     Kotlin 2.4.21 has a wasmtime subtarget (`wasmWasi { wasmtime() }`, used by Kotlin's own
     `kotlin-wasm-wasi-template`) whose plugin **downloads wasmtime 46.0.1 from GitHub releases into the Gradle home**
     (`WasmtimePlugin.kt`: `download.convention(true)`, `version.convention("46.0.1")`), so no sudo and no Arch
     package is needed. Its test runner (`KotlinWasmtime.kt`) passes only `-W function-references,gc,exceptions
     --invoke startUnitTests <file>` and no `--dir`, so a preopen needs a wrapper executable or a test task of kern's
     own.
   - wasmer: `--dir` and `--mapdir` were removed in wasmer 7.x; `--volume [HOST_DIR:]GUEST_DIR` now (docs.wasmer.io).
     Only one source read; not run.

## What each fs call would do on WASI

Each path is first split into (preopen fd, relative path) by the longest preopen; a path under none answers
`NotFound`. Failures are typed from the preview1 errno through `Errno.hereOrNull`.

| fs actual (Unsupported.wasmWasi.kt) | on WASI preview1 |
|---|---|
| `unsupportedHere` | null when at least one preopen exists, else `Unsupported(Wasi)` as today |
| `fileCalls.list/delete/move` | `fd_readdir` on an opened folder; `path_unlink_file`, then `path_remove_directory` on `EISDIR`; `path_rename` |
| `openFileSource`, `openFileSink`, `openAppendFile`, `createHeldFile`, `checkWritable` | `path_open` with `creat`, `excl`, `trunc`, `fdflags.append`; `fd_read`/`fd_write`/`fd_seek`; no mode: `permissions` asked are not applied (see Unsupported below) |
| `fileInfoAt`, `ownFileInfoAt`, `ownFileTypeAt`, `probePath` | `path_filestat_get` with or without `symlink_follow`: type, size, ns times, dev, ino, nlink; permissions, owner null |
| `setLastModified`, `setModifiedTime` | `path_filestat_set_times` / `fd_filestat_set_times` with `mtim` only: exact ns |
| `fileKeyOrNull`, `isSameFile` | (dev, ino) from `path_filestat_get` |
| `fileIdentity` | nlink from filestat; `ownedByCurrentUser` unknown, so `identityFromInfo` answers null as on Windows: `Auto` writes in place, as the JVM without a unix view does |
| `createFolder`, `restrictToOwner` | `path_create_directory`; `restrictToOwner` does nothing (no modes) |
| `holdFolder`, `pinFolder`, `openLevel`, `openWalkFolder` | the by-path variants, as Node (folder fds exist, but `symlink_follow` is not reliable on Node, see finding 7) |
| `renameOver`, `renameNoReplace` | `path_rename`; no-replace as Node: `path_link` then `path_unlink_file`, `Unavailable` for folders and links |
| `createLink`, `isSymlink`, `readLinkText`, `deleteLink`, `moveLink` | `path_symlink`, filestat type 7, `path_readlink`, `path_unlink_file`, `path_rename`; an absolute target is refused by Node (`EPERM`) |
| `realPath` | resolved in kern by `path_readlink` per component, as kotlinx-io's `resolvePathImpl` does (40 links at most) |
| `syncDirectory` | `fd_sync` on the opened folder (works on Node, run) |
| `sleepMillis` | `poll_oneoff` with a clock subscription |
| `isProcessRunning`, `currentProcessIdOrNull` | none: false and null, as today |
| `printToStandardError` | `fd_write` to fd 2 |
| `copyAttributes`, `copyGroup` | true copying nothing / false, as on Windows (no xattrs, no groups) |
| `isUnencodablePath`, `systemName` | paths are UTF-8 strings in preview1 |

**Stays `Unsupported(Wasi)`:** `tryOsLock` (no lock call: `withLock`, `tryLock`, `singleInstance`,
`createDirectoryAtomically`, `withRunTemp`, `staleTempRuns`), `setFilePermissions` and `permissionBits` (no modes),
`mkfifo` in fs-test. Writes asking for `ownerOnly` or explicit permissions: today Windows has the same gap; see the
Windows answer in commonMain and follow it.

## How it is tested

- A `build-logic` task (configuration-cache safe) that rewrites Kotlin's WASI test driver with
  `preopens: { '/tmp': <build dir>/wasi-root }`, as kotlinx-io does, so `wasmWasiNodeTest` runs fs's common tests on
  WASI (1,381 common test functions today; the permission, lock and owner ones skip as on Windows or the JVM without
  a unix view).
- `fs/build.gradle.kts` drops `WasiGateTest`'s filter for WASI; `WasiGateTest` keeps one test that a path under no
  preopen is `NotFound` and that no preopen at all is `Unsupported(Wasi)`.
- `newTempDir()`/`scratchDir()` on WASI must land under the preopen (`/tmp`).
- Optional, later: `wasmWasi { wasmtime() }` for a second, cap-std runtime, once a `--dir` route exists (D1).

## Size

About the Node port: `fs/src/webMain` is about 1,570 lines; a preview1 call layer needs its own memory marshalling
(`withScopedMemoryAllocator`, as env does), so expect 1,500 to 2,000 lines in `wasmWasiMain`, a 50 to 100 line
build-logic task, one `Errno` entry (`ENOTCAPABLE`), fs-test's WASI actuals, and doc updates (`known-limits.md`,
the targets table). Comparable to item 118's Node work, minus `node:ffi`.

## Decisions for the owner (3)

### D1. Port now on preview1, or wait for WASI 0.2

Before: every fs call on WASI answers `Unsupported(Wasi)`.

The call: `Path("/tmp/a.txt").writeText("hi")` in a Kotlin/Wasm WASI program run with `/tmp` preopened.

- **A (recommended): port now on preview1.** `Ok(Written(...))`, the file exists on the host. Precedent: Kotlin/Wasm
  only speaks preview1 today (finding 1), and kotlinx-io already ships preview1 files. Cost: about 2,000 lines on a
  legacy API that Kotlin plans to move past.
- **B: wait for Kotlin's WASI 0.2 support.** `Err(Unsupported(path, Wasi))` until then; no work spent on a legacy API.

### D2. What a relative path means on WASI

Before: `workingDirectory()` is `Err(Unsupported)` on WASI, and fs answers `Unsupported` for every path.

The call: `Path("notes/a.txt").readText()` with preopens `/tmp` and `/work`, a file at `/work/notes/a.txt`.

- **A (recommended): as wasi-libc, so as C and Rust on wasip1.** The path resolves against `/`, so it is
  `/notes/a.txt`, under no preopen: `Err(NotFound)`. A program that wants `/work` passes an absolute path.
  `workingDirectory()` then answers `Ok(Path("/"))` instead of `Unsupported`, which changes env's current answer.
  Precedent: POSIX is the standard (C and Rust's std via wasi-libc, finding 4).
- **B: as kotlinx-io.** Resolves against the first preopen: `/tmp/notes/a.txt`, `Err(NotFound)` here, found only when
  `/tmp` is listed first. Matches what `SystemFileSystem` does with the same path; depends on preopen order.
- **C: refuse relative paths.** `Err(Unsupported(path, Wasi))` for any relative path, consistent with today's
  `workingDirectory()`.

### D3. Which WASI runtime the tests run on

Before: WASI tests run on Node's WASI with no preopen.

The call: `./gradlew :fs:wasmWasiNodeTest` (or a wasmtime task).

- **A (recommended): Node's WASI with a rewritten driver.** Runs here today with no install (run, finding 9),
  kotlinx-io's precedent. Tests a runtime that ignores no-follow and refuses absolute symlink targets (finding 7),
  and lists no folder on Windows, so link tests skip or answer as Node's WASI does.
- **B: wasmtime through Kotlin's `wasmtime()` subtarget.** Gradle downloads wasmtime 46.0.1 itself; cap-std honours
  no-follow and sandboxes. Needs kern's own test task or a wrapper to add `--dir`, since Kotlin's runner passes none;
  not run here.
- **C: both.** Node locally and in CI, wasmtime in CI; twice the WASI test time and two sets of runtime skips.

## Not verified here

- Anything on wasmtime or wasmer: neither is installed; the wasmtime facts come from its source at `b3e41b6`
  (2026-12-12) and the Kotlin plugin's source, wasmer's from its docs page only.
- Whether `wasmWasiWasmtimeTest`'s download works behind this machine's network, and whether wasmtime 46.0.1 runs
  kern's test binary (proposal flags `function-references,gc,exceptions`).
- KT-65179's current state: YouTrack did not render; only kotlinx-io's TODO comment names it.
- Node on Windows or macOS hosts.

## Rulings made during implementation (2026-12-13, owner away; for the owner's review)

Made by the controller of the subagent-driven run, each with what it costs if wrong.

| # | Ruling | Cost if wrong |
|---|---|---|
| R1 | `mayExecute()` on WASI answers false: WASI runs no program. | One Boolean. |
| R2 | `Errno.linux` became `Int?` for the WASI-only `ENOTCAPABLE`; `EXDEV` and `EMLINK` added. | Callers of `.linux` handle null. |
| R3 | fs-test's hard links go through a common `@InternalKernApi createHardLink` in fs with an actual on every target (no public declaration in a platform-only source set); fs-test's per-platform copies are gone. | fs-test depends on an fs internal-API call everywhere. |
| R4 | `realPath` on WASI resolves links itself (component by component, a 40-link cap, absolute from `/`); a name with no preopen above it is NotFound, as wasi-libc answers. | A relative missing name is NotFound on WASI only. |
| R5 | File times on WASI are kept to the second: Node's uvwasi has no nanosecond precision. | None: the runtime's limit. |
| R6 | `fileIdentity` on WASI answers as mingw's does (link count, owned, no attributes), not null. | An owner or attribute check WASI cannot make is assumed fine, as on Windows. |
| R7 | kotlinx-io's WASI file system crashes once a descriptor above 3 is open: every common use and the test helpers go through kern's own calls on WASI. | None known. |
| R8 | chmod, owners, locks and FIFOs answer `Unsupported` (chmod and mkfifo as `WriteFailed` with cause `Unsupported`, as Node without mkfifo); tests skip them per test with the reason. | None: preview1 has no such calls. |
| R9 | Behaviour probes that decide test skips are pinned per target, so a regression on the JVM, Linux or Node fails instead of skipping. | None. |
| R10 | The finish ran as deslop, review, fix waves, ending at wave 2 with no findings. | None. |

Pending the owner: whether the runtime-limit test predicates get one public home in fs-test; the fs-coroutines
`ConfigRecipeJvmTest` that failed once.

## wasmtime (item 124, 2026-12-13)

Every module's WASI tests also run on wasmtime 46.0.1 as `wasmWasiWasmtimeTest`, locally in `check` and in CI's web
job. Run here unless marked otherwise.

- Kotlin's `wasmtime()` subtarget downloads wasmtime through Gradle (the ivy repository is in settings). Its runner
  (`KotlinWasmtime.kt`) passes only `-W function-references,gc,exceptions --invoke startUnitTests <module>` and the
  test filters; `wasmtimeRunArgs` reaches the run task, not the test task. kern's `wasmtimeArgs` puts `--dir` and
  `-S inherit-env` before the module by wrapping Kotlin's test framework. `TMPDIR` is set in the task's environment,
  not with `--env`: wasmtime lists inherited variables first and kern takes a name's first value, so a host `TMPDIR`
  would win.
- With `--invoke`, wasmtime 46.0.1 hands the program the module's file name and then the words after the module,
  though `wasmtime run --help` says they go to the function. Kotlin's test runner skips the first two words, Node's
  path and the script's under Node, so it skipped `--include` and `--dryRun` and ran every test; kern repeats the
  module's path after the module, so `--tests` narrows a wasmtime run, a dry run runs no test, and `arguments()`
  answers the module's path and then the filters, as it answers the script's path under Node.
- wasmtime refuses a symlink to an absolute target as cap-std does (`cap-primitives/src/fs/symlink.rs`,
  `escape_attempt`), so the link tests that need one still skip there; it makes a `..` target that Node refuses.
- wasmtime keeps file times whole: the second-only times are Node's alone.
- wasmtime's preview1 `fd_sync` takes only a file's descriptor (`crates/wasi/src/p1.rs`, `get_file_fd`): a folder's
  answers `EBADF`, so `syncDirectory` treats that as a folder it cannot sync, as on Windows.
- The tests learn the runtime from `KERN_WASI_RUNTIME`, which the build sets per test task, so a probe pinned per
  runtime fails instead of skipping when a runtime changes.
