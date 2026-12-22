# Writing

Saving a file goes wrong in quiet ways. The app is killed halfway, the file is a link, or a hard link shares it.
These calls replace a file's content by rename or in place, and copy a file. Each one tells you how it went.

This page is for a path the user picked. For your app's own folders, write through a [Writer](writer.md). A Writer
never writes through a link.

Part of [`fs`](../README.md).

```kotlin
fun Path.writeText(
    text: String,
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
): Result<Written, FileError.WriteFileError>
fun Path.writeBytes(
    bytes: ByteArray,
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
): Result<Written, FileError.WriteFileError>
fun Path.copyTo(
    target: Path,
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    keepAttributes: Boolean = false,
    modifiedAt: Instant? = null,
): Result<Copied, FileError>
inline fun Path.writeStreamed(
    mode: WriteMode = WriteMode.Auto,
    ownerOnly: Boolean = false,
    executable: Boolean = false,
    modifiedAt: Instant? = null,
    unchangedSince: FileStamp? = null,
    fill: (out: FileOut) -> Unit,
): Result<Written, FileError.WriteFileError>
fun Path.stamp(): Result<FileStamp, FileError.LookupError>
```

## Rules

### What a write answers

- A write answers `Written(way, info)`.
- `way` says how it replaced the file: `WriteWay.Renamed` or `WriteWay.InPlace`.
- `info` is the `FileInfo` of the file it left. It is read once the content and time are in, and for a rename once
  the file is renamed.
- Linux, the JVM and Android read that info from the written file itself, so a file another process puts at the path
  afterwards is never the one it describes.
- Without `/proc` the JVM and Android look the path up by name right after the write.

### By rename

- The content goes into a temp file `.<name>.<id>.tmp` beside the file. It is forced to disk, then renamed over the
  file.
- Readers see the old content or the new. A failure leaves the file as it was.
- A renamed file is a new file. It takes the old one's permissions and group, and it belongs to you.
- It gets the old file's ACL and extended attributes, and starts with fresh timestamps. Other hard links keep the old
  content.
- A new file is written by rename in every mode but `InPlace`.

### In place

- The old content is first copied to the backup `.<name>.<id>.bak`. Then the file itself is written, so its inode,
  owner and links stay.
- A failed write copies the backup back. If that fails too, the answer is `RestoreFailed`.
- The backup of a file with an ACL or extended attributes is `600`, so it lets no one in that the file's ACL keeps out.

### Permissions and time

- A new file gets the permissions the umask gives, such as `644`. An existing file keeps its own.
- `ownerOnly = true` leaves the file `600` before any content goes in. Each missing folder made on the way is `700`.
- `executable = true` adds an execute bit for each class that may read the file. `false` leaves the mode alone.
- `modifiedAt` gives the file that modification time. By rename, the new file gets it before it takes the name. In
  place, it is set once the content is written.
- Windows ignores `ownerOnly` and `executable`. By default, Windows' own rules on a user's profile, which holds
  `%APPDATA%` and `%LOCALAPPDATA%`, let in only that user, `SYSTEM` and the Administrators, so files kern's base
  directories hold are private there all the same.

### Links and other files

- **A link at the path is followed.** The file it points at is replaced, and the link stays a link.
- A missing target is created with its folders. A relative link is read from the link's folder, so a dotfile a
  manager linked is written in its repository.
- So a write through a dangling link creates its target and the missing folders on the way, wherever it leads.
- Where you do not want that, check `fileType(followLinks = false)` first. It answers `Symlink` for any link.
- `Path.writer()` on a dangling link makes the folder it leads to the same way.
- **A link another user left in a folder such as `/tmp` is refused** as `Inaccessible` with the cause `Denied`, by a
  write, a copy onto it, `Path.writer()` and `openAppend`, and by a lock as `LockFailed` with that cause. Such a folder
  is sticky and writable by everyone. Only your own links and those of the folder's owner are followed there, at the
  path itself and at each link it leads through. Linux keeps the same rule as `fs.protected_symlinks`; kern keeps it on
  macOS, iOS and Android too, and where Linux has it off.
- Anything at the path that is not a regular file is `NotRegularFile`, as for a read.

### A backup a killed write left

- A killed in-place write can leave its backup beside the file. For a write through a link, it sits beside the
  link's target.
- That backup stops every write of the file, a copy onto it included, as `PendingBackup` until you restore or
  discard it, just as a [Writer](writer.md) write is stopped.
- An append is never stopped. [Leftovers](leftovers.md#rules) has the rule.
- To find that backup, each write and copy lists the target's folder once. That costs more in a folder of many files.
- A folder it cannot list lets the write go ahead.

### A file changed since it was read

- `stamp()` tells the file as it is from the same file once written: which file it is, its size, modification time
  and change time. Two stamps are equal while nothing writes the file.
- A write given `unchangedSince = stamp` refuses a file that is no longer the one the stamp describes: written,
  replaced or removed since. The answer is `ChangedSince(path)`, and nothing is written.
- It compares twice. First before it looks for a backup beside the file, so a write under way that has emptied the file
  is `ChangedSince` and not `PendingBackup`. Then right before a rename puts the new file in place, or before an
  in-place write empties the file, once its backup is made.
- A refused rename deletes its temp, and a refused in-place write deletes its backup.
- Nothing locks the file between the last compare and the rename or the emptying, so two writes can still race there.
- A write in place that keeps the size and lands within one tick of the file system's clock can pass unseen.

### Write modes

This is what each `WriteMode` does to a file that already exists:

| `mode` | readers can see it half-written | other hard links | owner | group | permissions |
|---|---|---|---|---|---|
| `Auto`, the default | only when it writes in place | kept: it writes in place | kept: it writes in place | kept: it writes in place | kept |
| `Atomic` | never | kept: refused with `AtomicRefused(OtherHardLinks)` | kept: refused with `OtherOwner` | kept: refused with `GroupNotKept` | kept |
| `Replace` | never | cut off, keeping the old content | becomes you | kept when it can be | kept, see below |
| `InPlace` | yes | kept | kept | kept | kept |

- `Replace` keeps the permissions, less the group's when it cannot keep the group, so `660` becomes `600`.
- A rename gives the new file the old one's ACL and extended attributes, an SELinux label included, and takes off
  any the folder's default ACL gave it. One that cannot be copied makes `Auto` write in place and `Atomic` refuse
  with `AtomicRefused(Attributes)`. `Replace` renames anyway and loses it.
- That copy runs on Linux, on the JVM there, and on Node.js there with `node:ffi` on x64 or arm64. Windows native
  copies the DACL, protected from inheritance where the old one is. Android, macOS and Node.js without `node:ffi` do
  not copy, nor does any target copy `chattr` flags, so a rename loses those.

To pick one:

- `Auto` renames a file of yours with no other hard links, once the new file has its group, ACL and extended
  attributes. It writes any other file in place.
- Use `Replace` when a write must never go through a hard link into the content another name shows.
- `Replace` already is the policy "never half a file, cut hard links if needed", so you need no `Atomic` write before
  it. Pair the two only to learn that links were cut, as
  [Find out whether a write cut other hard links off](#find-out-whether-a-write-cut-other-hard-links-off) does.
- Use `Atomic` when a half-written file must never be seen and a refusal is fine.
- Use `InPlace` to keep the file's inode, owner, hard links, ACL and extended attributes.

## Tasks

### Pick the write for a user's own file

The right call depends on what is at the path and what you want to keep.

| the file at the path | to keep | write with |
|---|---|---|
| a symlink, such as a dotfile a manager linked | the link, writing the file it leads to | a `Path` write, which follows the link |
| a symlink | everything it leads to as it is | a [Writer](writer.md#rules) |
| one with other hard links | the content every name shows the same | `InPlace`, or `Auto`, which writes it in place |
| one with other hard links | never a half-written file, links cut | `Replace` |
| another user's | its owner | `InPlace` or `Auto` |
| a mode such as `664` | its mode | a `Path` write, or a shared `Writer` |

- A `Writer` answers a link with `NotRegularFile(path, Symlink)`. With `replaceLink = true` it puts a file in its
  place.
- A `Writer` write cuts other hard links too.
- For another user's file, `Atomic` refuses it as `OtherOwner`, and `Replace` makes it yours.
- A `Path` write with `Replace` drops the group's bits when it cannot keep the group.
- A private `Writer` makes the file `600`.

### Know whether readers could see a write half-written

`way` tells you which way the write went.

```kotlin
when (settings.writeText(text).getOrElse { return report(it) }.way) {
    WriteWay.Renamed -> Unit
    WriteWay.InPlace -> println("$settings was written in place, so readers may have seen it half-written")
}
```

### Keep a secret

```kotlin
(dirs.state / "secrets").privateWriter().getOrElse { return report(it) }.use { secrets ->
    secrets.writeText("token", token).onError { return report(it) }
}
```

Keep a token, key or password in `dirs.state`: a config folder often lives in a dotfile repo, and `dirs.data` is the
roaming `%APPDATA%` on Windows and the config folder on macOS.

A [`privateWriter()`](writer.md#keep-a-secret) writes the secret `600`. It makes its folders `700`, its root and those
below it. It refuses a link at its name as `NotRegularFile(path, Symlink)` and writes nothing through it.

Give it a `secrets` folder of its own in `state`. A log or any other shared writer that makes `state` makes it `755`.
`privateWriter()` on `state` itself refuses that as `OthersMayRead`. A `state` that `singleInstance` made first is
`700` and stays so.

When the folder is too open:

- A `secrets` folder its group or others may read is `Refused(path, info, OthersMayRead, asked)`.
- So is a file there that they may read, when the writer reads it.
- Fix the folder with `chmod 700` and the file with `chmod 600`, then call again.
- A folder others may write is `OthersMayWrite`. The same `chmod 700` fixes it.

### Write a script that runs

```kotlin
(dirs.data / "hook.sh").writeText("#!/bin/sh\nexec tool sync\n", executable = true).onError { return report(it) }
```

### Edit a file without losing another process's write

Take the stamp before you read, and give it to the write. A write by another process while you read or edited then
refuses yours.

```kotlin
val stamp = config.stamp().getOrElse { return report(it) }
val text = config.readText().getOrElse { return report(it) }
val written = config.writeText(edit(text), unchangedSince = stamp)
if (written.errorOrNull() is FileError.ChangedSince) {
    println("$config changed while it was edited, so nothing was written")
} else {
    written.onError { return report(it) }
}
```

To refuse a read that overlapped a write before you edit half a file, compare `config.stamp()` with `stamp` right
after the read too.

### Find out whether a write cut other hard links off

Try `Atomic` first. If it refuses because of other hard links, write with `Replace` and say so.

```kotlin
val atomic = settings.writeText(text, WriteMode.Atomic)
val refusal = (atomic.errorOrNull() as? FileError.AtomicRefused)?.why
if (refusal == AtomicRefusal.OtherHardLinks) {
    settings.writeText(text, WriteMode.Replace).onError { return report(it) }
    println("$settings had other hard links, which keep the old content")
} else {
    atomic.onError { return report(it) }
}
```

### Copy a file

```kotlin
val name = script.nameOrNull() ?: return println("$script names no file")
when (script.copyTo(backup / name, keepAttributes = true).getOrElse { return report(it) }) {
    is Written -> println("backed up $script")
    is Copied.Unchanged -> println("$script is its own backup already")
}

// Never writes through a link someone left at app.toml.
config.copyFrom(source, "app.toml").onError { return report(it) }
```

`copyTo` writes like `writeBytes`. It takes the same `mode`, gives the same errors and streams the content.

`keepAttributes = true` also gives the copy the source's permissions and modification time. `modifiedAt` gives it the
time you name instead, as for a write.

### Write a large file a piece at a time

```kotlin
export.writeStreamed { out ->
    for (row in rows) {
        val _ = out.writeLine(row)
    }
}.onError { return report(it) }
```

`writeStreamed` is `writeBytes` for content that arrives in parts, so a file too large to hold in memory is never held
whole. It takes the same `mode` and gives the same answers.

- By rename, the parts go into the temp, and the file is replaced only once the block returns.
- In place, readers may see the file partial while the block runs. A failure copies the backup back, and when that
  fails too the call is `RestoreFailed`.
- The first `out.write` that fails sticks. Every later write answers that same error, and so does the call, with
  nothing placed, even when the block returns normally. So a loop can leave each write's answer unread, as above.
- A throw out of the block, or a `return` out of the function around it, removes the temp, or puts the file back in
  place, and places nothing. The throw is rethrown once that is done. When the file could not be put back, its backup
  stays beside it as a `Leftover.Backup`, and the throw carries why as a suppressed exception.
- `out` is only for the block: used after it, a write is `Closed`.

## Reference

You do not need this part on a first read. Come back when a write leaves a name you did not expect, or a mode does
something you did not expect.

**Names.** `<id>` is a time-ordered UUID, version 7.

- A name over 213 bytes in UTF-8 has no room for `.<name>.<id>.tmp`. Its temp is then `.<id>.tmp`, which
  [Leftovers](leftovers.md) finds as a `Leftover.UnnamedTemp`.
- Every name up to 255 bytes writes by rename.
- The backup is first copied to `.<name>.<id>.bak.part`, 47 bytes longer than the name, so an existing file is
  written in place only with a name up to 208 bytes.
- A longer one is `NameTooLong(path, LongName.PartialBackup, bytes)` before anything is created. A new file needs no
  backup.
- `Auto` with a longer name renames. When it has to fall back to writing in place, it deletes its temp and answers
  that `NameTooLong`. Nothing is left behind.
- A file system that takes fewer bytes in a name, such as eCryptfs with about 143, can refuse a temp's name as too
  long. The write then makes its temp `.<id>.tmp` instead. A partial backup it refuses so is the same `NameTooLong`,
  with nothing created.
- After an in-place write, done or undone, the write tries to delete the backup. One that cannot be deleted stays.

**Modes:**

- A write by rename gives its new file the mode of the file it replaces, setuid and setgid left out. The sticky bit
  stays.
- A write in place clears the file's setuid and setgid bits before any content goes in, as Linux does for a writer
  that is not root. New content never runs with privileges nobody gave it.
- `copyTo(target, keepAttributes = true)` asks for the source's bits, so the copy gets its setuid and setgid bits once
  its content is in.

**`ownerOnly`:**

- A rename write's temp file is `600` rather than the old file's mode.
- An in-place write narrows the file before emptying it, and its backup is `600` too.
- In place it narrows the file itself, so every hard link to it is narrowed. A file you do not own is `WriteFailed`,
  unless the process may change the mode of any file, as root may: then it is narrowed too.
- A refused write, such as `AtomicRefused` or `NameTooLong`, changes nothing, so the file keeps its mode.
- For a file that must end up `600`, write with `WriteMode.Replace`. It never answers `AtomicRefused`.
- It applies on Linux, Android, and the JVM on a file system with POSIX permissions.
- Missing folders are made as [Creating folders](folders-and-moves.md#create-folders) describes.

**`executable`:**

- It is set at the same moment as `ownerOnly`, before any content goes in.
- A new file is `755` under umask `022`, and `700` with `ownerOnly`.
- A rename write's temp gets the bits. An in-place write adds them to the file itself, so every hard link sees them.
  There a file you do not own is `WriteFailed`, unless the process may change the mode of any file, as root may.
- With `copyTo(target, keepAttributes = true)`, the bits are added to the mode carried over from the source.

**`Auto` and `Atomic`:**

- `Auto` renames only a file that has no other hard links, belongs to you, and whose group the new file can be given.
- Otherwise it writes in place. It also writes in place when it cannot read or keep the file's links, owner or group.
- Linux refuses a rename over a mount point, such as a file bind-mounted into a container, with `EBUSY`. `Auto` then
  deletes its temp and writes the file in place. `Atomic` and `Replace` answer `WriteFailed` with `SystemCause.Busy`,
  the file as it was.
- `Atomic` refuses with `AtomicRefused` only a file it knows a rename would change. It renames one whose links or
  owner it cannot read.
- `Auto` writes a file with other hard links in place, so a crash leaves the content every link shows half-written.
- Where that matters, use `Atomic`, `Replace` or a [Writer](writer.md), which always renames.
- A file that cannot be read or written is refused in every mode. So is a folder that cannot be written.
- A file another program holds a Linux lease on, as Samba or an NFS server does, is written once the holder lets go.
  An in-place write, an append, and the check a rename makes that it may read and write the file wait for that at
  most `/proc/sys/fs/lease-break-time` (45 s by default) and a second, by which time Linux has broken the lease
  itself.
- `NotRegularFile` keeps a write from opening a FIFO, which waits on a reader that may never come. It also keeps a
  write from replacing a device node with a regular file.
- [Known limits](known-limits.md) has what the modes cannot promise, such as two writes at once.

**Links.** The temp file and the backup sit beside the link's target, not beside the link.
[`leftovers()`](leftovers.md) looks there.

**Copying:**

- The source must be a regular file you may read. Otherwise the answer is `NotFound`, `NotRegularFile` or
  `Inaccessible` naming the source, and `target` is left alone.
- Only the content is copied. An existing `target` keeps its permissions, and a new one gets the umask's.
- So a `600` source copied to a new `target` gives `644` under `022`, unless `ownerOnly = true` leaves it `600`.
- `keepAttributes = true` sets the source's permissions before any content goes in. It sets the modification time
  once the content is in, to the precision both file systems keep. `ownerOnly = true` still leaves the copy `600`.
- `modifiedAt` gives the copy that time in place of the one `keepAttributes` keeps. It is set as a write sets it,
  with or without `keepAttributes`, so a copy can carry its source's time without its permissions.
- Windows keeps the time.
- A `target` that is the source itself is left as it is. That covers another name, a hard link and a symlink. The
  answer is `Copied.Unchanged(info)`, with the file's info.
- Like a write, `copyTo` follows a link at `target`. `Writer.copyFrom` puts the copy in the link's place instead, also
  when the link leads to the source itself.
