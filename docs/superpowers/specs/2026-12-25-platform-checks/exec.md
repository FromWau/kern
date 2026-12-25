# Module check: exec, exec-coroutines, exec-test

Read at 7a8abbff. No kern file changed, no Gradle run. Probes and clones are in `modules/exec/`.
Grounding marks: [2, run] two sources and run here; [2] two sources, not runnable here; [1] one source; [read] read in kern's code.

## Decisions of the owner this rests on

- todo.md 176, Q3 A: "a module leaves out a target only where nothing in it can work there ... So `exec` leaves out iOS, tvOS, watchOS and WASI".
- todo.md 176, Q6 step 4: "`exec` on macOS, Windows, Node.js and Android, native and JVM."
- exec design, E3 A: "No stub targets: a target either works or is not published." E1 B: `stop` signals the whole group. E2 A: the `Signal` cases.
- The design's "later" platforms (macOS, mingw, Android) are exactly this work.

Q3 left one thing open: "that iOS's sandbox refuses them is not checked here". Checked now, and it holds:
- Apple's DTS says on its forum that iOS apps are not allowed to spawn child processes, and confirms EPERM as expected (developer.apple.com/forums/thread/706855 and 747499). I read these through search results only; the pages answered HTTP 429.
- PEP 730 (opened): iOS "does not provide any form of multiprocess support"; Python disables `subprocess` there.
- Trap: Kotlin's iOS bindings do list `fork` and `execve` [run: klib dump], so it would compile. Whether the simulator would allow a start was not checked.
- tvOS and watchOS bindings list neither [run].

## 1. Tables

### exec

| Target | Today | Possible | Verdict |
|---|---|---|---|
| jvm, Linux x64 | works | all | done |
| jvm, Linux arm64 | Unsupported(UnsupportedCpu) | all | **gap** (runtime only) |
| jvm, macOS | Unsupported(NotLinux) | all | **gap** |
| jvm, Windows | Unsupported(NotLinux) | most, see Windows | **gap** |
| android | not built | all, for programs Android lets an app run | **gap** |
| linuxX64, linuxArm64 | works | all | done |
| macosArm64 | not built | all | **gap** |
| mingwX64 | not built | most | **gap** |
| js, wasmJs on Node.js | not built | most, see Node.js | **gap** |
| js, wasmJs in a browser | not built | nothing | comes with the js target, answers `Unsupported.Platform(Browser)` |
| iosArm64, iosSimulatorArm64 | not built | nothing | leave out: iOS refuses |
| tvOS (2), watchOS (3) | not built | nothing | leave out: no fork or exec |
| wasmWasi | not built | nothing | leave out: preview1 has no process call |

### exec-coroutines
Same table. It has no platform code; it follows `exec`. Only JS needs work of its own (no `Dispatchers.IO`, no thread to block).

### exec-test
Same table, because its API is made of `exec`'s types. It is pure Kotlin and would run everywhere, but it can only have the targets `exec` has. Following Q3 it leaves out iOS, tvOS, watchOS and WASI too. Only JS needs a change (`runBlocking`).

## 2. How to close each gap

### 2.0 Common code first (needed by every other step)
- **Errno.** `Failures.kt`, `ChildCalls.awaitChild`, `ChildReader`, `ProgramLookup` and `StreamPlan` read numbers with `Errno.fromLinuxOrNull` or `.linux`. macOS numbers EAGAIN 35, not 11. Use `Errno.hereOrNull` and `valueHere()`, which `host` already has. On the JVM `valueHere` gives Linux's numbers, so `host` needs the macOS table there: shared with the `fs` step.
  - `PassedOver` holds ENODEV, ETIMEDOUT and ESTALE, which `Errno` lacks: add them.
- **Error numbers on Windows** are Win32 codes. Put one small seam in common code (`startCauseOf(number)`, `isMissing`, `isInterrupted`) with a POSIX and a Windows answer; `SystemCause.ofWindowsError` exists. `WindowsError` lacks ERROR_BAD_EXE_FORMAT (193: NotExecutable) and ERROR_BROKEN_PIPE (109).
- **`WaitNumber`** holds Linux values. macOS has no P_PIDFD, and its WEXITED and WNOWAIT values differ, so each platform supplies its own.
- KDoc and `ExecError.Unsupported` say "on the JVM alone" and "Linux": reword.

### 2.1 macOS, native and JVM: no spawn helper needed
What the musl helper does on Linux, macOS's own `posix_spawn` does in one call [2: XNU 12377 source, Rust std]:

| Linux child code | macOS |
|---|---|
| process group, session | `POSIX_SPAWN_SETPGROUP`, `POSIX_SPAWN_SETSID` (0x0400) |
| `close_range` | `POSIX_SPAWN_CLOEXEC_DEFAULT` (0x4000): only named descriptors reach the child |
| signal defaults and mask | `SETSIGDEF`, `SETSIGMASK` |
| `chdir` | `posix_spawn_file_actions_addchdir_np` (10.15 on; `addchdir` in the newest SDK) |
| report pipe | `posix_spawn` returns the exec errno itself |
| pidfd in `poll` | a kqueue with `EVFILT_PROC`/`NOTE_EXIT`; a kqueue can itself be polled |
| eventfd | a kqueue with `EVFILT_USER`, so `wake` stays one descriptor and `ChildEvents` is unchanged |
| `pipe2` | `pipe` then `FD_CLOEXEC` |
| `sigtimedwait` around the stdin write | `fcntl(F_SETNOSIGPIPE)` on the pipe |

`waitid` with WNOWAIT, `poll`, `FIONREAD`, `faccessat` stay as they are.

Traps:
- **`kill` of a group holding only zombies answers EPERM**, where Linux succeeds (`killpg1` in XNU skips SZOMB and returns EPERM). kern holds the zombie on purpose, so `stop` after the exit would answer `StopFailed(Denied)`. On EPERM, ask whether the child has ended; if so, `Ok`. [1: XNU source]
- Rust notes a macOS bug: a **relative program path with a chdir** starts the program yet returns ENOENT. Hand over an absolute path when a working folder is set; `argv[0]` stays as given. [1]
- `posix_spawn` does not say whether the chdir or the exec failed. After ENOENT or ENOTDIR, look at the working folder first.
- Attaching `EVFILT_PROC` to a child that already ended answers ESRCH: treat it as ended.

Source sets:
- `posixMain` (linux and macos): `ProgramFile`, `ChildLock`, the read, poll, kill, close and write calls, thread start. Mostly moves out of `linuxMain`.
- `macosMain`: `MacStarter` and the kqueue calls. `posix_spawn` is not in Kotlin's Apple bindings [run], so a `spawn_macos.def` is needed; `kqueue` and `kevent` are bound. Apple cinterops do not compile on Linux, so errors show in CI first.
- JVM: `MacFfm.kt` beside `FfmChild.kt`, the same calls through FFM for x64 and arm64. Split `Libc`: its object loads `eventfd`, `pipe2` and `environ` eagerly, which macOS lacks (`environ` there comes from `_NSGetEnviron`).

Dependencies: `ffm` needs macOS values for the open flags, `fcntl` commands and AF_UNIX. `programFile` on the JVM uses `fs`'s `fileType`, which answers Unsupported off Linux until Q6 step 3 lands, so do that step first.
Nothing answers Unsupported except `NativeAccessDenied`.
Size: native about 350 lines, JVM about 400. **Medium** each.

### 2.2 Windows, native and JVM: no spawn helper needed
Probed with a C program under wine [2, run under wine; wine is no proof, CI must confirm]: job list, handle list, zero-byte reads, exit after output, tree stop with a chosen exit code.

- Start: `CreateProcessW` with `STARTUPINFOEXW`:
  - `PROC_THREAD_ATTRIBUTE_HANDLE_LIST`, so the child gets only its three handles;
  - `PROC_THREAD_ATTRIBUTE_JOB_LIST` (Windows 10 on), so it is in its job from the first instruction. **The job is the process group.** Do not set KILL_ON_JOB_CLOSE: nothing may stop the child when kern exits.
- Read: a named pipe opened overlapped on kern's side. A zero-byte overlapped read completes when data is there, and `WaitForMultipleObjects` waits on both pipes, the process and a wake event. This gives `ChildCalls.poll`, so `ChildReader` and its ordering rules are reused whole. `pending` is `PeekNamedPipe`; a broken pipe (109) is the end of file.
- Microsoft documents that only the lower 32 bits of a handle matter, so handles fit the `Int` descriptors. [1]
- Exit: `GetExitCodeProcess`. The open process handle keeps the pid from being reused.
- Program lookup, by Rust's rule: `.exe` added to a bare name with no extension. kern keeps its own rule of searching only the child's `PATH`. No PATHEXT.
- **Quoting:** the C runtime's rule, as Rust's `append_arg`: quote when empty or holding a space or tab, double backslashes before a quote and at the end. Programs that parse their own line (`cmd /c`) see it differently: document.
- **`.bat` and `.cmd`:** Rust runs them through `cmd.exe /e:ON /v:OFF /d /c` with its own escaping and refuses what it cannot escape. kern follows Rust, so this is settled: a new `CommandProblem` case for the refusal.
- Environment: UTF-16 block, names compared ignoring case. `childEnvironment` compares bytes today, so `Path` and `PATH` would both be passed.
- Discard is `NUL`. `Inherit` duplicates `GetStdHandle`. `append` is FILE_APPEND_DATA.
- `newSession`: `DETACHED_PROCESS`, no console.
- Output is still decoded as UTF-8; a program that writes the console's old code page shows U+FFFD. Document.

Signals, no counterpart on Windows:
- `Terminate`, `Kill`, `Quit`: `TerminateJobObject(job, 128 + N)`, so `Exited` reads 143 or 137 as elsewhere. Precedent for ending at once: libuv. `run`'s two-second grace then does nothing.
- `Interrupt`: owner question 1.
- `Hangup` and other numbers: `StopFailed(InvalidInput)`.

Source sets: `mingwMain`; on the JVM `WindowsFfm.kt` in `jvmMain`. Quoting, the environment block and the lookup rule are pure, so they go in `commonMain` and are tested on every target. All calls needed are in Kotlin's `platform.windows` [run].
Size: pure rules 250, native 450, JVM 550. **Large.**

### 2.3 Android
The Linux C runs there: JNI over `spawn.def`'s functions, as `env` does with `kmp-android-jni` and its keep rules. No helper, no FFM, no `fs`.

- **Trap that would break it silently:** an app's seccomp filter kills a process that makes a call not on its list. From bionic's lists [1, several branches]:
  - `close_range` is allowed only from Android 13; it is missing in the lists of 10, 11 and 12.
  - `pidfd_open` is allowed from Android 11.
  - kern's child makes both without asking. Killed before the exec, it leaves the report pipe empty, which kern reads as "the program runs". CI's emulator is API 30, so it would hit this.
  - Fix: guard both by `android_get_device_api_level()` (33 and 30). The fallbacks exist already.
- What an app may run: `/system/bin` programs, and binaries shipped as native libraries. Apps targeting Android 10 or later may not `execve` files in their own home folder (Android's behaviour changes page); that is `NotExecutable` or `StartFailed(Denied)`, not Unsupported.
- `spawn.def` holds its C inline. Move the shared part to a header, which `JniLibraries` can include.
- `kern_exec_child.h` compiles unchanged for bionic [run: the helper built by the NDK's clang for x86_64 and aarch64]. 32-bit ABIs not tried.
- A missing library for the ABI needs an Unsupported case.

Size: JNI C 200, Kotlin 250. **Medium.**

### 2.4 JVM on Linux arm64
Only the helper is missing. Layouts in `ffm` cover aarch64, and `siginfo` offsets are the same.

- musl-gcc builds only for its own CPU. **The NDK's clang builds the same source as a static program for both** [run: x86_64 ran a full start; aarch64 ran under qemu up to its exec error].
- kern already needs the NDK for `env`, and it runs on macOS too. So it could replace musl-gcc, and the release's separate helper job and `-Pkern.spawnHelper` could go. Cost: building `exec`'s JVM jar then needs the NDK (jobs `jvm-x64`, `jvm-newest-x64`, `libc-matrix` install musl today).
- The libc matrix must pass with it, and the arm64 runner must run it, before musl goes.
- Drop the x86_64 check in `JvmSupport.kt`; pack `linux-aarch64` beside `linux-x86_64`.

Size: 80 lines. **Small.**

### 2.5 Node.js, js and wasmJs
The API blocks and Node's `child_process` does not. **A worker thread solves it**, on every Node version:
- One worker for all children runs `child_process.spawn` and posts events. The main thread takes them with `receiveMessageOnPort` and waits with `Atomics.wait`. [run on Node 26.15: works with the main thread blocked; first start 14 ms, later ones about 1 ms]
- The worker is this backend's reader thread, so the child is read from the start, as the README promises. `unref` it, so a child never holds Node open.
- Its code is a string passed with `eval: true`, so no bundler sees it.

Precedent for not using `node:ffi` for this: `fs` uses Node's own modules and `node:ffi` only for what they lack; `node:ffi` needs Node 26.9.

Differences found:
- **Exit can overtake output.** Node's `exit` came before the last output in 1 of 150 and 1 of 400 runs. Waiting for one event loop round with no new data gave 0 of 400. The rule needs a cap, so a background job that keeps writing does not hold the exit back.
- **The child sees sockets, not pipes.** `echo hi > /dev/stdout` fails with "No such device or address". Where `node:ffi` exists, `pipe2` from there with the descriptors handed to `spawn` fixes it [run]. Else document.
- **Groups:** only `detached: true` gives a group to signal, and it always makes a new session. So every child is as with `newSession = true`. Document.
- Node reaps at once, so the pid is not held: `stop` after the exit may only signal while the output is still open.
- argv and variables are strings: a word that is not valid text cannot be passed. Needs a typed refusal, never U+FFFD: a new `CommandProblem` case.
- A missing folder and a missing program both answer ENOENT: look afterwards, as on macOS.
- `--permission` refuses workers and children with `ERR_ACCESS_DENIED` [run]: a new `NativeUnavailable` case.
- **Windows:** `detached: true` is needed there too, since libuv otherwise puts the child in a job that dies with Node. `kill` reaches only the child, not its tree. For the tree use a job through `node:ffi`, as `fs` does its Windows calls; without it, `stop` reaches the child alone. Node also refuses `.bat` files, so kern's own command line goes in with `windowsVerbatimArguments`.

Source set `webMain`; `Command` checks, lookup and environment are shared; `ChildReader` is not. `ChildLock` has no counterpart, so `ChildStarter.start`'s thread code moves to a `threadedMain` (jvm, android, native).
Size: 550 lines. **Large.**

### 2.6 exec-coroutines
- JVM, Android, native: just the targets. `Dispatchers.IO` exists on all of them.
- JS: calling `next()` would block the event loop. Move `SuspendingChild` from here to `exec` (it needs only the standard library) and let the Node child implement it with `Atomics.waitAsync`; `events()`, `awaitExit()` and `run()` already prefer it. `waiting` becomes expect/actual, as `terminal-coroutines` splits `writing`.
- `awaitStart` still blocks for the start itself on JS, as `terminal-coroutines` accepts for writes there.
Size: 80 lines. **Small.**

### 2.7 exec-test
`FakeChild.next` uses `runBlocking`, which JS lacks: expect/actual, see owner question 2. The rest compiles as it is.
Size: 20 lines. **Small.**

## 3. CI

| Gap | Job | Change |
|---|---|---|
| JVM arm64 | `jvm-arm64` (ubuntu-24.04-arm) | remove the six `-x :exec...` lines, install the compiler |
| JVM macOS, Windows | `jvm` in ci-macos and ci-windows | remove the six `-x :exec...` lines in each |
| macosArm64 | `macos-arm64` | none, once `kern.appleSupported` is lifted |
| mingwX64 | `mingw-x64` | none, once `kern.mingwSupported` is lifted |
| Android | `android-device` (API 30) | none; an API 33 or newer device would cover the other side of the guards |
| Node.js | `node-x64`, `node-arm64`, macOS and Windows `node` | none |
| browsers | `browsers-x64` | one `...BrowserTest`: every start is Unsupported |

`gradle.properties` of all three: `kern.appleSupported` and `kern.mingwSupported` go, `kern.iosTargets=false` comes (it leaves out tvOS and watchOS too), `kern.androidTarget=false` goes. The web needs `jsAndWasm()`, which is private in `KernTargets.kt`: only `kernLoggerTargets()` calls it without WASI, so give it a public name.

Tests:
- `commonTest` is common already, but nearly every start goes through `/bin/sh`, and some through `/proc`, `pgrep` or GNU `grep -P`. macOS and Android have `sh`; `/proc` tests stay Linux.
- Split: `commonTest` keeps the pure ones (AwaitChild, ChildEvents, StreamPlan, Failures, ExecError, Types); a new `shellTest` (Linux, macOS, Android) takes Start, Output, Control, Destination, NonUtf8.
- Windows needs a test child of its own, built from the test sources as `process` builds `shutdownChild`. It prints its arguments, so it proves the quoting.
- `ForkSignalTest`, `CloexecFallbackTest` and `DescriptorTest` stay Linux. `ClosedStandardStreamTest` and `OwnBugLinuxTest` can move to a POSIX test set.

## 4. Order of work, each step one commit

1. Common: errno by `hereOrNull`, the error seam, `WaitNumber` per platform. No new target. Small.
2. JVM on Linux arm64. Small.
3. `posixMain` out of `linuxMain`, then macosArm64 for all three modules. Medium.
4. JVM on macOS, after `fs` on the JVM off Linux (Q6 step 3). Medium.
5. Android, with the two seccomp guards. Medium.
6. Windows' pure rules in common code: quoting, batch files, environment, lookup. Medium.
7. mingwX64. Large.
8. JVM on Windows. Medium to large, as 6 and 7 settled the design.
9. `SuspendingChild` into `exec`; Node.js for all three modules. Large.
10. READMEs and target lists.

Total about 3,300 lines of code, tests not counted.

## 5. Questions for the owner

**1. What does `stop(Signal.Interrupt)` do on Windows?** The precedents disagree.
- A (recommended): send Ctrl-Break to the child's console group. The program can handle it, as Ctrl-C on Linux, and `kern:process` reads Ctrl-Break as `Interrupt` already. Windows cannot send Ctrl-C to one group. It reaches only children that share this process's console, so not one with `newSession`: that answers `StopFailed`.
- B: end the tree at once, as libuv does. Always works, never polite.

**2. What does a live `FakeChild.next()` do on JS when nothing has been emitted?** JS has one thread, so nothing can emit while it waits.
- A (recommended): throw an `IllegalStateException` that says so. It is a bug in the test, and the test fails at once.
- B: wait forever, as a real child would. The test hangs until its runner gives up.

## 6. Not verified
- Nothing ran on macOS, real Windows, Android or ARM64 hardware.
- The Apple forum pages themselves (429), only their search summary.
- That Android 12 and later kill an app's extra child processes: Android's behaviour page does not mention it, so I leave it out.
