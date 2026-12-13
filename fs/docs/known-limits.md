# Known limits

Some things the library cannot promise. Read these before you count on a write surviving a crash, a power cut or a
second writer.

Part of [`fs`](../README.md).

**A full disk** is `NoSpace` only where the system's error code says so. This library never reads a message to type
a cause.

- Linux: `NoSpace` for the calls this library makes itself, such as an append, a write's temp file or an in-place
  write.
- JVM and Android: `Other`, because Java raises a bare `IOException` for `ENOSPC`.
- Node.js: `NoSpace`, from the error's `code`.

**Long paths.** A walk or a mirror that meets a path past the system's limit reports that entry as a failure.
[Walk](walking.md#walk) describes it. `deleteRecursively()` removes such a tree on Linux, macOS, iOS and the JVM, and
fails there on Android, Windows and Node.js.

**Removing a tree another user can change.** On Android, Windows and Node.js `deleteRecursively()` reaches each
folder by its path. A folder in the tree swapped for a symlink while it runs is followed, and what the link leads to
is removed. Linux, macOS, iOS and the JVM hold each folder open instead, so the link's target is left alone.

**Durability.** kotlinx-io forces nothing to disk on its own, so an in-place write survives a crashed process but not a
power cut. A rename write forces the temp file and then the folder: `fsync` on Linux and Node.js, `FileChannel.force`
on the JVM.
Windows has no call that forces a folder, so a power cut just after a rename write can leave the old file at the name,
never a half-written one.

**Concurrent writes.** An in-place write is not atomic. That is `WriteMode.InPlace`, or `Auto` when it falls back.

- Readers can see the file half-written while it runs.
- Only one write may run on a file at a time. Two at once can mix, and a failed one can undo another that finished.
- A rename write is atomic for readers. But of two at once, the last rename wins and the other is lost.
- A write given `unchangedSince = stamp()` refuses a file another write changed since the stamp, as
  [Writing](writing.md#a-file-changed-since-it-was-read) describes. It narrows that race but locks nothing.

**A killed write** leaves something beside the file, depending on when it stopped. `<id>` identifies the write, so a
copy of your own such as `.app.toml.before-my-edit.bak` is never counted.

- During a rename write: the file as it was or fully replaced. At most an orphan `.<name>.<id>.tmp` stays (or
  `.<id>.tmp` for a long name). It is found as `Leftover.Temp` or `Leftover.UnnamedTemp`, and it is safe to delete.
- During an in-place write: a half-written file and the backup `.<name>.<id>.bak`, found as `Leftover.Backup`. The
  file may still parse and say less, so check both copies.
- While the backup was being copied: only `.<name>.<id>.bak.part`, a `Leftover.PartialBackup`. The file is untouched.
- During an in-place write that creates the file: a half-written new file. There is nothing to back up or find.

**Temp and backup files** sit beside the file.

- They need write permission on the folder, not only on the file.
- Their names are longer than the file's, as [Writing](writing.md#reference) counts. The limit is 255 bytes in
  UTF-8 everywhere, Windows' UTF-16 count included.
- A name with no room for `.<name>.<id>.tmp` is still written by rename, through an `UnnamedTemp` named `.<id>.tmp`.
- Only an in-place write of a file already there needs the room, for its backup. One without it is `NameTooLong`.
- Both are created afresh, never over a file at their name. They get the file's permissions, or `600` with
  `ownerOnly`, before any content goes in.

**A `Writer` on the JVM, Android, Windows and Node.js** can follow a folder swapped for a link just as a call reaches
it.

- A writer holds its root open so the folder cannot be replaced by a new one that passes for it. Windows holds no
  folder open, since a held folder there could not be removed or renamed, and Node.js has no call that holds one, so a
  root replaced there can go unnoticed.
- On the JVM without native access, or off Linux, a root the process may not list is held by nothing, so a replaced
  root can go unnoticed there too.
- [Writer](writer.md#permissions-and-platforms) says more.

**`createDirectoryAtomically` on the JVM, Android and Node.js** can replace an empty folder made at the path between
the last check and the rename, since java.nio and Node.js have no rename that refuses one. A folder with entries, a
file or a link there is `AlreadyExists`.

- Linux native refuses it, with `RENAME_NOREPLACE`.
- The exception is Linux before 3.15, or a file system without that flag.

**Names Windows reserves are not refused.** Only a NUL, half of a surrogate pair and a name over 255 bytes are
refused. Neither `nameProblem()` nor `relativePathProblem()` checks more, so a name such as `CON` or `a.` goes to
Windows as written.

**Links on Windows**, unverified there:

- The JVM asks `Files.isSymbolicLink`, which likely answers false for a junction, so a walk under `NoLinks` or
  `AsLinks` may enter one.
- `realPath()` uses `toRealPath()`.

**Run temps on Windows.** `withRunTemp` deletes its lock file while still holding the lock. Windows allows that only
because the file is opened with share-delete. This is unverified on Windows.

## Node.js

`fs` runs on Node.js through its `fs` module, for js and wasmJs alike. In a browser there are no files, and every
call with a `Result` answers `Unsupported` with `why` `Browser`. [WASI](#wasi) has files of its own. On Node.js:

- **No folder is held open.** Node.js has no call that opens a name inside an open folder, and no `O_PATH`, so a
  `Writer` and a walk reach each folder by its path. The limits above for Windows apply: a folder swapped for a link
  as a call reaches it is followed, and a replaced root can go unnoticed.
- **Locks need `node:ffi` on a 64-bit Linux or macOS.** `node:ffi` is there from Node 26.1 behind
  `--experimental-ffi`, and on by default from 26.9. Every call that takes a lock or a claim needs it: `withLock`,
  `tryLock`, `singleInstance`, a `Writer`'s `tryLock` and `withLock`, `createDirectoryAtomically` on a path or a
  `Writer`, `withRunTemp`, `staleTempRuns` and `clearStaleTempRuns`. Such a call answers `Unsupported` with `why`
  `NodeWithoutFfi` without `node:ffi`, and `FfiDenied` under `--permission` without `--allow-ffi`. On a CPU other than
  x64 or arm64 it answers `UnsupportedCpu`. On a Windows host it answers `NodeOnWindows`, since Node gives no handle
  to lock, and on any other system but Linux and macOS, such as Android (Termux) or FreeBSD, `NodeOnOtherSystem`. It
  makes no folder before it answers.
- **Worker threads on macOS can share a lock.** On Linux the lock belongs to the open file, so two worker threads of
  one process keep each other out as two processes do. macOS has no such lock: there the whole process holds it, so a
  second worker takes a lock the first one holds, and a worker that closes the lock file drops the lock for both.
- **`node:ffi` prints a warning.** The first time a process loads `node:ffi`, Node prints
  `ExperimentalWarning: FFI is an experimental feature and might change at any time` to standard error. kern loads it
  for the first lock or claim, for the first modification time it sets (a write with `modifiedAt`, a `copyTo` with
  `keepAttributes`, `mirrorTo`), and, on Linux on x64 or arm64 only, for the first write over a
  file that exists, to read its attributes.
  Start Node with `--disable-warning=ExperimentalWarning`, on the command line or in `NODE_OPTIONS`, to silence it.
  The warning has no code of its own, so this silences every experimental warning.
- **Modification times are exact only with `node:ffi` on a 64-bit CPU.** On Linux and macOS on x64 or arm64 a time
  is set with `utimensat` or `futimens`, to the nanosecond, and the access time is left alone. Without `node:ffi`, on
  another CPU, or on a Windows host, it is Node's `utimes`, which takes one double of seconds: about 240 nanoseconds
  for today's dates, and it sets the access time too. A time set that way can read back unequal, so `mirrorTo` copies
  those files again on each run. Reading a time is exact everywhere.
- **Extended attributes and ACLs are copied only with `node:ffi` on a 64-bit Linux.** On Linux on x64 or arm64 a
  rename write gives the new file the replaced file's ACL and extended attributes, as on native Linux. Without
  `node:ffi`, on another CPU, or on another system, a rename write drops them, as on Android and macOS.
- **Tested on Linux only.** macOS and Windows hosts run the same code with their own rules, unchecked here.

## WASI

`fs` runs on WASI preview1, the WASI that Kotlin/Wasm builds for, through its own calls. It is tested on Node.js's
`node:wasi` and on wasmtime, on Linux.

- **Only what the host pre-opened is there.** A WASI program sees the folders its host hands it, and nothing above
  them. Node's `WASI` takes them as `preopens`, such as
  `new WASI({ version: "preview1", preopens: { "/tmp": "/tmp" } })`, and wasmtime as `--dir`, such as `--dir /tmp`.
  A path belongs to the pre-opened folder that is the longest whole-name prefix of it, as wasi-libc decides, so with
  `/a` and `/a/b` pre-opened `/a/b/c` is in `/a/b`. A path under no pre-opened folder is not found, `ENOENT` as in
  wasi-libc, and with no folder pre-opened at all every call answers `Unsupported` with `why` `Wasi`.
- **A relative path is read from `/`**, the working directory wasi-libc starts in and `kern:env`'s
  `workingDirectory()` answers there, so `notes/a.txt` is `/notes/a.txt`. Unless `/` itself is pre-opened,
  `Path(".").realPath()` is `NotFound`.
- **No folder is held open.** A `Writer` and a walk reach each folder by its path, as on Node.js, with the same limits.
- **No locks.** Preview1 has no lock call, so every call that takes a lock or a claim answers `Unsupported` with `why`
  `Wasi`: `withLock`, `tryLock`, `singleInstance`, a `Writer`'s `tryLock` and `withLock`, `createDirectoryAtomically`
  on a path or a `Writer`, `withRunTemp`, `staleTempRuns` and `clearStaleTempRuns`. `currentProcessIdOrNull()` is null.
- **No permission bits and no owners.** `info().permissions` and `permissions()` are null, `ownerOnly`, `executable`
  and the bits a write is given are ignored, as on Windows, and a trusted read refuses nothing for its mode or owner.
  `mayExecute()` answers false for every file, since WASI runs no program.
- **No FIFOs, extended attributes or ACLs.** Preview1 has no call for any of them, so a write by rename drops a
  file's extended attributes and ACL, as on Android and macOS.
- **Node's WASI keeps modification times to the second**, since it drops the fraction it is given, so `mirrorTo`
  copies a file again on each run when the source's time has one. wasmtime keeps the whole time. A time before 1970
  is refused as invalid input, since preview1 holds none.
- **No link to an absolute target.** Node's WASI refuses one with `EPERM`, and wasmtime refuses one as cap-std
  does, so that no program on the host follows it out of the sandbox: `createSymlink` answers `WriteFailed` with the
  cause `Denied`. Node's WASI also refuses a target starting with `..` with `ENOTCAPABLE`, wherever the link is;
  wasmtime makes it.
- **wasmtime syncs no folder.** Its preview1 `fd_sync` takes only a file's descriptor, so a write by rename is not
  followed by a sync of its folder there, as on Windows.
- **Node's WASI opens a link's target where it was asked not to.** So a read that must not follow a link looks at the
  name first, and a link swapped in between the look and the open is followed.
- **Node's WASI lists no folder on a Windows or Android host**, where its `fd_readdir` is `ENOSYS`, so `list()` and a
  walk fail there. This is unverified here.
