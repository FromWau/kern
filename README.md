# kern

kern is a set of small Kotlin Multiplatform modules for the things every project ends up needing. Each module
publishes on its own. You take the one you want, and the rest stays off your classpath.

Something enters kern once two real projects already need it, never because one might.

## Modules

Pick a module from the table. The last column says what it brings along.

| module                       | what it is                                                                         | pulls in                              |
|------------------------------|------------------------------------------------------------------------------------|---------------------------------------|
| [`result`](result/README.md) | a typed-error `Result<S, E>`: an expected failure is a value, not an exception     | nothing on JVM/Android, serialization-core elsewhere |
| [`result-test`](result/README.md#testing) | test assertions for a `Result`: `assertSuccess()`, and `assertError { it is … }` checked by the compiler | `result`, kotlin-test |
| [`result-coroutines`](result-coroutines/README.md) | `suspendCatching`, flows of results (`asResult`, `mapSuccess`) and `parMapResult`, which stops at the first error | `result`, coroutines |
| [`text`](text/README.md) | kern's own text rules, such as how invalid UTF-8 decodes, shared so every module behaves the same; not for your code | `result` |
| [`host`](host/README.md) | which OS this process runs on, its effective user and what a system error means, answered once so every module agrees; not for your code except `SystemCause` | `text` |
| [`ffm`](ffm/README.md) | the Linux flags, struct layouts and C strings kern's modules hand to libc on the JVM and Android, held once so every module passes the same; not for your code | `text` |
| [`path`](path/README.md) | `Path` and `OsString`: a path held as the system's own bytes, so a name that is not UTF-8 lists, opens and deletes; one set of path rules on every target | `text`, kotlinx-io; at runtime `host` |
| [`terminal`](terminal/README.md) | stdout/stderr, reading stdin, tty and width detection, styled text, and one ANSI colour policy that honours `NO_COLOR` | `result`, `text`; at runtime atomicfu, `env`, `host` |
| [`terminal-test`](terminal-test/README.md) | `RecordingTerminal`: a test terminal that keeps what each stream was sent, feeds standard input, and fails a stream's writes or the read when told to | `terminal`; at runtime atomicfu |
| [`terminal-coroutines`](terminal-coroutines/README.md) | `outEach` for a `Flow`: writes it to stdout in chunks of about 64 K characters, stopping at the first failed write to stdout | `terminal`, coroutines |
| [`logger`](logger/README.md) | a logger that throws nothing unless the stack or the memory is full: every destination is a sink with its own queue, so a log call waits for a sink to write only where you ask for that | `result`, `terminal`, coroutines; at runtime `text`, atomicfu, datetime, serialization-json |
| [`logger-file`](logger-file/README.md) | `FileSink`: a log file that rolls by size, survives rotation and deletion and fails with `fs`'s typed `FileError` | `logger`, `fs`; at runtime `text`, atomicfu |
| [`logger-sentry`](logger-sentry/README.md) | `SentrySink`: entries as Sentry events, breadcrumbs and logs, each from its own level | `logger`; at runtime the Sentry KMP SDK |
| [`logger-slf4j`](logger-slf4j/README.md) | an SLF4J 2.0 provider: what a library logs through SLF4J reaches the sinks of `Log`, with the MDC, markers, key-value pairs and the thread's name as fields | at runtime `logger`, slf4j-api |
| [`logger-test`](logger-test/README.md) | test sinks: `TestSink` waits for what your code logs, `RecordingSink` records each write of a sink of your own | `logger`, coroutines, kotlin-test; at runtime atomicfu |
| [`crash-screen`](crash-screen/README.md) | a crash screen for a Compose app: catches a crash, saves its report and shows it with the trace, the last log lines and a button to start the app again | `logger`, `dirs`, `result`, Compose; at runtime `host`, `text`, Material 3, serialization-json; on Android, iOS and macOS `fs`; on Android `androidx.activity` |
| [`dirs`](dirs/README.md) | where an app's config, data, state, cache and temp belong, as `Path`s read from the environment without a text step | `env`, `path`, `result`; at runtime `host`, `text` |
| [`fs`](fs/README.md) | calls on kern's `Path` that return typed errors: read, write by rename or in place, append, list, walk, move, delete and lock, a name that is not UTF-8 included; `mayExecute()` and `currentUserId()`; also on Node.js and WASI; a browser answers `Unsupported` | `dirs`, `path`, `result`, `host`, kotlinx-io; at runtime `ffm`, `env`, `text` |
| [`fs-test`](fs-test/README.md) | test helpers for `fs`: `scratchDir()`, and `symlinkTo`, `hardLinkTo`, `chmod` and `mkfifo` failing with `fs`'s `FileError` | `fs`, `result-test` |
| [`fs-coroutines`](fs-coroutines/README.md) | `awaitLock`: the `fs` file lock, waiting by suspending instead of blocking the thread; `changes()` and `textChanges()`: a flow of a file's `info()` or text each time it changes, by the system's watch, a lookup on a timer, or for `/proc` and `/sys` a read on a timer | `fs`, coroutines; at runtime `ffm`, `host` |
| [`permissions`](permissions/README.md) | whether the app holds a runtime permission, and `request` to ask the user through Android's dialog or, on the desktop, your own prompt with the answer remembered; a permission not granted is a typed error, `requiring` runs work once every permission it needs is granted, and `grants` follows a grant as it changes | `result`, coroutines; on Android `androidx.activity`; elsewhere `dirs`, `fs`, `path`; at runtime atomicfu, and serialization-json elsewhere |
| [`permissions-test`](permissions-test/README.md) | `FakePermissions`: holds the grants a test chooses, answers each request as scripted, records what was requested, and emits each change through `grants` | `permissions` |
| [`process`](process/README.md) | `onShutdownRequest` or `stopOnShutdownRequest`: a handler, or a flag your loop polls, for Ctrl-C, `SIGTERM` and `SIGHUP`, then the shell's 128+N exit code; `handleWriteSignals`: a write to a closed pipe fails instead of ending the process; `exit(code)`: end the process, as Rust's `std::process::exit` | `result`; at runtime `host` |
| [`process-test`](process-test/README.md) | `FakeShutdownSource`: sends a shutdown request to your handler or stop in a test and records the exit code, without exiting | `process` |
| [`exec`](exec/README.md) | `SystemStarter.start`: run a program with the argument list you give, read its stdout and stderr as it writes them, `stop` it by a signal or `detach` from it; nothing stops behind your back | `result`, `path`, `env`, `dirs`, `host`; at runtime `fs`, `ffm`, `text`, kotlinx-io |
| [`exec-coroutines`](exec-coroutines/README.md) | a child's events as a `Flow` and a suspending `awaitExit` | `exec`, coroutines |
| [`exec-test`](exec-test/README.md) | `FakeStarter`: scripts what each command does, runs no process, and records the commands and children | `exec`; at runtime atomicfu |
| [`socket`](socket/README.md) | Unix domain sockets: `connect`, `listen` and `serve`, lines or bytes read without blocking a thread, `UnixSocket.pair()`, and file descriptors passed to the other end; every failure is a typed error | `result`, `fs`, `path`, `host`, coroutines; at runtime atomicfu, `ffm`, `text` |
| [`env`](env/README.md) | environment variables as the system holds them (`getOs`, `allOs`) or as text with a typed error (`variables[name]`, `all()`), read through a `Variables` a test can replace, `MapVariables` holding ones that came from elsewhere; `splitPaths`; `workingDirectory()`: the process's working directory as a `Path`, or why it has none | `host`, `path`, `result`; at runtime `text` |
| [`fuzzy`](fuzzy/README.md) | `didYouMean`: the name someone most likely meant by a word that is not one, and `editDistance` | nothing |
| [`number`](number/README.md) | numbers read the same on every target where the standard library differs: `hexFloatToDoubleOrNull` reads a C hex float such as `1.8p1`, which `toDouble()` refuses on JS and Wasm | nothing |
| [`time`](time/README.md) | `timeZoneOf(name)`: kotlinx-datetime's `TimeZone` by its IANA name, `UTC` or an offset, alike on every target, WASI included, from the IANA table kotlinx-datetime-zoneinfo bundles, with a typed error for a name it lacks; `currentTimeZone()`: the zone the system is set to, or only its offset when the system names none | `result`, kotlinx-datetime, kotlinx-datetime-zoneinfo; at runtime `env` on native Linux and Apple |

`fs-test`'s `scratchDir()` makes a fresh folder under `TMPDIR` when that is an absolute path. Otherwise it uses the
platform's temp folder.

Add a module by its name:

```kotlin
implementation("com.fromwau.kern:result:$kernVersion")
```

Published versions are listed at [maven.frommhund.xyz](https://maven.frommhund.xyz/#/releases/com/fromwau/kern). You
can read it without credentials.

With `result`, your own function returns its failure as a value:

```kotlin
fun findUser(id: Long): Result<User, CrudError> = users[id].toResult { CrudError.NotFound(id) }
```

Every kern function that returns a value marks it as one to use. With Kotlin's return value checker on, a dropped
`Result` warns. `onSuccess`, `onError`, `bind`, `collect` and the `result-test` assertions are exempt. See
[must-use results](result/README.md#must-use-results).

**Targets:** JVM, Android and linuxX64 in a local build, and the web (JS and Wasm, tested on Node.js and in Chromium,
Firefox and WebKit, and WASI, tested on wasmtime) where a module has code for it. A release also publishes the targets
kern's CI tests on GitHub Actions, where a module has code for them: linuxArm64, Windows native (mingwX64), and macOS,
iOS, tvOS and watchOS.
These modules differ:

- `result`, `result-test`, `result-coroutines`, `text`, `fuzzy` and `number` build every Kotlin target that is not
  deprecated. Their tests run on each compiler backend here: the JVM, Kotlin/Native on linuxX64, Node.js and the
  browsers for JS and Wasm, and wasmtime for WASI.
- `logger-slf4j` builds for the JVM and Android only.
- `logger-sentry` has no watchosDeviceArm64, which Sentry's own library does not publish.
- `crash-screen` builds for the JVM, Android, js, wasmJs, macosArm64, iosArm64 and iosSimulatorArm64, the targets
  Compose has a UI for.
- `exec`, `exec-coroutines`, `exec-test` and `socket` build for the JVM, linuxX64 and linuxArm64 only.
- `fs` and `fs-test` build the web targets too, and make files on Node.js and under WASI, in the folders the host
  pre-opened; a browser answers `Unsupported`.
- `time` builds the web targets too, with the same zones there as everywhere else.
- `permissions` has no iOS, tvOS or watchOS target.

A local build leaves the extra targets off; one line in `gradle.properties` turns each group on:
`kern.linuxArm64Target=true`, `kern.mingwTarget=true` or `kern.appleTargets=true`. Two kinds of test run only when asked
for:

- In browsers, a download of several hundred megabytes for each engine:
  `./gradlew jsBrowserTest wasmJsBrowserTest -Pkern.browsers=chromium,firefox,webkit`.
- On an Android emulator, which Gradle downloads and starts, and which needs KVM:
  `./gradlew atdApi30AndroidDeviceTest -PkmpDeviceTests=true`.

## Requirements

- Kotlin 2.5.0 or newer.
- The JVM and Android artifacts are Java 17 bytecode, so they need JDK 17 or newer; `crash-screen`, `exec`,
  `exec-coroutines`, `exec-test`, `ffm`, `fs`, `fs-coroutines`, `fs-test`, `logger-file`, `permissions`,
  `permissions-test` and `socket` need JDK 22 or newer on the JVM.
- Android needs `minSdk` 26 and `compileSdk` 37.
- The native and web targets have no such requirement, except `fs`'s file locks on Node.js, which need `node:ffi`:
  Node 26.9 or newer, or 26.1 to 26.8 with `--experimental-ffi`.

## License

Licensed under [Apache-2.0](LICENSE).
