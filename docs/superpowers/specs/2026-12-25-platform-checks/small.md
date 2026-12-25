# Module check: the small modules

Modules: `result`, `result-test`, `result-coroutines`, `text`, `fuzzy`, `number`, `path`, `env` (it has no test module),
`host`, `time`, `dirs`, `terminal`, `terminal-test`, `terminal-coroutines`, `process`, `process-test`, `test-support`.
Read at commit 7a8abbff on 2026-12-25; `process` from `HEAD`, its Apple part left out as asked.

## Short answer

- **No target is missing** outside `process`'s Apple part. Every module has all 16.
- **Run-time gaps are in `terminal`, `process`, `host` and `time`.** The largest is `terminal` on the JVM: no width, no
  answer per stream, no proper Windows console. The rest is small.
- **A documented claim is wrong:** kern says Node ends with exit code 128+N as it would without a handler. Node really
  dies by the signal, and kern can do the same.
- **CI:** the tests of all 16 published modules ran on the JVM, Node.js and wasmtime on Linux, macOS and Windows, and on
  linuxX64, linuxArm64 and mingwX64. The browser jobs, the emulator job for
  every module, and tvOS and watchOS for `dirs` and `terminal` have no run yet.

Grounding used below: "2 sources, run here"; "2 sources, not runnable here"; "1 source"; "code" (kern's own source).

## 1. Gaps, in order of value

| # | module | platform | today | possible | size |
|---|---|---|---|---|---|
| G1 | `process` | Node on Windows | Ctrl-Break ends the program without the handler | `SIGBREAK` as `Interrupt` | small, ~10 lines |
| G2 | `process` | mingwX64 | logoff and system shutdown, so also `docker stop` of a Windows container, are ignored | `Terminate`, as on the JVM | small, ~10 lines |
| G3 | `process` | Node on Linux and macOS | after a request exits with 143; `endByBrokenPipe()` answers `Unsupported` | die by the signal | small, ~40 lines |
| G4 | `terminal` | Android | one probe for all streams, `errIsTerminal` always false | `Os.isatty` per stream | small, ~10 lines |
| G5 | `host` | JVM on macOS | an errno is read by Linux's numbers | Darwin's numbers | small, ~40 lines |
| G6 | `terminal` | JVM on Linux and macOS | no width; one probe for stdin and stdout; stderr never a terminal | `isatty` and `ioctl` through FFM | medium, ~200 lines |
| G7 | `terminal` | JVM on Windows | no width, escape codes sent to a console that may print them raw, text past ASCII garbled | the calls the mingw build makes, through FFM | medium, ~200 lines |
| G8 | `time` | WASI | always `UTC`, also when the host passes `TZ` | read `TZ` | small, ~25 lines |
| G9 | `terminal` | Node on Windows | text past ASCII typed at the console is garbled | `ReadConsoleW` through `node:ffi` | medium, ~100 lines |
| G10 | `terminal` | JVM, all | a failed read or write is `Unknown`, a closed pipe too | `write` and `read` through FFM give the errno | medium, after G6 |
| G11 | `host` | Node | a throw from a handler skips `uncaughtException` listeners | hand it to them if there are any | small, ~10 lines, optional |
| G12 | `env` | JVM on macOS | a variable that is not UTF-8 is decoded by the JDK | `_NSGetEnviron` through FFM | small after G6, optional |
| G13 | `process` | JVM on Linux and macOS | `endByBrokenPipe()` is `Unsupported` | `raise(SIGPIPE)` through FFM | small after G6, optional |

### G1. Node on Windows: Ctrl-Break
- Node delivers Ctrl-Break as `SIGBREAK`, and libuv maps `CTRL_BREAK_EVENT` to it. kern listens to `SIGINT`, `SIGTERM`
  and `SIGHUP` only (`Shutdown.web.kt`), though the KDoc of `ShutdownRequest.Interrupt` promises Ctrl-Break on Windows
  and excepts only the JVM. 2 sources (Node `process.md`, libuv `src/win/signal.c`), not runnable here.
- Fix in `webMain`: also listen to `SIGBREAK` and report `Interrupt`, only when `hostOs` is Windows. The rest is right:
  a console close arrives as `SIGHUP`, and libuv keeps the process alive for the handler.

### G2. mingwX64: logoff and system shutdown
- `requestFor` in `Shutdown.mingw.kt` knows Ctrl-C, Ctrl-Break and close; the other two events fall through and Windows
  ends the process. The JVM reports both as `Terminate`, by the owner's decision W3 (`todo.md`, "JVM on Windows").
- Why it matters: `docker stop` sends `CTRL_SHUTDOWN_EVENT` to a console program in a Windows container.
  Sources: a .NET runtime issue (dotnet/runtime 35990) and a Go issue, both read only as search excerpts.
- Microsoft: a program that loads `user32.dll` or `gdi32.dll` never gets these two events. kern's test binaries for
  mingwX64 import only `KERNEL32.dll` and `msvcrt.dll` (`objdump`, run here), so they qualify.
- Fix: map `CTRL_LOGOFF_EVENT` and `CTRL_SHUTDOWN_EVENT` (both in Kotlin's bindings, checked) to `Terminate`. In
  `onStopControlEvent` block for them as for `Hangup`, since Windows ends the process once the handler returns.
- **Check a service first:** a logoff of any user reaches a service too, which should live on. HotSpot therefore ignores
  a logoff in a session that is not interactive. Do the same, or map the shutdown event alone.
- libuv ignores both events on purpose, as "only sent to services". The container case is why kern should not.

### G3. Node on Linux and macOS: end by the signal
- **Measured here**, Node 26.15.1 and Bun: with no listener, `SIGTERM`, `SIGINT` and `SIGHUP` each end the process by
  that signal (exit code null, signal set). kern's KDoc and README say Node "exits with the `exitCode`".
- **Measured here:** from an `exit` listener, `removeAllListeners(sig)` and `process.kill(process.pid, sig)` end the
  process by the signal, after the app's own `exit` listeners registered earlier have run.
- **Measured here:** `SIGPIPE` is ignored by Node, but adding and removing a listener puts it back to its default; then
  `process.kill(process.pid, 'SIGPIPE')` ends the process by it. So `endByBrokenPipe()` can work.
- **Trap, measured here:** the terminal stays in raw mode after such a death. Call `process.stdin.setRawMode(false)`
  first when `isRaw`; that restored it.
- Fix in `webMain`: where `exitCode` is null or the handler threw, end by the signal, else `process.exit(code)` as now.
  Only off Windows. macOS was not run; Node's code is the same there. Update the KDoc and the README's tables.

### G4. Android: ask each stream
- `Os.isatty(FileDescriptor)` is public since API 21 (`android.jar` and `api-versions.xml` of the installed SDK, checked
  here; the call itself was not run).
- Fix in `androidMain`: give `jvmPlatformIo` three probes for `FileDescriptor.in`, `out` and `err`. The width stays
  `COLUMNS` or 80: `Os` has no public `ioctl`. An app process has no terminal anyway; this serves a program started
  through `adb shell` or Termux.

### G5. `host`: errno on the JVM on macOS
- `Errno.valueHere()` in `jvmAndroidMain` answers Linux's number on every OS. `env` already asks macOS's `getcwd` from
  JDK 22 on and reads its errno by this table. `ENOENT` and `EACCES` are the same on both, so today's effect is small.
- 11 of the numbers differ (compared here with Kotlin's macOS bindings): `EAGAIN` 35, `ENAMETOOLONG` 63, `ENOSYS` 78,
  `ELOOP` 62, `EILSEQ` 92, `ENOTSUP` 45, `EADDRINUSE` 48, `ECONNRESET` 54, `ENOBUFS` 55, `ECONNREFUSED` 61, `EDQUOT` 69.
- **`fs`, `exec` and `socket` on the JVM on macOS (item 176, Q6 3 to 5) need this first.**
- Fix: a `darwin` column in `Errno`, and the JVM's actual chooses by `hostOs`. Keep the Apple actual, which reads the
  headers, and test the column against it in `appleTest`, as `ErrnoLinuxTest` does for Linux.
- `NativeUnavailable.NotLinux` goes away or gets a new meaning in the same work; that belongs to the `fs` report.

### G6. `terminal` on the JVM on Linux and macOS
- **Measured here** on JDK 25 and 27 under a pseudo terminal of 133 columns, stdin redirected: `System.console()` says
  no terminal, while `isatty(1)` is 1 and `ioctl(1, TIOCGWINSZ)` gives 133. So `app < input.txt` loses its colour and
  width today for no reason the system has. macOS was not run.
- Calls: `isatty`, and `ioctl` with `Linker.Option.firstVariadicArg(2)`, which arm64 macOS needs. `TIOCGWINSZ` is
  `0x5413` on Linux and `1074295912` on macOS (Kotlin's bindings).
- `terminal` supports JDK 17, so the calls go through reflection as `env`'s `ForeignGetcwd.kt` does. Move its reflective
  part into `host` (`jvmMain`) and use it from both.
- **The catch:** without `--enable-native-access` the JDK prints a four-line warning on standard error at the first
  call (seen here on 25 and 27). See the owner question.
- Without FFM on Linux, `/proc/self/fd/1` and `/proc/self/fd/2` name the terminal (`/dev/pts/0`, seen here on JDK 17 and
  25), which answers `outIsTerminal` and `errIsTerminal` on every JDK with no warning. `stty size` with `/dev/tty` as its
  input gives the width with no warning too, at about 8 ms for a child process (run here on JDK 17); JLine has such a
  provider. I would leave that child process out.

### G7. `terminal` on the JVM on Windows
- Mirror `Platform.mingw.kt` through the same FFM helper: `GetConsoleMode` per handle, `GetConsoleScreenBufferInfo` for
  the width, `SetConsoleMode` with `ENABLE_VIRTUAL_TERMINAL_PROCESSING`, `WriteConsoleW` and `ReadConsoleW`.
- `WideInput` and `WideOutput` are already in `commonMain`, so the UTF-16 logic is shared and tested.
- `ansiCapable` is always true on the JVM; with the call it gets the true answer. A `System.in` the program replaced must
  still win over `ReadConsoleW`.
- Capture `GetLastError` through `captureCallState("GetLastError")`. kern code and Microsoft's console docs; not
  runnable here, as there is no Windows JDK. A CI runner has no real console either, so tests need one made with
  `AllocConsole`, or a stand-in for the calls.

### G8. `time` on WASI: read `TZ`
- kern's docs say WASI has no such setting. It has the environment: wasmtime 52 hands `TZ` over with `--env` and with
  `-S inherit-env` (run here with a small module).
- Precedents differ. C (wasi-libc) and Go answer UTC, and neither carries zone data there. Rust's `iana-time-zone` reads
  `TZ`, else `Etc/UTC`. kern bundles the zones, and POSIX makes `TZ` the setting, so reading it follows kern's own rule.
- Fix in `wasmWasiMain`: a name the bundled table has is `Known`; no `TZ` stays `Known(UTC)`; an unknown name is
  `OffsetOnly(0, unknownName)`. A rule such as `EST5EDT,M3.2.0,M11.1.0` needs a rule reader kern lacks, so it is
  `OffsetOnly(0, null)`, the clock WASI runs on. `wasmWasiMain` needs `:env`, which has the target.
- A user who passes the host's whole environment then gets that host's zone instead of UTC: say so in the docs.

### G9. `terminal` on Node on Windows: typed text
- kern reads descriptor 0 with `fs.readSync`. libuv's file read is a plain `ReadFile`, with no console case, so the
  bytes come in the console's input code page, not UTF-8. Its `uv_tty` uses `ReadConsoleW`, but only asynchronously.
  libuv source and Microsoft's docs; the effect was not seen, as it cannot run here.
- Fix: `ReadConsoleW` through `node:ffi` when `inIsTerminal` on Windows, as `fs` does for locks (`NodeFfi.kt`), reusing
  `WideInput`. That helper would have to move to `host`. Without `node:ffi` (before Node 26.9) it stays as today.
- Prove it on a Windows machine first. Until then a sentence in `docs/reading-input.md` is owed.

### G10 to G13
- **G10:** the JDK hides the errno, so a closed pipe on the JVM is `Unknown` and the README's sample exits 1, not 141.
  `write(2)` through the G6 helper gives it, only where FFM may be used without a warning.
- **G11:** native hands such a throw to the app's hook and the JVM to its handler; on Node kern only prints it.
  `process.emit('uncaughtException', e, 'uncaughtException')` when `listenerCount` is above 0. Not tried. No kern
  module reports one in a browser today, so `reportError` there has no use yet.
- **G12:** only for values that are not UTF-8.
- **G13:** `SIG_DFL` through `sun.misc.Signal`, then `raise(13)` through FFM, ended JDK 25 and 27 by `SIGPIPE` (run here).
  `Signal.raise` itself refuses ("Unhandled signal: SIGPIPE" on 17, 21, 25 and 27).

## 2. Tables per module

"done" means built, and works or correctly answers that there is nothing.

### `result`, `result-test`, `result-coroutines`, `text`, `fuzzy`, `number`, `path`
Done on all 16 targets, the JVM on all three systems, Node and browsers included. No main code answers `Unsupported`.
`text` and `path` take Windows' separator from the host on the JVM and Node, and POSIX rules in a browser, which has no
paths of its own.

### `env`
| target | today | verdict |
|---|---|---|
| jvm Linux, Windows | variables and working directory work | done |
| jvm macOS | works; variables decoded by the JDK | done, G12 optional |
| android, linuxX64, linuxArm64, mingwX64 | works, as bytes or UTF-16 | done |
| Apple, all | works; names from Foundation, values live as bytes | done |
| Node.js | works, decoded as UTF-8 | done, documented |
| browser | no variables; `workingDirectory()` is `Unsupported` | done, there is none |
| wasmWasi | the variables the host passes; folder `/`, as C and Rust | done |

Rust's source notes that Foundation's list is itself read from the live environment, so the KDoc's "it may lack a
variable set since" on Apple may be too careful (1 source).

### `host`
| target | today | verdict |
|---|---|---|
| jvm Linux | works | done |
| jvm macOS | errno by Linux's numbers | G5 |
| jvm Windows | user id null, as Windows has none; errno numbers are Linux's, used by nothing there | done |
| android, native, Apple | works | done |
| Node.js | works | G11 optional |
| browser | OS `Other`, no user, no errno | done: `hostOs` picks path rules and folder layouts, which a page has none of |
| wasmWasi | OS `Other`, no user | done: WASI tells neither |

### `time`
| target | today | verdict |
|---|---|---|
| jvm, android, native, Apple, Node.js, browser | works | done |
| wasmWasi | zones by name work; the current zone is always UTC | G8 |

### `dirs`
| target | today | verdict |
|---|---|---|
| jvm on all three, android, native, Apple | works | done |
| Node.js, Windows included | the roots of the system it runs on | done |
| browser | `UnableToResolve(Home)` | done, there is no home |
| wasmWasi | XDG rules from the host's variables | done; no owner or mode there, so never a runtime folder |

On Windows the JVM takes home from `user.home`, native and Node ask `USERPROFILE` first. It is documented
(`docs/environment-variables.md`), so not counted as a gap.

### `terminal`, `terminal-test`, `terminal-coroutines`
| target | today | verdict |
|---|---|---|
| jvm Linux, macOS | no width, one probe for stdin and stdout, stderr never a terminal | G6, G10 |
| jvm Windows | the same, and no console mode or UTF-16 | G7 |
| android | the same probe | G4; no width possible |
| linuxX64, linuxArm64, mingwX64, Apple | works | done |
| Node.js on Linux and macOS | works | done |
| Node.js on Windows | works but for typed text past ASCII | G9 |
| browser | writes to the console, never a terminal, no input | done |
| wasmWasi | works, no width | done: preview1 has no call for the width, and `COLUMNS` works |

Reading single keys (raw mode) is not in the API on any platform, so it is a feature to decide on and not a platform gap.
`terminal-test` and `terminal-coroutines` have no gap of their own.

### `process`, `process-test` (without Apple)
| target | today | verdict |
|---|---|---|
| jvm Linux, macOS | works; `endByBrokenPipe` `Unsupported` | G13 optional |
| jvm Windows | works; Ctrl-Break stays the thread dump, decided in W3 | done |
| android | `exit` works; requests `Unsupported` | done: an app is ended by `SIGKILL` |
| linuxX64, linuxArm64 | works | done |
| mingwX64 | logoff and shutdown missing | G2 |
| Node.js on Linux and macOS | exits with a code | G3 |
| Node.js on Windows | Ctrl-Break missing | G1 |
| browser | `Unsupported`, `exit` throws | done, decided and documented |
| wasmWasi | `exit` works; requests `Unsupported` | done: no signals |

### `test-support`
Not published. All targets but its shell and limit helpers, which are Linux only and are being moved in the current work.

## 3. Continuous integration

Counted from the job logs, for the 16 published modules. Linux and Windows are run 51601123165 and 51601123182 (commit
f7cf427f), macOS is run 51589633559 (d85d6641).

| job | modules whose tests ran |
|---|---|
| JVM on Linux x64, Linux arm64, macOS arm64 and Windows x64, on JDK 25 and 17; newest JDK on Linux x64 | 16 of 16 |
| linuxX64, linuxArm64 (real ARM64), mingwX64 | 16 of 16 |
| js and wasmJs on Node.js, Linux, macOS and Windows | 16 of 16 |
| WASI on wasmtime, Linux, macOS and Windows | 16 of 16 |
| macosArm64 | 14: all but `process` and `process-test` |
| tvOS simulator | 10: also not `dirs` and the three `terminal` modules, whose targets are newer than this run |
| iOS and watchOS simulators | not read: both jobs were cancelled in that run |

- **Only linked, never run:** iosArm64, tvosArm64, watchosArm64, watchosDeviceArm64. Decided (Q1 A). `watchosArm64` is
  the one target with 32-bit pointers, so that width is never run.
- **No run yet:** all three browser jobs (added in e4801b66, whose push stopped in the setup step), and the emulator job
  for every module (cc86cef7, not pushed). Before that the emulator ran `env` and three modules outside this list.
- **No green macOS run:** of the 32 among the newest 100 runs, 28 failed and 4 were cancelled. Some ended because no runner came; in 51589633559 the JVM job
  failed in `logger`, not in these modules.
- **The JVM on Windows arm64 and on Intel Macs has no job.** GitHub lists `windows-11-arm` and `macos-26-intel` as
  standard labels. Node.js could run there too; Kotlin/Native could not on either.
- **Node shutdown is never tested with a signal:** `ShutdownNodeTest` only installs. That is how G1 and G3 stayed hidden.

**Shared Apple and Linux code tested on Linux alone.** These can move to a `posixTest` or to the new `linuxAndMacosTest`:

| tests now in `linuxTest` | code they cover | can move to |
|---|---|---|
| `env`: `WorkingDirectoryLinuxTest`, `SystemVariablesLinuxTest` | `posixMain`, `nativeMain` | `posixTest` |
| `time`: `LinuxTimeZoneTest`, `CLibraryAgreementTest` | `posixMain` | `posixTest` for the first, whose settings are stand-ins; the second needs the system's zone files, so macOS |
| `terminal`: the `StdioSink` tests and `BrokenPipeLinuxTest` with its child programs | `nativeMain`, `posixMain` | macOS, but for `/dev/full`; the child needs its binary wired for macOS |
| `terminal`: `StdinTest` | `nativeMain` | macOS, but for the `epoll` case |
| `host`: `UserIdLinuxTest` | the Apple actual has none | `posixTest` |

I judged these by their imports and did not compile them on Apple.

## 4. READMEs against the build

| README | says | should say |
|---|---|---|
| `env`, and `host` and `path` which point to it | JVM, Android, linuxX64, js, wasmJs, wasmWasi | add the release targets, in the words `terminal` and `dirs` use |
| `process` at `HEAD` | the same six | already being corrected in the working tree |
| `result`, `result-coroutines`, `text`, `fuzzy`, `number` | target list right, but tests run "on linuxX64, Node.js and wasmtime" | CI runs them on every target, browsers and simulators too |
| `terminal`, "Width" | how Linux native, the JVM and Android find it | Apple, Windows, Node.js, browser and WASI are missing |
| `terminal/docs/reading-input.md` | the JVM, Android, Linux and Node | Apple, Windows native, WASI and browser are missing |
| `dirs/docs/environment-variables.md` | Linux means linuxX64 and the JVM; strict is for "the JVM and Linux factories" | linuxArm64, mingwX64, native macOS, Node.js and WASI take part too |
| root README | the pure modules' tests run on each backend | the same correction |

`time`'s list is right. `result-test` has no README, and `test-support`'s names no targets.

## 5. Question for the owner

**On the JVM, may `terminal` call the C library when the app has not allowed it?** From JDK 22 the JDK then prints a
four-line warning on standard error, once per run. `env` accepts that on macOS, where nothing else gives the answer.
- **A (recommended): only when allowed.** `Module.isNativeAccessEnabled()` tells without a warning. An app started with
  `--enable-native-access=ALL-UNNAMED`, or whose jar's manifest has `Enable-Native-Access`, gets width, the answer per
  stream and the Windows console. All others keep today's answers, plus `/proc/self/fd` on Linux.
- **B: always from JDK 22 on.** Every program gets the right answers, and every program that prints also prints the
  warning until its author adds the flag.

Everything else has a precedent.

## 6. Order of work, each step a commit of its own

1. `process` G1, with a test that emits `SIGBREAK` in Node.
2. `process` G3, with a test that starts a Node child, sends it each signal and checks how it ended.
3. `process` G2, with a `requestFor` test in `mingwTest`.
4. `terminal` G4, checked by the emulator job.
5. `host` G5, before any JVM work on macOS.
6. `time` G8, with the variables handed in, so the test needs no host setting.
7. READMEs and docs (section 4).
8. The Linux-only tests moved to shared source sets (section 3), one module per commit.
9. CI: a JVM and Node.js job on `windows-11-arm`, and a JVM job on `macos-26-intel`.
10. After the owner's answer: `ForeignGetcwd`'s reflection into `host`, then G6, then G7, then G10, G12 and G13.
11. G9, once shown on a real Windows console. G11 whenever.

Steps 1 to 6 are about 150 lines without tests, step 10 about 500.

## 7. How it was checked

- Run here: Node 26.15.1, Bun, JDK 17, 21, 25 and 27, wasmtime 52.0.0, a pseudo terminal made with `script`, `klib
  dump-metadata` of Kotlin 2.5.0's bindings, `javap` on the Android SDK's `android.jar`. Probes: `small/node`,
  `small/java`, `small/env.wat`; upstream files read: `small/src`; CI logs: `small/log_*.txt`.
- Not run: anything on macOS, Windows or Android.
- No Gradle was started, no file in the kern tree changed, and no background process is left.
