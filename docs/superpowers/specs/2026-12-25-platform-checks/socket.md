# Module check: `socket` and `ffm`

Read on 2026-12-25 against the working tree (`dev`). Nothing in the kern tree was changed, no Gradle was run.
Grounding tags: **[2, run]** two sources and run here; **[2]** two sources, not runnable here; **[1]** one source;
**[read]** read in kern's code; **[open]** not found out, CI has to show it.

Owner decisions this keeps, from `todo.md` item 176:
- Q3 A: "`socket` leaves out WASI", "`logger-slf4j` and `ffm` stay JVM and Android".
- Q1 A: an Apple device target counts as tested when CI links it and its simulator twin runs.
- Q4 A: Android counts on the emulator. Q5 A: no iosX64.
- Q6, gap 5: "`socket` on Apple, Windows, Node.js and Android, native and JVM". Gap 3 (the JVM on macOS and Windows)
  replaces the path design's "No fs on the JVM off Linux".
- 169: "FFI is preferred over JNI", JNI only while Android has no `java.lang.foreign`.

---------------------------------------------------------------------------------------------------------------------

# 1. `socket`

## 1.1 Targets

| Target | Today | Possible | Verdict |
|---|---|---|---|
| jvm, Linux x64 and arm64 | works, through FFM | all | done |
| jvm, macOS arm64 (and x64) | built, answers `Unsupported(NotLinux)` | all, descriptors included, through FFM | **gap (runtime)** |
| jvm, Windows x64 and arm64 | built, answers `Unsupported(NotLinux)` | everything but descriptors, through FFM on `ws2_32` | **gap (runtime)** |
| android | not built (`kern.androidTarget=false`) | all, descriptors included, through JNI | **gap** |
| linuxX64, linuxArm64 | works | all | done |
| mingwX64 | not built | everything but descriptors | **gap** |
| macosArm64 | not built | all | **gap** |
| iosArm64, iosSimulatorArm64 | not built | all, inside the app's container or app group | **gap** |
| tvosArm64, tvosSimulatorArm64 | not built | as iOS | **gap** |
| watchosArm64, watchosDeviceArm64, watchosSimulatorArm64 | not built | API is there; what a real watch allows is **[open]**, see 1.6 | **gap** |
| js, wasmJs on Node.js, Linux and macOS | not built | connect, listen, serve, pair; no descriptors | **gap** |
| js, wasmJs on Node.js, Windows | not built | only `pair()`. Node's `net` reaches named pipes there, not Unix sockets | build, connect and listen answer `Unsupported` |
| js, wasmJs in a browser | not built | nothing of the system | comes with the js target, answers `Unsupported(Browser)`, as `fs` does |
| wasmWasi | not built | preview1 can neither open nor connect a socket | **leave out**, owner's Q3 A |

## 1.2 What each system can do

| | Linux, Android | Apple | Windows | Node.js on Linux/macOS |
|---|---|---|---|---|
| Path room, NUL not counted | 107 bytes | 103 by `sizeof(sun_path)`; the kernel takes 252 (below) | 107 bytes, UTF-8 | as its host |
| Descriptors (`SCM_RIGHTS`) | 253 a message | 254 a message | none | none in `net` |
| `socketpair` | yes | yes | none | none in `net` |
| Close on exec in one step | `SOCK_CLOEXEC`, `accept4` | no: `fcntl` after | `WSA_FLAG_NO_HANDLE_INHERIT`; an accepted socket needs `SetHandleInformation` | libuv does it |
| No SIGPIPE | `MSG_NOSIGNAL` | `SO_NOSIGPIPE`, inherited by accepted sockets | no such signal | Node ignores it |
| Connect to a live server with a full backlog | `EAGAIN` | `ECONNREFUSED` | **[open]** | as its host |
| Connect to a regular file | `ECONNREFUSED` | `ENOTSOCK` | **[open]** | Linux: `ECONNREFUSED`, run here |
| Waiting | epoll and eventfd | kqueue | `WSAPoll` | Node's own loop |

Grounding:
- **Apple path length [2]**: xnu `sockargs` and `unp_bind`/`unp_connect` bound the address by `SOCK_MAXADDRLEN` 255, not by
  the 104 bytes of `sun_path`; libuv's `union uv__sockaddr_un` uses that room on purpose. Node's documentation still says
  103. The address length is one byte (`sa_len`), so 255 - 2 = 253 bytes with the NUL.
- **Apple descriptors [1, xnu]**: `sockargs` doubles the room for the descriptors and refuses past `MCLBYTES` 2048, so
  (2048 - 12) / 8 = 254. kern's `MAX_FDS` of 253 holds on both. `unp_internalize` wants `cmsg_len` equal to the whole
  control length; Apple's 4-byte alignment makes that so by itself.
- **Apple at the descriptor limit [1, xnu]**: `recvmsg` fails with `EMSGSIZE`, the descriptors are closed and the bytes stay
  queued. That is what `SocketError.DescriptorsDropped` promises, by another way than Linux's `MSG_CTRUNC`.
- **Windows [2]**: Microsoft's "AF_UNIX comes to Windows": stream only, no ancillary data, no `socketpair`, no autobind;
  path as UTF-8. The JDK (`UnixDomainSockets.c`) and Rust's std (`std::os::windows::net`, stable since 1.102.0 in its main
  branch) do the same: 108-byte `sun_path`, UTF-8, a name that is not Unicode refused. From Windows 10 1803.
- **Node [2, run here on 26.15.1]**: its docs say named pipes on Windows. Run here: `connect` errors carry `code`
  `ENOENT`, `ENOTDIR`, `ECONNREFUSED`, `ELOOP`; `readable`/`read()` and `write()`/`drain` fit kern's `Connection`; a half
  close works with `allowHalfOpen`.
- **Peer credentials**: `socket` has no API for them on any target, so there is nothing to port and no gap. If one is
  wanted later: `SO_PEERCRED` (Linux, Android), `getpeereid` and `LOCAL_PEERPID` (Apple; `getpeereid` is in
  `platform.posix`), only a process id on Windows (`SIO_AF_UNIX_GETPEERPID`), nothing on Node.
- **Abstract names**: kern refuses them today on Linux as `InvalidPath(Empty)` or `InvalidPath(Nul)`. Keep that everywhere.
  Apple has none; Microsoft's post claims them for Windows. No gap.

## 1.3 Before any target: split the module

`commonMain` assumes Linux and threads today. Three things block every new target:

1. **epoll is in `commonMain`** (`Epoll.kt`, `PollerCalls.epollCreate/eventfd/addWake`, `PollerFds`, `SocketCall`'s names).
2. **Errnos are compared by their Linux number** (`Errno.EAGAIN.linux` in `SocketErrno.kt`). Must become
   `Errno.EAGAIN.valueHere()`. On the JVM `valueHere()` itself answers Linux's number always
   (`host/Errno.jvmAndroid.kt`), so `host`'s `Errno` needs a Darwin column first. `fs` on the JVM on macOS needs the same.
3. **`Dispatchers.IO` as a public default and in `Outbox`**: kotlinx.coroutines has it for JVM and native only, so
   `commonMain` stops compiling with a web target. Use an `internal expect val` (IO there, `Dispatchers.Default` on the web).
   `fs-coroutines` meets the same wall; share the answer.

Source sets after the split:

```
commonMain            public API, UnixSocket, Outbox, Users, MadeOn, Serve, Connection, Listener
  systemMain          SocketCalls, PollerCalls, SharedPoller, SystemConnection, SystemListener, SocketErrno
    jvmAndroidMain    the poller thread
      jvmMain         FFM: Linux, macOS, Windows, chosen once by hostOs
      androidMain     JNI
    nativeMain        PosixPollerThread (pthread is in the mingw bindings too)
      posixMain       open, connect, bind, recvmsg, sendmsg
        linuxMain     epoll, accept4, socket.def
        appleMain     kqueue, fcntl
      mingwMain       winsock
  webMain             node:net; no SystemConnection
```

The seam is already right: `Connection` and `Listener` are interfaces, and only `connectTo`, `listenAt`,
`connectedPair` and `unableToReach` need to become `expect`.

Changes to the seam that pay off on every target:
- `PollerCalls`: replace `epollCreate` + `eventfd` + `addWake` by one `open(): Result<PollerHandle, Failed>`; `await`, `arm`,
  `disarm`, `wake` and `close` take the handle. kqueue needs no second descriptor, Windows needs a table.
- `MessageCalls`: pass descriptors as an `IntArray` and not as encoded control bytes. `Rights` is Linux 64-bit only: Apple has a
  12-byte header with a 4-byte length, alignment 4 and `SOL_SOCKET` 0xffff, and 32-bit Android has a third layout.
- `Received`: a new case `DescriptorsDropped` with no bytes, for Apple's `EMSGSIZE`.
- `SUN_PATH_BYTES` becomes a value of the host: 108 on Linux, Android and Windows, 253 on Apple.
- Public: `SocketCall` gains `Kqueue`, `Kevent`, `WsaPoll`; `PathTooLong`'s text stops saying 107; a write with descriptors
  where the system passes none answers `SocketError.Unsupported(why)` with a new `NativeUnavailable` case, such as
  `NoDescriptorPassing`. `NotLinux` needs a new name and text once macOS and Windows work (shared with gap 3).

Size: medium, about 300 changed lines, no new behaviour. Tests stay green on Linux throughout.

## 1.4 Gap by gap

### A. Apple native (macOS, iOS, tvOS, watchOS): medium, about 250 lines and 120 of tests
- Mirrors `SocketCalls.linux.kt` and `Poller.linux.kt`; goes in `posixMain` and `appleMain`.
- Bindings checked with `klib dump-metadata` for macOS, iOS, tvOS, watchosArm64 and watchosDeviceArm64: `platform.posix` has
  `socket`, `socketpair`, `connect`, `bind`, `listen`, `accept`, `sendmsg`, `recvmsg`, `SO_NOSIGPIPE`,
  `F_DUPFD_CLOEXEC`, `pthread_create`. `platform.darwin`, dumped for macOS, iOS and watchosArm64 (not tvOS and watchosDeviceArm64), has `kqueue`, `kevent64`
  and `EV_DISPATCH`. **`sockaddr_un` is in neither.** Write it as bytes: length, family, path. That avoids a cinterop, so Linux
  can still compile the Apple klibs.
- Descriptor flags: `fcntl(F_SETFD, FD_CLOEXEC)` and `fcntl(F_SETFL, O_NONBLOCK)` after `socket`, `socketpair`, `accept`
  and for each received descriptor. A child started at that moment can inherit one: Apple has no atomic call. Document it.
- Poller: `kqueue()` (closed on exec and on fork by the kernel, xnu `kern_event.c`), `kevent64` with `udata` as the
  registration number, which is 64 bits even on watchosArm64 with its 32-bit pointers. `EV_ADD | EV_ONESHOT` for
  `EVFILT_READ` and `EVFILT_WRITE`, `EVFILT_USER` with `NOTE_TRIGGER` to wake.
- Errnos: `ENOTSOCK` (new in `host`'s `Errno`, as is `EMSGSIZE`) on connect is `Refused`; `EMSGSIZE` on receive is `DescriptorsDropped`.
- Full backlog: see the owner question in 1.7.
- Needs first: `fs`, `fs-test` and `test-support` on tvOS and watchOS (gap 1, built, not yet run in CI).
- Nothing answers `Unsupported`.

### B. The JVM on macOS: small to medium, about 220 lines in `socket`, with `ffm`'s part in section 2
- FFM, mirroring `LibC.kt`; the calls of A.
- Not `java.nio`: `SocketChannel` with `StandardProtocolFamily.UNIX` works there, but passes no descriptors, hides its own,
  and tells a missing file from a denied one only by the exception's message, which kern never reads.
- Needs first: `host`'s Darwin errnos, `ffm`'s macOS values, and `fs` on the JVM on macOS (gap 3), since `listen` asks `fs`
  for the file type and deletes through it.

### C. Android: medium, about 150 lines of C, 120 of Kotlin
- A JNI library `kern_socket.c` in `src/androidMain/c`, built by `kmp-android-jni` as `env`'s is. Each function answers the
  result or minus the errno, exactly `SocketCalls`' contract. The kernel is Linux: epoll, `accept4`, `eventfd`, all of it.
  C's `CMSG_*` macros settle the 32-bit layouts.
- Why JNI and not the platform's API **[checked in `android.jar` 37.2]**: `android.system.Os` has public `socketpair`, `bind`, `connect`,
  `sendmsg` and `recvmsg`, but the last two are API level 31, above kern's minSdk 26, no epoll is offered, and the SDK has no
  public address class for a Unix path (`UnixSocketAddress` is absent). `LocalSocket` does name files and pass descriptors, but blocks a
  thread per read and fails with a plain `IOException`, whose cause only its message tells.
- What an app may do **[1, AOSP sepolicy main]**: make a socket file in its own data (`untrusted_app_all.te`:
  `app_data_file:{ lnk_file sock_file fifo_file } create_file_perms`) and connect to itself (`domain.te`:
  `self:unix_stream_socket ... connectto`). `mls` lets `connectto` through only at the same level, and `seapp_contexts` gives each
  app its own from targetSdk 28. So: between the processes of one app yes, between two apps no, which is `Denied`.
- Without the library for a device's ABI: `Unsupported(UnsupportedCpu)`.
- `androidTarget` on in `gradle.properties`; `androidDeviceTest` needs the actuals of `Descriptors.kt`.

### D. Windows native (mingwX64): medium to large, about 350 lines
- `mingwMain`. `platform.posix` has `WSAStartup`, `WSASocketW`, `connect`, `bind`, `listen`, `accept`, `send`, `recv`,
  `ioctlsocket`, `WSAPoll`, `closesocket`, `WSAGetLastError`, `AF_UNIX`. `sockaddr_un` is missing (Kotlin's mingw ships no `afunix.h`):
  write the bytes, or declare the struct in a `.def`, as ktor does.
- A `SOCKET` is 64 bits, kern's calls take an `Int`: only 32 bits are significant, and the JDK casts too.
- Poller: `WSAPoll` sees no change of its set while it waits, so `arm` and `disarm` change a table and wake the thread through a
  loopback UDP socket, as libwebsockets does. Alternatives: `WSAEventSelect` (ktor) stops at 64 sockets a wait; wepoll (the JDK)
  uses undocumented calls. **No source says `WSAPoll` takes `AF_UNIX`: probe it on `windows-2025` before writing the rest [open].**
- Errors: Winsock's own numbers (10013, 10035, 10054, 10061), not the C runtime's. `host` needs them, beside
  `WindowsError`. What a connect to a missing path answers is **[open]**, so on a refusal ask `fs` what is there: nothing is
  `NotFound`, anything is `Refused`.
- **`fs` gap found on the way**: `fs` knows only the symlink and junction reparse tags (`ReparseData.kt`). A Unix socket file is a
  reparse point with `IO_REPARSE_TAG_AF_UNIX`; Go answers a socket for it. Without `FileType.Socket` there, a dead server's
  file is never replaced. Fix in `fs` first.
- `pair()`: no `socketpair`. See F.
- `Unsupported`: a write with descriptors. `OwnedFd.dup` and `close` can use `_dup` and `_close`.

### E. The JVM on Windows: medium, about 300 lines
- FFM on `ws2_32`, the same calls as D. The JDK's linker captures `WSAGetLastError` (`Linker.Option.captureCallState`), so codes
  stay typed. `java.nio` would again leave only messages.
- `ws2_32` is not in the default lookup: `SymbolLookup.libraryLookup`, so `ffm` needs a handle function that takes a library.
- Needs first: `fs` on the JVM on Windows (gap 3), D's error table, D's `WSAPoll` answer.
- `Unsupported`: a write with descriptors, `OwnedFd.dup`.

### F. JS and Wasm on Node.js: medium, about 350 lines
- `webMain`, `node:net` through `nodeModuleOrNull`, typed as in `fs`'s `Node*.kt`. Errors by `code` through `Errno.namedOrNull`.
- Node being asynchronous is no obstacle, since `connect`, `listen`, `accept`, reads and writes all suspend:

  | kern's `Connection` / `Listener` | Node |
  |---|---|
  | `receive` | `socket.read()`; null is `NothingYet` |
  | `awaitReadable` | `readable`, `end`, `close`, `error` |
  | `send` / `awaitWritable` | `write()`; false, then `drain` |
  | `finishSending` | `end()`, with `allowHalfOpen: true` |
  | `accept` | a queue filled by `connection` |

- Traps, all seen in the probe or in libuv's source:
  - A bind in a missing folder answers `EACCES`: libuv turns `ENOENT` into it. Ask `fs` to tell `NotFound` from `Denied`.
  - `server.close()` removes the socket file itself, after kern may have let a second server take the path. Order it.
  - After a reset with unread bytes the last data was still readable though `close` said it had an error, so read before reporting.
  - `read(n)` with fewer than n bytes waiting answers null: always call `read()` without a count.
  - `net` takes the path as a string, so a name not in UTF-8 cannot be reached. Needs a typed answer:
    `InvalidPath(path, PathProblem.NotUtf8)`. The same case serves Windows.
  - An open handle keeps Node's process alive, where kern's poller thread on the JVM is a daemon. Document it.
- **`pair()`** is not a suspend function and Node has no `socketpair`. Two ends joined in memory, a small `Connection` in common
  code, give every promise of `pair()`, since `UnixSocket` exposes no descriptor. Use the same one on Windows (D, E): no temp file, no
  race, and it is tested on Linux. (`stream.duplexPair` does it too, run here, but only from Node 20.17 and 22.6.)
- `Unsupported`: a write with descriptors, `OwnedFd.dup`, connect and listen on a Windows host, everything but `pair()` in a
  browser. In a browser `pair()` should also answer `Unsupported(Browser)`, so that one answer covers the page.
- Descriptors a peer sends to Node are closed by the kernel unseen, so `DescriptorsDropped` cannot be told. Document it.
- `kernWebTargets()` includes WASI. Make `jsAndWasm()` in `KernTargets.kt` public under its own name.

## 1.5 Tests and CI

- **Move first**: 19 test files use `runBlocking`, which JS and Wasm lack. `UnixSocketTest`, `UnixSocketServerTest`, `PairTest`,
  `ReceiveTest`, `OutboxTest`, `DispatcherTest`, `ReadmeSnippets`, `SocketErrorTest` stay in `commonTest` on `runTest`.
  `SharedPollerTest`, `SystemSocketTest`, `SocketErrnoTest`, `PollerLifecycleTest`, `FdPassingTest`, `OwnedFdTest` go to `systemTest`;
  `EpollTest` to Linux. Tests with descriptors do not run on Windows: they pin `Unsupported` there.
- `RefusedTest` and the actuals in `Descriptors.linux.kt` move to `posixTest`. `DroppedDescriptorsLinuxTest` and
  `PathTooLongAtLimitLinuxTest` go to Linux and macOS, on the `linuxAndMacos` shell helper being written now. iOS, tvOS and watchOS start
  no process. `ListenNonUtf8LinuxTest` stays on Linux: APFS refuses such a name.
- **Scratch paths are too long.** `scratchDir()` adds 50 characters. Counted: a simulator's temp folder is about 100, an app's in the
  simulator 165, Android's cache folder about 47, Windows' temp about 40. So a simulator passes only with Apple's 253-byte room, and
  Android and Windows leave about 10 to 17 characters for a name. Give the socket tests a short scratch name.

| Target | Job | Change |
|---|---|---|
| macosArm64, iOS, tvOS, watchOS | `ci-macos.yml`: `macos-arm64`, `ios`, `tvos`, `watchos` | none; drop `kern.appleSupported=false` |
| JVM on macOS, on Windows | `ci-macos.yml` and `ci-windows.yml`: `jvm` | drop `-x :socket:jvmTestOnTarget` and the `LinuxOnlyJvmTest` filter; that test goes |
| mingwX64 | `ci-windows.yml`: `mingw-x64` | none; drop `kern.mingwSupported=false` |
| Android | `ci-linux.yml`: the emulator job | none; drop `kern.androidTarget=false` |
| js, wasmJs | the `node` jobs on Linux x64/arm64, macOS, Windows; the browser job | a `BrowserGateTest`, as in `fs` |

`release.yml` line 137 and the README's target lines name `socket` as Linux only.

## 1.6 Not settled
- **watchOS on a real watch.** Apple's TN3135: "The BSD sockets API doesn't work for networking on watchOS under any
  circumstances", and "the simulator always allows low-level networking". It speaks of networking; whether a Unix socket inside
  the app is meant is not said, and ktor's maintainers could not tell either (their PR 4024). Nothing here can test it. Building it follows Q3 A and
  Q1 A, with a line in the README that a real watch is unverified.
- Windows: `WSAPoll` with `AF_UNIX`, a missing path, a full backlog, a connect to a regular file. One CI probe answers all four.

## 1.7 Question for the owner

**On Apple a live server with a full backlog looks dead. What does `listen` do?** macOS answers `ECONNREFUSED` for both (xnu
`unp_connect`; its backlog is capped at 128, `kern.ipc.somaxconn`), where Linux answers `EAGAIN` for the live one. `listen` deletes a
socket file that refuses, so on a Mac it could take the path of a running, overloaded server.
- A (recommended): on Apple only, `listen` asks a refusing socket file again for up to one second before it replaces it. A dead
  file then costs that second.
- B: replace at once and document it, as the race between two servers is documented already.

No precedent: C and Rust never delete the file, and `connect` itself simply reports `Refused`, as POSIX has it.

## 1.8 Order of work
1. Split the module, `valueHere()`, the new seam, the dispatcher. Linux only, no new behaviour. Medium.
2. Move the tests to `commonTest`/`systemTest`/`posixTest`, short scratch names. Small.
3. Apple native (A). Medium. Needs gap 1 green.
4. Android (C). Medium. Needs nothing else, so it can go before 3.
5. The in-memory pair, then Node.js and the browser gate (F). Medium.
6. The Windows CI probe; `FileType.Socket` in `fs` on Windows; Winsock errors in `host`. Small.
7. Windows native (D). Medium to large.
8. The JVM on macOS (B), after `ffm` and gap 3. Small to medium.
9. The JVM on Windows (E), after 7 and gap 3. Medium.
10. README, KDoc, `release.yml`, the root README. Small.

About 2,000 lines of main code and C, 600 of tests. Large as a whole.

## 1.9 Found on the way
- `UnixSocket.pair()`'s KDoc says to "pass one end's descriptor to a child process". No public API gives a `UnixSocket`'s descriptor, so
  nobody can. Drop the sentence.
- The README's **Targets** line names JVM and linuxX64 but not linuxArm64, which is built and tested.
- `/kmp`'s matrix page says Linux skips the compile of a module with an Apple cinterop, with only a warning; kern's memory note of
  2026-12-08 (Kotlin 2.4) says it compiles, cinterop included. Not run here. The plan above needs no Apple cinterop, so either is fine.

---------------------------------------------------------------------------------------------------------------------

# 2. `ffm`

## 2.1 Targets

| Target | Today | Verdict |
|---|---|---|
| jvm on Linux | works | done |
| jvm on macOS | the class files load, but the numbers are Linux's | **gap (runtime)** |
| jvm on Windows | the same | **small gap (runtime)**: handles and error capture, no constants |
| android | flags only, no FFM on Android | done |
| every native, js, wasmJs, wasmWasi | not built | leave out, owner's Q3 A: native reads the system's headers, the web has no libc |

## 2.2 Should `ffm` grow, or should those JVMs use plain JDK APIs?

**macOS: grow `ffm`.** `java.nio` has no descriptor passing, no `fcntl` lock and no typed cause, and kern may not read messages. It is
also cheap, as the layouts are few and the same on Intel and Apple chips. Reuse the shape `OpenFlag` has for ARM: one more column.

**Windows: no constants in `ffm`.** Nothing in `LinuxFlags.kt` or `Layouts.kt` exists there. `ffm` gets two helpers: a handle from
a named library (`kernel32`, `ws2_32`), and `CapturedErrno` widened to `GetLastError` and `WSAGetLastError`. Winsock's numbers stay in
`socket`, their only user. Where a JDK call does the whole job with a typed answer, use that instead.

Values for macOS, from xnu's `fcntl.h`, `socket.h` and `event.h` **[1, Apple's own source]**; Kotlin's macOS bindings hold them too, so a
native test can check the table:

| | Linux | macOS |
|---|---|---|
| `O_NONBLOCK`, `O_APPEND`, `O_NOFOLLOW` | 0x800, 0x400, 0x20000 | 0x4, 0x8, 0x100 |
| `O_CREAT`, `O_TRUNC`, `O_EXCL` | 0x40, 0x200, 0x80 | 0x200, 0x400, 0x800 |
| `O_NOCTTY`, `O_DIRECTORY`, `O_CLOEXEC` | 0x100, 0x10000, 0x80000 | 0x20000, 0x100000, 0x1000000 |
| `O_PATH` | 0x200000 | none (0x200000 is `O_SYMLINK`, so a wrong table opens something else) |
| `AT_FDCWD` | -100 | -2 |
| `F_GETFL`, `F_SETFL`, `F_DUPFD_CLOEXEC` | 3, 4, 1030 | 3, 4, 67 |
| `MSG_DONTWAIT`, `MSG_NOSIGNAL`, `MSG_TRUNC`, `MSG_CTRUNC` | 0x40, 0x4000, 0x20, 0x8 | 0x80, 0x80000, 0x10, 0x20 |
| `MSG_CMSG_CLOEXEC`, `SOCK_NONBLOCK`, `SOCK_CLOEXEC` | yes | none |
| `SOL_SOCKET` with `SCM_RIGHTS` | 1, 1 | 0xffff, 1 |
| `AF_UNIX`, `SOCK_STREAM`, `POLLIN`, `struct pollfd` | same | same |
| memfd and seals | yes | none |

`msghdr` on macOS is 48 bytes: `msg_iov` 16, `msg_iovlen` 24 (an int), `msg_control` 32, `msg_controllen` 40 (32 bits), `msg_flags` 44.
`cmsghdr` is 12 bytes: length 0, level 4, type 8, alignment 4. New: `kevent64_s`, 48 bytes: ident 0, filter 8, flags 10, fflags 12,
data 16, udata 24.

A flag macOS lacks must not come back as a number. Make the per-system value nullable, as `Errno.linux` is.

## 2.3 How
- `jvmAndroidMain`: `LinuxFlags.kt` becomes `SystemFlags.kt`, each enum with a `linux` and a `macos` number and `bit` for the host.
  `ffm` then depends on `host` for `hostOs`; `host` does not use `ffm`, so no cycle.
- `jvmMain`: `SocketMessage` becomes one layout per system behind the same names; `Kevent`; `libraryHandle(library, name, ...)`.
- `libcHandle` works on macOS unchanged. `fcntl` and `open` are variadic there and need `firstVariadicArg`, or arm64 passes the argument
  in the wrong place; `socket`'s `fcntl`, `fs`'s `openat` and `exec`'s `open` already have it.
- On an Intel Mac `stat` and its family need the `$INODE64` names (from memory, for the `fs` work; not checked here).

## 2.4 Tests and CI
Drop `-x :ffm:jvmTest -x :ffm:jvmTestOnTarget` from the `jvm` job in `ci-macos.yml`, then `ci-windows.yml`. `LayoutsJvmTest` gets the macOS numbers.
No runner is an Intel Mac in kern's CI, so x64 macOS is by the headers only.

## 2.5 Size and order
Small to medium: about 200 lines, 80 of tests. Two commits: macOS (before `fs`, `exec` and `socket` on that JVM), then the Windows helpers.
It is part of gap 3 and blocks it, so it comes first there. No owner question.

---------------------------------------------------------------------------------------------------------------------

# Sources
- xnu, apple-oss-distributions main: `uipc_usrreq.c`, `uipc_socket.c`, `uipc_socket2.c`, `uipc_syscalls.c`, `kern_event.c`, `sys/un.h`, `sys/socket.h`, `sys/event.h`, `sys/fcntl.h`
- libuv v1.x `src/unix/pipe.c`; Node.js main `doc/api/net.md`, `stream.md`
- https://devblogs.microsoft.com/commandline/af_unix-comes-to-windows/
- https://learn.microsoft.com/en-us/windows/win32/api/winsock2/nf-winsock2-wsapoll
- OpenJDK master: `UnixDomainSockets.c` (Windows), `WindowsFileSystemProvider.java`, `PipeImpl.java`, `Linker.java`
- Rust main: `library/std/src/os/windows/net/addr.rs`, `stream.rs`; Go master: `os/types_windows.go`
- AOSP sepolicy main: `untrusted_app_all.te`, `domain.te`, `app.te`, `mls`, `seapp_contexts`
- ktor main, `ktor-network`; https://github.com/ktorio/ktor/pull/4024
- https://developer.apple.com/documentation/technotes/tn3135-low-level-networking-on-watchos
- Kotlin/Native 2.5.0 `klib dump-metadata`
- Probe: `<scratch>/probes/net.mjs`, run on Node 26.15.1
