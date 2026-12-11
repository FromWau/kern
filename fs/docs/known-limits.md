# Known limits

Some things the library cannot promise. Read these before you count on a write surviving a crash, a power cut or a
second writer.

Part of [`fs`](../README.md).

**A full disk** is `NoSpace` only where the system's error code says so. This library never reads a message to type
a cause.

- Linux: `NoSpace` for the calls this library makes itself, such as an append, a write's temp file or an in-place
  write.
- JVM and Android: `Other`, because Java raises a bare `IOException` for `ENOSPC`.

**Long paths.** A walk or a mirror that meets a path past the system's limit reports that entry as a failure.
[Walk](walking.md#walk) describes it. `deleteRecursively()` removes such a tree on Linux, macOS, iOS and the JVM, and
fails there on Android and Windows.

**Removing a tree another user can change.** On Android and Windows `deleteRecursively()` reaches each folder by its
path. A folder in the tree swapped for a symlink while it runs is followed, and what the link leads to is removed.
Linux, macOS, iOS and the JVM hold each folder open instead, so the link's target is left alone.

**Durability.** kotlinx-io forces nothing to disk on its own, so an in-place write survives a crashed process but not a
power cut. A rename write forces the temp file and then the folder: `fsync` on Linux, `FileChannel.force` on the JVM.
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

**A `Writer` on the JVM, Android and Windows** can follow a folder swapped for a link just as a call reaches it.

- A writer holds its root open so the folder cannot be replaced by a new one that passes for it. Windows holds no
  folder open, since a held folder there could not be removed or renamed, so a root replaced there can go unnoticed.
- On the JVM without native access, or off Linux, a root the process may not list is held by nothing, so a replaced
  root can go unnoticed there too.
- [Writer](writer.md#permissions-and-platforms) says more.

**`createDirectoryAtomically` on the JVM and Android** can replace an empty folder made at the path between the last
check and the rename. java.nio has no rename that refuses one. A folder with entries, a file or a link there is
`AlreadyExists`.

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
