# logger, logger-test, logger-file, logger-sentry, logger-slf4j, logger-benchmark, fs-coroutines

Read at dev 7a8abbff, 2026-12-25. Nothing was built with Gradle and no kern file was changed.
Grounding is given per finding: "2 sources, run here", "2 sources, not runnable here", "1 source".

## What holds for all of them

**No dependency blocks WASI, except Sentry.** Maven Central's Gradle metadata, at the versions in
`gradle/libs.versions.toml`, lists a `wasm-wasi` variant (and `js`, `wasm-js`, `watchosdevicearm64`) for coroutines-core and
coroutines-test 1.11.0, datetime 0.9.0, datetime-zoneinfo 2026f-spi.0.9.0, atomicfu 0.33.0, serialization-json 1.13.0,
io-core 0.9.3, benchmark-runtime 0.6.0. `kotlin-test` 2.5.0 has it too. (Published metadata; the wasm-wasi artifacts are
also in the local Gradle cache. 2 sources.) kern's own `text`, `result`, `terminal`, `terminal-test`, `test-support`,
`fs`, `fs-test`, `dirs`, `path`, `host` all build wasmWasi today.

**How coroutines run on WASI** (kotlinx.coroutines 1.11.0 `wasmWasi/src/EventLoop.kt`, Kotlin 2.5.0
`stdlib/wasm/wasi/.../internalCallback.kt`; 2 sources, read, not run):
- One thread. `Dispatchers.Default` is one event loop. There is no `Dispatchers.IO` and no `runBlocking`.
- The loop runs only **when the exported function (`main`) returns**, then until no task and no timer is left. Between
  tasks it sleeps in `poll_oneoff`.
- So a timer that is still set keeps the program running. There is no counterpart to Node's `timer.unref()`.
- atomicfu's `SynchronizedObject` and `reentrantLock` exist there. `ParkingSupport` is not needed.

**Clocks and zones.** `TimeSource.Monotonic` and `Clock.System` work. kotlinx-datetime's system zone on WASI is
hard-coded `UTC` (`TimeZonesInitializer.kt`), and kern `time` documents "always `UTC`" (`time/docs/current-zone.md:25`).
So log lines on WASI are stamped in UTC. Settled by that precedent, no question.

**A full stack on WASI** traps: "wasm trap: call stack exhausted", exit 134, nothing to catch (run here on wasmtime
52.0.0). That is Kotlin/Native's case, not the browser's, so no stack check is needed.

**CI needs no new job.** `wasmWasiWasmtimeTest`, `jsTest`, `wasmJsTest` and the browser jobs run for every module that has
the target: wasmtime and Node.js on ubuntu x64, ubuntu arm64, macos-26 and windows-2025, browsers on ubuntu x64.

**tvOS and watchOS** were added on 2026-12-25 to every module below that has Apple code. They compile on Linux; the
macOS CI run is still to come. "built" in the tables means that.

---

## 1. logger

| Target | Today | Possible | Verdict |
|---|---|---|---|
| jvm Linux, macOS, Windows | works (console, queues) | same | done |
| android, linuxX64, linuxArm64, mingwX64, macosArm64, iOS (2) | works | same | done |
| tvOS (2), watchOS (3) | built | same | done once macOS CI is green |
| js, wasmJs on Node.js | works, but no `StdoutSink`/`StderrSink` | both sinks work | small gap |
| js, wasmJs in browsers | works through the console | same | done |
| wasmWasi | not built | everything but blocking waits | gap |

### Gap A: wasmWasi
Nothing blocks it. All of `commonMain` already copes with one thread, since `hasThreads` is false on JS and Wasm:
`flush` and `close` write on the calling stack (`Drain.writeHere`, `InstalledSink.closeHere`).

Source sets:
- New `singleThreadMain` below `webMain` and `wasmWasiMain`. Move there from `webMain`: `QueueLock.web.kt`, and from
  `Platform.web.kt` `sinkDispatcher` (`Dispatchers.Default`), `hasThreads`, `parkUntil`, `currentParkableThread`,
  `currentWriter`, `isReporting`, `fieldsRun` and the three interrupt functions. `withinLimit` stays per platform.
- Split `stdioMain`: `StdioConsole.kt` (`ConsoleWriter`, `terminalWriter`, `writeToStandardError`) is right for WASI as
  it is, because `terminal` has a WASI implementation that writes at once. `ThreadParking.kt` and `Blocking.kt` are
  not. Put those two into a new `threadsMain` for JVM, Android and native.

New in `wasmWasiMain`, about 60 lines:

| `expect` | On WASI |
|---|---|
| `platformWriter` | `terminalWriter()`, as `PlatformSink.linux.kt` |
| `systemLocalClock` | fixed `UtcOffset.ZERO`; `isPlatformZoneFailure` is false |
| `isRoomChecked`, `makeRoomFor...` | as `StackRoom.native.kt`: true and no-ops |
| `addWithoutRoom`, `addedWithoutRoom` | as `WithoutRoom.wasmJs.kt`: a plain field |
| `withinLimit` | see below |

**The one real trap: `withinLimit`.** A sink on `SinkFailure.Retry` that always fails sets one timer after another.
On Node.js kern uses an unref'd timer, so the program ends (`ProgramEndNodeTest`, "a program with a plain sink that
always fails ends"). On WASI the same code would keep the event loop, and so the program, running for ever. "The same
behaviour on every target" settles what must happen: the program ends. Way there:
- On WASI the wait before a retry sets no timer. It ends at a flush, a close, a removal (all three bump `wakes`
  already), or at the first log call after `retryAt` has passed. That last one is new: one check in the offer path,
  for a target without such a timer only.
- `awaitNode` is the other caller of `withinLimit`. No sink holds Node lines on WASI, so it returns before the wait.
- `FileSink`'s default is `Retry`, so this must be right before `logger-file` follows.

**To document, no change:** as on Node.js, the worker cannot run while `main` runs without suspending. A program that
logs more than `capacity` (10,000) lines in such a stretch drops the least severe ones unless it calls `Log.flush()`. On
WASI this matters more, as command-line programs there are usually synchronous. What is queued when `main` returns is
still written; what is queued when the program calls `exitProcess` or traps is lost.

Build: `kernLoggerTargets()` becomes `kernWebTargets()` for `logger` and `logger-test`; `logger-sentry` keeps js and wasmJs
only. `whenPresent` for the WASI set, as the web targets are always on.

Tests: `commonTest` (457 tests) runs on WASI as it is, plus a `runBlockingOrNull` actual that returns null. Move
`WebFlushTest` (20) and `WebSendTest` (18) to a `singleThreadTest` set, as neither uses JavaScript itself. New: the program-end
tests on WASI. A WASI test cannot start a process, so use `kernWasiChildForJvmTests` as `terminal`'s pipe child does.
Expect a few common tests that assume a named zone or a real pause on another thread to need a look.

### Gap B: `StdoutSink` and `StderrSink` on Node.js and WASI
They sit in `desktopMain` (JVM, Linux, Windows, macOS). A Node.js or WASI command-line tool owns its terminal just as
much, and today cannot log to standard error only. `ConsoleWriter` needs just `terminal`, which on Node.js writes pipes
and files with `writeSync` and keeps failures. In a browser `terminal` writes to the console. Making `desktopMain` cover
`webMain` and `wasmWasiMain` is a source-set change plus docs (`logger/README.md:270`, KDoc). See owner question 2 for the
remaining targets.

**Size:** A medium: about 60 new and 120 moved lines of main code, 200 lines of tests. B small: under 30 lines.

---

## 2. logger-test

| Target | Today | Verdict |
|---|---|---|
| all but wasmWasi | works or built, as `logger` | done |
| wasmWasi | not built | gap |

Pure common code (274 lines, atomicfu and flows). It gains WASI by the same build line as `logger`, in the same commit,
since `logger`'s own tests need it. Its 26 common tests run there. **Size:** small, no main code.

---

## 3. logger-file

| Target | Today | Possible | Verdict |
|---|---|---|---|
| jvm Linux | works | same | done |
| jvm macOS, Windows | every write is `Unsupported(NotLinux)` | works once `fs` does there | gap of `fs`; no code here |
| android, linuxX64, linuxArm64, mingwX64, macosArm64, iOS (2) | works | same | done |
| tvOS (2), watchOS (3) | built | same | done once macOS CI is green |
| js, wasmJs on Node.js | not built | all of it | gap |
| js, wasmJs in browsers | not built | nothing; same targets as Node.js | every write answers `Unsupported(Browser)`, free from `fs` |
| wasmWasi | not built | writing and noticing rotation; rolling is question 1 | gap |

**Main code needed: one actual.** `FileSink.kt` and `Rolling.kt` are common and use only calls `fs` already has on Node.js
and WASI: `openAppend`, `AppendFile.append/finish/state/lastByte`, `moveTo`, `info`, `Writer`. The only `expect` is
`loadFileSink()`, a no-op off the JVM. Move `Loading.native.kt` to a `nonJvmMain` set (native, web, WASI), as
`logger-sentry` has. One thread is enough: both locks are `SynchronizedObject`, and nothing waits or sleeps.

**Rotation by another program (logrotate):** works on both. `state()` compares device and inode and reads the link count
on Node.js (`fstatSync`, bigint) and WASI (`fd_filestat_get`). Exception, already documented and decided (WA1): on a
Windows host wasmtime opens files without `FILE_SHARE_DELETE`, so nothing can move or delete an open log. A roll by
kern itself fails there too, with `Denied`, as the sink renames the file while it is open.

**Rolling and its lock, `.app.log.lock`:**
- Node.js with `node:ffi` (26.9 or newer; from 26.1 with a flag): `fs` takes the same lock as native and the JVM, so a
  Node.js process and a JVM process can roll one log. Nothing to do.
- Node.js without `node:ffi`: `tryLock` answers `Unsupported(NodeWithoutFfi)`. The code then calls `putOff`: one line on
  standard error, the sink writes on, and the file is never rolled. This is what the README promises ("Where it cannot be
  locked ... the roll fails as above").
- WASI: preview1 has no lock call, so the same happens **always**. `Rolling` would do nothing there but let the file
  grow. Owner question 1.

**Modes on WASI:** files have none. `permissions` is null, so `accessBefore` and `giveAccess` are skipped by the code as it
stands. `openAppendPrivately` ignores its mode, as on Windows.

**On Node.js, to document:** writes and the `fsync` at a rotation or close run on the only thread, so a slow disk holds up
the app's other work.

**Tests:** 105 common tests. None uses `runBlocking`. Needed in the build file: Node 26.15.0 (for `node:ffi`),
`--disable-warning=ExperimentalWarning`, `wasiTestPreopen()`, and in browsers one `BrowserGateTest` only. `fs` and `fs-test`
hold those lines twice already, so make them one build-logic function first. The rolling tests need a WASI branch
by the answer to question 1. The permission contract already skips where there are no modes (`hasModes`). A new test:
two Node.js processes, or Node.js and the JVM, roll one log.

**Size:** small to medium: 10 lines of main code, 40 of build logic, 150 of tests; option A of question 1 adds about 15.
**Depends on:** `logger` and `logger-test` on WASI. Node.js depends on nothing and can go first.

---

## 4. logger-sentry

| Target | Today | Possible | Verdict |
|---|---|---|---|
| jvm (all OS), android | sends | same | done |
| macosArm64, iOS, tvOS, watchosArm64, watchosSimulatorArm64 | sends once the app links Sentry's framework | same | done (tvOS and watchOS wait for CI) |
| linuxX64, linuxArm64, mingwX64, js, wasmJs | built, answers `Rejected(NotEnabled)` | nothing until Sentry sends there | done |
| watchosDeviceArm64 | not built | nothing | leave out |
| wasmWasi | not built | nothing | leave out |

**Verified:** 0.30.0 is the newest release (17 November 2026). Its metadata lists neither variant, and Maven Central
answers 404 for both artifact names. Its build file declares neither target. On js, wasmJs, Linux and Windows it is a stub
that "does nothing at runtime" (its README, and `src/commonStub`). (2 sources, checked here.)

**No WASI by kern alone:** without Sentry's SDK nothing in the module can work, so Q3 A ("a module leaves out a target only
where nothing in it can work there") leaves both out. Add the WASI reason beside the target list; the watchOS one is
already in `gradle.properties`. Consequence to document: a project with `wasmWasi` or `watchosDeviceArm64` puts this
dependency in the source sets of its other targets, not in `commonMain`.

**Not a gap of kern:** Sentry has JavaScript and native SDKs, which its KMP library does not call. Its issue 227 (Wasm
support) is open since 2024 with "no plan". kern could bind `@sentry/browser` itself, but the app initialises Sentry
through the KMP SDK, so there would be two SDKs to set up. Not advised.

**Size:** a comment and a README line.

---

## 5. logger-slf4j

JVM on Linux, macOS and Windows, and Android: works, done. All else: leave out, final (Q3 A: "`logger-slf4j` and `ffm`
stay JVM and Android"). SLF4J is a Java library. No work.

## 6. logger-benchmark

JVM and linuxX64. Not published. Final (Q3 A: "`logger-benchmark` is no library"). No work.

---

## 7. fs-coroutines

| Target | Today | Possible | Verdict |
|---|---|---|---|
| jvm Linux | works: inotify through FFM, else `WatchService` | same | done |
| jvm Windows | `Unsupported(NotLinux)` from `fs` | `WatchService` code is there | opens up with `fs`; tests only |
| jvm macOS | the same, and behind it `WatchRefused(Unsupported)` | kqueue through FFM | gap |
| android | works, `WatchService` | same | done |
| linuxX64, linuxArm64, mingwX64, macosArm64, iOS (2) | works | same | done |
| tvOS (2), watchOS (3) | built, kqueue | same | done once macOS CI is green |
| js, wasmJs on Node.js | not built | locks and watching | gap |
| js, wasmJs in browsers | not built | nothing; same targets | one `Unsupported(Browser)`, then the flow ends |
| wasmWasi | not built | `Watch.Poll` and `TextWatch.Read`; no locks, no system watch | gap |

### What blocks js, wasmJs and WASI
1. `Dispatchers.IO` in `WatchDispatcher.kt` and as the public default in `AwaitLock.kt` (3 functions). Give both an
   internal `expect val`: IO on threads, `Dispatchers.Default` on one thread. The signatures stay.
2. Two actuals: `openFolderWaker` and `pseudoFileSystemOf`.
3. `SharedInotify` and `Inotify*` are in `commonMain`. They compile there, but only Linux and the JVM use them. Moving them
   to a `threadsMain` set is cleaner, and takes their tests, which use `runBlocking`, along.

`pathError()` runs first in both flows and already answers `Unsupported` in a browser and on a WASI host with no pre-opened
folder, so there the flow gives one answer and ends with no new code.

### Watching on Node.js: `fs.watch`
Facts (Node.js 26 docs and libuv source; Linux run here on 26.15.1, macOS and Windows not runnable here):

| | Linux | macOS | Windows |
|---|---|---|---|
| Underneath | inotify, one instance for the whole process (300 watches, 1 descriptor) | FSEvents for folders, kqueue for files | `ReadDirectoryChangesW` |
| Write, replace, delete, chmod in the folder | told, with the name | told | told |
| Write through a hard link elsewhere | only with a second watch on the file itself | the same is to be expected | no |
| Folder moved or deleted | told, with the folder's own name | told | moved: silent; deleted: `EPERM` error event |
| Name not in UTF-8 | right with `encoding: 'buffer'` | n/a | n/a |
| Queue overflow | dropped silently by libuv | not told | event without a name |
| Folder missing | throws `ENOENT` with `errno` | same | same |

Design, new `webMain/FolderWaker.web.kt`, about 150 lines, mirroring `FolderWaker.apple.kt`:
- One `fs.watch(folder, { encoding: 'buffer' })` per folder and one per watched file, plus one per folder above on Linux.
  Callbacks put a `Wake` into a conflated channel; `next` receives from it with a time limit. No thread is held.
- `ENOENT` and `ENOTDIR` are `FolderWatch.Missing`. Any other code is a `WatchRefusal` with `SystemCause.ofErrnoName` and the
  errno negated. `ENOSPC` becomes `NoResources`, as `inotifyRefusal` does. `EPERM` on Windows is `FolderGone`.
- `filename` may be null: then `Wake.Changed`.
- A slice ends in `Wake.Look`, not `Quiet`, so what libuv dropped is found by comparing the info. 250 ms as on Apple and
  Windows; 5 s on Linux once every folder above is watched. A watched file is re-watched after each event, as kqueue does.
- Keep the watch `persistent`: a collector that is waiting keeps the program running, as `Watch.Poll`'s timer does and as
  `runBlocking` does elsewhere. (Run here: `persistent: true` keeps Node running, `false` lets it end.)
- Not `fs.watchFile`: it polls, and it takes no name outside UTF-8. `Watch.Poll` is that, done right.

`pseudoFileSystemOf` on Node.js: `MountInfo.kt` is plain Kotlin over `/proc/self/mountinfo`. Move it to common code and use it
for JVM, Android, Node.js and WASI; where there is no such file the answer is null.

### Watching on WASI
Preview1 has no call that tells of a change. `Watch.System` answers `WatchRefused(Unsupported)` and asks again, exactly as the
JVM on macOS does today ("Use `Watch.Poll` there"). No silent polling: that precedent settles it. `Watch.Poll` and
`TextWatch.Read` work with `delay`, once `main` suspends or returns. The actual is one line.

### Locks
- Node.js with `node:ffi`: `awaitLock` and `awaitSingleInstance` work as they are; the wait is a `delay`. Without it they
  answer `Unsupported(NodeWithoutFfi)` at once, as only `LockBusy` is waited for.
- WASI: `Unsupported(Wasi)` at once, from `fs`.

### JVM on macOS
Needs `fs` on that JVM first. Then kqueue through FFM: `kqueue`, `kevent`, `open` with `O_EVTONLY`, `close`. Split the logic of
`FolderWaker.apple.kt` from its calls behind a `KqueueCalls` interface, as `InotifyCalls` does for inotify, and share it.
`open` is variadic, so FFM needs `firstVariadicArg` on arm64. (1 source: the native code in the repo. Not runnable here.)
On the JVM on Windows `WatchService` is enough: no `errno` in refusals, which the KDoc says already.

### Tests
235 common tests. In 7 files `runBlocking` is used: `SharedInotifyTest`, `FakeInotifyCalls`, `InotifyInstancesTest` and
`ChangesAboveTest` go to `threadedTest`; `ChangesStartTest` and `LockedInstallTest` change to `runTest` or move;
`DaemonSnippetTest` has a stand-in of its own. The rest use `runTest`. Same build lines as `logger-file` (Node 26.15.0,
WASI pre-open, browser gate test). New: `FolderWakerNodeTest`, after `FolderWakerMingwTest`, about 200 lines. Watch for Mocha's
2 seconds in tests that wait for real events. Lock tests and `Watch.System` tests expect their typed answer on WASI.

**Size:** Node.js medium (250 lines main, 300 tests). WASI small after it (20 lines main, 50 tests). JVM on macOS medium
(200 lines, 150 tests).

---

## Questions for the owner

**1. Should `FileSink` roll its log where no file lock exists?** That is every WASI program. The lock only stops two
processes from rolling one log at the same moment; without it one of them can replace a file the other just moved, and up
to `maxBytes` of lines are lost.
- **A (Recommended): on WASI, roll without the lock**, and document "one program per log". Python's `RotatingFileHandler`
  does this on every system: it takes no lock between processes, and its docs say several processes on one file are not supported.
  Node.js without `node:ffi` keeps today's rule, as several processes on one log are common there and a newer Node fixes it.
- **B: leave it as the README has it.** The sink says once on standard error that it cannot roll, and the file grows without
  end.
- **C: refuse it up front.** `Log.configure` answers `ConfigError.Invalid` for a `Rolling` on WASI, by the `refusalOf` hook that
  exists. Nobody is surprised by a full disk, but WASI has no size limit at all.

**2. Should `StdoutSink` and `StderrSink` exist on Android, iOS, tvOS and watchOS too?** Today common code that names one does
not compile for a project with an Android or iOS target, although your rule is that public API lives in common code. Node.js
and WASI get them in any case.
- **A (Recommended): in `commonMain`, on every target**, writing through `terminal`, which is on all of them. On Android and iOS
  the KDoc says that nobody reads the stream and names `PlatformSink`.
- **B: the same, but there each write answers `Rejected`**, as `SentrySink` does where Sentry sends nothing. The loss is counted and
  reported, but a simulator or `adb` run that does show the stream loses it.
- **C: leave them out there**, as now.

## Order of work, each step a commit of its own

1. build-logic: one function for Node 26.15.0, the `node:ffi` warning, the WASI pre-open and the browser gate, used by `fs` and
   `fs-test`. Small.
2. `logger-file` on js and wasmJs. Small.
3. `logger`: source sets split into `threadsMain` and `singleThreadMain`, no new target. Small.
4. `logger` and `logger-test` on wasmWasi, with the retry wait and its program-end test. Medium.
5. `StdoutSink` and `StderrSink` on Node.js and WASI, or everywhere by question 2. Small.
6. `logger-file` on wasmWasi, with the answer to question 1. Small.
7. `fs-coroutines`: dispatchers behind `expect`, inotify out of `commonMain`, `runBlocking` tests moved. Small.
8. `fs-coroutines` on js and wasmJs with `fs.watch`. Medium.
9. `fs-coroutines` on wasmWasi. Small.
10. After `fs` on the JVM on macOS and Windows: `logger-file` and `fs-coroutines` tests there, then kqueue through FFM. Medium.
11. `logger-sentry`: the reason for no WASI beside its targets, and the README line. Small; look again at each Sentry release.

Docs that change along: target lists in each README, `logger/docs/platforms.md`, `shutdown.md` ("On JS and Wasm"),
`logger-file`'s "On the JVM this needs Linux", `fs-coroutines/docs/watching.md`.

## Not verified
- Nothing was compiled: the lists of what must move come from reading imports. A compile may find one or two more.
- That a WASI program with a pending timer keeps running is read from the coroutine library's loop, not run.
- `fs.watch` on macOS and Windows is from Node's docs and libuv's source; the hard-link row for them is an expectation.
- FSEvents may start late or tell of changes from just before the watch. The 250 ms look covers it; macOS CI must show it.

Probes and clones are in <scratch>/ . No background process was started.
