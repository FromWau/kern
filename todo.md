# todo

Rule (2026-12-21): kern gives the same behaviour on every target. Only where that is impossible, or would surprise a
user of that platform, does kern do what a user of that platform expects; the difference is recorded here, never
hidden by a skip.

Gaps CI showed where a commonMain call does not answer the same on every target. Each stays failing in CI until it
is closed; none is skipped.

## Audit round of 2026-12-29 and 30 (22 areas, nothing merged into `dev` yet)

Agents read each area, wrote tests and fixes on a branch of their own and built nothing; the coordinator builds. Every
fix sits on a local branch `audit/<name>`, cut from `01d0f6bb`. The plans are in `handoff/audit-2026-12-30/`.

### State of the branches

- **Batch 1, proved:** every new test of these failed without its fix (JVM, linuxX64, jsNode, wasmJsNode) and all 11
  together pass every module's tests there (105 tasks, 17,540 tests, 2026-12-30): `result` a5efe22d, `permissions`
  f64e974b, `fs-locks` ee31089a, `fs-writer` 5f69b809, `fs-walk` 81f10b23, `fs-posix` 6b95a48f, `logger-family`
  5aa07fd8, `path-text` 2aa491c6, `exec` e2f9a9f3, `time-dirs` 5aa9a9d9, `socket` 0365b820.
- **Batch 2, tests seen failing, the fixes not built:** `fs-watch` d9f76db7, `process` ee951129, `terminal` a813f237.
- **Batch 3, neither tests nor fixes built:** `fs-windows` e5835e42, `fs-web` f00b8d41, `fs-writes` bac0319d, `fs-jvm`
  79e52f3d, `env-host` ba25979f, `fs-mirror` a06391f8, `build-ci` 4394b4be.
- The branch `audit-gate` (4c5de34a) holds batch 1 and 2 with their fixes, `fs-windows` at f2d62dd6 (the head above is
  newer), and of `fs-web`, `fs-writes`, `fs-jvm`, `env-host` and `fs-mirror` the tests alone, so those tests fail there.

The helper scripts the ledger names (`g.sh`, `red2.sh`, `full.sh` and others) were in `/tmp` and went with the reboot
of 2026-12-30; the branches, the plans and the ledger are safe.

To do, in this order:

- [ ] Run the new tests of batch 3 at `audit-gate`, they must fail: `NodeWritesTest`, `WasiFilesTest`
      (`:fs:wasmWasiWasmtimeTest`), `UndoneModeTest`, `PlacedWriteTest`, `StreamedWritesTest`, `FileReadsTest`,
      `FilesLinuxTest`, `ProcessIdJvmTest`, `MirrorMountsLinuxTest`, `WorkingDirectory*JvmTest`, `VariableLookupTest`.
- [ ] Merge the heads of batch 3, run every module's tests, then WASI, `jvmTestOnTarget`,
      `compileNativeMainKotlinMetadata` with `-Pkern.appleTargets=true`, `:terminal:compileTestKotlinMingwX64`, and the
      Android device tests of `fs` (`InterruptedThreadAndroidTest`, `ModifiedTimeAndroidTest`).
- [ ] In `fs/docs/locking.md` keep `fs-locks`' new sentence for Android only: `fs-web` fixed its half on Node on macOS.
- [ ] `build-ci`: `./gradlew :logger:wasmJsNodeTest --tests NoSuchTest` must fail now (it passed with 0 tests), and the
      same for `:text:linuxX64Test` and `:text:wasmWasiWasmtimeTest`.
- [ ] Review findings of `fs-mirror`, `result`, `socket`, `permissions`, `process`, `exec` and the `fs` branches: see
      "Reviews" below. `fs-mirror` deletes files, so it is not merged before its review is settled.
- [ ] Merge into `dev`, push, read Windows and macOS CI: `fs-windows`, `NulMingwTest`, `ShutdownMingwTest`,
      `FolderWakerMingwTest`, `NodeLocksTest`, `MirrorIgnoredCaseTest` and `ForceToDiskAppleTest` run only there.
- [ ] Only a phone shows two fixes of `permissions`: open a dialog, kill the process, return, tap Allow, rotate.
- [ ] Tick what the branches close: the `process` items on the native hang (fixed) and on the app's own C output (right
      as it is), Q10 and Q11, `env`'s `ForeignGetcwd` items, `shellQuoted()`, the flags of `FileAppender` and
      `forkRootScopes` (stay as they are), lines on a WASI writer that pins its root (it pins nothing).
- [ ] Remove the worktrees `~/Projects/kern-audit/*`, `kern-audit-gate`, `kern-integration`, `kern-logger-split` and
      `kern-logger-sink` and their branches once merged.

The worst that was found, for the changelog: `mirrorTo` deletes the copy of an entry renamed by case alone where the
destination ignores case; `result { }` throws `BindSignal` when two blocks on one thread unwind at once; a permission
request on Android hangs for ever beside another dialog; an append on Node with a full disk throws; closing a socket
server deletes another server's file; one failed read in the shared inotify leaves every watch deaf.

### Logger: the open branch `integration`

`dev` plus `logger-split` (Logger.kt split up) plus `logger-sink-state` (2d65bc62, edge cases, reviewed, findings
fixed). The logger's gate was green before the last review fixes. A full stack in a sink's write on Wasm stopped every
logger for good; the fix is committed there (`TurnDispatcher`, `SinkRunner.stepHere`).

- [x] Wasm: after a full stack in a `flush`, the next line was dropped. Fixed on `integration` (f2f38afe): the flush
      looks after itself in the next microtask.
- [x] Merged into `dev` (8314d7a4, 2026-12-31): all modules green on the local targets (22,785 tests), Firefox green, the
      Apple and Windows sources compile. Seven mutations, each turns a test red. The others of the review touch code
      that steps 3 to 6 remove.
- [x] Red on Windows in CI (ecf669c3, 2026-12-31): two threads that tell of the end of a removed sink at once could say
      "ended" before the last loss was reported. Now whoever takes the last loss tells of both.
- [x] Speed against `dev` before the merge: within 4 % for a call to an idle sink (0.73 us), a burst (0.14 us a call) and
      draining (0.33 us an entry), less than runs differ. This is the base for the 10 % limit of L1.
- [ ] An entry logged on Wasm between a full stack and the microtask that clears its marks is lost uncounted: KDoc line.
- [ ] A send whose resume the dispatcher refused may still run beside the new worker (also before these branches).
      Still so with step 4 (L2), only where an app's dispatcher throws and runs the task all the same.
- [x] **L1 decided: A** (2026-12-30, the owner): the worker becomes a plain task, steps 1 to 7 of
      `handoff/audit-2026-12-30/logger-rule-plan.md`. About 725 lines go, H1 included, and counts can be one too high.
      Stop and come back to the owner if log calls get more than 10 % slower or a full-heap test goes silent. Build
      nothing more on `Unmade`, `Unclosed`, `isAgain`.
      - Steps 1 and 2 of the plan are done and on `dev` (2026-12-31).
      - Step 3 is done on `integration` (2026-12-31), not merged, so that CI sees steps 1 and 2 alone first. All modules
        green, the logger in Firefox too, 240 of 240 programs on a full stack end well. A burst call is 2.2 % slower
        than before L1 (95 %: -5.3 to +6.8), all else less or within that.
      - Two things differ from the plan. The room check up front is on JS and Wasm only: on the JVM a frame takes 96
        bytes interpreted and 14 compiled, so a count of frames says nothing. So row 19 stays (`isUnlinking`,
        `strandedBatch`, 40 lines), with its test.
      - No test covers the outer note in `Logger.apply` (`behind.isAny` where `retire` cannot even begin): without it 80
        of 80 programs still end well. Kept as it is one line.
      - Steps 4 and 5 are done and on `dev` (2026-12-31): 24,051 tests on the local targets green, 3,000 of 3,000
        programs log again after a full heap. Against the old worker: a call to an idle sink -15 %, a burst -10 %, a
        trip -4 %, draining +3 %.
      - Steps 6 and 7 are done and on `dev` (2026-12-31): 23,980 tests on the local targets green, the logger on JDK 17
        and in Firefox too, 1,912 of 1,912 programs end well on both JDKs. Against the old worker: idle -6 %, burst
        -7 %, trip -5 %, draining +2 %, a disabled call +2 %. Two reviews found eight holes by reading: seven are fixed,
        five of them with a test seen failing, and the eighth is the double line of L4.
- [x] **L2 decided: A** (2026-12-31, the owner): 10 tests of the old worker go (7 of `Mailbox`, 3 of a send that fails
      to start), 2 are replaced (a removed sink whose close finds no room once is closed; a config that found no room as
      it ended notes that), and `close` returns the error of a lost warning though it closes the sink.
- [x] **L3 decided: A** (2026-12-31, the owner): after the silent sink on JDK 17 steps 6 and 7 go on, with every full-heap
      check on JDK 17 as well.
- [x] **L4 decided: A** (2026-12-31, the owner): 12 tests of the exact tracking and the special close states go, 3 are
      replaced. A count can be one too high, and a held entry can be written twice where HotSpot ends the offer to the
      first sink during a replay (found by reading). Counting it instead would lose entries that `HeldOfferJsTest` keeps.
- [ ] A log call threw at `checkNotNullParameter` in 1 of 50 `SeveralNoRoomProgram` runs on a full stack, also with the
      code before step 4 (1 of 600), and in none of 1,200 later ones. The stack ended before any code of the call ran.
- [x] Refuted: a send that succeeded is sent again when the library loses what comes after it. Does not happen here.
- [x] Red on ARM in CI (1fab6079): 2 of 200 removed sinks stayed in memory. The old worker fails 8 of 460 programs on
      four cores, the new one 0 of 660.
- [ ] Red on Windows in CI (1fab6079): `the end of its time and the removal of the sink wake nothing of a lost send` saw
      entry 7 sent twice. Not in 7,435 runs of the old worker here nor 6,956 of the new. Either the send truly took its
      200 ms on that machine or there is a race: see whether it comes back with the new worker.
- [ ] On a full heap the JVM breaks a class for good that it first loads then. `Offered.Outcome` is an enum for that, and
      `Logger` loads what a job ends with ahead. Others first used late, as `Todo.CloseAndEnd`, are not looked at yet.
- [x] Red on macOS in CI (436f6dfa, JDK 17): a full heap ended a write and the sink went silent for good. Step 4 brought
      it: 36 of 70 programs here on JDK 17, none on JDK 27, none on JDK 17 before step 4. HotSpot ended `wake()` without
      its `catch`, and the `catch` around it in `died()` noted nothing. Now it notes the wake as lost: 0 of 140. The
      gate of steps 4 to 7 runs `:logger:jvmTestOnTarget` and the full-heap programs on JDK 17 too.
- [ ] Red once on Node.js on ARM in CI (436f6dfa, run 52960572002): `another logger writes after a full stack ended a
      write on its worker` got no line of the other logger. Not reproduced: 285 stack sizes, 432 runs on starved cores,
      48 runs of the whole suite, one with a stall forced into each wait. Cause open.
- [ ] After L1: may `Waiter` (236 lines) go; may the order under `Wait` break on a full heap; is "nothing is counted"
      all right for a log call that itself overflows on Wasm.
- [ ] After L1: an app's own dispatcher for sinks, `LoggerConfig(dispatcher = ...)`, nine small decisions in
      `handoff/audit-2026-12-30/dispatcher-design.md`. Its first step stands alone: a pool of the logger's own on
      native.

### Decisions for the owner, one at a time (the first answer is the pick)

- [ ] `exec`: a job that ignores SIGTERM and redirected its output survives `run()`. SIGKILL right after; or later in
      the background; or document.
- [ ] `exec`: a child that reads the terminal is stopped, and `run` waits. Document `newSession`; or an option to stay
      in the group; or an event.
- [ ] `fs`, `/tmp`: systemd removes a run's claim file after 10 days, and the next `clearStaleTempRuns()` deletes the
      folder of the live run. Make the file `1644`; or touch it; or document.
- [ ] `fs`, Apple: a `Writer` opens every folder from `/` down for reading, so it fails below a `711` home and perhaps
      on every real iPhone. One open with `O_NOFOLLOW_ANY`; or `searchOpen` above the root; or document. Try a real
      iPhone.
- [ ] `fs`, native Windows: a name ending in dots or spaces reaches another entry (`writeText("a.")` replaces `a`). Take
      it literally behind `\\?\`, in walks and `deleteRecursively` too; or refuse; or document.
- [ ] `fs`, Windows: a file moved in from a private folder may get the new folder's access rules at kern's first write.
      Copy the descriptor as it is, after a probe; or document; or protect it.
- [ ] `fs`, Windows: `moveTo` now replaces a read-only file. Keep; or refuse as before.
- [ ] `mirrorTo`: a case-only rename keeps the old spelling. Keep it so; or rename; or copy again.
- [ ] `mirrorTo`: skip the removals of a run in which a copy failed; or remove all the same. Read rsync's docs first.
- [ ] `mirrorTo` on Android copies again each run, as times are set to the microsecond and read to the nanosecond.
      Compare at the step the platform can set; or document.
- [ ] `moveTo` between two hard links of one file does nothing. As POSIX; or remove the old name.
- [ ] Walk: a folder removed between its open and its listing. `Gone` everywhere; or an empty folder; or leave it apart.
- [ ] Walk: `openRead` from several threads. One KDoc line; or a lock.
- [ ] Walk: excluding a file excludes its hard links too. Yes, which allows the simpler walk below; or no.
- [ ] `fs-test`: `setModifiedAt` with nanoseconds by `utimensat`; or leave it.
- [ ] Node on Windows: `info()` of an app execution alias as native does; or document.
- [ ] Node: lock files are not guarded across worker threads. Document; or share the table.
- [ ] Watch: the README says changes are not folded, but they are. Correct the text; or one answer for each event.
- [ ] Watch on Apple: a file that may not be read is `WatchRefused`, as on Linux; or leave it silent.
- [ ] `process` on Windows: `main` returning ends the program while a handler runs. Wait as elsewhere; or document.
- [ ] `process` on the JVM: a handler's `exit` wins over `main`'s code, as natively; or leave the difference.
- [ ] `socket`: `serve` ends at the descriptor limit. Wait and accept again; or keep; or a callback.
- [ ] `socket`: `readToEnd` after an own close answers `Closed`; or the bytes so far, as now.
- [ ] `dirs` on Node: `accountHome()` from the account database on POSIX; or `$HOME`, as now.
- [ ] `env`: Native Image metadata adds 2.4 MB to every image (klap: 12.1 to 14.5). Keep; or try a `typeReached`
      condition (not tried); or macOS only.
- [ ] `env`: a refusing `SecurityManager` is `Refused(Denied)`; or a throw, as now.
- [ ] `terminal`: the Windows console mode is not put back at exit. Document; or restore.
- [ ] `logger-file`: a torn last line of an earlier run swallows the first new entry. Document; or check; or lock.
- [ ] `permissions`: Back pressed twice answers `OnlyInSettings`. Keep; or `Denied`.
- [ ] `permissions-test`: the fake cannot play `Consent.Once`. Leave it; or new API.
- [ ] `result`: `AllErrors(emptyList())` throws. Take `first` and `rest`; `parMapResult(concurrency = 0)` keeps
      throwing.
- [ ] `result`: an exception in cleanup while a `bind` unwinds is dropped. Document; or rethrow.
- [ ] `result`: no `callsInPlace` contracts on the operators. Leave; or add.
- [ ] CI: a push cancels the macOS run under way. Keep; or let it finish.
- [ ] CI: `rerun-macos.yml` and its script to `master` ahead of the rest (it works only from there); or with a release.
- [ ] CI: publish secrets into the `release` environment, `v*` tags only; or leave them.
- [ ] CI: pin the actions of the publish job by commit hash; or all; or none.

### Found and not built

- [ ] `text`: one function for the letter at an index, for the nine places in kern that check surrogate pairs by hand:
      `Cuts.kt:23`, `Utf8.kt:29, 47, 68, 98`, `Printable.kt:56`, `DisplayColumns.kt:27`, `ErrorPrints.kt:59`,
      `Budget.kt:179`. Shape: `String.codePointAt(index)` and `codePointBefore(index)`. klap no longer wants it
      (2026-12-31), as it needs the letter as text; it relies on `hasUnpairedSurrogate()`, which stays.
- [x] `terminal`: `displayColumns()` answers at once for a text whose characters are all below U+0300 (32fa4ddb): a table
      cell of 40 letters takes 34 ns instead of 484 on the JVM, and 0.19 us instead of 12 in a Linux debug build. Text
      with a wide character reads up to that character twice: 10.6 us instead of 10.4 there. Not published yet.
- [ ] `fs`: `singleInstanceAttempt`, `claimRunTemp` and `makeStage` keep their lock after an `Error`.
- [ ] `fs`: `WriterLeftovers.kt:114` cannot restore a file an in-place copy had made `0444`.
- [ ] `fs`, WASI: `moveTo` in `HeldFiles.wasmWasi.kt` throws when the reopen after a rename fails (wasmtime on Windows).
- [ ] `fs`, `PosixHeldFile.keepForReading` opens by name again without comparing the file key.
- [ ] `fs`, native Linux: a lookup in a held folder takes a descriptor, so it fails with `EMFILE` where `statx` does
      not.
- [ ] `fs`, Android: held files through `android.system.Os` instead of `FileChannel`, which an interrupt closes.
- [ ] `fs`, walk: tell what is excluded by file identity instead of spelling (675 lines shrink), and one way to reach
      folders instead of three.
- [ ] `fs`, mirror: two source names that differ in accent form are no clash; a source below the destination by a bind
      mount is refused only when something would be removed; an unmounted source reads as empty (a line in
      `walking.md`).
- [ ] `fs`, in-place writes: an open that then fails can leave a new empty file; `createTemp`'s short name too.
- [ ] `fs`, stale KDoc: `FilePermissions.kt:43`, `Appending.kt:224`, `FileInfo.kt` `setLastModified`, `FileLocks.kt` on
      "a Windows host"; to check: `FileLocks.kt:517`, `FileError.kt:820`.
- [ ] `fs-coroutines`: `TextChanges.kt:55` and `docs/watching.md:116` say sysfs reports size 0; it reports 4096.
- [ ] `fs-coroutines`, Windows: a change told under an 8.3 short name is missed.
- [ ] `logger-file`: `openAppendPrivately` should say whether it made the file, so a file logrotate made keeps its mode.
- [ ] `kern.result` helpers written out by hand: `FileWrites.kt:292, 382`, `Writer.kt:1006` (`errorOrNull`,
      `getOrNull`), `Rolling.kt:178` (`orIfNotFound`).
- [ ] `exec`: a helper that may not run from a memfd never tries the cache folder; stdin's thread hangs with a
      grandchild that never reads.
- [ ] `socket`: a descriptor write waiting behind a full socket keeps its descriptor after `close()`.
- [ ] `process`: a program that closes kern's pipe (`closefrom`, a daemonizing fork) swallows the first request.
- [ ] `time`: `TZ` reaching a zone by another spelling (`./Europe/Vienna`) gives `OffsetOnly`.
- [ ] `dirs`: `getpwuid_r` gives up on `EINTR`.
- [ ] `permissions`: `NotGranted.Unsupported` and `NotDeclared`; a device test of `attach`.
- [ ] CI: a table of test counts in each job's summary; delete `build-logic`'s unused wrapper; `distributionSha256Sum`;
      name the deprecated Gradle feature of the newest-JDK job.

### Reviews

All by reading. `result`, `socket`, `permissions`, `process`, `exec`, `fs-writer` and `fs-walk` are ready to merge;
`fs-locks`, `fs-posix` and `fs-jvm` have minor findings only. Not reviewed: `fs-windows`, `fs-web`, `fs-writes`,
`fs-watch`, `env-host`, `terminal`, `path-text`, `time-dirs`, `logger-family`, `build-ci`, `native-image`.

- [ ] **`fs-mirror` is not ready: 1d06f30a brings a new way to delete copies.** `dst` ignores case and holds `Docs/`;
      the source has the folder `Docs` and a file or link `docs`. All of `Docs/*` in `dst` is removed as `InTheWay`,
      which the default approves (`Mirror.kt:498, 523, 746`). Clear nothing where a twin in `kept` or `holds` is the
      same entry, and fail that placement with `OutputClash`. Test first: `dst/Notes/x` in place, then a file and a link
      `notes`, with `Notes` readable and refused. b5e41431, a06391f8 and 45937326 look fine by themselves.
- [ ] `fs-mirror`: folders that are one in `dst` by more than case (`straße` and `strasse`, `é` as NFC and NFD) lose a
      current copy every second run, with a clean report (older than the branch, `MirrorNames.kt:33`). Compare the file
      key before a stale entry is removed.
- [ ] `fs-mirror`: a failed `typeAt` or `list` counts as "not there", so the copy goes (`MirrorNames.kt:74, 93`). Let
      the folder's unexplained entries stay and report the error.
- [ ] `fs-mirror`, minor: a false `OutputClash` for `I.txt` beside `ı.txt` (`:62`); a listing for each entry with a twin
      (`:51`, quadratic); a bind mount of a source's subfolder in `dst` (owner's choice); `walking.md` on a file that
      clashes with a folder. The case tests pass as skipped where tmpfs has no casefold: check that CI's kernel has it.
- [ ] `fs-locks`: an `Error` in `releaseQuietly` or while `LockBusy` is built still lets a lock go twice
      (`FileLocks.kt:382, 393`); one between entering the file and the `try` keeps it (`PosixLocks.kt:30`).
- [ ] `fs-posix`: `utimes`, `stat`, `chown` and `changeGroupAt` are not made again after `EINTR`, as `fs-jvm` does.
- [ ] `fs-jvm`, Android: `withOwnerRead` puts the mode back on `Exception` only; `ModifiedTime` changes it by path, so a
      file swapped in between gets the old mode.
- [ ] `socket`: two servers starting at once can note each other's socket file as their own; a test for a descriptor
      write refused while it waits behind a full socket.
- [ ] `process`: kern's `exit` from another thread than the handler's own (`runBlocking(Dispatchers.Default)`) waits for
      ever: say so in the README, `docs/while-a-request-is-handled.md` and the KDoc.
- [ ] `permissions`: the KDoc of `attach` does not say that a request waiting in the background may wait without end.
- [ ] `fs-walk`: watch the new test on excluded names in macOS CI, as `realpath` may answer a file with a trailing
      slash.

### Native Image (`audit/native-image` merged)

- [x] Compiled and tested (2026-12-31): 3,019 JVM tests of `exec`, `socket`, `fs-coroutines`, `terminal`, `fs` and `ffm`
      green, then a review of every binding against `dev`, which found none changed.
- [x] One small program for each module run as an image, with and without the metadata: see the item on GraalVM below.
- [x] Read how klap checks images (`.superpowers/specs/2026-12-30-236-graalvm-for-kern.md` in klap's repository). Asked
      again on 2026-12-31: copy `example/graal-image` (image and JVM compared byte for byte), with one small program for
      each module that calls every C function, error paths too. The tracing agent alone is not enough: it records only
      what ran. klap has no plan for `exec` or `socket`, so their programs are kern's own to write.
- [x] Told klap (2027-01-01, `dev` bb37f668 in Maven Local) that the metadata is in the `fs` jar: it then drops its stand-in and runs its check on kern's.
      It keeps `--enable-native-access=ALL-UNNAMED`, which stays the app's to pass.
- [ ] `env`: without metadata an image in a deleted folder throws `java.lang.Error: Properties init` uncaught, with it
      the answer is `Deleted` (klap ran both). A call that is not registered is a `LinkageError` since GraalVM 25, which
      the `catch (_: ReflectiveOperationException)` in `ForeignGetcwd.kt:21` misses. On macOS this is the main path; no
      image was run there.
- [ ] The owner: a function missing from the image's metadata is a case of its own, decided once in `host` (pick); or
      `NativeAccessDenied`; or left, in which case `exec` and `socket` let a `LinkageError` escape.

### The saved unified log on Apple

- [x] `log show` printed `<compose failure>` for every line, as the format was not in the program's file. Fixed with a
      C helper (`logger`'s cinterop `oslog`); all logger tests passed on a Mac on 2027-01-01.
- [x] **P1 decided: A** (2027-01-02, the owner): on a host other than a Mac the remote publish of the logger's Apple
      files is refused before anything is uploaded; every other publish goes on. The local publish still warns, now for
      every Apple target.
- [x] `publishToMavenLocal --dry-run` on a Mac with the Apple, mingw and linuxArm64 flags, as `release.yml` has them:
      passes since `fs`'s circular dependency is gone (run 53210370490, 2027-01-01). A whole release was not tried.
- [ ] Read the saved log of a release build on an iPhone once (`log collect`); tests cover macOS only.

### macOS CI: two tests of a lost send

- [x] Run 53137830855 (bb37f668): `LostSendTest`, `the end of its time and the removal of the sink wake nothing of a lost
      send` on macosArm64, and `LostSendThreadedTest`, `a sink goes on whichever dispatch of a send fails` on the tvOS
      simulator. Both tests were wrong, the logger was not; the build before 5f04fcab failed the second just as often
      (11 of 180). Reproduced on Linux with hundreds of runs crowded onto two cores. The first gave every send 200 ms, and
      one held up longer is rightly sent again. The second counted on 8 dispatches where 7 can do, and on a line logged
      just as a dispatch fails being written without another log call, which the logger leaves to the next call.

- [x] Run 53144506219 (a88a9646): `LostSendTest`, `a sink goes on after a send that the library cancelled and never ends`
      on the JVM of macOS. A fault of the logger, older than L5: a send cancelled while the worker still began it was
      seen neither by a log call in that moment nor by the worker, so the entry waited for the next call. The worker
      now looks once more before it leaves. `LostSendThreadedTest` holds the moment open and failed before.
- [x] Run 53144506352 (a88a9646, AMD EPYC 7763): `NewProcessJvmTest` of `logger-slf4j`, `a first use on several threads at
      once`. The machine was so slow that the 5 seconds of `Log.close()` ran out, and the logger named its 15 entries.
      The same on Linux with 50 programs on one core, before L5 and after. The test now allows 40 seconds.

### Windows: a full stack ends the JVM

The AMX state of newer Intel servers: Windows saves about 11 KB of registers on the thread's own stack at each
exception, and HotSpot keeps only 7 or 8 shadow pages there against 20 on Linux. No code of kern can catch it. Sources,
the probe and its results are in `handoff/audit-2026-12-30/`.

- Again on 2026-12-31 (436f6dfa, run 52960571948, Intel Xeon 6973P-C): `ColdStackOverflowJvmTest` and the
  `NewProcessJvmTest` of `logger-slf4j`, all 8 programs.
- Again on 2027-01-01 (5f04fcab, run 53135105650, Intel Xeon 6973P-C): those two, `FlushStackOverflowJvmTest` and
  `WakeStackOverflowJvmTest`. The next run (bb37f668, AMD EPYC 9V45) was green.
- [x] Decided by the owner (2027-01-01): no `-XX:StackShadowPages` for the tests; the bug itself is to be found.
- [x] Found (run 53158227587, 12 servers, plain Java without kern). Five servers had the same Xeon 8573C: with AMX on
      (2 of them, saved state 11,567 bytes) 74 of 240 programs died on JDK 17 and 21, a full stack alone is enough; with
      AMX off (3 of them) and on the 7 AMD servers none did. JDK 25: none of 120 even with AMX, though kern's own
      programs died on the newest JDK too. The probe's runs with the flag say nothing: PowerShell passed it wrongly.
- [x] Decided by the owner (2027-01-01): no report to OpenJDK.
- [ ] The owner: whether the tests stay red on such servers.

## Handoff: `logger` (work in progress, 2026-12-23)

For an agent that starts here with nothing but this repository.
The folder `handoff/` holds what else helps: the ledger (`ledger.md` in this file means `handoff/ledger.md`), the QA and
review reports, and the probes. See its README.

### Where things stand

- All work is on `dev`. The last state that passed the full gate and Linux and Windows CI is `a5954f3e`, reviewed up to
  `5b166c02` (after that only tests, docs and KDoc changed). It is published to mavenLocal, and klap was told
  (2026-12-23). `master` is older and has neither this work nor the hang below.
- `logger` had its second blind QA round: 8 of 10 from all four testers, the goal is 8.5. The rest of this section is
  what came out of it.
- Goals of `logger`, in this order: never crash or hang the app, do not drop lines, recover a failed line on the next try.

| Part | State |
|---|---|
| Hang on a full heap (JVM, Android) | fixed and reviewed once; reviewed three times (2026-12-23), the third found nothing big |
| Same weakness in other places | the worst are fixed, the rest found by reading only (list below) |
| Order of lines under `Wait` on a full heap | much better: 29 of 200 runs wrong before the last commit, 6 of 200 after |
| Fields on every line, two forms | built (2026-12-23), docs in `logger/docs/fields.md` |
| Decisions from the QA round | nine questions drafted (list below) |
| Docs from the QA round | written (2026-12-23); what breaks for good is in `logger/docs/full-memory.md` |
| macOS CI | on `5b166c02` watchOS, tvOS and Node.js green; JVM, iOS, macosArm64, WASI and Android's library got no machine |

### Do this first, in this order

1. The decisions are all made (list below), but for two small ones about `@Volatile` (end of this file). Next the full
   gate (command below), a review by someone who did not write it until a round finds nothing big, and a push.
   - **Sixth review** (2026-12-24, `00574922..3286ae1e`, so W5 to W10, W3b, W3c and the atomics): nothing critical, three
     important findings and four minor ones, all seven fixed on `dev`. The important ones: a blocking flush on JS and
     Wasm made the pause of `Retry` grow, a worker that failed after a partial rejection counted the taken entries as
     lost, and a failed log call could throw on a full stack. All seven are fixed.
   - **Seventh review** (2026-12-24, those fixes): one important find, a regression of theirs, fixed: a sink whose
     `Rejected.entries` throws when read got stuck for good, and `flush` threw on JS. The list is now read once, right
     after the call. Left: nothing tests the lock order in `beginRetryWait`; on a thread of the app the mark
     `isReporting` can stay set after a full stack or heap (`failures.md` says so).
2. Look at macOS CI. `fs` for macOS does not compile on Linux (the `openat` cinterop is skipped although the build says
   SUCCESSFUL), so macOS CI is its only proof.
3. A third blind QA round of `logger`: done on 2026-12-28, its findings are below.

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
  - the worker (`launchOn`, `Piece.run`) counts as running for good. Idea: a completion handler on its job.
  - the marks of `fields { }` (that block is skipped for good), `isSignalling` (a flush hears of drops late),
    `Published.asked` (collectors see no more changes), `mend` (a repair is left undone).
- **Order under `Wait`:** 6 of 200 runs still had a line out of order. Guess, not proven: new calls pass the line on
  purpose while the worker is stuck. So the subject of c9667a09 ("never passes") says too much.
- **Counts:** a line that was written and also counted as lost is fixed: with `Wait` 6 of 64 runs before, 0 of 64 after.
  With `LeastSevere` the wrong count (1 run in 5 on the first machine) never showed on this one, before or after.
- **A line neither written nor counted**, and the call throws: only with compiler flags that force the frame of
  `Logger.logEntry` to end, 6 of 24 JVMs, 0 of 24 without. Left: its `catch` is gone with the frame.
- **`Logger.logEntry` must stay small** (about 68 bytes of bytecode): HotSpot inlines no
  method above 325, and a filtered call then gets 2.5 times slower.
- **`awaitFlushed` and `awaitClosed` with no byte of heap free** can still lose the coroutine that calls them, by
  exclusion inside the coroutine library; `full-memory.md` says so. `flush` and `close` are not affected.
- **`Published` on a full heap:** collectors can still go silent for good, less often than before. A round that throws is
  caught now, and a task that ended before it began counts as lost after a second (2026-12-27). With the heap filled for
  0.1 s over and over for 25 s, a new collector heard nothing in 4 of 4 JVMs before, within 3 rounds, and in 2 of 4
  after, in rounds 2 and 50. Guess: the JVM ends `show` without its `catch`, which leaves `asked` above 0. Idea: keep
  the round's `Job` next to the count, and start anew where it has completed.
- **A removed sink** that is done before the next mend loses the report a failed call left unsaid (by reading).
- **`Logger.pruneAsked`** has the same shape: where taking the lock throws, `draining` and `abandoned` change only at the
  next `configure`, `flush` or `close`. Only a full heap can do that, as its callers are the logger's threads (by reading).
- **Two rare ones from the third review, by reading:** on JS and Wasm `runningClose` stays set where making the answer of
  a close fails twice, so later closes of that sink say `TimedOut` (clear it in `closeHere` when `recover` throws). A
  failed log call from inside a sink's own write also counts as lost for that sink.
- **Minors of the fifth review** (`handoff/reports/review-2026-12-23-fifth.md`), none loses an entry: a flush reports the
  larger of two loss counts but takes both, so it can say too few (`takeLost`; `health` and closes count all); a flush can
  name the same entries as lost and as still queued when a close drops them meanwhile; a `BatchSink` whose rejected call a
  close cuts off gets no `givenUp`; a `SuspendingSink`'s entry can count twice where the memory runs out right after a
  close counted it; on Node, lines are counted as lost after the app called `process.stdout.end()`.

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

Each question with examples, evidence and sources is in `handoff/logger-decisions.md`, W2 to W10. Answers so far:

**Third blind QA round (2026-12-28, `8b70eca5`, fresh testers).** Not at the goal of 8.5 from all four:

| Tester | Tier | Overall |
|---|---|---|
| Logback user | B | 7.5 |
| Chat app (all targets, Sentry) | A, lower edge | 7.5 |
| Backend service | A | 8 |
| Command line tool | A | 8.5 |

- [x] Docs batch: `MDC` lost at a cold start of SLF4J (rerun here: 3 of 3 cold, 0 of 3 after `getILoggerFactory()`),
  audit by marker, `ROOT` and dropped lines on the Logback page, consent that comes back, a stuck sink and `health`,
  `NoSpace` and `FileTooLarge` on the JVM, `ALWAYS` under `NO_COLOR`, the 300 ms of the command line recipe, masked
  throwables in Sentry, the oldest entries first in the one send on JS and Wasm.
- To decide with the owner, one at a time (each a change of the public API or of behaviour):
  - [x] Q1. An exit code that is known only after `Log.close()`, on a stop signal: `onShutdownRequest` takes its
    `exitCode` before the handler runs. **A** (2026-12-28): add `exitOnShutdownRequest { code }`, the rest stays. Built.
  - [x] Q2. A close or flush that gives up for lack of progress, not on total time: 300 ms cost a slow reader 6,248 of
    75,604 lines. **A** (2026-12-28): `idle` on `flush`, `close`, their `await` forms and a sink's `close`; without it
    nothing changes. A `Retry` backoff is idle. Built.
  - [x] Q3. A sink stuck in one call shows. **A** (2026-12-28): `InstalledSink.busyFor`, not in `health`, which would
    then change with every write. Built.
  - [x] Q4. Losses by cause. **A** (2026-12-28): `SinkHealth.droppedBy`, a count for each `DropCause`; `dropped` is
    their sum. Built.
  - [x] Q5. A filter that runs before the queue, so skipped entries take up no room (an audit sink kept 129 of 160).
    **C** (2026-12-28): no new API, as `level` and `tags` already filter there; the migration page says so.
  - [x] Q6. Standard error coloured on a JVM terminal under `AUTO`. **A, and `isatty`** (2026-12-28): `kern:terminal`
    asks each stream on its own on Linux by `/proc/self/fd`, and on macOS by `isatty` where native access is given.
    Windows stays as it was. Built. Then, for a bare Linux console and an emulator, **A**: `Terminal.isLinuxConsole`,
    from `TERM`. Built.
  - [x] Q7. What goes out first when a web page closes, and how to hand it to `sendBeacon`: a recipe in `shutdown.md`,
    no new API. **A** (2026-12-28): a request under way as the page closes still blocks what waits behind it, as the
    docs say; a flush that resumes the app's send needs a limit, or one that gives way again and again never ends.
  - [x] Q8. Masking that keeps an exception's type and stack trace for Sentry. **A** (2026-12-28): no new API;
    `logger-sentry/README.md` masks the exception in Sentry's own hooks on Android and the JVM, which also covers
    crashes. On Apple the SDK ignores changes to an exception, so the recipe that moves the trace stays there.
  - [x] Q9. Small ones. A printable `Path`: **A** (2026-12-28), `toEscapedString()` and every kern error escape what does
    not show, as Rust's `Debug` does. No new API for the others: an id comes from the sink's function (docs), markers
    are the field `marker`, `fields` on `Logger` is a helper of the app's own, and virtual time would be API for tests.
- [ ] **Audit of `logger`'s design on Fable** (owner, 2026-12-28), once the fixes of this batch are in: does it do too
  much, and is it built in a hacky way? Measured that day: 9,622 lines of main code, 41% of them in `InstalledSink.kt`
  (2,385 lines, 143 functions) and `Logger.kt` (1,588). Asks: which promises cost the most code (going on after a full
  stack or heap first), what could go, what a simpler core would look like. No code changes; cuts go to the owner.
  The owner's idea to judge (2026-12-28): one sealed state per sink and actions that move it (`onAction`), in place of
  the 42 separate mutable fields at the top of `InstalledSink`, as most of the races were between those. `Life` in
  `SinkLife.kt` already works so for a sink's life; batch, retry, close and the counts do not. To answer: who owns the
  state while a call into the sink hangs, how `flush` runs it on JS where no thread waits, and what a full heap costs.
  A deslop pass (2026-12-28, ten small commits, merged) answered part of it and left six proposals for the audit to
  judge, none built. Its answers: the lock owns the state, as the stall watch has to act while the worker hangs, so no
  actor; on JS the caller runs the same transitions; a new state is built first and stored in one assignment. Several
  small states, not one for the sink, as the counters change on every write.
  - P1 the close: `closeRequest`, `runningClose` and `finalOutcome` as `None | Asked | Running | Ended`. A probe over
    the JVM tests (1.75 million looks) never saw asked and running together; ended beside either does occur.
  - P2 the batch in hand: `retryWaiting`, `takenFromRetry`, `EntryQueue.taken` and five `var`s of `Batch` as
    `Nothing | Trying | AwaitingRetry`. Costs most: `EntryQueue.settle` clears `taken` without the lock for speed, so
    `:logger-benchmark` before and after.
  - P3 the loss counts: about 15 fields into a `LossLedger` that shares the sink's lock; the largest cut in file size.
    What runs on a full stack (`countFailed`, `addWithoutRoom`) stays where it is.
  - P4 the stall watch: `stallWatch` and `callStarts` into `Life.Running.Draining`, as they mean something only there.
  - P5 `InstalledSink.Wait`: `giveUp` and `isCutOff` as `Open | CutOff | GaveUp`.
  - P6 the kind of sink: `batches`, `suspending` and `writeStep` as one sealed type. The pass itself doubts this one.
  - Its order: P1 and P5 as a trial, then P4, P3, P2.
  **The audit ran** (2026-12-28, Fable, read only, no test run by it). Verdict: too much, yes; the workmanship is
  not hacky, but the inside of `InstalledSink` is patch on patch, as six parties change one sink's state under two
  locks and every statement may fail on a full stack or heap. The three apps here that use it (echo, Enigma, kortex)
  use `Log`, `configure`, `StderrSink`, `LogFormat` and `TestSink` only (checked by grep). Cuts by its ranking, each
  for the owner to decide, lines as its own estimates:
  - [ ] A1 going on after a full stack or heap: 1,500 to 1,900 lines, 100 to 294 tests, 47% of the JVM test time,
    `failAt` at 35 places in main code. No logger it read promises this (Logback, Log4j2, Kermit, Napier, Rust, Go).
    Owner (2026-12-28): a log call that runs out of stack or memory drops its line, nothing is thrown, and the next
    call that has room works again. So no pass through of the VM's error, and no more than that either: what the
    machinery adds beyond it (exact counts of such losses, a worker replaced halfway, all classes loaded ahead of
    the first use) was asked as A1b.
    **A1b: the rule and the count** (owner, 2026-12-28). A line dropped for lack of stack or memory is counted;
    nothing else of the machinery is promised: no worker replaced halfway (the next call with room restarts it), no
    loading ahead of the first use (the docs say to use `Log` once at startup). The count is one plain field bumped
    where the log call catches, which needs no call and no memory. Not built yet; A2 and A3 are decided first.
    Owner, same day: never silently. Once there is room again the logger writes its own line into the sinks that
    says how many lines were dropped for lack of stack or memory, as it does for a full queue, and the count shows in
    the sink's health and in what flush and close return. The count is the fallback where that line cannot be
    written either.
  - [ ] A2 the life of a removed sink (drain in the background, add back with its queue, abandon, stall watch): 900
    to 1,200 lines.
    **A2: A** (owner, 2026-12-28). A removed sink takes no new entries, writes what it holds within a timeout and
    then closes itself; its handle is dead, and the same sink added back starts fresh. No adding back with the old
    queue, no `draining` and `abandoned` lists.
    **A2b: A** (owner, 2026-12-28). `configure` returns at once and the sink finishes on its own worker; when the
    timeout ends first, the logger lets go of it and reports once how many lines were lost. The same on every target.
  - [ ] A3 exact loss books (drops by cause, pending against lost per close, tables by name): 600 to 800 lines.
    **A3: A** (owner, 2026-12-28). One count per sink and cause, the `Map<DropCause, Long>` that `health` already
    shows, and the warning line, `flush` and `close` all read it. Gone: the split of a close into gave up and timed
    out, the counts since the last report, and losses remembered for sinks removed earlier (reported once as they
    close). Inside, one counter per cause that needs no memory to bump; the map is built when someone reads it.
  - **A4: it stays** (owner, 2026-12-28: "keep a http sink"). kern ships no HTTP sink and has no Ktor dependency;
    `SuspendingSink` is the hook for one. 
    **A4b: A** (owner, 2026-12-28). A blocking `flush` or `close` on JS and Wasm starts no send; it reports those
    entries as still queued, and `awaitFlushed` and `awaitClosed` wait for them.
  - [ ] A4 `SuspendingSink` out of the core: 500 to 600. A5 close extras (`idle`, closes from inside a sink, joined
    requests, `once`): 400 to 500. **A5a: A** (owner, 2026-12-28): `idle` goes from all six calls; one timeout
    per call, and a slow sink is closed first by its own `close(timeout)`, which stays. **A5b: refused** (owner, same day, replacing a first
    answer that kept today's rule): a `flush`, `close`, `awaitFlushed` or `awaitClosed` called from inside a sink's
    `write`, `close()` or function returns a typed error at once and closes nothing; one mark per thread tells. A
    sink is a destination, and closing is the program's call. So no ring of sinks can form, and the sets of callers
    carried through closes go. Logging from a sink stays as it is. **A5c: A** (owner, same day): a sink that is closed
    stays closed until something is written to it; a close that finds it closing waits for that close, one that
    finds it closed returns the remembered result. Its `close()` runs once after the last write, not at every call.
    **A6** (owner, 2026-12-28): "we remove the internal need for mutablestateflow. but provide a flow for outsiders
    to listen to it". So the logger's own logic reads only its own state (no `publishedHealth.value` inside, no flow
    to wait for a close), and the flows are outputs, set after the lock is released. `Published` goes. Taken as: the
    public type stays `StateFlow`, on the library's `MutableStateFlow` used for output alone.
    **Not asked, as earlier decisions cover them:** A7 the waiting for Node's pipes stays (W2, 2026-12-23); its
    other half went with A4b. A8 follows from A3: the warning reads the counters. A10 `Rejected(entries)` stays (W3b,
    2026-12-24). A11 `holdUntilConfigured` stays, cheap on a simple core.
    **A9: A** (owner, 2026-12-28): a `fields { }` block runs on each thread that logs, at the same time; no log call
    waits for another, and a block that is not thread safe is the caller's bug. The 100 ms, the list of waiters and
    the rule for a block that hangs go.
    **All eleven are decided. Nothing of it is built yet.**
    **A1c: A** (owner, 2026-12-28), found while building: on JS the `catch` that counts a drop is itself a call and
    finds no room in the last frames of a full stack (measured on Node.js: 13 to 16 of each full stack neither
    written, counted nor thrown). There the catch bumps a counter that needs no call, and health, flush and close add
    it in later. Never thrown, never silent. On Wasm the engine's error cannot be caught at all.
    **Built** (2026-12-29, on `dev` since `da7e2f88`): six reviewed tasks and three finish waves. Main code of
    `logger` 9,629 to about 8,800 lines; one immutable state per sink with a pure step. What is left is the item
    "Logger core, left after the rebuild" below.
    A6 own `StateFlow`s: 350. A7 Node pipe tracking and the blocking flush that
    starts sends on JS: 300. A8 gap entries made simple: 600. A9 `fields` without waits across threads: 180.
    A10 `Rejected(entries)`: 150. A11 `holdUntilConfigured`: 200.
  - On P1 to P6: the close, the batch in hand and the life are one state, not three, since keeping them apart keeps
    the epoch counters (`abandons`, `wakes`, `removals`); P4 and P5 agreed, P3 only after A3, P6 no (those are
    `val`s, no state). Decide A1 to A3 first, as they delete most of the fields the states would rearrange.
  - Its sketch of a simpler core: one `Phase` per sink replaced whole under one lock by a pure `next(core, action)`,
    where a late answer for a call the state has left changes nothing. Its guess: 2,500 to 3,000 main lines.
- [ ] **Logger core, left after the rebuild** (2026-12-29; found by the reviews of branch `logger-core`, each by
  reading unless it says measured or run).
  - [x] **Decided, B1 (2026-12-29): keep the own threads**, with `PoolStackOverflowJvmTest` as their reason
    (merged) and the KDoc reworded. Was: the logger's own daemon threads on the JVM (`SinkThreads.jvmAndroid.kt`, 173 lines)
    replaced `Dispatchers.IO.limitedParallelism(1)`. The reason given, a dispatch on a full stack breaking that pool
    for the whole app, was not reproduced by the reviewer and has no test. Prove it with a test and keep them, keep
    them as they are, or go back to the shared pool. Waiting on it: new threads inherit thread locals and priority; a
    mark left set on a pooled thread after a full heap sends its later reports to standard error. Also with it: every caller that waits in a flush or close can start a
    thread of its own (`Waiter.add`, `SinkThread.run`), which then idles up to 10 s; only one stays serving, but
    nothing bounds the peak below the number of callers (277 for 1,000 flushes on Windows CI, 54 on Linux here).
    **Evidence (2026-12-29, branch `b1-sink-threads`, `83773fb4`, not merged):** reproduced for a full stack on
    coroutines 1.11.0 and all 9 JDKs here. `LockFreeTaskQueueCore.addLast` moves the tail, then stores the task by a
    call; where that call overflows, the slot stays empty, threads spin on it until more tasks come, and then nothing
    queued on that pool runs. Bare dispatches broke the pool in 78 of 144 JVMs (JIT) and 131 of 144 (`-Xint`); real
    log calls with sinks on the shared pool in 42 of 45 and 45 of 45, with own threads in 0 of 90; 0 of 72 once the
    dispatch path was compiled. Not reproduced for a full heap as worded (0 of 144), though there a sink on the
    shared pool went silent in 6 of 96 runs, 0 of 96 with own threads. `PoolStackOverflowJvmTest` pins both sides in
    about 7 s. The one line fails 8 tests of the logger's promises; a stack check before the shared pool fails 2.
    The shared pool does not bound the peak of waiting callers either. The KDoc of `SinkDispatcher` needs its
    "spinning for ever" and its heap half reworded. Android, Windows and macOS not covered.
  - [ ] **Planned (owner, 2026-12-29): the app can pass where sinks run.** The logger runs on threads of its own by
    default on every platform that has threads, and a public `dispatcher` in `Logger.configure` replaces it. To
    design: a `CoroutineDispatcher` only, no whole context (a `Job` or handler in it would tangle with the logger's
    shutdown and reports); a passed pool is narrowed with `limitedParallelism(1)` for the order of entries; a passed
    dispatcher loses the full-stack promise and the docs say so; native runs on `Dispatchers.IO.limitedParallelism(1)`
    today (`Blocking.native.kt:8`), so own threads there are new code (whether a stack overflow can be caught there
    at all is unchecked). The seam is `SinkTerms.dispatchers`, internal. Still open from B1: new threads inherit
    thread locals and priority; no bound on the peak of threads of
    waiting callers.
    - [ ] **Before that parameter ships:** a dispatcher that queues a task and then throws can still give two sends at
      once where that hits a later resumption (the start of a send is safe). `Dispatchers.Default` can do so where it
      cannot start a thread, so a contract alone does not do. Each refused send that runs all the same also reports
      a `CoroutinesInternalError` as "a task of the logger failed" (`SinkRunner.noting`).
  - **CI of `08d23353`** (steps 6 and 7; Windows green, Linux and macOS red), three causes:
    - [x] `DroppedFrameJvmTest` on the ARM JVM: a line is written and counted as lost too. Not of ARM: 2 of 36 programs
      with JDK 25 on x64, 0 of 12 with JDK 17. It is the "one too high" that L1 accepts, which this program does not
      allow yet. **L5 decided: B** (2027-01-01, the owner): the logger counts
      exactly, so a written line is never counted as lost, and the test stays as strict as it is. It
      changes what L1 accepted, for this case. Built: each log call has an `Owed`, two small arrays that say what it
      still counts, and the queue settles it in the step that takes the entry. Three new tests in `DroppedFrameJvmTest`
      end a chosen method and failed every time before. Designs and reviews: `~/.cache/kern-l1/l5/` (local). In CI of `d928ebf1` it failed all three JVM jobs (Linux, newest JDK,
      Windows) and nothing else did there.
    - [x] **L5 decided again: C** (2027-01-01, the owner: "either the count is correct or not, an approx count is not
      useful"). It replaces B, and L1's "one too high". Entries lost because the stack or the memory is full are not
      counted: the sink reports only that lines were lost for that reason. Entries dropped by a full queue keep their
      exact count; where a full stack or heap may have broken that count, the report gives no number. As before: the
      line is dropped, the next one with room works, the logger never hangs, its worker survives. The recovery code for
      exact counts goes. First a list of what can be deleted, for the owner to see, then the code. Other loggers, read
      in source: none counts these losses exactly; Log4j2 has one catch (`AbstractLogger.tryLogMessage`) and goes on.
      **L7 decided: A** (2027-01-02, the owner saw the list): the exact number of a full queue stays, with the note "and
      may have lost more, as the stack or the memory was full" (`no_room=true`), for the sinks that take the lost
      line's level. A note can come though the sink lost nothing. No number only where the counting itself broke. The
      rest as the plan picks: a broken count stays unknown until the sink is removed, `count` and `dropped` are
      nullable, a held line may be written twice as in L4, a sink's own failed `write` counts as `FAILED`, and
      `TimedOut(pending)` keeps its number. Plan: `~/.cache/kern-l1/l5/l5-c-plan.md` (local). Built and
      reviewed twice (2027-01-02). As fast as before (JVM, 16 runs each: within 0.5 %, a dropped line +1.4 %), and no
      shorter: about 290 lines went and as many came. Bugs found with it: a written line counted as lost where the
      memory ran out right after the write; classes that first load on a full heap stay broken, so the logger loads
      them as it is configured (`LateClassesJvmTest` lists the rest).
      - [ ] A sink already closed when a log call finds no room says nothing. Telling would cost every log call.
      - [ ] The table of calls in `logger/docs/full-memory.md` still has the numbers of the build before.
      - [ ] `terminal`: where the first use of `defaultTerminal()` hits a full heap, its class is broken for good: the
        logger's own reports on standard error are lost, and each line of a console sink counts as `FAILED`. It could
        load ahead if it read `System.in` only at the first read. Found by reading (2027-01-02).
    - [x] **L6, decided by the owner (2027-01-01): every feature stays, the bugs get fixed.** No smaller logger, no move
      to Kermit. Four independent reads came before it: kern is ahead for native command line tools, Kermit for phone
      apps, Logback for JVM services.
    - [ ] What holds the logger back, seen in source (2027-01-01). Fixed: a long line was
      cut off by logcat (about 4,050 bytes, for `WTF` or many bytes per character) and by the unified log (1,008 bytes,
      measured on macOS 15); both get it in pieces. Missing, for the owner to choose from: Crashlytics, use from Swift, stripped calls,
      download size and minSdk 26 on phones; `FileSink` on the JVM without JDK 22 and on Windows, rolling by time,
      compression, settings from a file, a hook that closes at exit, the caller's line on the JVM.
    - [ ] Wanted by the owner (2027-01-01): a Crashlytics sink as a module of its own, for Android and iOS, and a logger
      that works well in iOS apps, from Swift too. Check that no platform log cuts an entry off.
      **C1 decided** (2027-01-01, the owner): the crash screen comes first, Crashlytics waits until an app needs it. Then
      most likely as CrashKiOS does it: Google's classes looked up at run time (`NSClassFromString`), no Swift to copy.
      Research: `handoff/crashlytics/research.md`. The crash screen is the next item.
    - [x] **A crash screen with a restart button** (owner, 2027-01-01): `kern:crash-screen`, a module of its own for
      Android, desktop, iOS, native macOS and web. Design: `docs/superpowers/specs/2027-01-01-crash-screen-design.md`.
      Left open in it:
      - [ ] Windows: Restart only for a packaged app started without arguments, as Java does not know them there.
        `GetCommandLineW` through FFM would give them.
      - [x] Desktop: where Restart fails to start the app, the report stays for the next start, as on Android
        (`082a7676`).
      - [x] Windows: no report was saved, as `kern:fs` answers `Unsupported` there on the JVM. The JVM's
        `FileReportStore` uses `java.nio` now, on every system.
      - [ ] Web: an app that clears `localStorage` and `sessionStorage` at start and then crashes reloads without end.
      - [x] **C2 decided: A** (2027-01-02, the owner), done as `CrashReport.crashedAt`: the report says
        when the app crashed, on a line of its own after "at ...", on the screen and in the copied text:
        `on 2027-01-01T23:10:04.512+01:00`, the local time in the format of a `LogFormat.TEXT` line.
      - [ ] A save that the end of the process cut off leaves a file that can hold log lines: on the desktop until the
        next report is dismissed, on Android and Apple for good, as `kern:fs` names it `.crash.json.<uuid>.tmp`.
      - [ ] Not tried: Restart from an AppImage, a minified Android app. A production web bundle works (JS and wasmJs in
        Chromium, 2027-01-01): report, Restart, Copy, and "Not copied" over plain HTTP.
    - [ ] Left in `EntryQueue` where a full heap ends a step (found by reading, 2027-01-01; the first needs two such
      breaks, the others are older than L5):
      - [x] `callers.remove` left a null head: a call behind it never got room. The line is linked by hand now
        (`EntryQueueJvmTest`, seen failing before).
      - [x] The oldest entry left its line ahead of `waiting` and the count (`DroppedQueueFrameJvmTest`).
      - [x] `drain`: the count is written in the step that empties the queue. Found by reading, never reproduced.
      - [x] A break between `leave` and `unpark`: a waiting call looks for itself once a second (seen failing before).
      - [x] `takeDropped` has the hole `drain` had: a break there makes the count null now, as one in `drain` does
        (`EntryQueueTest`).
    - [x] `NoRoom*JsTest` in Chromium: 21 to 30 calls refused, at most 20 allowed, 12 to 18 before. V8 inlined the look at
      the tag's level into `log.i`, whose frame grew from 640 to 904 bytes. It is in `buildAndSend` now.
    - [x] `FullStackHostNodeTest` on Node: the test waited 20 ms, while tasks that other tests had left in the shared
      dispatcher ran first. The line came late and was not lost (5 of 56 runs under load, 0 with a wait for it).
    - [x] Found with it: a taken log call on JS took 864 ns instead of 507, as each call of a burst read the clock for a
      wake that is overdue. Without threads every 16th looks now.
    - [ ] `NoRoomEvenJsTest` "every entry given to the logger itself..." counted one too many (77 for 76) once each at the
      Node stack sizes 616 and 856, not at the default. Not looked into; perhaps the accepted "one too high" again.
  - [ ] **`DroppedFrameJvmTest` past its 90 s on slow runners, fixed in the test (`dae96522`), to be seen in CI.**
    macOS (`aae7972d`) showed a slow runner and no hang: its wakes still rose, as each of 24,000 parks of 20
    microseconds took 5 to 11 ms. The program now waits for its worker without a timer, in 8 rounds, and ends a
    method as often as before. With late timers on 3 cores 11 s; the old one was in its second of three rounds at
    92 s. The one timeout on Windows (run 52502704553) is likely the same, not proven.
  - [x] **First macOS results for the rebuilt core** (2026-12-29, runs 52502704663 and the one on `8794b802`): no
    logger defect, every failure a test that assumed more cores, punctual timers or Linux's thread limit (the runner:
    3 cores, 7 GB, timers about 90 ms late, 2048 threads per process). Fixed in the tests: removed sinks in
    `ThreadedTest` get 20 s to drain and not 500 ms; `ManyStacksJsTest` with 9 and 17 sinks runs in thirds; a blocked
    collector has a gate per flow; `EarlyTimeoutProgram` stops a stack once it has room; `SinkThreadsJvmTest` peaks
    near 1,030 threads and counts only dispatches cut off inside the dispatcher; `LateWarningTest` ends its send
    without a timer. New tests from the review: `SinkRunnerSendTest` "a close whose time a warning took tells of the
    batch it then dropped", `NoRoomJvmTest` "a wait that a full stack cuts short has no answer" (the `isCutShort`
    check in `SinkWait.kt` was pinned by none). On `8794b802` iOS, tvOS, macosArm64 and Node.js on macOS are green;
    the JVM job is green on `aae7972d` but for `DroppedFrameJvmTest` (below).
  - [x] `ThreadedTest` "every entry logged while the sink list changes..." did not end in 60 s on Windows native CI
    (`df530d7c`). Most likely the test's cost: its swapper had no bound, removed sinks piled up (721 open) and each
    swap waited behind them for `Logger.lock`; under load here one phase took 61 s, and no hang showed in about 3,900
    runs. At most 8 now drain at once, and a failure says where it stood.
  - [ ] Seen with it: on native a removed sink whose write hangs holds two `Dispatchers.IO` threads (worker and
    deadline watch), so about 1,000 of them fill the pool the app shares; for the planned dispatcher of the app.
  - [ ] Windows JVM CI (`83bf05bb`, run 52549639069): child programs that fill their stack ended with `0xC00000FD`
    (Windows' stack overflow, before Java threw its own) in `NoRoomJvmTest`, `ColdStackOverflowJvmTest` and
    `NewProcessJvmTest`; same image and JDKs as the green run before, only test code changed. The rerun of the
    same commit passed, so it goes with the machine or chance; the job now prints its processor.
  - [ ] `ManyStacksJsTest` leaves its sinks ending for the next test: in WebKit the first test after it takes 10 to
    11 s, and one with a 5 s wait placed there would fail as `NoRoomJsTest` did in CI (fixed there, `179531b9`).
  - [x] **H2, decided (owner, 2026-12-29): the slower call to a sink that does nothing stays.** It is the objects the
    immutable state makes per step (`drain` 695 against 1207 bytes an entry). Measured again on a nearly idle machine
    (load 2 to 6 on 32 threads), JDK 25, before the rebuild and `9b461dfe` in turns, mean of three rounds in ns:
    `logCallWithoutFields` no-op 186 against 215 (medians 186 and 202), file text 89 against 83, file JSON 86 against
    84; `logCallWithFixedFields` no-op 198 against 215, file text 93 against 89, file JSON 93 against 89;
    `logCallSixteenThreads` -11 to +8 %, within its noise.
  - [ ] Mutable state still beside the core, the next cut: `SinkBooks.again` (belongs on the call), `gatherEnd` and
    `urgentUpTo` (a phase the state does not know; `gatherEnd` is stale after a close out of time and costs one batch
    its gathering), `EntryQueue.taken` with the mutable `Batch`, `Delivery`'s `atEnd`/`unfinished`/`ended`; the
    worker's four fields as one sealed state; `isAnyBehind`, `unsettled`, `isRetired`, `unfinished` as one. Split
    `Logger.kt` (1,174 lines): the hold into its own class first, then the config change. Move report wording and wait
    building out of `SinkBooks.kt`.
  - [ ] A replay that replaces a broken worker calls `job.cancel()` under `Logger.lock`; an app's
    `invokeOnCancellation` handler or `Unconfined` coroutine of a suspended send can run there and deadlock with a
    `configure` (`SinkRunner.kt`, the worker's replacement; needs a refused thread in a narrow window). End the old
    worker in a task while a replay runs.
  - [ ] Full heap on the JVM, where a method can end without its `catch`: news taken for telling is lost, so a
    waiting flush or close answers only at its deadline and a removed sink's `state` may never show its end
    (`SinkBooks`, the telling of news); `isReplaying` can stay set until the next hold ends.
  - [x] **H1, built (2026-12-29, `a87b20b7`, `da7aea97`): a sink goes on after a full heap lost one of its sends.**
    `withContext` (coroutines 1.11.0) runs out of memory as it starts, already attached to the `withTimeoutOrNull`
    around it, which then waits for ever. The send notes it, and the worker is replaced once its piece ends; the batch
    fails as `onFailure` says, and nothing goes out twice. The same for the wait while a batch gathers, the pause
    before a retry, and a warning before a close. Eight suspending sinks per JVM: 28 of 200 runs silent before, 0 of
    200 after. Reviewed twice. Left of it:
    - [ ] Two failures in a row at one close (a lost warning, then no room at the close itself) end a removal as
      `Done.Closed` though `close()` was never called; `Abandoned` would be true. Very rare.
    - [ ] A worker that breaks after its sink was let go of is not replaced: that sink's `close()` never runs and the
      same object cannot be added again. Older than this.
    - A send lost once the sink's own code has begun still leaves the sink silent; the docs say so.
  - [x] `NoRoomOddJsTest` "an entry of a hold counts once however little stack the flush that ends it found" passed
    Mocha's 2 s on macOS CI (`9e9e5250`). `testLogger()` copied a map of every logger made so far; changed in place
    (`5525f65c`), and the full stacks are split over more tests with the same stacks in total (`5ebb7dd4`).
    Green on macOS on `aae7972d`.
  - [ ] A removal without time after a worker died reports `CLOSED`, not `FAILED` (counted, wrong cause).
  - [ ] Tests to add: branches of the step function not pinned (a batch taken during a call, a drop after an expired
    close, `Rejected` in a close); several threads out of room at once; S1 on Android; the `try` in `Waiter.resume`;
    the queue's break-off tests on Wasm. Tests that rest on 20 ms.
  - [ ] A wake of a sink's worker that a full JVM heap ends without its `catch` is noted as lost since `e538e81c`
    (CI on arm64 and Windows found it). Without a test of their own: the report of a throw that reaches no block's
    `catch` (`reportThrow`), and the wake after a wait for room (provoked 3 of 86 on the old code with JIT flags that
    name private methods, 0 of 160 after; too rare for a test).
  - [ ] Small: `Waiter.awaitEnded` takes a list for one job; `FullStack` and `Sent` twice in `stdioMain` and
    `wasmJsMain`; `FileAppender`'s flags and two test-only counters, and `forkRootScopes` in `logger-sentry` (both
    older than the rebuild); the KDoc of `state` should say a `close` can return a moment before `state` shows it.
  - [ ] Not run: WebKit (the full-stack tests and `InternalError` handling were fixed for Firefox, WebKit is assumed
    to throw `RangeError`); the beacon recipe of `shutdown.md` in a real browser; Apple, Windows, Android devices
    (CI).
  - Known and documented, no work: on JS a log call's own first frame, a function's first call, and
    `awaitFlushed`/`awaitClosed` can throw the engine's error on a full stack; Wasm cannot catch a full stack.
- [x] **The gate reported green over a failed test** (found 2026-12-29, reproduced): with `allTests` in the build the
  Kotlin Gradle plugin sets `ignoreFailures` on the test tasks it covers, so a failed test task succeeded, went into
  the build cache and came back `FROM-CACHE` with exit 0. Fixed for every module by
  `kotlin.tests.individualTaskReports=true` in `gradle.properties` (the merged HTML report goes; a `check` without
  `--continue` now stops at the first failing test task). A local build cache filled before that may still hold such
  results: one run with `--no-build-cache --rerun-tasks` settles a doubt.
- [ ] Not checked yet: the native hang when a handler and `main` both call `exit` (`while-a-request-is-handled.md` names
  it), and `sift foo dir >&-` exiting 0 on the JVM but 2 natively.

**macOS JVM job of `8b70eca5` (run 52195244387): the first on a Mac since `fs` came there.** 11 tests fail, on both JDKs.

- [ ] `FileSinkLoadingJvmTest`: on macOS a `FileSink` loads classes after it was made, so a full heap could break it.
- [ ] The other ten, all in `fs`, rested on Linux in the test itself. Changed 2026-12-29 (`9a61e8e1` to `c1b8add3`,
  tests only, all green on a Mac on `aae7972d`): six check their promise on macOS (descriptors found by `fstat`, sockets bound
  through a short link as macOS takes 104 bytes, `ReadOnly` for `/`, the config folder under a scratch `user.home`, a
  new test that shuts the folder after the JVM started), four are skipped there by `assumeTrue` (`unshare`, `statx`,
  two names not in UTF-8).
  - [ ] Three tests still report a pass on macOS without checking (`return println(ONLY_UTF8_NAMES)` in
    `NonUtf8NameJvmTest` and `ReadmeSnippetsJvmTest`).
  - [ ] `env`: the `workingDirectory()` KDoc and `env/README.md` say that below a folder that may not be searched
    `getcwd` names the folder the process started in; on macOS `getcwd` failed there in CI.
  - The old `GettingStartedJvmTest` wrote `settings.toml` into the real `~/Library/Application Support/myapp` on a
    Mac, as `HOME` does not move the JVM's home; fixed with `-Duser.home`.

- **W2: A** (2026-12-23). On Node `awaitFlushed` and `awaitClosed` wait until Node has handed the lines over, up to their
  timeout, then `TimedOut`. `flush` and `close` stay, with the limit documented. Built
  (`2a45132a`) and reviewed. A line Node fails to write is lost even under `Retry`, as its write had returned `Ok`.
- **W3: A** (2026-12-23). `SinkError.Rejected(error)`: the lines of that call are dropped and counted, under `Retry` too,
  and the next go out at once. Built and reviewed. Two questions came out of it:
  - **W3b: A** (2026-12-24). `SinkError.Rejected(error, entries = null)`: with `entries` only those of the call are lost
    and counted, the others count as written. Built and reviewed.
  - **W3c: A** (2026-12-24). Where `sendsHere` is false, `SentrySink` returns `Rejected(NotEnabled)`, so `Retry` waits for
    nothing. Built and reviewed.
- **W4: A** (2026-12-23). No new API; `sinks.md` shows `installed.close(Duration.ZERO)` before the removal. Such a close
  first tried to send once or twice more; since `b7493cc8` it writes nothing that was queued. Done.
- **W5: A** (2026-12-24). `DropPolicy.Wait` waits on an interrupted thread too, up to `max`, and the thread keeps its
  interrupt. Built and reviewed.
- **W6: A** (2026-12-24). `LoggerConfig(sinks, onReport = ...)` gets typed reports in place of standard error (a sink
  failed, a sink drops entries, something threw). Without it, standard error as now. If the function throws, the logger
  prints both. Built and reviewed.
- **W7: A** (2026-12-24). `logger-slf4j` adds the calling thread's name as the field `thread`. One from the `MDC`, a
  marker or the call wins. Your own `Log` lines stay without. Built and reviewed.
- **W8: A** (2026-12-24). `SinkFailure.Retry(backoff, atMost = null)`: with `atMost` the pause doubles up to it, each
  shortened by up to a quarter at random. An answered call, a flush, a close and a removal start it over. Built and
  reviewed.
- **W9: the owner's own idea** (2026-12-24, in place of colouring every format). `LogFormat.render` returns a
  `CharSequence`, so a format may return `Styled` text; a `String` stays plain. `LogLevel.style` is public and `logger`
  has `terminal` as `api`. Built and reviewed.
- **W10: no `child`** (2026-12-24). One logger per class with one tag is the usual way; `Log.tag("scan.walk")` is there.
  The README's "a class with several tags" is reworded. Done.

Still open:

- Settled, no question: the burst loss of `FileSink` (L4, L5 and the `Wait` recipe in the README), `fields { }` on one
  thread at a time (the fixed form), U+202E (L8).
- To build without asking:
  - `shutdown.md`, "On JS and Wasm": correct the sentence on a full pipe on Node, with W2.

### After that

- **First, once the handoff is done** (owner, 2026-12-23): publish `dev` with `publishToMavenLocal`, then message the
  Claude session in `~/Projects/klap` that kern changed and klap should adopt it, with a list of what changed for klap.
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
- **Closed:** the 31 failures left in run 50854078307; the job is green in runs 51310688433 and 51342759835. 16 of them
  pass because the tests expect `Denied` there: a file kern holds open cannot be moved or deleted (the limit above).

### JS and wasmJs on Node

- **Open: the Wasm tooling's install sometimes lacks `kotlin-web-helpers`** on Windows (runs 51788074418 and 51797786712,
  2026-12-25; green between them): every `wasmJsTestBundleAsEsm` fails, though `kotlinWasmToolingSetup` passed. Refuted:
  that it overlaps `kotlinNpmInstall`; yarn's `--mutex network` holds (tried on Linux, 1.22.22 on Node.js 26.15), and an
  install from a filled cache takes half a second. The job now keeps `build/npm-installs.txt`: read it at the next failure.
  Read (runs 52263212892 and 52268443160, 2026-12-28, both of the day's runs): the tooling folder
  `.kotlin/kotlin-npm-tooling/yarn/8bda5c24…` held no file at all under `node_modules`, while `build/js` was whole
  (5,071 files, finished). So the install is not cut short: it leaves nothing, and the task still passes.
  **Cause found** (2026-12-28, reproduced on Linux by an agent, with yarn alone and through the plugin): a yarn 1.x
  that waits for another one on `--mutex network`, which the Kotlin plugin always passes, exits 0 after 60 to 90
  seconds without installing; Node's HTTP server drops the idle connection the wait rests on (KT-92901, yarn issue
  8960). In the four red runs `kotlinNpmInstall` took 83 to 108 s, in nine green ones 21 to 57 s. Any target can hit
  it. Fix in the root build: a build service that runs one yarn task at a time, and a check that fails a yarn task
  which left no `.yarn-integrity`. Remove both once kern is on a Kotlin with the fix (the agent read it in
  2.5.20-Beta1: `--mutex file`).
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

- **Local publish, found 2026-12-28 while publishing for kotoml:**
  - [x] `-Pkern.linuxArm64Target=true` broke `publishToMavenLocal`, and with it `release.yml`: "Circular dependency",
    `:fs:commonizeCInterop`. `fs`'s own tests had a cinterop for both Linux targets and use `fs-test`, which needs `fs`.
    The helper is in `test-support` now (2027-01-01), and Linux CI repeats the dry run with every target on.
  - A publish without the opt-in flags rewrites the root `.module` of fs, dirs and terminal without the Apple and
    mingw variants, so a consumer that targets them stops resolving. The publish needs
    `-Pkern.appleTargets=true -Pkern.mingwTarget=true`; a plain `publishToMavenLocal` should say so or do it.
  - `fs` on macosArm64 has a C binding that cannot be cross-compiled from Linux, so a Linux publish skips it, but the
    root `.module` still names the variant and Maven Local keeps the klib of 2026-11-25. A consumer compiling for
    macosArm64 gets the old fs without a warning. Either leave the variant out where it was not built, or publish
    from a Mac.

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
- `ZoneLookupError` has one case left, `OutOfRange` (only `Instant.toLocalDateTime(zone)` returns it): a better name
  before 1.0.
- `time`'s Android device test (`./gradlew :time:atdApi30AndroidDeviceTest -PkmpDeviceTests=true`) runs by hand only;
  it proves the bundled table loads from an APK. Passed once on 2026-12-22.
- [x] `shellQuoted()` returns a plain word at once (32fa4ddb, asked for by klap): `src/main/App.kt` takes 6 ns instead of
  64 on the JVM, 0.15 us instead of 2.3 in a Linux debug build. klap may drop its own way out once it is published.
- [ ] **GraalVM Native Image:** a JVM app that uses kern should build and run as a native image (owner, 2026-12-27;
  kotoml would probably want it).
  - `env`, `exec`, `fs`, `fs-coroutines` and `socket` call C through `java.lang.foreign`. Native Image needs each call's
    signature, and whether it captures `errno`, under `foreign` in a `reachability-metadata.json`; kern ships none. Its
    docs: https://www.graalvm.org/dev/reference-manual/native-image/native-code-interoperability/ffm-api/
  - They list Linux x64, Windows x64 and macOS arm64 only, so check Linux arm64. Shared arenas need an experimental
    flag, but only a test of `exec` uses one.
  - Start with what kotoml uses: `result`, `fuzzy`, `terminal`, `dirs`, `fs`. Its own program is built with
    Kotlin/Native already, so this is for JVM apps that use its library.
  - `env` and `terminal` first, as every klap app depends on them (klap's todo item 236). `env` calls `getcwd` only
    where `/proc` does not answer, and by reflection (`ForeignGetcwd.kt`), so it needs `reflection` entries too.
    `terminal` needs no entry for `Console.isTerminal`: its arguments are constant, so the image finds it as it is built
    (klap, 8 cases in a pty equal to the JVM, 0.7.0). Its `isatty` fallback came later and looks classes up by computed
    names (`StreamProbes.kt`), which does fail in an image, so it needs its entries. `host` does neither.
  - **klap tried it** (2026-12-28, kern 0.7.0, Linux x64, GraalVM CE 25.6.5.1; not rerun here). Report in the klap
    repository: `.superpowers/specs/2026-12-28-236-graalvm-native-image.md`; the probe and its metadata (`env` complete, `fs`
    outdated) in `.superpowers/specs/2026-12-28-graal-probe-metadata/example/graal-probe/` there.
    - [ ] `fs`: every call fails in an image, since its C calls are not registered. With `foreign.downcalls` in a
      `reachability-metadata.json` in the jar a file read works, and its `errno` errors too. That took 14 descriptors; the
      other calls are not recorded.
    - [ ] `fs` then answers `NativeAccessDenied`, the wrong reason: the image throws a `LinkageError` for a call that is
      not registered (`FfmFiles.kt:46`).
      klap again (2026-12-28, not rerun here): the message names `--enable-native-access`, and the flag alone does
      not help there. A fresh tracing run gives the same 14 downcalls for a readable file, a missing one and a
      directory, and none for stdin alone. The list depends on the platform (C `long` differs), so the metadata kern
      ships needs one set per platform.
      klap again (2026-12-29, GraalVM CE 25.6.5.1+2.1, Linux x64, not rerun here): the 0.7.0 published to Maven Local
      on 2026-12-28 23:47 makes 28 kinds of downcalls to read a file, the build before it 14. An image built with
      metadata for the old 14 fails every file read with "native access is not enabled". So a consumer's own list
      breaks with every change of the calls `fs` binds: the metadata has to ship in the `fs-jvm` jar
      (`META-INF/native-image`), before 0.7.0 is released. klap's list, for the calls its read makes only:
      `example/graal-image/src/main/resources/META-INF/native-image/com.fromwau.kern/fs-jvm/reachability-metadata.json`
      (klap, local `dev`, `ee260f6`).
      kotoml again (2026-12-29, GraalVM CE 25.6.5.1, kern 0.7.0 from Maven Local, Linux, not rerun here): its CLI needs
      29 downcalls, klap's 14 read-only ones and 15 more that the tracing agent recorded over reads, `-i` writes (temp
      and rename, hard link with backup, read-only folder), `~`, a missing file, a folder, a trailing slash,
      permission denied and stdin; two of them are variadic. Its list, to start kern's own from:
      `~/Projects/kotoml/graal-image/src/main/resources/META-INF/native-image/com.fromwau.kern/fs-jvm/`
      (`reachability-metadata.json`, and `native-image.properties` with `--enable-native-access=ALL-UNNAMED`).
      `terminal` (isatty fallback) and `env` (`ForeignGetcwd`) make downcalls too, not reached on Linux there.
      Corrected by kotoml the same day: one entry was never traced and is dropped, so its list is exactly the 28 of
      klap's `ee260f6`. One list for kern to ship, not two.
      **Shipped for `fs`** (2026-12-29): `fs-jvm` carries
      `META-INF/native-image/com.fromwau.kern/fs-jvm/reachability-metadata.json`, 34 entries for the 44 C functions
      it binds (the traced 28 and 6 of macOS). All bindings are one internal enum, `Downcall`, and
      `NativeImageMetadataJvmTest` fails where the list and the code disagree or a binding is made outside it. An
      image with only this metadata ran `fs`'s write and link programs on Linux x64 (GraalVM CE 25.6.5.1); macOS and
      arm64 images not run. No `native-image.properties`: the flag is the app's to pass. klap and kotoml can drop
      their lists and keep the flag.
    - [x] `exec` 20 functions, `socket` 16 and `fs-coroutines` 8 (merged 4498b27a, 2026-12-31). A program over each gave
      in an image what it gives on the JVM (Linux x64, GraalVM CE 25): `run` with output, a failure code, a missing
      program and a timeout; listen, connect, write, read and `pair`; a watched text and a lock. Without the metadata
      the first two end with `MissingForeignRegistrationError`, and the third answers `NativeAccessDenied`. arm64 and
      static images not run. The programs are not in the repository.
    - [x] `terminal` 1 (merged 2026-12-31): in an image `isatty` answers as on the JVM, in a terminal and with piped streams;
      without it null, and Linux still knows by `/proc`. An image of `terminal` alone grows from 6.7 to 12.7 MB, one that
      uses `fs` too not at all (14.0 MB). A Mac image, where it matters, is not run.
    - [ ] `env` 2, bound by reflection, need `reflection` entries too. `fs` starts
      relative paths from `env`'s working directory, so a macOS image of an `fs` user meets `env`'s gap (it falls
      back to `user.dir`; with `--exact-reachability-metadata` a missing entry may come as an uncaught `Error`).
    - An unregistered call throws `org.graalvm.nativeimage.MissingForeignRegistrationError`, a `LinkageError`; the
      code could tell it by class name without a GraalVM dependency. For the `NativeUnavailable` question below.
    - [ ] `NativeUnavailable` should tell a call that is not registered in an image apart from native access that is
      not enabled (asked by klap, 2026-12-29; to decide).
    - [ ] `env`: `ForeignGetcwd` builds its class names at run time, which an image cannot resolve, so `user.dir` answers.
      Only where there is no `/proc`, so macOS (not run). The metadata for it is on the branch and worked on Linux.
    - [x] `env`: in a deleted folder `System.getProperty("user.dir")` throws a `java.lang.Error` in an image, uncaught.
      It is `Refused(Other, 0)` now, as the JDK does not say why. Run in an image on Linux x64 (GraalVM CE 25,
      2027-01-02), with the way without `/proc` called directly: before, the program ended with the error. An entry
      that is missing leads to `user.dir` too. A Mac image is not run.
    - [ ] A missing entry throws `MissingReflectionRegistrationError`, which is no `ReflectiveOperationException`. The
      tracing agent misses paths a run did not take, so write the entries from the code or catch `LinkageError` too.
    - `Args = --enable-native-access=ALL-UNNAMED` in `native-image.properties` silences the warning in an image. The calls
      add about 2.4 MB to every image; a `typeReached` condition may avoid that (not tried).
    - `terminal`'s lookup of `Console.isTerminal` works without an entry. `process`, `host`, `path`, `result`, `fuzzy` and
      `number` showed nothing wrong in the calls klap makes.
  - Done when a small program over each module runs as a native image in CI.

### Carried over from the first machine's `todo.md` (2026-12-23)

Its numbers, as the ledger and older commits use them. Closed or replaced since: 83, 90, 120, 143, 162, 165, 170 to 175;
172 (f), wasmtime on Windows opening files without `FILE_SHARE_DELETE`, is under "WASI on wasmtime" above.

- **176, every Kotlin target tested in CI.** Owner (2026-12-16): "all targets that kotlin offers we support. and need to
  be tested via CI". A target Kotlin deprecates is dropped in that upgrade.
  - Decided, Q1 A: an Apple device target counts as tested when CI links it and its simulator twin runs.
  - **Q2 decided** (2026-12-24), owner: "web targets are for every major browser engine. so chromium, gecko and (if we
    have time webkit and maybe even ladybird)". **Built**: `-Pkern.browsers=chromium,firefox,webkit` runs the JS and Wasm
    tests in them, through Kotlin's experimental Playwright DSL; off by default. CI has one Linux job per engine. A
    `...NodeTest` runs on Node.js only, a `...BrowserTest` in browsers only; `fs` and `fs-test` run only their test that a
    browser has no files. WebKit needs Ubuntu's libraries, so it runs in CI, not on Arch.
  - [ ] Ladybird (alpha since 2026-11-23) has WebDriver, but Playwright and so Kotlin's DSL do not drive it: it needs a
    runner of our own.
  - [ ] Kotlin's browser runner prints "Failed to load Kotlin ... tests entry point" and passes with the tests that loaded
    before, often none. `failWhereTestsDidNotLoad` in `KernTargets.kt` fails the task on that line. Report it to JetBrains.
  - **Q3 decided: A** (2026-12-25): a module leaves out a target only where nothing in it can work there; every other
    missing target is a gap. So `exec` leaves out iOS, tvOS, watchOS and WASI, `socket` leaves out WASI, `logger-slf4j`
    and `ffm` stay JVM and Android, and `logger-benchmark` is no library. `fork` and `execve` are missing in Kotlin's tvOS
    and watchOS bindings; that iOS's sandbox refuses them is not checked here.
  - **Q4 decided: A** (2026-12-25): Android counts as tested on the emulator, so every module with an Android target runs
    there. **Built**: `kern-module` applies `kmp-device-tests`, and CI's emulator job runs all of them. The host tests of
    `env`, `permissions` and `logger-slf4j` stay, each for the reason its build file gives.
  - **Q5 decided: A** (2026-12-25): no `iosX64`, the iOS simulator on Intel Macs, the one exception to every target Kotlin
    offers; owner: "it gets dropped probably soon". It is not deprecated in 2.5.0 and all 22 modules with iOS compile for
    it, but Kotlin runs its tests only on an Intel Mac, and 2.5.0 has no compiler for one.
  - **Q6 decided** (2026-12-25), owner: "all gaps on all platform ... look at each kern module and enable all platform
    targets for it that are possible/ make sense. kern is a utils/core repo that should be able to be used by every kmp
    project". Small gaps first:
    - [x] 1. tvOS and watchOS for `dirs`, `terminal`, `logger`, then `fs`, `fs-test`, `fs-coroutines`, `logger-file`.
      Built on 2026-12-25 and its tests passed in CI (run 51754648149). `logger-sentry`
      lacks `watchosDeviceArm64` until Sentry publishes it (not in 0.30.0). On tvOS `dirs` keeps config and data in
      Caches, the one place Apple lets an app write files there.
    - [x] 2. `process` on macOS, iOS, tvOS and watchOS. Built on 2026-12-25: macOS shares Linux's code and its signal
      tests, the others answer `Unsupported` for a shutdown request. Passed in CI
      (run 51754648149).
    - Every module was checked on every platform on 2026-12-25, by six agents. Their reports, with the calls to use, the
      sizes and each module's own order of steps, are in `docs/superpowers/specs/2026-12-25-platform-checks/`.
    - [x] 3. First, since the rest needs it: `host`'s `Errno` answers Linux's numbers on every JVM, wrong on macOS, and
      `exec`'s and `socket`'s common code compares Linux's; `ffm` gets macOS values and layouts (`host`, `fs`, `socket`).
      Built on 2026-12-25: the numbers (`Errno.apple`, checked against Apple's headers by a test that needs the macOS CI).
      `ffm` numbers its flags for macOS too, and keeps what only Linux has apart (`LINUX_O_PATH` and the like); macOS's
      `msghdr` and `kevent` layouts come with `socket` (step 9), the only module that needs them.
    - [x] 4. Bug: native Apple syncs with `fsync`, which leaves the data in the drive's cache; Rust uses `F_FULLFSYNC`
      (`fs` 3.4). Built on 2026-12-25; passed in CI (run 51754648149).
    - [x] 5. Small ones. Built on 2026-12-25: `time` reads `TZ` on WASI; `process` takes Ctrl-Break on Node.js on Windows
      and a system shutdown on mingw (a logoff reaches only services, which run on), and ends Node.js by the signal, as
      Node.js does without a handler; `terminal` asks each stream on Android; `fs` on the JVM on Linux and on Node.js
      with `node:ffi` refuses to replace an empty folder, and both name a lock's holder on Linux. Found on the way:
      native `LockBusy` named a holder on Node.js as pid -1, now null. Left: Node.js on macOS names no holder, since
      `fcntl` takes its pointer there in a way `node:ffi` cannot pass on arm64 (`small`, `fs`).
    - Where step 6 stands (2026-12-25): the JVM's `fs` makes only the C library's calls, on macOS too, with `fs-test`,
      `logger-file` and `permissions`; java.nio's way is Android's alone. No Mac has run it yet: read the macOS JVM job
      first. Next: `fs-coroutines`' watch on the JVM on macOS by kqueue, as native (until then its macOS job runs only
      `LinuxOnlyJvmTest`), then Windows.
    - CI of `928df2c8`, still open:
      - [x] `logger`, JDK 25 and newest: `BoundFieldsJvmTest` failed with the fields skipped, on arm64 in `7933c129` too.
        **Fixed** (2026-12-27): see `FieldsRun.isOver` under "`@Volatile` fields become atomics".
      - Windows, Node.js: the Wasm tooling folder held no file under `node_modules`, though `kotlinWasmToolingSetup`
        passed. `kotlinNpmInstall` ran at the same time. Suspected, not proven: the yarn that waits on `--mutex network`
        ends without installing. To try: order `kotlinWasmToolingSetup` after `kotlinNpmInstall`.
      - The Android emulator job was ended by a runner shutdown, not by a test.
    - [ ] 6. The JVM on macOS, then on Windows: `fs` and all built on it answer `Unsupported(NotLinux)` there. This
      replaces the path design's "No fs on the JVM off Linux". Large (`fs`).
      Looked at on 2026-12-25, no code yet. Against the report's order:
      - The one place that picks the system comes with macOS's side, not before it. Many of the 26 actuals in
        `jvmAndroidMain` go through java.nio and hold on macOS too, so only what differs goes behind an interface.
      - `posixMain` is 1,900 lines over some 36 C calls. `PosixCalls` holds those with plain Kotlin types; the logic moves
        to `commonMain` over it, one area per commit: info and folders, then reads, writes and appends, then locks.
      - `PosixCalls` through `java.lang.foreign` takes the numbers and layouts of Linux too, so that a JVM test here runs
        the shared logic before any Mac does.
      - `host` stays Java 17 and cannot call `geteuid` there, so `fs` asks for it itself on macOS.
      - `nativeUnavailable` lets `fs` run on macOS only in the last of these commits, once every area is there.
      Done on 2026-12-25: `PosixCalls` with lookups, links and folders held open, which native and the JVM on Linux both
      run now; `MacPosixCalls` is there, and only its tests make it. A folder held open listed nothing the second time
      on the JVM. Listing by path, `holdFolder`, `pinFolder` and the rename that must not replace run through it
      too. Then the `Writer`'s `Level`, opens, writes, appends and locks, also on both; what java.nio needed
      `/proc` and a `FileChannel` for is Android's alone now, its tests with it. Found and fixed on the way, native's
      too: a second name (a hard link) of a held lock file was locked again, and closing it dropped the first lock; a
      lock did not wait for a lease; a folder opened for writing was not `NotRegularFile`; the last byte of a file one
      may only write was `BadDescriptor`, now `Denied`. An append on the JVM costs 240 ns instead of 200, `state()`
      0.7 us instead of 2.4.
      Next: what else of the JVM asks java.nio or `FfmFiles` (attributes, identity, folders made, times, modes), then the
      place that picks the system.
    - [ ] 7. `terminal` on the JVM: width, each stream asked alone, the Windows console, a closed pipe. Medium (`small`).
    - [ ] 8. `exec` family: Linux arm64 JVM, macOS, Android, Windows, Node.js. Large (`exec`).
    - [ ] 9. `socket`: split `commonMain`, then Apple, Android, Node.js, Windows, the JVM off Linux. Large (`socket`). `fs`
      on Windows must first know a Unix socket's file.
    - [ ] 10. `logger-file` and `fs-coroutines` on Node.js, then `logger`, `logger-test`, `logger-file` and
      `fs-coroutines` on WASI. Medium (`logger`).
    - [ ] 11. `permissions` on iOS, tvOS, watchOS, the browser, Node.js and WASI, and macOS's own prompts, which it does
      not see today. Large (`permissions`).
    - [ ] 12. CI: Apple tests of `env`, `time` and `terminal` moved out of the Linux source sets; JVM jobs on Windows
      arm64, Intel Macs and musl arm64; README target lists (`small`).
    - **Q7 decided: A** (2026-12-25): on WASI a `Rolling` rolls without a lock, and the docs say only one program may use
      a log there. WASI has no lock call: left out of preview 1, cut from preview 2 for time
      (WebAssembly/wasi-filesystem#136; WebAssembly/WASI#773 is open).
    - **Q8 settled by the rule** that public API lives in `commonMain`: `StdoutSink` and `StderrSink` move there, on every
      target, and write as asked; on Android, iOS, tvOS and watchOS the KDoc says nobody reads the stream and names
      `PlatformSink`.
    - **Q9 decided: A** (2026-12-25): on Windows `stop(Signal.Interrupt)` sends Ctrl-Break to the child's group, and
      answers `StopFailed` where the child does not share this console. The docs say a JVM child prints its threads and
      runs on, so it needs `Terminate`, which ends the whole tree at once.
    - **Q10 decided: A** (2026-12-25), owner: "if the check takes times then suspend". `granted()` becomes `suspend` on
      every platform and still only checks, never asks; `request()` stays `suspend`.
    - **Q11 decided: A** (2026-12-25): a third answer, `Granted.Undisclosed`: asked, but the system hides what the user
      chose, as Apple does for the heart rate. `requiring` counts it as granted and runs the work.
    - **Q12 decided: A** (2026-12-25): on Apple, where a full server refuses as a dead one does, `listen` asks a refusing
      socket file again for up to one second before it replaces it.
    - **Q13 decided: B** (2026-12-25), owner: "we already have some modules on 22 because they add the needed feature".
      From Java 22 on, `terminal` on the JVM always calls the C library, allowed or not, as `fs`, `exec` and `env` do; the
      README names the warning and `--enable-native-access`. Where a JVM refuses the call, today's answers stand.
  - Gaps counted on 2026-12-25 from the build itself, of 16 targets: `iosX64` and d8 nowhere. All 16: `env`, `fuzzy`,
    `host`, `number`, `path`, the `result` family, `text`, `time`. Without tvOS and watchOS: `dirs`, `fs`, `fs-test`,
    `logger` family, `terminal` family, `fs-coroutines`, `logger-file`. The `logger` family also without WASI;
    `fs-coroutines` and `logger-file` without web and WASI; `process` without Apple; `permissions` without iOS, tvOS,
    watchOS, web and WASI; `exec` family and `socket` only JVM and Linux; `ffm` and `logger-slf4j` only JVM and Android.
- **169, env's Android JNI to FFM** once Android offers `java.lang.foreign` (owner: FFI is preferred over JNI). The native
  calls sit behind `NativeEnviron`, so one file changes. Not in `android.jar` up to API 37.2; look again at each new API
  level (`unzip -l android.jar | grep java/lang/foreign/`).

### `@Volatile` fields become atomics (the owner's preference, 2026-12-24)

**Decided: A** (2026-12-24): all of them. **Built and reviewed**: `13e52549` to `9354cf7d` on `dev`. New code uses
`kotlin.concurrent.atomics`, never `@Volatile`. The fields that load `logger` and `logger-file` on the JVM are guarded
by a lock instead: on JDK 17 the first atomic made on a full stack broke `AtomicReference` for the whole program.

These are not atomics:

- [x] `Path.parsedPath` (`path`): an atomic makes each `Path` 48 bytes instead of 32, and making one 6 ns instead of 2
  (`parentOrNull` 12 instead of 7.5). Parsing one costs 62 ns either way. **Decided: A** (2026-12-24): it stays
  `@Volatile`, as threads that race only parse the same bytes again.
- [x] `InstalledSink.failedWithoutRoom` (`logger`): counts a failed log call where a full stack has no room for a call.
  **Closed** (2026-12-24): an `Int` under `synchronized` on the JVM and Android, whose monitor instructions make no
  call. 720,000 counts at the end of the stack from 16 threads, on six JDKs in three modes: an atomic threw 12 to
  60,000 times, a volatile field missed 4,473 to 27,776, this did neither. On JS a Kotlin property is read and written by
  calls outside its class, so all 6,000 counts at 100 stack depths threw (CI's ARM run found it): it is a field of
  JavaScript's own now, and none threw. The monitor can throw too, from JDK 22 on, at a thread's first full stack: 17 to 69
  of 24,000 in a fresh JVM (found by the ninth review), so there a field without a lock counts, exact in 120 of 120 runs
  on ten JDK installs, though two threads at the same moment could count as one. Checked by `CountWithoutRoom*Test` on JVM, JS and Android (API 30 emulator).
  `FullStack*Test` pins that a full stack ends the process on Linux and Windows, and on macOS once CI gets a Mac. On Wasm the
  overflow passes every `catch` (probe). iOS starts no process, so nothing there tests it.
- [x] `FieldsRun.isOver` (`logger`): as an atomic since `9354cf7d`, a stack that overflowed in a fields block could
  leave the block skipped on every thread until the program ended. Setting it is a call where C2 does not inline it
  (JDK 21 and later), and that call overflowed as well. **Decided** (2026-12-27): `@Volatile` again. An entry whose
  fields block fails is still logged, with `<fields threw ...>` in place of the fields. Of 300 fresh JVMs on JDK 21, 25
  and 27, 174 failed with the atomic and none without. A JVM test fails each time on JDK 25 with the atomic. Left: JS
  sets it by a call (stuck in 2 of 1,150 runs), and Wasm runs no `finally` on a full stack, so the block stays off.
- [x] The same change broke three more, reproduced on JDK 25 (2026-12-27); two others were suspected:
  - [x] `Published.Showing.isRoundLost`: collectors of a logger's config, sinks and health never heard of a change again.
    **Fixed** (2026-12-27): the flag is gone, and only a task begins a round, on its own stack. 44 of 72 fresh JVMs on
    JDK 25 and 27 missed a change before, 0 of 140 after. A plain `MutableStateFlow` inside does not do, as one collector
    whose dispatcher throws would silence the others (`cf662a4f`). The first version started a task for each change,
    which the review measured at up to 720 threads: now a change joins the round under way or the task about to start.
    With 8 threads changing a collected value: 225 to 477 ns and 23 threads before, 4,900 to 10,700 ns and 429 threads
    with the first version, 208 to 337 ns and 21 threads now, and 0 of 24 JVMs (JDK 21, 25, 27) missed a change.
    Left: where the last change of all meets a full stack, collectors have the one before until the next change.
  - [x] `Logger.isMendDue`: queued entries waited for a later log call, `flush` or `close`. **Decided** (2026-12-27):
    `@Volatile`, as is `Delivery.isCountOff`, set next to it. Both are only set and read. On JDK 25 the last entry stayed
    queued in 34 of 40 fresh JVMs before, on JDK 25 and 27 in 0 of 100 after.
  - [x] `InstalledSink.isSignalling`: a flush heard late of drops. **Fixed** (2026-12-27): the log call looks for room on
    the stack before it claims the flag, so it never has to give the claim back without room. It stays an atomic, as many
    threads claim it (owner). Too rare to meet by chance (0 of 32,000 overflows), so its test keeps the JVM from
    compiling `AtomicBoolean.set`: 7 of 8 programs got stuck before, 0 of 48 after.
    On Windows in CI one of its programs ran into its 60 seconds (2026-12-27, JDK 17; 3 seconds here), so each stops
    after 20. Starting nearer the end of the stack is ten times faster and never meets the bug (0 of 96).
  - [x] `ThrowReport.hasFailed`: **refuted** (2026-12-27), nothing changed. `reportDue` runs right before it from the same
    frame and goes deeper, so where that had room the flag has it too. 0 of 4,800 overflows on JDK 25, also interpreted
    and with `AtomicBoolean.set` kept from being compiled.
- [ ] `EntryQueueJvmTest` "taking what was dropped allocates nothing but the gap" failed once in a whole run on JDK 17
  (2026-12-27): the bare `Gap` it compares with measured 256 bytes instead of 32, while the queue took the right 32. 0 of
  400 fresh JVMs that ran it alone failed, so the cause is not known.
- [x] **One check for stack as the first step of `flush` and `close`** (decided by the owner on 2026-12-27, from the seventh
  review): for 300 levels of `requireStackRoom`, and a call without them changes nothing and reports what is queued or
  held as pending. Before, each step looked for room by itself, and four reviews in a row found a gap between two of
  them. `Wait.isWorkerAwake`, the second `hurry` and the check in `dropQueued` are gone with it. The cost: calls with
  about 25 to 35 KB left no longer wait.
  - [x] Held entries were counted as lost at 12 to 18 levels, and a loss went unreported at 16 to 22, for `close` too:
    seen failing in `FlushStackOverflowJvmTest` before.
  - [x] The first `flush` that ended in `StillQueued` threw with 60 levels: `useEverythingOnce` now loads what it needs.
  - [x] A retry sat out its pause where a flush had no time left and could not wake it: a call either wakes it or has
    changed nothing.
  - [x] JS and Wasm go from "changes nothing" to "written and closed" with no depth in between, probed from 300 to 520.
  - [x] Eighth review (2026-12-28), each seen failing in a test before: the answer without room said `FullyWritten` though
    a log call had just failed on the same stack, and left out what Node.js still holds for `awaitFlushed` and
    `awaitClosed`. A wake-up that failed once on a full heap cost a `close` its queue: the task that waits repeats it
    when a mend is due. The web test for `close` could run into Mocha's 2 seconds on a slow machine.
  - [x] The web test for `close` no longer depends on a runner that never stalls for 500 ms, and `LongPauseProgram`
    asserts that its call returned.
  - [x] Ninth review (2026-12-28), nothing important: the repeated wake-up also cut a backoff short that nobody asked to
    cut, seen as a third try in a test before. The rest was docs and time margins of tests.
  - [ ] That wake-up is still missing where another call's mend clears `isMendDue` and then fails for this sink too:
    `close` waits out its time and drops the queue. Needs two failed mends and exact timing, seen with injected
    failures only. Idea: a flag of the sink's own instead of the logger's.
- [x] **A `flush` or `close` on a nearly full stack stopped a sleeping worker** (fifth review of 2026-12-27, reproduced
  there on JDK 17, 21 and Node.js): the queue stayed unwritten until the next logger call, and was lost if none came, as
  `SinkWorker.replaceWorker` gave the old worker's place away before the launch looked for room. **Fixed**: it looks
  first, for a little more than a launch needs, as the launch is a few calls further down. On the JVM the queue was left
  at 5 or 6 of 8 depths before and at none after; on JS and Wasm `FlushFullStackWebTest` failed before.
  - [x] That fix widened a band of 200 to 250 levels of room, where the wake-up failed but the wait still began (sixth
    review): with a pause longer than the timeout, `flush` waited all of it for nothing and `close` then dropped the
    queue. **Fixed**: the task that waits has a stack of its own and repeats the failed wake-up (`Wait.isWorkerAwake`).
- [x] **`flush` or `close` near the end of a full stack could stop `Dispatchers.IO` for the whole process** (found by the third
  review of 2026-12-27, older than its range): the call overflowed inside the coroutine scheduler as it queued its task,
  and coroutines of the app no longer ran. With a `flush` in each call on the way back from an overflow, 17 to 28 of 42
  fresh JVMs. **Fixed**: every task the logger starts looks for room first (`launchWithRoom`, `asyncWithRoom`), the watch
  of a retired list and of a removed sink included, and a flush without room reports the queue as pending, as on JS.
  0 of 384 JVMs on JDK 17, 21, 25 and 27 after. A `close` without time dropped the queue on a path of its own, where a
  flush waiting on another thread was resumed without room and hung until its timeout (fourth review): 24 of 24 JVMs
  before, 0 of 24 after.
- [x] A sink's first drop that met a nearly full stack was never reported, on standard error or to `onReport` (found by the
  review of 2026-12-27, older than the atomics): the name was marked as reported before the launch that failed, and only
  the first drop asks for the line. **Fixed**: the name is marked once there is room, and the next mend says what a failed
  call left unsaid, the loss of failed log calls included, which is noted before it is counted: the second review lost
  that line in 17 to 19 of 200 rounds with one health read near the end of the stack. 0 of 24 JVMs (JDK 21, 25, 27)
  stayed silent after a first drop.

Measured, three rounds in turns at load 5 to 10, so rough: a call that no sink takes went from 0.58 to 0.77 ns, in every
round. The other log calls and the drain show no clear change.

- [x] Whether 0.2 ns for a filtered call is fine. **Closed** (2026-12-24): yes, it is what "all of them" costs there: 0.2 ms
  for a million filtered calls.

Left from the ninth review:

- [ ] On Wasm a full stack inside the app's `onReport` leaves `isReporting` set, so later failures go to standard error
  and no longer to `onReport`, where the host goes on after the error, as a browser does. Clearing it at each task, as
  before, let `onReport` call itself.

- [x] **A browser app on JS could not bundle `host`, `terminal` or `dirs`, nor what is built on them**: webpack ended
  with "Can't resolve 'os'", as `require('os')` stood in their main code as text. **Fixed**: `nodeModuleOrNull` in `host`
  is the one place that loads a Node module, by a name no bundler reads. The browser tests bundle every module.
- [x] `LoggerLoadingJvmTest` "a logger once made loads nothing a full heap could break" failed on busy runners (runs
  51754648149 and 51764471446). A real gap: the coroutine library's `CancelledContinuation` loads at the first wait that
  is cut short, and whether the rehearsal cut one short depended on how far its workers had come. **Fixed**: it now does
  so itself. Late in 64 of 720 runs on one crowded core before, in 0 of 720 after.
- [ ] On Windows a full stack can end the whole program (exit -1073741571, `STATUS_STACK_OVERFLOW`), with no error to
  catch. Seen once in CI (run 51585881335, `ColdStackOverflowJvmTest` on JDK 25 and `NewProcessJvmTest` on JDK 17). Plain
  Java with no kern code does it too (probe in 6d875548, since removed), only on Intel runners and only where
  the stack fills several times: 65 of 160 runs on JDK 17, 58 of 160 on JDK 21, 0 of 160 on JDK 25, on 8 Intel machines;
  never on the 9 AMD ones of the first probe. Open: why JDK 25 did it in the logger's test, whether a stack setting of
  Java's helps. The two tests stay red on such a runner, as "How the owner works" has it.

### Text keeps a lone surrogate (S1, the owner's decision, 2026-12-24)

- [x] **Decided: B, and built.** Text written as UTF-8 keeps half of a surrogate pair as its three WTF-8 bytes
  (`ED A0 80` for U+D800), as an `OsString` does, and no longer as U+FFFD; those bytes read back as that half. Files,
  the terminal, a child's output, socket lines and log files all go by `text`'s one rule, and `path` now uses it too in
  place of its own copy. A text log line escapes a half as any code that does not print, `\355\240\200`; JSON has
  `\ud800` as before. Known when deciding: such output is not valid UTF-8, and other programs may refuse it. A path or
  name shown to people still has U+FFFD. Bytes that are no UTF-8 at all still read as U+FFFD in a `String`.

### `process`: ending after a stop signal can wait for the app's own C output (by reading, not reproduced)

`kern_process_end` in `process/src/nativeInterop/cinterop/signals.def` calls `fflush(0)` before `_exit` or the death by
signal. If the app itself has a `printf` blocked on a pipe nobody reads, or text for it left in C's buffer, that call
waits, so the process does not end after the first signal. A second signal ends it, since the handler then skips the
flush. kern's own output no longer causes this. A fix has to choose between losing the app's buffered text and waiting
for it. Reproduce it first.
