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
[Walk](walking.md#walk) describes it. `deleteRecursively()` removes such a tree on Linux, macOS, iOS, the JVM and
Android, and fails there on Windows and Node.js, and on Android without `/proc`.

An append or a lock through a link, like a write, joins the folder of the link and the target as written. Where that is
past the limit it fails with the cause `NameTooLong`, also where the system would have followed the link.

**A short path through links to a deep folder.** macOS and iOS hold a link's target together with the names after it
to 1024 bytes, so they refuse a short path that Linux follows.

- On macOS and iOS native, a walk, `info()`, `mayExecute()`, `list()`, `readSymlink()` and a read of a file follow the
  links one by one instead, so they work as on Linux. Before macOS 13 and iOS 16 a folder on the way then has to be
  readable, not only searchable. Writes, moves and removals of such a path still fail with the cause `NameTooLong`.
- On Node.js on macOS every such call fails with `NameTooLong`, but for a walk [with `node:ffi`](#nodejs).
- `realPath()` of a place whose real path is past `PATH_MAX` fails with `NameTooLong` on every system but Windows, which
  tells a path of up to 32,767 units and walks such a folder like any other. Elsewhere a walk works that place out
  itself where it can hold folders open: native Linux, macOS and iOS, the JVM, Android and Node.js on Linux with
  `/proc` mounted, and Node.js on macOS with `node:ffi`. Where it cannot, such a folder is a failure in the walk and is
  not entered.
- A link to something with no name left, as `/proc/self/fd` holds for a deleted file, is a failure in a walk under
  `Inside` or with an `exclude`, since the walk cannot tell where it is. One to a deleted folder is `Skipped(Gone)`.

**A write through a link in `/proc/self/fd` or `/dev/fd`.** It lands in the open file itself, in place where that file
has lost its name. A path straight into such a folder then fails as `WriteFailed`, since there is no room for the backup
beside it. A link elsewhere that leads there works.

**A walk or a mirror of a tree another program changes.** A walk cannot hold a folder open on Windows, on WASI, on
Node.js outside Linux, or on Android and Node.js where `/proc` is not mounted.

- There a walk reaches each folder by its path, asks where it is before and after it lists it, and looks at its entries
  after that. A folder swapped for a link after the last question, or swapped and back between the two, can still show
  names and sizes from outside the root, under `Inside` too.
- A folder that may not be listed while `exclude` is resolved, but may be by the time of the walk, can show an entry
  that `exclude` spells in another way.
- A file is asked the same before and after it is opened, so such a swap can have a mirror copy a file from outside.
- Everywhere else a walk never leaves the folders it holds, whatever is swapped meanwhile.
- What a mirror writes goes through a `Writer`, whose own limits are below.
- On Linux, a folder that ignores case is named by the spelling the system last looked it up in. A link that spells it
  in another case can be told from it once that name was forgotten in between, and the folder is then walked twice. What
  is in `exclude` is left out all the same, since the walk brings each place to one spelling before it compares them.
- A file or folder in `exclude` is not read or entered through a link by any spelling of its name, where the folder it is
  in ignores case. A name that is not listed as spelled is told by that listing, or by the file's device and inode.
- A link is a failure where its target may be an excluded one and nothing can tell. So it is in a folder you may search
  but not list, and on a file system that gives each spelling its own inode, as sshfs does over a folder that ignores
  case. A link that spells an ordinary name there in another way can fail too.
- In a folder you may search but not list, a link to an ordinary name beyond ASCII fails too where neither that name nor
  an excluded one there has an ASCII letter, or where the folder ignores case. On macOS and iOS native it is read in a
  folder that ignores case, unless it has no inode of its own, or the size and the times of an excluded file there whose
  name could be the same one: what both have in ASCII at the start and at the end agrees but for case.
- The call also fails where the name the root was given by is not listed, no listed entry has its inode, and an
  `exclude` or a folder above one could be the same: by a short name where the two have one size and one set of times or
  no inode, or beyond ASCII where the size and the times do not tell.
- In a folder above the root that you may search but not list, and that ignores case, the call fails on an `exclude`
  whose name could in that way be the one on the path to the root, if both folders have one size and one set of times.
  Two folders made right after each other mostly have the same times on Linux and Android.
- A file system can heed case, take both forms of an accent for one name and give each its own inode, as sshfs may
  over a case-sensitive macOS volume. In a folder you may not list, a link by the other form of an excluded name is then
  a failure by its size and times, and so is one to another such name with the same size and times where either name has
  a combining accent. A link by the other form is read all the same while the file is written, or where the
  forms differ in no combining accent, as for Hangul syllables and their jamo, or the Ångström sign and `Å`.
- In the same way a link by a name with a `~` fails in a folder that heeds case and that you may not list, where an
  excluded file or folder there has its size and times. While that file is written, or shortly before where the client
  caches attributes, a link by its short name is read if the short name has an inode of its own.
- On macOS a network file system may give a spelling an inode of its own. An excluded file there that is written during
  the walk, in a folder you may not list, can then be read through a link that spells it in another way.
- With the exceptions below, `exclude` can spell a name in any way its folder takes, a short name such as `PROGRA~1`
  too, where the inode tells which listed one it is. Where none does, as on such a file system, ASCII case still tells.
  Of a name beyond ASCII case tells only where the folder ignores ASCII case and both spellings have one size and one
  set of times. Otherwise the call fails with `Inaccessible`.
- A name that its folder takes but does not list, as `.snapshot` on some file systems, is taken for a hidden entry. It is
  a failure where the name goes beyond ASCII and no listed entry has its inode. One with a `~`, as `~snapshot`, fails
  only where it has no inode, or where an entry beside it has its size and times and could be the same one. A short name
  with an inode of its own is taken for a hidden entry while the file it is for is written. A short name without a
  `~` is not told where files have no inode or one for each spelling: `exclude` by it leaves nothing out, and a link by
  it can read what is excluded. So can such a link to another hard link in a folder you may not list.
- In a folder that heeds case, `exclude` by a short name without a `~` leaves nothing out. NTFS on Linux heeds case, and
  a short name there can be set by hand to one without a `~`.
- Where a folder above the root may be searched but not listed, `exclude` can spell the root in another way if both have
  one inode. The call fails with `Inaccessible` where they may be one and nothing tells, as where files have no inode.
- Another hard link of an excluded file is not excluded. Where its name goes beyond ASCII and its folder ignores case,
  a link that spells that name in another way is left out all the same.
- Under WASI, and on Android and Node.js on Linux where `/proc` is not mounted, a link that spells an excluded file with
  several hard links in another way is a failure where its folder cannot be listed.
- A listing made to tell names is kept while the times of its folder stay the same. Where a file system keeps coarse
  times or caches them, a change made during the walk can be missed.
- On macOS a link inside the root can be `LeadsOutside` when the root is on the data volume, its real path is within 20
  bytes of the limit of 1024, and a folder above may be searched but not listed: the system then names the folder by
  its `/Users/...` path in one place and by its `/System/Volumes/Data/...` path in the other.

**Removing a tree another user can change.** On Windows and Node.js, and on Android without `/proc`,
`Path.deleteRecursively()` reaches each folder by its path. A folder in the tree swapped for a symlink while it runs is
followed, and what the link leads to is removed. Linux, macOS, iOS, the JVM and Android hold each folder open instead,
so the link's target is left alone.

**A link switched while an append or a lock opens it.** The open is done again where the link leads now. It can leave an
empty file where the link led before, when the file there was deleted in that moment. kern leaves that file, since
another program may have it open by then.

**Links other users leave in `/tmp`.** A write, `openAppend` and a lock refuse one, as
[Writing](writing.md#links-and-other-files) says.

- Only the last name is judged, as Linux judges it. A folder on the way that is another user's link is followed.
- Every read leaves the question to the system. Linux refuses such a link while `fs.protected_symlinks` is on. Where
  nothing like it is on, the link is followed.
- WASI does not say who owns a file, so kern follows every link there that the runtime follows.
- In a user namespace every id it has no name for reads as one id, `65534`. Kern cannot tell such users apart, so
  there only the system judges a link, and one swapped as it is judged can be followed.

**Durability.** An in-place write forces nothing to disk, so it survives a crashed process but not a power cut. A rename
write forces the temp file and then the folder: `fsync` on Linux and Node.js, `FileChannel.force` on the JVM.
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

**A `Writer` on Windows, Node.js and WASI** can follow a folder swapped for a link just as a call reaches it. What the
link leads to can then be written to or removed from, by a mirror into that `Writer` too.

- The JVM and Android name what is in a folder they hold open through `/proc/self/fd`. Where `/proc` is not mounted, as
  in some chroots, they reach each folder by its path and share this limit.
- Android sets the mode and time of a file by its name where that name is not text, since `android.system.Os` takes
  names as text. A program that swaps that very file for a link in that moment has them set on what the link leads to.
- A writer holds its root open so the folder cannot be replaced by a new one that passes for it. Windows, native or
  under Node.js, and WASI hold no folder open, since a held folder on Windows could not be removed or renamed and
  WASI cannot tell a Windows host, so a root replaced there can go unnoticed.
- On the JVM and Android an open `AppendFile` takes two descriptors, one of them to know the file by.
- Where folders are held open, a `Writer` call and `deleteRecursively()` take one descriptor for each folder down to
  the deepest. A tree nested deeper than the process may open files fails with the cause `TooManyOpenFiles`.
- [Writer](writer.md#permissions-and-platforms) says more.

**`createDirectoryAtomically` on the JVM, Android and Node.js** can replace an empty folder made at the path between
the last check and the rename, since java.nio and Node.js have no rename that refuses one. A folder with entries, a
file or a link there is `AlreadyExists`.

- Linux native refuses it, with `RENAME_NOREPLACE`.
- The exception is Linux before 3.15, or a file system without that flag.

**Names Windows reserves are not refused.** A path call refuses only a NUL, a name over 255 bytes and, on Windows, a
name that is not WTF-8. A `Writer` call given a `name: String` also refuses half of a surrogate pair, as
`BadName(UnpairedSurrogate)`. Neither `nameProblem()` nor `relativePathProblem()` checks more, so a name such as `CON`
or `a.` goes to Windows as written.

**The JVM on Windows has no file calls.** Every call with a `Result` answers `Unsupported` with `why`
`NotLinux`. Use Windows native or Node.js there.

## Names that are not UTF-8

A Linux file system holds any bytes but `/` and NUL as a name, so `fs` hands the system the bytes a path holds, and a
name a listing gives keeps the bytes the system holds. A name that is not UTF-8 then opens, lists and deletes like any
other. Some systems and runtimes hold or pass only UTF-8:

- **wasmtime** takes every path and name as UTF-8. Creating a name that is not answers
  `InvalidName(path, NameProblem.NotUtf8)`. A folder that holds such a name, made by the host, cannot be listed:
  `list()`, a walk and `deleteRecursively()` answer `UnlistableName(folder)`, while every other entry in it still opens
  by its name. Node's WASI, untested here, passes the bytes, so there such a name works as on Linux.
- **APFS**, on macOS and iOS, holds only UTF-8 names. Creating one that is not answers
  `InvalidName(path, NameProblem.NotUtf8)`. An SMB, FAT or NFS volume mounted there may hold one, and `fs` reads its
  bytes as the system lists them; this is not tested.
- **The JVM** reads a relative path from `user.dir`, decoded text that loses each byte that is not UTF-8, so java.nio
  cannot reach any relative path when the working directory's name is not UTF-8. `fs` resolves a relative path through
  `/proc/self/cwd` instead on Linux. Without `/proc`, as on macOS and the BSDs, the working directory comes from
  [`kern:env`](../../env/README.md#the-working-directory)'s `workingDirectory()`. Where that answers `user.dir`, on a
  JDK before 22 or one that denies native access, a relative path under a working directory whose name is not UTF-8
  still misses there.
- **Android** reaches a path that has no exact text through java.nio, since `android.system.Os` takes paths as text.
  java.nio types only a refusal (`EACCES`), a missing name (`ENOENT`) and a name already there (`EEXIST`). For any
  other failure `fs` looks up the folders on the way itself: a file where a folder should be answers `NotFound`, as
  `ENOTDIR` does, and more than 40 links answer `Loop`. The tree can change between the failed call and that lookup,
  so the cause describes it a moment later. A read-only file system (`EROFS`) and a busy mount point (`EBUSY`) still
  answer `SystemCause.Other`: a lookup can tell what the place is like, not which of those the call met. Without
  `streams` a FIFO at such a name is refused by a look before the open, so one put there between the look and the
  open makes the read wait for a writer.
- **A link target's trailing slash**, as in `createSymlink(Path("x/"))`, is kept everywhere but on Android when the
  link's path or its target has no exact text: java.nio makes that link, and it stores `x`.
- **Node.js** gets every path as a `Buffer`, so a name that is not UTF-8 works as on Linux. `fs.watchFile`, `fs.glob`,
  `file:` URLs and the JS `fs.realpath` cannot carry such a name, and `fs` calls none of them.
- **[`fs-test`](../../fs-test/README.md)'s `mkfifo`** of such a name answers `NotUtf8` on Node.js, the JVM and Android,
  since there it runs the `mkfifo` command with its arguments as text.
- **Windows** holds a name as UTF-16. One with half of a surrogate pair opens, lists and deletes like any other, on
  Windows native and on Node.js.
- **Not tested:** Android's shared storage, which reaches its files through FUSE.

## Node.js

`fs` runs on Node.js through its `fs` module, for js and wasmJs alike. A name that is not UTF-8 works there, as
[Names that are not UTF-8](#names-that-are-not-utf-8) says. In a browser there are no files, and every
call with a `Result` answers `Unsupported` with `why` `Browser`. [WASI](#wasi) has files of its own. On Node.js:

- **A `Writer` holds no folder open.** Node.js has no call that opens a name inside an open folder, and no `O_PATH`, so a
  `Writer` reaches each folder by its path. The limits above for Windows apply: a folder swapped for a link as a call
  reaches it is followed, and a replaced root can go unnoticed. Only a walk on Linux holds its folders, through
  `/proc/self/fd`.
- **Locks need `node:ffi` on a 64-bit Linux, macOS or Windows.** `node:ffi` is there from Node 26.1 behind
  `--experimental-ffi`, and on by default from 26.9. Every call that takes a lock or a claim needs it: `withLock`,
  `tryLock`, `singleInstance`, a `Writer`'s `tryLock` and `withLock`, `createDirectoryAtomically` on a path or a
  `Writer`, `withRunTemp`, `staleTempRuns` and `clearStaleTempRuns`. Such a call answers `Unsupported` with `why`
  `NodeWithoutFfi` without `node:ffi`, and `FfiDenied` under `--permission` without `--allow-ffi`. On a CPU other than
  x64 or arm64 it answers `UnsupportedCpu`, and on any other system but Linux, macOS and Windows, such as Android
  (Termux) or FreeBSD, `NodeOnOtherSystem`. It makes no folder before it answers. On Windows the lock is the byte range
  lock `LockFileEx` takes on the whole file, as on Windows native, taken with `NtLockFile` on the handle behind Node's
  descriptor: another handle is refused it, one of the same process too.
- **Worker threads on macOS can share a lock.** On Linux the lock belongs to the open file, so two worker threads of
  one process keep each other out as two processes do. macOS has no such lock: there the whole process holds it, so a
  second worker takes a lock the first one holds, and a worker that closes the lock file drops the lock for both.
- **A walk past macOS's limit on a path needs `node:ffi` on x64 or arm64.** Node's own calls refuse a short path
  whose links lead further than 1024 bytes, as said above. There a walk, and so `mirrorTo` reading its
  source, goes on through macOS's calls on open folders, as on macOS native: it lists the folder, looks at its
  entries and reads its files, with `Inside` and `exclude` holding. Every path Node takes stays with Node's calls.
  Without `node:ffi`, where its calls do not answer as Node's do, or where they place the root or an excluded folder
  elsewhere than Node does, such a folder is the failure `NameTooLong` and is not entered. `node:ffi` is there from
  the Node versions named above for locks.
- **`node:ffi` prints a warning.** The first time a process loads `node:ffi`, Node prints
  `ExperimentalWarning: FFI is an experimental feature and might change at any time` to standard error. kern loads it
  for the first lock or claim, for the first modification time it sets (a write with `modifiedAt`, a `copyTo` with
  `keepAttributes`, `mirrorTo`), and, on Linux on x64 or arm64 and on Windows only, for the first write over a file
  that exists, to read its attributes or owner. On Windows it also loads it for the first symlink it makes and the
  first rename Windows refuses, and on macOS for the first path a walk finds too long for Node.
  Start Node with `--disable-warning=ExperimentalWarning`, on the command line or in `NODE_OPTIONS`, to silence it.
  The warning has no code of its own, so this silences every experimental warning.
- **Modification times are exact only with `node:ffi` on a 64-bit CPU.** On Linux and macOS on x64 or arm64 a time
  is set with `utimensat` or `futimens`, to the nanosecond, and on Windows with `SetFileTime`, to the 100 nanoseconds
  Windows keeps; both leave the access time alone. Without `node:ffi` or on another CPU it is Node's `utimes`, which
  takes one double of seconds: about 240 nanoseconds for today's dates, and it sets the access time too. A time set
  that way can read back unequal, so `mirrorTo` copies those files again on each run. Reading a time is exact
  everywhere.
- **Extended attributes and ACLs are copied only with `node:ffi` on a 64-bit Linux or Windows.** On Linux on x64 or
  arm64 a rename write gives the new file the replaced file's ACL and extended attributes, as on native Linux, and on
  Windows its DACL, as on Windows native. Without `node:ffi`, on another CPU, or on another system, a rename write
  drops them, as on Android and macOS.
- **Windows without `node:ffi` is Node's own.** With `node:ffi` a Windows host does what Windows native does where
  Node falls short, through kernel32, ntdll and advapi32, with Windows native's limits. Without it: a rename that
  Windows' `MoveFileExW` refuses, onto a file another handle holds open or onto a link to a folder, fails with `EPERM`
  as `Denied`; no owner is known, so an `Auto` write updates a file in place; a link is made by Node's `symlinkSync`,
  which stores an absolute target behind `\\?\` and drops a trailing separator, and a target that is not UTF-8,
  which it would store changed, is refused as `InvalidName` with `NotUtf8`.
- **Tested on Linux and Windows, with `node:ffi`.** A macOS host runs the same code with its own rules, unchecked here.

## WASI

`fs` runs on WASI preview1, the WASI that Kotlin/Wasm builds for, through its own calls. It is tested on wasmtime,
on Linux and Windows hosts. Node.js's `node:wasi` is not tested: the limits below that name it are known from its uvwasi
layer, not checked here. wasmtime takes only UTF-8 names, as
[Names that are not UTF-8](#names-that-are-not-utf-8) says.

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
  `mayExecute()` answers false for every file, since WASI runs no program. A write or an
  `openAppend` cannot refuse another user's link in a folder such as `/tmp` either.
- **No FIFOs, extended attributes or ACLs.** Preview1 has no call for any of them, so a write by rename drops a
  file's extended attributes and ACL, as on Android and macOS.
- **Node's WASI keeps modification times to the second**, since it drops the fraction it is given, so `mirrorTo`
  copies a file again on each run when the source's time has one. wasmtime keeps the whole time. A time before 1970
  is refused as invalid input, since preview1 holds none.
- **No link to an absolute target.** Node's WASI refuses one with `EPERM`, and wasmtime refuses one as cap-std
  does, so that no program on the host follows it out of the sandbox: `createSymlink` answers `WriteFailed` with the
  cause `Denied`. Node's WASI also refuses a target starting with `..` with `ENOTCAPABLE`, wherever the link is;
  wasmtime makes it.
- **On a Windows host, wasmtime pins every file kern holds open.** It opens files without `FILE_SHARE_DELETE`, so
  until kern closes a file, no program, this one included, can move or delete it: a log another tool rotates stays
  where it is and an `AppendFile` with `Reopen.WhenMoved` keeps appending to it, a file being read cannot be deleted
  or replaced, and a write by rename onto a file kern holds open fails. kern answers such a move or delete as
  `WriteFailed` with the cause `Denied`.
- **On a Windows host, a link swapped in can be missed.** When wasmtime refuses a file link that now leads to a
  folder, kern reads the links itself and retries, so a link swapped in between those two steps is not seen.
- **wasmtime syncs no folder.** Its preview1 `fd_sync` takes only a file's descriptor, so a write by rename is not
  followed by a sync of its folder there, as on Windows.
- **Node's WASI opens a link's target where it was asked not to.** So a read that must not follow a link looks at the
  name first, and a link swapped in between the look and the open is followed.
- **Node's WASI lists no folder on a Windows or Android host**, where its `fd_readdir` is `ENOSYS`, so `list()` and a
  walk fail there.
