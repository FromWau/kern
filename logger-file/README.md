# logger-file

## Quick start

`FileSink` is the log file sink for [`kern:logger`](../logger/README.md). A log file stays when the app crashes, and
logrotate can manage it, or the sink [rolls it by size](#rolling-by-size) itself. Every failure comes back as a typed
`FileError` from [`kern:fs`](../fs/docs/types.md).

**Targets:** JVM, Android, linuxX64. A release also has
linuxArm64, mingwX64, macosArm64, and iOS, tvOS and watchOS with their simulators.

```kotlin
implementation("com.fromwau.kern:logger-file:$kernVersion")
```

```kotlin
import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.result.*
import com.fromwau.kern.path.Path

fun main() {
    val file = FileSink(Path("app.log"), format = LogFormat.JSON)
    Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(file)) }
        .onError { error -> println("logging to the console only: $error") }

    Log.tag("App").i("version" to "1.2.0") { "started" }   // one JSON line in app.log, and one in the platform's log
    Log.close().onError { failed -> println("log entries lost: ${failed.errors}") }
}
```

The rest of this page covers the two ways to make a `FileSink`, how lines are written, failures, rolling and rotation.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:logger-file:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- `kern:logger` and `kern:fs` come along as `api`, so `Log`, `Path`, `/`, `AppDirs` and `FileError` are on your
  classpath.
- The class is `com.fromwau.kern.logger.file.FileSink`.
- Needs what [every kern module needs](../README.md#requirements), with JDK 22 or newer on the JVM.
- On the JVM, run your app with `--enable-native-access=ALL-UNNAMED`, as [Platform notes](#platform-notes) explains.

## The log file

`FileSink` appends whole lines to a file, in as few writes as the queue allows. It starts a new file when the old one
is rotated or deleted.

There are two ways to make a `FileSink`. Pick by who owns the folder.

**Your app's own log.** `FileSink(writer, name, format, sinkName, onFailure, capacity, drop, rolling)` appends to the
file `name` below the writer's root. Use it for your app's log in `dirs.state`.

- The folders on the way keep to that root.
- A symlink planted at `name` is replaced by a new file. It is never written through.
- Missing folders are created.

```kotlin
import com.fromwau.kern.fs.writer
import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.result.*

val state = dirs.state.writer().getOrElse { return warn(it) }
val file = FileSink(state, "app.log", format = LogFormat.JSON)
Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(file)) }
    .onError { error -> Log.tag("App").w(error) { "logging to the console only" } }
// at exit:
Log.close().onError { failed -> println("log entries lost: ${failed.errors}") }
state.close()
```

- The sink borrows the writer. Keep it open while the sink lives, and close it after the logger is closed.
- `dirs` is an `AppDirs` from [`kern:dirs`](../dirs/README.md). It reaches your classpath through `kern:fs`.
- `writer()` is kern:fs's [`Writer`](../fs/docs/writer.md).
- `getOrElse` and `onError` come from [`kern:result`](../result/README.md#consuming-one), along with `onSuccess`
  and `isError()`.

**A file the user picked.** `FileSink(path, format, name, onFailure, capacity, drop, rolling)` appends to the file at
`path`.

- You hand over a finished kern `Path`, and kern opens exactly that.
- It never expands a `~` and never picks a folder of its own.
- Missing parent folders are created.

Only the file is required. The rest has defaults:

| parameter   | default                 |
|-------------|-------------------------|
| `format`    | `LogFormat.TEXT`        |
| sink's name | `file:<path>`           |
| `onFailure` | `SinkFailure.Retry()`   |
| `capacity`  | 10,000                  |
| `drop`      | `DropPolicy.LeastSevere`     |
| `rolling`   | `null`, one file that is never rolled |

`format` is `LogFormat.TEXT` for a person. It is `LogFormat.JSON` for a log shipper, with one object per line. The
logger's README describes [both](../logger/README.md#line-formats), and how to pass
[a format of your own](../logger/README.md#a-format-of-your-own). A log file is never coloured.

### How lines are written

- A lone entry is appended at once, in one write.
- When several entries wait in the queue, as under a burst, they go out together. One write holds up to 256 lines.
  That lets the file keep up with a far heavier load.
- A longer burst fills the queue, and then the least severe lines are dropped and counted. To keep every line, pass
  `drop = DropPolicy.Wait(10.seconds)`: a log call then waits for room, for at most that long. The logger's README has
  [the recipe](../logger/README.md#more-entries-than-a-sink-can-write).
- Each write holds only whole lines.
- In a text file, a line that starts at the margin starts an entry. The further lines of an entry are indented.
- A crash keeps everything already written.
- Two processes or two loggers writing to one local file never tear each other's lines. A network file system does
  not promise that, and neither does a write the system cuts short, as below.
- After a failed write, such as a full disk, the next entry starts on a line of its own.
- A write that fails before any byte goes in fails for all its lines. `Retry` tries them again together. `Drop`
  loses them together, and each one is counted in `health.dropped`.
- A write the system cuts short, as on a nearly full disk, is `PartlyWritten` with the bytes that went in. The
  lines it wrote whole stay in the file, and a retry of that batch leaves them out. What it left of the line it cut
  goes into the same file first, so no line is in the file twice. The logger still counts the whole batch as
  failed, so under `Drop` the lines that went in are counted as dropped too.
- A line cut that way can be torn by a line another process appends between its two writes.

### Two sinks on one file

Two processes, or two loggers, may each have a `FileSink` on the same file, as above. In one logger use a single one:

- `configure` refuses a second `FileSink` of the same path with `ConfigError.NameTaken`, since both have the name
  `file:<path>`. Under another name it is accepted, and each entry is then in the file twice.
- **When you change the config, keep the same `FileSink` object.** A new one in its place writes at once, while the old
  one still writes what it had queued. No line is lost, but lines can be out of order. To change the level or the tags,
  [`copy` its `ConfiguredSink`](../logger/README.md#changing-levels).

## Failures

A file can fail to open or fill up, and you want to know rather than lose lines quietly. A failure is
`SinkError.Dropped`, carrying kern:fs's `FileError`. By default the entry is retried every second until it is
written.

For a path the user typed on the command line, pass `onFailure = SinkFailure.Drop()` instead. The logger's README
shows [the recipe](../logger/README.md#console-sinks).

- Under `Retry`, a path that cannot be opened keeps its entries queued. `close()` retries them for its whole timeout.
- Under `Drop`, they are lost at once, and `close()` returns without waiting.

| `FileError`                      | when                                                                     |
|----------------------------------|--------------------------------------------------------------------------|
| `WriteFailed(cause, exception)`  | the file would not open or the write was refused, such as on a full disk |
| `PartlyWritten(written, cause)`  | the write was cut short after `written` bytes, such as on a full disk     |
| `NotRegularFile(type)`           | a folder, FIFO or device stands at the path                              |
| `NotADirectory(type)`            | a file stands where a parent folder should be                            |
| `Inaccessible(cause, exception)` | the path may not be looked up                                            |
| `InvalidRelativePath`, `Escapes` | a `NameRefused`: a `name` a sink's `Writer` refuses, or a link out of it |
| `FolderReplaced`                 | the folder of a sink's `Writer` was moved, deleted or replaced           |
| `Unsupported`                    | the JVM is [not on Linux, or denies native access](#platform-notes)      |

`cause` is a `SystemCause` such as `Denied` or `NoSpace`. It is typed only where the platform says so without its
message being read. Otherwise it is `Other`, with the platform's own exception in `exception`.

- A native build types a full disk as `NoSpace` and a refused open as `Denied`.
- On the JVM a refused open is `Denied` too. A full disk is `Other`, since Java reports it with an exception whose
  type does not say why.
- The [fs Types page](../fs/docs/types.md#systemcause) has the details.

```kotlin
when (val error = installed.health.value.lastError) {
    is SinkError.Dropped -> (error.error as? FileError)?.let { showBanner("The log file failed: $it") }
    else -> Unit
}
```

## Rolling by size

Without logrotate, a log grows until the disk is full. `rolling` keeps it small:

```kotlin
import com.fromwau.kern.logger.file.Rolling

val file = FileSink(state, "app.log", rolling = Rolling(maxBytes = 10_000_000, keep = 5))
```

- Before an entry that would take `app.log` past `maxBytes`, `app.log` becomes `app.log.1`, `app.log.1` becomes
  `app.log.2`, and so on up to `app.log.5`. The old `app.log.5` is replaced. Then a new `app.log` starts.
- So the log and its old files take about `maxBytes` times `keep + 1`, here 60 MB.
- An entry larger than `maxBytes` is not cut. It gets a file of its own.
- A file that is already too large when the sink starts is moved before the first entry.
- It is off by default. There is no compression, and no rolling by day.
- `Log.configure` refuses a `maxBytes` or a `keep` below 1 as `ConfigError.Invalid`.
- After you lower `keep`, the files with a higher number stay. Delete them yourself.
- Any file at `app.log.1` to `app.log.5` counts as an old log, whoever put it there.
- Each roll renames up to `keep` files, so the time it takes grows with `keep`.

**Use `rolling` or logrotate, not both.** They use the same names, and logrotate does not know the sink's lock, so one
could replace a file the other just moved.

**A roll that fails loses no line**, such as in a folder you may not write to. The sink writes on to the file it has
open and tries again every second.

- The first failed roll is told on standard error, with its `FileError`. The next one is told only after a roll worked.
- No entry failed, so `health` does not change.
- When the file was moved but no new one can be opened, the sink writes on to the moved file, `app.log.1`.

**A log that is a mount point of its own never rolls**, such as one file bound into a container, since no mount point
can be renamed. Bind the folder instead.

**A crash in the middle of a roll loses no file.** A file is only ever moved to a free number, but for the oldest one.
The next roll goes on where the last one stopped.

**Several processes may roll one log.** Only one does it at a time.

- They agree by a lock on `.app.log.lock`, a small file beside the log. Where it cannot be locked, or another holds it
  for more than a second of logging, the roll fails as above.
- Do not delete that file. Two processes could then roll at once and lose a file.
- Whoever can open it can hold the lock and so stop every roll. The sink makes it `600`, unless the group or others may
  write `app.log`.
- In a folder others may write to, they can also stop the rolls with a file of their own at that name.
- Of several users who share a log, only the owner of the lock file rolls it. The others write on, as each new
  file [has the mode of the last](#rotation-and-deletion).
- Give each of them the same `rolling`.
- A process that starts in the middle of a roll can, in rare cases, leave the new log and all after it at `600` where
  the old one was open to others. So can one that starts after a crash in the middle of one, if `app.log.1` belongs to
  another user and it may not write there. It is never more open than the old one. `chgrp` and `chmod` it once, and it
  stays so.
- Each looks at the file every ~100 ms, so a file can pass `maxBytes` by what the others write in that time.
  Under a heavy load that can be megabytes: two loggers that log as fast as they can leave files of up to 12 MB with a
  `maxBytes` of 100 kB. Choose one well above what all of them write in 100 ms, and leave room for that on the disk.

What is at a number already:

- A link is moved or replaced as a link. What it leads to is never written.
- A folder, FIFO or device is left alone, and the roll fails with `NotRegularFile`.
- For a `FileSink(path)` on a link, the numbered files lie beside the file the link leads to, and the link stays.

## Rotation and deletion

**Rotation needs no hook.** When logrotate moves the file away, or someone deletes it, the sink notices on its next
write. It then starts a new file at the path.

- It looks at the path at most once every ~100 ms, so a write within 100 ms of the last look appends to the file it
  has open.
- A look that fails, such as when a folder above the file may no longer be searched, cannot tell whether the file
  moved. The sink then goes on writing to the file it has open, as an open file in C or Rust does, and looks again
  after the next ~100 ms.
- Before it lets go of a rotated file, and on close, the sink syncs it to disk and closes it. A failure either
  reports, as a network file system or a disk quota can, fails that write or that close with `WriteFailed`.
- Lines written to a moved file before the move was noticed stay in it.
- A `copytruncate` rotation works too, since every write appends at the file's current end. But a line written after
  logrotate copied the file and before it empties it is lost, and nothing counts it. Prefer a rotation that moves the
  file, logrotate's default.
- A rotation that leaves another hard link to the file is a move. Its lines stay in the linked file.

**The new file has the mode and the group of the old one**, also when the sink itself rolls the log. A log that is `600`
or `640` stays so. Until the new file has them, only your user can open it.

- A file already at the path, such as one logrotate's `create` made, keeps the mode it has.
- Below a `privateWriter()` every file is `600`.
- The very first log gets the mode your umask gives, and at most `644` below a `Writer`. With `rolling`, a file at
  `app.log.1` counts as the last one.
- If your user may not give it the old group, that group loses its rights, and your own group gets none that everyone
  did not have.
- The new file belongs to the user who writes. So a process of root's that writes a `600` log of the user `app` makes a
  new one that `app` can no longer open.
- A process of another user that shares the log writes on to the moved file for that moment. Where the new file stays
  closed to it for a second of logging, its writes fail with `WriteFailed` and `SystemCause.Denied`. For a process that
  logs less often than every 100 ms, that is ten writes. After a deletion it does not wait, so those writes fail at
  once until the new file has its mode.
- An access control list is not carried over, and on Linux and Android no one gains a right by that. The group and
  everyone else get only what each user and group named in the list had as well. With a list the new file has from its
  folder (`setfacl -d`), those named in it get no more than they had before. Where that list names someone who could not
  read the old log, its group loses that right too, so a `640` log becomes `600`.
- On macOS and iOS, someone whom only a list kept out of the old file can open the new one, if its mode lets them.

This logrotate entry needs no `postrotate` script:

```
/var/log/myapp/app.log {
    size 10M
    rotate 5
    compress
    delaycompress
}
```

Keep `delaycompress` when you use `compress`. The sink may write to the moved file for ~100 ms more. Compressed at once,
the file can miss those lines, or they end up in it and in the new file too.

Calling `close()` on its `InstalledSink` releases the open file at any time. The next entry opens it again.

### Details: lines around a deletion

Lines written in the ~100 ms before a deletion was noticed are written again at the start of the new file. That
goes for up to the sink's `capacity` of them.

Lines written before that window went with the deleted file. They are not written again and not counted as dropped,
so a file deleted after a quiet spell starts with the next entry, and `flush` and `close` report no loss for it.

A close of the sink in that window writes them at once. Any line of that window not written again shows in
`health.dropped` and in a warning line in the new file.

Writing them again can fail, as any write can. That is a failure of the sink like any other:

- `health` shows it in `failingSince` and `lastError`.
- The first failure goes to standard error.
- The next attempt tries the lines again.
- A close that cannot write them counts them as dropped, so `Log.close()` returns a `CloseError` naming the sink,
  with that `FileError` in `SinkError.Dropped`, then `SinkError.Lost` with how many lines it dropped.

## Platform notes

**The JVM needs Linux.** A JVM on macOS or Windows fails every write with `FileError.Unsupported`.

**The JVM's native access.** `kern:fs` calls the C library through the JDK's foreign function API. Run your app with
`--enable-native-access=ALL-UNNAMED`, or put `Enable-Native-Access: ALL-UNNAMED` in an executable jar's manifest.
Without it the JDK prints a warning on the first use. On a JDK told to deny it, every write fails with
`FileError.Unsupported`.

**The first `FileSink` of a JVM process takes 0.3 to 0.4 s**, and up to 1 s on a single processor. It loads all that any
`FileSink` needs, so that a full heap cannot break it later. Make it at the start of your app, not when the first line
is due.

**A file size limit ends a native process.** Under `ulimit -f` or systemd's `LimitFSIZE=`, the write that crosses
the limit ends the process with `SIGXFSZ`. Ignore `SIGXFSZ` at the start of `main` to avoid that, with
[kern:process](../process/README.md)'s `handleWriteSignals()` or a signal call of your own. The write then fails
like a full disk instead: `PartlyWritten` for `FileTooLarge` when it got some bytes in before the limit, and
`WriteFailed` for `FileTooLarge` when it got none. The JVM types that cause as `Other`.

## License

[Apache-2.0](../LICENSE).
