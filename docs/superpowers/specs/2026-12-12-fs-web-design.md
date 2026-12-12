# fs and fs-test on the web targets (decided 2026-12-12)

klap-io needs `fs` on JS and Wasm. `fs` and `fs-test` build for JVM, Android and native today; `dirs`, `env`, `host`,
`text`, `result`, `result-test` and `test-support`, everything they depend on, already build for the web.

## What the web runtimes give

Checked on Node 26.15.0 (`probe.mjs` in the session scratchpad) and in kotlinx-io 0.9.2's source:

| primitive fs uses | Node | browser | WASI under Kotlin's Node runner |
|---|---|---|---|
| open with flags (`O_EXCL`, `O_NOFOLLOW`, `O_APPEND`, `O_DIRECTORY`) | yes, `fs.openSync` and `fs.constants` (no `O_PATH`) | no file system | no folder: the loader passes no preopens |
| `lstat` with dev, ino, mode, uid, ns times | yes, `lstatSync(p, {bigint: true})` | | |
| errno of a failure | `e.code` (`ENOENT`) and `e.errno` (negative) | | |
| fsync of a file and of a folder | yes | | |
| `link`, `symlink`, `readlink`, `realpath`, `chmod`, `chown`, `utimes` | yes | | |
| names as raw bytes | yes, `{encoding: 'buffer'}` | | |
| calls relative to an open folder (`openat` and kin) | **none** | | |
| `renameat2(RENAME_NOREPLACE)` | **none**; `link` refuses an existing target, so files can still move without replacing | | |
| file locks (`fcntl`, `flock`) | **none** in `fs`; libc's through `node:ffi` (26.1+, see "Locks on Node") | | |
| `mkfifo` | **none** (the `mkfifo` command, as the JVM's tests use it) | | |
| pid, a pid's liveness, a blocking sleep | `process.pid`, `process.kill(pid, 0)` (ESRCH, EPERM), `Atomics.wait` | | |

kotlinx-io's own Node and WASI file systems keep the errno only inside an exception's message
(`IOException("Move failed …", cause)`, `"…: ${res.description}"`), which kern never reads, so fs calls Node itself
and uses kotlinx-io only for `Path`.

## The shape

fs already has a path-based variant of everything Linux and Apple do through an open folder: `PathLevel`,
`holdFolderByPath`, a `pinFolder` that holds nothing, and `NoReplaceRename.Unavailable`. Windows, the JVM and Android
use them today. Node joins that group; nothing in commonMain changes shape.

```
commonMain
├── webMain          Node's fs through process.getBuiltinModule('fs'); every call gated: a browser answers Unsupported
│   ├── jsMain       (nothing expected; only if a binding differs)
│   └── wasmJsMain   (same)
└── wasmWasiMain     every call answers Unsupported (W1)
```

The gate is the one fs has: `unsupportedHere(path)`, checked through `refusedPath()` at 25 sites in commonMain, as
the JVM without FFM uses it. A browser answers `FileError.Unsupported(path, why)` from it, so no call below it needs a
browser branch. S1 checks that every public call reaches the gate; one that does not gets it.

## Decisions

| ID | Question | Proposed |
|---|---|---|
| W1 | Which web runtimes get real files | **Decided A (owner, 2026-12-12).** Node (JS and wasmJs). Browser and WASI answer `Unsupported`. A real WASI port (preview1 `path_open` against preopens) is its own item: it needs a runner with preopens, such as wasmtime, which Kotlin's Node runner is not. |
| W2 | File locks on Node (`FileLock`, `SingleInstance`, leases) | **Decided A (owner, 2026-12-12, replacing the first A for `Unsupported`).** `lockf(F_TLOCK, 0)` through `node:ffi`, the lock kern takes everywhere; `LockFileEx` from kernel32 on Windows. A held lock is `LockBusy(path, holderPid = null, 0)`, null as on the JVM. `Unsupported` only without FFI: `NodeWithoutFfi` (below 26.1, `--no-experimental-ffi`, Bun; on 26.1 to 26.8 run with `--experimental-ffi`) and `FfiDenied` (`--permission` without `--allow-ffi`). See "Locks on Node". **Amended by controller ruling 2026-12-12, pending the owner's review:** Linux hosts take `fcntl(fd, F_OFD_SETLK)` on the whole file, a lock of the open file description, so two worker threads of one process exclude each other and closing another descriptor keeps it; it still contends with the classic fcntl locks of the JVM, native kern and `lockf`. macOS keeps `lockf(F_TLOCK, 0)`, where two workers of one process can share a lock. Windows hosts answer `Unsupported(NodeOnWindows)` in place of `LockFileEx`, which needs a handle Node's descriptors do not give (todo 120). Only x64 and arm64 take locks; another CPU answers `Unsupported(UnsupportedCpu)`. |
| W3 | Node on macOS and Windows | **Decided A (owner, 2026-12-12): CI tests what we cannot.** Same code, the host's rules (`hostOs`), as `dirs` on Node does; tested on Linux only until item 83's web job gains those runners. |
| W4 | The `why` of each `Unsupported` | **Decided A (owner, 2026-12-12): runtime names, each stating its fix.** New `NativeUnavailable` entries: `Browser`, `Wasi`, and from W2 `NodeWithoutFfi` and `FfiDenied`. **Amended by controller ruling 2026-12-12, pending the owner's review:** a fifth, `NodeOnWindows`, from the W2 amendment; Node on a CPU other than x64 or arm64 reuses `UnsupportedCpu`. |

## Locks on Node (researched 2026-12-12)

Node's own `fs` has no lock call; requests for one were declined (nodejs/node #122, #49256, #54446). Others use a
native addon (`fs-ext`, `@lickle/lock`), a lock directory (`proper-lockfile`), or a runtime that has one (Deno's
`FsFile.tryLockSync`). Node 26.1 added `node:ffi` (Experimental), which reaches libc directly.

Run locally on Linux x86_64, Node 26.15, Deno 2.9.9; scripts in the session scratchpad `locks/`. "excludes" means a
second holder was refused (errno 11), both ways round:

| approach | excludes itself | freed when the holder is killed -9 | excludes kern's JVM lock (`FileChannel.tryLock`) | excludes an `fcntl(F_SETLK)` lock (kern native) |
|---|---|---|---|---|
| `node:ffi` + `lockf(F_TLOCK, 0)` | yes | yes | yes | yes |
| `node:ffi` + `fcntl(F_SETLK)` (variadic, x86_64 struct) | yes | yes | yes | yes |
| `node:ffi` + `flock` | yes | yes | no | no |
| `@lickle/lock` (Rust addon, `flock`) | yes | yes | no | no |
| Deno `tryLockSync` (`flock`) | yes | yes | no | no |
| `proper-lockfile` (a `.lock` folder, mtime) | yes | **no**: refused at 1 s and 6 s, taken at 12 s (stale after 10 s) | no | no |
| `fs-ext` (`flock`, `fcntl` addon) | not run: its build script was blocked; it wraps the same calls as `node:ffi` above | | | |

Only an `fcntl`-family lock excludes kern's other targets: on Linux `flock` and `fcntl` locks ignore each other.
`lockf` takes kern's lock exactly (exclusive, whole file from offset 0) with no struct and no variadic call, so no
per-CPU layout and no macOS arm64 variadic hazard.

Grounding, per the two-source rule (2026-12-12):

- No lock in Node's `fs`: 2 sources, run here. Issues #122 (closed 2014; its last comments point to fs-ext),
  #49256 and #54446 (both closed not planned), read with `gh issue view`; Node 26.15's `fs` has no lock function.
- `node:ffi` added in 26.1.0, behind `--experimental-ffi` until 26.8, on by default from 26.9.0: 2 sources, run
  here for 26.15 only. `doc/api/ffi.md` at v26.8.0 says "gated by the `--experimental-ffi` flag", at v26.9.0 "can be
  disabled with the `--no-experimental-ffi` flag"; CHANGELOG_V26.md 26.9.0 lists "ffi: enable module by default"
  (#65475). Running Node 24 to see the module missing was blocked.

How Node reports `node:ffi` (`process.getBuiltinModule('node:ffi')` then `dlopen`): default 26.15 works;
`--no-experimental-ffi` and Bun give no module; `--permission` throws `ERR_ACCESS_DENIED` at `dlopen`, and
`--allow-ffi` lifts it. Not run here: Node below 26.1 (the docs say the module is missing), macOS, and Windows, which answers
`NodeOnWindows` per the W2 amendment.

## Plan

Each step ends green (`check`, plus the Windows, Apple and Android-native compiles of fs) and is one commit on dev.

| Step | What | Done when |
|---|---|---|
| S0 spike | `node:ffi` reached from Kotlin on JS and wasmJs (one `lockf`). One call, `probePath`, through webMain on JS and wasmJs: typed `external` declarations against `JsAny` versus the string encoding `dirs` uses; the cost of moving a `ByteArray` into a Node `Buffer` on wasmJs. Pick one style for the module. | A Node test reads a file's type on both targets. |
| S1 build | `kernWebTargets()` for fs and fs-test; every web actual answers `Unsupported`; the host entries of W4; `fs-coroutines` and the other dependents stay off the web. | fs compiles on web, its common tests are switched off there, browser and WASI gate tests pass. |
| S2 reads | `probePath`, `fileInfoAt`, `ownFileTypeAt`, `openFileSource`, `list`, `realPath`, `readLinkText`, `isSymlink`, `systemName`, `isUnencodablePath`, `platformCause` (by `e.code` through `SystemCause.ofErrnoName`). | The read tests pass on Node. |
| S3 writes | `openFileSink`, `createHeldFile`, `checkWritable`, `openAppendFile`, `createFolder`, `delete`, `renameOver`, `renameNoReplace` (`link` and `unlink` for a file, `Unavailable` for a folder), `syncDirectory`, permissions, `setLastModified`, `copyAttributes`, identities. | The write, append and permission tests pass on Node. |
| S4 writer | `openLevel`, `holdFolder`, `pinFolder` and `openWalkFolder` by path; `Writer`, `Mirror`, staged folders, leftovers, the walk. | Their tests pass on Node. |
| S5 rest | Locks per W2 (`node:ffi` `lockf`, the FFI availability check); `currentProcessId`, `isProcessRunning`, `sleepMillis`, `printToStandardError`. | Every fs common test passes on Node or is skipped there with the reason in its name's file. |
| S6 fs-test | `scratchDir` under `os.tmpdir()`, `hardLinkTo`, `chmod`, `mkfifo` through the `mkfifo` command, the fifo tests on Node. | fs-test's own tests pass on Node. |
| S7 finish | `fs/README.md`'s target table, `known-limits.md` (no open folders, no locks, no `O_PATH`), `every-call.md`; deslop, review, publish. | Gate, compiles, Maven local. |

Out of scope, each its own item later: `exec`, `fs-coroutines`, `logger-file`, `permissions` and `socket` on the web;
WASI files (W1).

## Risks

- **wasmJs byte copies.** A Kotlin `ByteArray` is not JS memory on wasmJs; each read and write copies through an
  `Int8Array`. S0 measures it before S2 builds on it.
- **Test volume.** fs has about 90 common test files written against Linux, Apple, Windows and the JVM. Each failure on
  Node is a finding for `bug-proofing`, not a skip: a skip needs a reason Node itself gives.
- **Names that are not UTF-8.** Node turns a string path into UTF-8; a listing read as strings loses bad bytes. fs
  lists with `{encoding: 'buffer'}` and reports such a name as the other platforms do.

## Rulings made during implementation (2026-12-12 and 13, for the owner's review)

Made by the controller of the subagent-driven run, each with what it costs if wrong. W2 and W4 above carry the two
that amend the owner's decisions.

| # | Ruling | Cost if wrong |
|---|---|---|
| R1 | Tasks 3 and 4 ran in parallel git worktrees, at most two builds at once; serial tasks committed on dev. | Merge rework. |
| R2 | fs pins Node 26.15.0 for its web tests, since Kotlin's default Node lacks node:ffi on by default. | fs tests run on a newer Node than other modules. |
| R3 | The gate (`unsupportedHere`) also runs in linkChain, linksOnTheWay, the run-temp link check and pathError, so the JVM without FFM answers Unsupported there too, and fs-test's chmod and setModifiedAt answer it off Node. | A JVM-without-FFM answer changed. |
| R4 | `currentProcessId(): Long` became `currentProcessIdOrNull(): Long?`, null in a browser and under WASI. | 16 call sites renamed. |
| R5 | WalkHoldsTest, WalkLookupsTest and WriterLifeTest's held-folder assertions are gated where no folder is held (Node, mingw). | Less coverage on path-based targets. |
| R6 | Node copies no xattrs or ACLs on a rename write (as mingw); todo 119 proposes them through node:ffi. | A rename write on Node Linux drops them. |
| R7 | Exact file times through node:ffi (utimensat, futimens) on Linux and macOS, 64-bit; utimes (about 240 ns, access time set) elsewhere and on Windows hosts. | Per-OS constants to keep right. |
| R8 | Node on Windows answers Unsupported(NodeOnWindows) for locks (todo 120). Amends W2. | No Node locks on Windows until todo 120. |
| R9 | Linux locks with F_OFD_SETLK so worker threads and other descriptors of one process exclude each other; macOS keeps lockf and documents that two workers can share it. Amends W2. | A variadic fcntl on Linux x64 and arm64. |
| R10 | The node:ffi ExperimentalWarning is documented with how to silence it; kern does not patch process.emitWarning. | One stderr line per process for users who do not silence it. |
| R11 | host's web `Errno.valueHere()` answers Node's `os.constants.errno` numbers. | Web code that relied on null errnos changes. |
| R12 | Node locks on Android (Termux), FreeBSD and other systems answer the new `NodeOnOtherSystem`; NotLinux means the JVM only. | One more public enum entry. |
| R13 | A folder name that is not UTF-8 is a defect on every target, not Node's: todo 122. | None now. |
| R14 | The finish ran as deslop, review, fix waves (the owner's override of SDD's single wave), ending at wave 5 with no findings. | None. |
