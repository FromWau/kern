# todo

Rule (2026-12-21): kern gives the same behaviour on every target. Only where that is impossible, or would surprise a
user of that platform, does kern do what a user of that platform expects; the difference is recorded here, never
hidden by a skip.

Gaps CI showed where a commonMain call does not answer the same on every target. Each stays failing in CI until it
is closed; none is skipped.

## Handoff: `logger` (work in progress, 2026-12-23)

For an agent that starts here with nothing but this repository.
The folder `handoff/` holds what else helps: the ledger (`ledger.md` in this file means `handoff/ledger.md`), the QA and
review reports, and the probes. See its README.

### Where things stand

- All work is on `dev`. Its top is a WIP state: **not reviewed, no full gate**. The last state that passed the full gate,
  a review and Linux and Windows CI is `301bd790`. `master` is older and has neither this work nor the hang below.
- `logger` had its second blind QA round: 8 of 10 from all four testers, the goal is 8.5. The rest of this section is
  what came out of it.
- Goals of `logger`, in this order: never crash or hang the app, do not drop lines, recover a failed line on the next try.

| Part | State |
|---|---|
| Hang on a full heap (JVM, Android) | fixed, 0 hangs in 637 repeat runs; full gate and review missing |
| Same weakness in other places | the worst are fixed, six are left, found by reading only (list below) |
| Order of lines under `Wait` on a full heap | much better: 29 of 200 runs wrong before the last commit, 6 of 200 after |
| Fields on every line, two forms | decided, **no code yet** |
| Decisions from the QA round | none asked yet but the fields (list below) |
| Docs from the QA round | not started (list below) |
| macOS CI | 5 of 9 jobs green on `301bd790`, the other 4 never got a machine |

### Do this first, in this order

1. **Full gate** on `dev` (command below). The 14 commits from b4f10f91 to c9667a09 compile for JVM, Android, linuxX64,
   mingwX64, macosArm64, JS and Wasm, and `checkTestNames` passes. Only some JVM classes were run on them: `EntryQueue*`, `DropPolicy*`,
   `LateOffer*`, `QueueThreaded*` on c9667a09, `LoggerLoadingJvm`, `DropPolicyThreaded`, `DroppedFrameJvm` and the
   `FileSink` tests on earlier ones. Nothing ran on native, JS or Wasm.
2. **Review** `301bd790..HEAD` by someone who did not write it, then fix, until a round finds nothing big. fe757b06 and
   the commits before it are reviewed.
3. Push `dev`, look at CI. `fs` for macOS does not compile on Linux (the `openat` cinterop is skipped although the build
   says SUCCESSFUL), so macOS CI is its only proof.
4. Build the fields, then the decisions, then the docs.

```fish
timeout 3000 ./gradlew -Dorg.gradle.jvmargs=-Xmx3g --max-workers=6 --console=plain --continue \
    -Pkern.mingwTarget=true -Pkern.appleTargets=true \
    :logger:jvmTest :logger:jvmTestOnTarget :logger:linuxX64Test :logger:jsTest :logger:wasmJsTest \
    :logger-file:jvmTest :logger-file:jvmTestOnTarget :logger-file:linuxX64Test :logger-slf4j:jvmTest \
    :logger-sentry:jvmTest :logger-sentry:jsNodeTest :logger-test:jvmTest :logger-test:jsNodeTest \
    :terminal:jvmTest :terminal:linuxX64Test :terminal:jsNodeTest :terminal:wasmJsNodeTest \
    :fs:jvmTest :fs:jvmTestOnTarget :fs:linuxX64Test :fs:jsNodeTest :fs:wasmJsNodeTest :fs:wasmWasiWasmtimeTest \
    :fs-coroutines:jvmTest :fs-coroutines:linuxX64Test \
    :logger:compileTestKotlinMingwX64 :logger-file:compileTestKotlinMingwX64 :fs:compileTestKotlinMingwX64 \
    :terminal:compileTestKotlinMingwX64 :logger:compileTestKotlinMacosArm64 \
    :logger-file:compileTestKotlinMacosArm64 :terminal:compileTestKotlinMacosArm64 :fs:compileKotlinIosArm64 \
    :logger:compileAndroidMain :logger-file:compileAndroidMain :fs:compileAndroidMain \
    :logger-benchmark:compileKotlinJvm checkTestNames
```

Without `musl-gcc` add `-x :exec:buildSpawnHelper`. On `301bd790` this gave 16,996 tests, 0 failed, 5 skipped.

### The hang, in short

On a full heap HotSpot can drop a compiled frame without running its `finally` or `catch` ("failed reallocation of
scalar replaced objects"). It releases monitors, but not a lock of our own, which then stays taken for ever. So
`QueueLock` and the locks of `FileSink` are monitors on JVM and Android. `DroppedFrameJvmTest` and
`FileSinkDroppedFrameJvmTest` show it, mainly on JDK 25. The repeat runs logged from several threads with
`DropPolicy.Wait(20.milliseconds)`, a capacity of 200 and `-Xmx128m`; before the fix 2 of 100 hung.

- **Price on the JVM**, ns a call before and after: 1 thread 181 and 398, 4 threads 1,148 and 1,566, 16 threads 8,391 and
  6,299, 64 threads 47,364 and 25,201, a filtered call 1.1 both. A short spin before the monitor did not help. The
  monitor stays: not hanging comes before speed. The commits after df36cb85 are not measured.
- **Still open, by reading, none reproduced.** A skipped `finally` could leave these stuck:
  - `Waiter.serve`: `run` stays set, so `awaitFlushed` or `awaitClosed` could wait past its limit. Look at this first.
    Idea: replace a run whose park time is long past.
  - the worker (`launchOn`, `Piece.run`) counts as running for good. Idea: a completion handler on its job.
  - the marks of `fields { }` (that block is skipped for good), `isSignalling` (a flush hears of drops late),
    `Published.asked` (collectors see no more changes), `mend` (a repair is left undone).
- **Order under `Wait`:** 6 of 200 runs still had a line out of order. Guess, not proven: new calls pass the line on
  purpose while the worker is stuck. So the subject of c9667a09 ("never passes") says too much.
- **Counts:** 39 of 200 runs counted 1 or 2 lines too many as lost, never too few; see the entry at the end of this file.
- `logger/docs/failures.md` says an `OutOfMemoryError` can reach the app out of a log call. The 637 runs never showed
  it: check the sentence.

### Fields on every line (decided by the owner, to build test-first)

Today: `TaggedLogger.fields(fields: () -> Map<String, Any?>)`, run for every line, one thread at a time, up to 100 ms of
waiting, then the line goes out without them. Agreed:

```kotlin
val worker = Log.tag("Worker").fields("job" to id, "worker" to 1)   // stored once, nothing runs per line, no waiting

val checkout = Log.tag("Checkout").fields {                         // run for every line
    "user" to session.user
    if (session.isTest) "test" to true
    putAll(mdcValues())
}
```

- The block's receiver is a scope of kern's own with a member `infix fun String.to(value: Any?)` and `putAll(map)`. A plain
  `MutableMap` receiver loses `"a" to b` with only a warning (tried). `mapOf("a" to 1)` does not compile inside the
  block; the docs should say what to write instead.
- The block that returns a map goes. All other rules of the block stay: 100 ms, a throw is logged once per class, the
  line is always logged. Calls add up, the later call wins, fields given with the entry win over all.
- To decide while building: whether a run that throws halfway adds none of its fields. Pin it in a test.
- To change with it: `BoundFields*Test` and the other tests that use `.fields`, `logger-benchmark`, `CallFields.kt` in
  `logger-slf4j`, `logger/docs/fields.md`, `coming-from-logback.md`, the README.

### How the owner works

- Decisions go to the owner one at a time, with a before and after example and lettered options, the recommended one
  first; check every claim before asking.
- **Decided for `logger`, do not ask again** (name it when new evidence speaks against one): the first use of `Log` stays
  as it is (about 74 ms on the JVM, no switch); no hidden context; tags per sink; `Wait` has a longest wait; dropping
  the least severe line is the default; on JS `close` writes the queue itself; an interrupted `close` still waits;
  messages are indented and control characters escaped; one entry function per sink; `SuspendingSink` on every target;
  `LogFormat` is open; `Rolling` goes by size; `logger-slf4j` and `takes(level)`; `logError` takes fields and a level;
  no `RecentSink`.
- The same behaviour on every target. A gap CI shows is fixed or stays red, never skipped or hidden in a test. Widening
  a time margin is not a fix.
- A bug gets a test that fails first. `dev` may be pushed freely (a push cancels the CI run under way), `master` only
  with the owner's yes. Commits: one short subject line, no body, no trailers.
- A test that starts a child program must never let that child start another: one did, and made 513 processes.

### To decide, one at a time

- **Node.js, a pipe nobody reads:** `terminal` writes with `writeSync` and retries a full pipe for ever, so the whole
  event loop stands still and `close(timeout)` cannot end the program. Plain `console.log` goes on, and
  `process.exit()` ends it (tried on Node 22.24). Idea: the console sinks leave the line in the queue and try again
  later, `terminal` itself keeps waiting. Not reproduced through kern yet.
- `fields { }` runs on one thread at a time; the fixed form may settle most of it.
- A failure that will never pass under `Retry` (`SinkError.Rejected(reason)`).
- Dropping what is queued when a sink is removed, for withdrawn consent.
- `flush()` on JS starting a `SuspendingSink`'s send before it returns.
- The thread's name on SLF4J lines.
- `FileSink(path)` loses 58 % (native) to 87 % (JVM) of a burst of 100,000 lines from 8 threads by default: wait by
  default, or a README recipe with `DropPolicy.Wait(10.seconds)`.
- The app words the logger's own failures: `LoggerConfig(sinks, onReport = ...)` or `FileSink.open(path): Result`.
- Smaller wishes: growing backoff, `configure` refusing a wrapped `SuspendingSink`, `Wait` on an interrupted thread,
  short coloured lines, `log.child("walk")`, escaped bidi controls (U+202E).

### Docs to write (no decision needed)

- README: console sinks mention `DropPolicy.Wait` for batch tools; a library takes a `Logger`, since an unconfigured
  `Log` writes INFO to stdout; `Log.flush()` before other code writes to stderr; a service sets `Wait`.
- `shutdown.md`: `handleWriteSignals()`, and a recipe for command line tools (close the file sink first, then the
  console briefly).
- `logger-test` names `kotlinx-coroutines-test`; `logger-file` shows the import of `Rolling`, how far a file can grow
  past its size, and two `FileSink`s on one path.
- No thread name on SLF4J lines, what iOS has, a message block can throw on a full heap, `escapeControls()` doubles
  backslashes, nested markers, a `NonCancellable` send after its timeout counts as written, a removed `Retry` sink sends
  for up to 5 s, a masking example, `tags` by name. Perhaps "what can break for good" on a page of its own.

### After that

- **First, once the handoff is done** (owner, 2026-12-23): publish `dev` with `publishToMavenLocal`, then message the
  Claude session in `~/Projects/klap` that kern changed and klap should adopt it, with a list of what changed for klap.
- Opt-in warnings in `fs` for web (`WalkFolders.web.kt:27,30`) and unused `kill` results (`NodeLocksTest.kt:30,44`).
- A third blind QA round of `logger` (the second gave 8 of 10, the goal is 8.5), then `env` with `dirs`, then `fs`.
- Remove merged worktrees and branches.

## macOS

### WASI on Node answers Unsupported for a name APFS refuses

**No longer tested (2026-12-21, W4: A):** WASI runs on wasmtime only; the main-code mapping stays, pinned by
`WasiCallsTest`.

- **Seen:** CI macOS run 49716592926, WASI on Node.js: `LoneSurrogateNamesTest` (2 tests), `NonUtf8NameWasiTest`.
- **Gap:** `(dir / "caf\xE9.txt").writeText("x")` answers `Err(WriteFailed(cause = Unsupported, exception = ENOSYS,
  at = Temp(...)))` there; native macOS and wasmtime answer `Err(InvalidName(path, NotUtf8))`
  (`fs/src/commonMain/kotlin/com/fromwau/kern/fs/FileError.kt:800`, `EILSEQ` to `NotUtf8`).
- **Cause:** Node's WASI layer, uvwasi, has no case for `UV_EILSEQ` and turns it into `ENOSYS`
  (`nodejs/uvwasi` `src/uv_mapping.c`, the `default:` branch, checked at `20a4f65`).
- **Proposed:** under WASI, an `ENOSYS` from a call whose path holds a name not in UTF-8 becomes
  `InvalidName(NotUtf8)`; kern checks the name's bytes itself. Then `OnlyUtf8NamesTest` runs on WASI on Node too.
  Cost: kern infers `EILSEQ` from `ENOSYS` plus the bytes. Also worth reporting upstream to uvwasi.
- **Closed:** green in CI macOS run 50718176281 (OnlyUtf8NamesTest, NonUtf8NameWasiTest, LoneSurrogateNamesTest).
- **Decided (2026-12-21):** the proposal, option A. Done in `wasiFailure` (`fs/src/wasmWasiMain/kotlin/com/fromwau/kern/fs/WasiCalls.kt`),
  pinned by `WasiCallsTest`; the macOS CI run still has to show `OnlyUtf8NamesTest` passing on WASI on Node.

### The JVM on macOS never answered Deleted for a deleted working directory

- Fixed: from JDK 22 the JVM without `/proc` asks `getcwd` through FFM; before, Deleted once `user.dir` is no longer the
  working directory (89411480). Passed macOS CI in run 50714792844. A folder's link count on XNU is never 0, so the
  first idea (`unix:nlink` of `.`) could not work.

### JDK 17 on macOS hands kern NFD paths

- **Seen:** CI macOS run 49716592926, `jvmTestOnTarget` (JDK 17) only: `NioPathsJvmTest.a relative path comes back as
  written whatever stands at the root under its name`: `Paths.get("größe").toKernPath()` gave the NFD bytes.
- **Cause:** JDK 17's `MacOSXFileSystem.normalizeNativePath` turns every path beyond ASCII into NFD before kern sees
  it (`openjdk/jdk17u`); current JDK no longer does. kern reads it back by the file URI and reports the NFD bytes the
  JDK would hand to the system (`path/src/jvmAndroidMain/kotlin/com/fromwau/kern/path/NioPaths.kt:69`).
- **Open:** report the bytes the nio path names (NFD, today), or normalize back to NFC so it reads as written.

### The JVM on macOS answers Unknown for a deleted open file

- **Seen:** not a CI failure: `FileSinkTest.deletedState()` (logger-file) documents `AppendState.Unknown` on the JVM on
  macOS where other platforms answer `AppendState.Deleted`.
- **Gap:** `AppendFile.state()` and `Reopen.WhenMoved`'s `replaced` answer `Unknown` there, since the platform cannot
  tell deleted from moved (`fs/src/commonMain/kotlin/com/fromwau/kern/fs/Appending.kt:82`, `appendStateOf` at 200).
- **Open:** how the JVM on macOS could learn that an open file lost its last name (a link count of 0 through the open
  descriptor, as `fstat` gives natively).

### Node on macOS: a walk through a short link cannot reach a folder past PATH_MAX

- **Seen:** CI macOS 51096224197: 11 tests of `WalkPastPathMaxTest` on js and the same 11 on wasmJs, each reached with
  `NameTooLong` (`stat ENAMETOOLONG`); every other `fs` test on Node there is green, exclude in another case included. Native Apple had it too; fixed with `apple-path-max` (`247f81b0`), confirmed by
  CI macOS 51096224197 on macosArm64 and iosSimulatorArm64.
- **Cause:** XNU limits a link's target plus the rest of the path to 1,024 bytes together (`vfs_lookup.c`,
  `lookup_handle_symlink`); Linux limits each link alone. Node has no `openat`, so kern cannot hold a folder there.
- **Decided 2026-12-22 (M1, A):** `node:ffi`, only when a path is too long; without it `NameTooLong` stays. In work on
  `apple-path-max`; only CI can prove it. Last seen red: 20 tests, CI 51165956931.
- **Closed 2026-12-23:** green on a real Mac in CI macOS run 51210049271 (attempt 4), js and wasmJs, through `node:ffi`.

### Node on macOS: other calls than a walk still answer NameTooLong for a long way

- **By reading, not run:** `info()`, `list()`, `readSymlink()`, `mayExecute()`, probably `isSymlink()`, and direct reads
  of a file whose path with its links passes macOS's limit; native macOS takes them. Removing a tree deeper than the
  limit goes by path in Node, while native holds the folders. The walk is done with `node:ffi` (`apple-path-max`).

### A write by rename can give a watcher two answers

- **Seen:** `FileWatcherTest.a writeText by rename gives one answer with the new info and no repeat of the old`
  (fs-coroutines) on mingwX64 in CI Windows runs 49716592790 and 50695905678, on iosSimulatorArm64, and on macosArm64 in CI macOS run
  50695905580 (not in run 49716592926). Linux passes.
- **Gap:** after `writeText("a = 10")` the watcher answers the new info (size 6) and then a second, different info of
  the same size: on mingwX64 `modifiedAt` and `changedAt` both `23:51:08.922928500Z`. The test now prints the first
  answer too, so the next run shows which field differs.
- **Found (CI run 50714792757/50714792844):** the second answer equals the first field for field on mingwX64 and the
  iOS simulator: one write by rename is told as several events there. Decided F1 (owner): every told change emits;
  no folding inside kern, a caller debounces. The test checks no answer carries the old info.

## Linux

### Native Linux found no region zone on Red Hat-family hosts (closed)

- **Seen:** CI Linux runs 50693832630, 50854078462 and 50953503322, libc matrix, glibc 2.28 (AlmaLinux 8) and 2.26
  (Amazon Linux 2): `time`'s `RegionZoneTest` and `ReadmeSnippets`, and `logger`'s `StdioRenderingTest` Vienna stamp.
- **Cause:** those hosts' TZif files open with zic's dummy transition at -2**59 (written by zic 2013d to 2018e, valid
  per RFC 8536 section 3.2). kotlinx-datetime's system reader turns every transition into a `LocalDateTime` and
  throws `DateTimeArithmeticException` on that one (`TimeZoneRules.kt:59-70`, v0.9.0 and master `2d4e91e`), so
  `TimeZoneContext.System.get` failed for every region zone, and `timeZoneOf` let the exception escape.
- **Fixed (2026-12-22), T1:** `time` takes every zone from `kotlinx-datetime-zoneinfo` (`TimeZoneContext.Bundled`) on
  every target (12358320..4421ba18, ledger.md); `logger`'s test reads the bundled table too, its main code uses the C
  library on Linux and Apple. Both linuxX64 test binaries pass in both images locally. No upstream report (owner).
- **Closed:** CI Linux run 50969890743 on 4421ba18 is green, libc matrix included.

## Windows (triaged 2026-12-21 from CI run 50695905678)

**All five Windows jobs are green since run 51023409336 (268ee6ec, 2026-12-22), again in
51037214222 (e66a1f78) with seven tests added.** The entries below are older than that
run: those not marked closed may be fixed, or decided and pinned by a test. Check each against the code before working
on it.

- **Untested on Windows:** a serial port such as `COM1`, a real cloud placeholder, a FAT volume, the own type of a
  device, Node without `node:ffi` (only simulated).

### Cross-cutting

- **One path, three spellings.** `realPath` and `readSymlink` answer `C:/Users/...` (`plainSpelling`, `fs/.../Symlinks.kt:490`),
  `div` joins with `\` (`C:/Users/.../root\sub`), `canonicalPath`/`scratchDir` give `C:/Users\runneradmin\...`
  (`byNames`, `fs/.../PathNames.kt:220`). Equal by components, different as text.
  **Decided (2026-12-21): as Rust.** `userSpelling` drops `\\?\` only where Rust's `from_wide_to_user_path` does
  (under 260 units, `GetFullPathNameW` unchanged), keeps `\`; a link target reads back as stored. Done for mingw;
  a target written `sub/b.txt` is stored as `sub\b.txt` on Windows, by Node and by mingw alike, and reads back so.
- **Under WASI kern cannot see the host.** `hostOs` is `Other`, so a Windows host gets POSIX behaviour: `env("PATH")`
  is exact-case and misses Windows' `Path` (`env/.../Variables.kt:137`); a writer pins its root by fd, which Windows
  then cannot rename (`Levels.wasmWasi.kt:9`).
- **Probe-based skips hid gaps:** `locksHere` is decided by host since e78ac42a, so the lock tests fail visibly on
  Node on Windows (FileLocksTest 15 in run 50708261451).

### WASI on Node (uvwasi 0.0.23 in Node 26.15.0)

**No longer tested (2026-12-21, W4: A):** Kotlin 2.5.0 deprecates WASI tests on Node, so kern tests WASI on wasmtime
only (b89fe1ce). The limits below stay in `fs/docs/known-limits.md` as untested, known from uvwasi's sources.

- **No folder can be listed:** `fd_readdir` is a stub answering ENOSYS on Windows (`uvwasi.c:18-20,1547-1549`). Every
  `list`, walk, mirror, leftovers and recursive delete fails. It also hides ~1,330 test bodies, which fail only in
  their cleanup `deleteTree()` (`TestFiles.kt:72-90`).
- **Folder sync answers EPERM** (libuv `FlushFileBuffers` on a folder handle, `src/win/fs.c:2343`); kern's WASI
  `syncDirectory` accepts only SUCCESS or EBADF (`RenameProbes.wasmWasi.kt:49-52`); mingw skips folder syncs.
- **Paths past 260 characters** fail as ENOENT: libuv's `fs__mkdir` uses the plain DOS path (`src/win/fs.c:1281`).

### WASI on wasmtime (52.0.0 since b89fe1ce; triaged on 51.0.1)

- **Files and folders are opened without FILE_SHARE_DELETE** (`crates/wasi/src/filesystem/windows.rs:145-148`):
  - kern renames a temp or backup it still holds open (`HeldFiles.wasmWasi.kt:29`, from `FileWrites.kt:649,528`):
    ~179 tests answered EACCES. **Closed:** on EACCES a held file is closed, renamed by path and reopened if still
    the same file (4315cc68, 62ebfc06, 891948bf, 7e9141e1); CI Windows run 50737140511 shows no refused temp rename.
  - a writer's pinned root (`Levels.wasmWasi.kt:9`) cannot be moved: ~40 tests. Mingw pins nothing.
    **Decided (2026-12-21), W2: B.** WASI holds nothing, as Windows native does, so every host answers alike (the move
    succeeds, the write is FolderReplaced); Linux WASI gives up the inode-reuse protection of `cfc7be1b`.
    Consequence seen in CI run 50708261548: a root removed and made again can get its old inode back on Linux WASI,
    so the `WriterLifeTest`/`WriterStreamedTest` inode-reuse tests skip under WASI only (73d8a3b2).
  - a file kern holds open (append log, reader) cannot be moved or deleted by anyone: ~13 tests (log rotation).
- **Symlinks:** wasmtime stats the target relative to the preopen, not the link's folder, and refuses a missing
  target (`windows.rs:177-183`; wasmtime's own test says Windows has no dangling links): ~144 tests answer ENOENT.
  **Mostly fixed in 52.0.0:** the target is resolved from the link's folder and a missing one makes a file link
  (`crates/wasi/src/filesystem/primitives/mod.rs:194-223` at v52.0.0). CI Windows run 50854078307 (8384a5aa): fs
  failures under wasmtime fell from 92 (run 50737140511, 51.0.1) to 31.
  Still open in 52.0.0: every open sets `maybe_dir`, which drops FILE_SHARE_DELETE (`filesystem.rs:899`,
  `windows/oflags.rs:25-33`).
- **The 31 left in run 50854078307:**
  - likely a file held open that cannot be moved or deleted (FILE_SHARE_DELETE above; grouped by test name, the
    messages not yet read), 19 tests: `ReopenTest` (9),
    `FileReadsTest` (3), `FileWritesTest` (2), `AppendingTest` (ownerOnly reopen), `BusyRenameTest` (Auto write
    in place), `LeftoversTest` (two killed writes), `StreamedWritesTest` (temp deleted while fill runs),
    `WriterTest` (openAppend WhenMoved).
  - a link loop is not answered as Loop, 9 tests: `SymlinkLoopTest` (8) and `WriterTest` (writer on a link loop).
  - `CanonicalPathTest`: the answer through a dangling link differs from the one once the target exists.
  - `SymlinkCallsTest`: a drive relative target is not InvalidName on Windows.
  - `WasiLinksTest`: a link target as long as the host holds does not read back whole.
  These still need triage against wasmtime's sources: which are wasmtime limits, which kern can close.
- A folder moved onto a file with a trailing separator succeeds (`primitives/mod.rs:272-280`).

### JS and wasmJs on Node

- **jsNodeTest** ran on Windows in run 50708261451 (192 fs failures, as wasmJs); the earlier missing mocha did not
  come back.
- **Closed** (that error no longer exists in the code): **Locks answered `Unsupported(NodeOnWindows)`** (documented, `FileLocks.web.kt:57`, `fs/docs/known-limits.md:137`);
  Windows has locks (mingw uses LockFileEx).
- **Renames refused with EPERM** where mingw retries (`Symlinks.mingw.kt:166-221`): replacing a link to a folder, a
  file someone holds open.
- **No file identity:** `identityFromInfo` is null without an owner (`RenameProbes.kt:92-95`), so an Atomic write
  breaks a hard link (`FileWrites.kt:381`) though the link count is known.
- **Times lose precision** (`utimes` as a double, documented in `known-limits.md:150-153`).
- **Absolute link targets:** Node stores every absolute target behind `\\?\` (short and rooted too; a rooted `\name`
  on the working directory's drive), mingw only from 260 units and on the link's drive (wave 4 review M3).
- **A non-text link target is stored changed:** Node's `preprocessSymlinkDestination` decodes a Buffer target, so
  `caf\uD800…` reads back with U+FFFD; kern should refuse it as `InvalidName(NotUtf8)`.
- A lookup below a link loop answers NotFound, where mingw answers Loop.
- **Closed, a test fault:** `MkfifoNodeTest` "mkfifo of a name not in UTF-8 is InvalidName NotUtf8" expected
  InvalidName on Windows (run 50854078307, js and wasmJs) for a lone surrogate, but fs takes that name on Windows
  (`LoneSurrogateNamesTest`), so mkfifo answers Unsupported there as it does for any name, as mingw and its KDoc do.
  The test now expects that on Windows.
- **Closed, a test fault:** `BaseDirForTest` "strict turns an XDG_RUNTIME_DIR that names no private folder into
  NotPrivate" ran out of mocha's 2000 ms on js (2.162 s; 0.001 s for its neighbours), runs 50737140511 and
  50854078307. On Windows `absolute("/nowhere/run")` is `//host/share/nowhere/run` (`dirs/.../HostRoots.kt:12`) and
  only `strict` stats it. The strict tests now take a fake privacy check. In run 50877647908 the timeout moved to
  `FromXdgTest` (the public `fromXdg`, which stats the same share), and the Node job's probe confirmed the cause:
  `//host/share/nowhere/run` UNKNOWN after 2720.7 ms, the same again after 0.25 ms (cached), `C:/kern-nowhere/run`
  ENOENT after 0.06 ms. `FromXdgTest` now names a missing folder on a local drive (`missingLocalFolder`).

### Native Windows (mingwX64)

- **Run 50854078307:** only `LinkResolvedFromTest` "a link above the root of the file system stays at the root" fails
  (the 4392 item below); the owner and `resolvedFrom` items below did not show there.

- **Owner check against the elevated token:** `RenameProbes.mingw.kt:58-77` compares the owner with `TokenUser`; a
  file an elevated admin makes is owned by `TokenOwner` (Administrators, unverified). 12 tests: atomic writes refused
  as OtherOwner, Auto writes fall back to InPlace.
- **`resolvedFrom` is off on Windows** (`Symlinks.kt:438-439`): 9 tests.
- **A link made to a missing target is a file link** (`Symlinks.mingw.kt:255-265`); a writer on a dangling link that
  makes the target folder then cannot follow it (windows error 5).
- **The held file works by path**, so a deleted temp is lost in an in-place fallback (`FileOpens.mingw.kt:213`).
- A link whose `..`s climb above `C:\` gives windows error 4392 on mingw and NotFound on Node on Windows, where Linux
  stays at `/` (LinkResolvedFromTest "a link above the root…"). Closing it means a name-by-name fallback in realPath
  and info when the system refuses to follow, and reads through such a link would still be refused (wave 2 fixer).

### JVM on Windows

- **Ctrl-Break never reaches kern** (HotSpot keeps SIGBREAK for its thread dump unless `-Xrs`), though the
  `ShutdownRequest.Interrupt` KDoc lists it; **a console close arrives as Terminate**, where mingw reports Hangup;
  `-Xrs` reserves two requests there, not the three the `ShutdownError.Reserved` KDoc says.
  **Decided (2026-12-21), W3: B.** On the JVM on Windows a console close, logoff and shutdown all report `Terminate`
  (HotSpot raises SIGTERM for each): the KDoc says so and the test expects it. Ctrl-Break stays HotSpot's thread
  dump on the JVM and `-Xrs` reserves Interrupt and Terminate there (both impossible to match): KDoc notes, tests
  expect it.
- **Gone with T1:** the NPE once seen in `time`'s ZoneFailureTest on the JVM on Windows (run 50708261451); the test
  and `ZoneRules.kt` were removed when `time` moved to the bundled table.
- Signals ignored at start are not checked on Windows (the KDoc says so already).
  CI run 50708261451: `ShutdownJvmTest` "an interrupt ignored at start stays ignored…", "a terminate ignored at
  start…", "a stop leaves an interrupt ignored at start ignored" stay red there; open whether Windows can tell a
  console handler ignored at start (an inherited `SetConsoleCtrlHandler(NULL, TRUE)`).
- A path of 260 units or more keeps `\\?\` on mingw (Rust's rule) but not on the JVM or Node on Windows, whose
  libraries never add it back (inference, wave 1 review M10).

## Cross-platform

### The JVM deleted a file named with a trailing separator (closed)

- **Seen:** wave 1 review of the Windows work (2026-12-22), probe at 4421ba18: `(dir / "a.txt/").delete()` is
  `Success` on the JVM and the file is gone; linuxX64 answers `NotFound` and keeps it. Not in a CI run yet.
- **Gap:** a path ending in a separator names a folder; every other target refuses it for a file.
- **Closed (2026-12-22):** `324fb22a`; one helper `toNioAsNamed` in jvmAndroidMain makes delete, isSymlink, openAppend
  and tryLock answer as the other targets (NotFound, IsADirectory); PathsTest pins it on every target.
- **Left:** `createHardLink` (internal API) still links through `name/` on the JVM; `deleteRecursively()` on `file/`
  answers Success on every target while the file stays, which is odd but the same everywhere.

## `exclude` on a file system that ignores case

- **Closed 2026-12-23:** an excluded file was read where the file system names a folder by the spelling it was last looked
  up in. `exclude`, the root and each link are now spelled in one place (`ListedSpelling`), shown on a FUSE file system.
- **Open:** try it on real ext4 or f2fs with case folding, on vfat, and on Android's shared storage.

## Folders swapped by another program

- **The JVM `Writer` works by path:** it wrote to and deleted from folders outside its root when a folder below was
  swapped for a link. Fixed for the JVM on Linux and Android (`fs-jvm-held`, merged 2026-12-22). What stays open there:
  - Without `/proc` (some chroots) the JVM and Android fall back to paths.
  - `deleteRecursively` and `createDirectories` keep one descriptor per level open, on native too: 1,500 nested folders
    fail at a limit of 1,024 with `TooManyOpenFiles`. The JVM managed that before. Fix: climb back with a checked reopen.
  - Node.js on Linux could hold its folders for a `Writer` the same way, through `/proc/self/fd`.
- **Links planted by another user:** fixed 2026-12-22 for writes, `writer()`, `openAppend` and locks on every target
  (`fs-jvm-held`, merged). The tests pass on native macOS, iOS, watchOS
  and Node on macOS (CI 51165956931, 2026-12-22). Open: not run there against a real second user; WASI has no owner ids and follows as
  before; an append whose link is switched at all 4 tries answers `WriteFailed`, and an empty file can stay where the
  link led before; reads follow such a link, on purpose.
- **Walks and mirrors by path** on Windows, WASI, and Node on macOS and Windows are checked before and after, so a swap
  undone in between can still show or copy something from outside the root.
  A swap after the last question shows names and sizes too, without being undone. Idea from the review of 2026-12-23,
  not tried: ask `movedFrom` once more after a folder's entries were looked at and before the first is yielded, for one
  more real path and `isLink` per folder; links judged later go through `openAgain`, which would need the same.
- **A lookup refused once and then allowed** (`ownKey`, `ownInfo` of a folder) can still show an excluded entry in a
  walk by path. Only made by a stand-in so far; no real permission setup is known that does it.

## Can wait

- **Apple, a log with an access control list:** kern cannot read the list there (Kotlin/Native has no binding for the
  call), so someone whom only the list kept out can open the new file if its mode lets them. Documented in
  `logger-file/README.md`; closing it takes a cinterop binding of our own.
- **Android, `FileSink` on a device:** it loads what it needs through `/proc/self/comm`; whether an app may open that for
  writing is not tried on a device. If not, it loads at the first write as before. CI's emulator runs `fs` and `env` only.

- **`InstalledSink.kt` still has 1,788 lines** after the worker moved out into `SinkWorker.kt` (logger-rolling
  4ce78a35). Closing and the gap entries are the next candidates; nobody has looked into either.

- **Rolling with several processes passes `maxBytes`** by what they write in about 100 ms (documented). After an
  `O_APPEND` write the file position is the true end of the file, so one `lseek` per write would close it; `AppendFile`
  would have to offer that (review of 88c70a05).
- **`logger` levels per tag are remembered for 256 tags** (`MAX_REMEMBERED_TAGS`): an app whose libraries log through
  `logger-slf4j` can have more names, and each further one is worked out anew for every call once any sink has `tags`.
  Right, only slower; not measured (review S5).
- **`logger-slf4j` as a Java module:** all of kern's jars are automatic modules, so a modular app needs
  `--add-modules ALL-MODULE-PATH`; a `module-info` for kern would be a decision of its own (review S4).
- **When Kotlin/Wasm gets threads** that share objects (JetBrains named it as upcoming work in May 2025): check every
  place that relies on one thread there. First `logger`, where `close()` and `flush()` write the queue on the calling
  thread (L6; a `TODO` stands next to that code), then a search for `webMain`, `nonJvmMain` and `wasmWasiMain` code
  without a lock. Look at this with each Kotlin upgrade.
- `time` has no platform code left: switch it from `kernAllTargets()` to `kernEveryTarget()` and list it with the
  every-target modules in `README.md` (around line 72). Released artifacts are the same either way.
- `ZoneLookupError` has one case left, `OutOfRange` (only `Instant.toLocalDateTime(zone)` returns it): a better name
  before 1.0.
- `time`'s Android device test (`./gradlew :time:atdApi30AndroidDeviceTest -PkmpDeviceTests=true`) runs by hand only;
  it proves the bundled table loads from an APK. Passed once on 2026-12-22.
- WASI on wasmtime on Windows: the job is green, so none of the 31 failures listed above is left; tidy that list.

### Carried over from the first machine's `todo.md` (2026-12-23)

Its numbers, as the ledger and older commits use them. Closed or replaced since: 83, 90, 120, 143, 162, 165, 171, 172, 173
and 174; 172 (f), wasmtime on Windows opening files without `FILE_SHARE_DELETE`, is under "WASI on wasmtime" above.

- **176, every Kotlin target tested in CI.** Owner (2026-12-16): "all targets that kotlin offers we support. and need to
  be tested via CI". A target Kotlin deprecates is dropped in that upgrade.
  - Decided, Q1 A: an Apple device target counts as tested when CI links it and its simulator twin runs.
  - To decide, one at a time. Q2: js and wasmJs in one environment each (Node.js, as now), also in Chromium through
    Kotlin's experimental Playwright DSL (recommended), or in every engine and d8. Q3: which modules stay narrow on purpose.
    Q4: Android host tests or the emulator. Q5: `iosX64`, which no module builds and which needs an Intel macOS runner
    (`macos-26-intel`, `macos-15-intel`). Q6: the gaps without a stated reason.
  - Gaps counted on 2026-12-16, before the logger work, so count again first: `iosX64` nowhere; d8 nowhere; browser test
    tasks off; Android only compiled in 22 modules; tvOS and watchOS missing in 11 modules with Apple code; `process`
    without Apple; the logger family without WASI; logger-sentry's Apple tests not linked; fs-coroutines, logger-file and
    permissions without web; exec and socket Linux only; ffm JVM only.
- **169, env's Android JNI to FFM** once Android offers `java.lang.foreign` (owner: FFI is preferred over JNI). The native
  calls sit behind `NativeEnviron`, so one file changes. Not in `android.jar` up to API 37.2; look again at each new API
  level (`unzip -l android.jar | grep java/lang/foreign/`).
- **170, a Gradle 11 deprecation:** kotlinx-benchmark 0.5.0 and 0.6.0-rc2 call `Configuration.setVisible`. kern is on
  0.6.0 now: run `logger-benchmark` with `--warning-mode all`, and close this if the warning is gone.
- **175, named destructuring (D2):** done but for two lambdas in fs's tests, `HeldLevelContract.kt:58` and
  `WalkLookupsTest.kt:1109`.

### `process`: ending after a stop signal can wait for the app's own C output (by reading, not reproduced)

`kern_process_end` in `process/src/nativeInterop/cinterop/signals.def` calls `fflush(0)` before `_exit` or the death by
signal. If the app itself has a `printf` blocked on a pipe nobody reads, or text for it left in C's buffer, that call
waits, so the process does not end after the first signal. A second signal ends it, since the handler then skips the
flush. kern's own output no longer causes this. A fix has to choose between losing the app's buffered text and waiting
for it. Reproduce it first.

### `logger`: on a full heap `flush` can count one line too many as lost

About 1 run in 5 with `LeastSevere` and 1 in 18 with `Wait` (JVM, 128 MB heap filled again and again) reports one line,
once two, more lost than were. Never one too few. Ruled out by tracing: recovery counting the line written last, a line
written twice, a line written after it was counted, the logger's own report lines. Not traced: log calls that fail
before their entry is queued; the probe itself may be off.
