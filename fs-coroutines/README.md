# fs-coroutines

The file lock from [`kern:fs`](../fs/docs/locking.md) blocks the thread while it waits. In coroutine code you would
rather suspend. This module gives you the same lock with a suspending wait, and a flow that tells you when a file
changes.

**Targets:** JVM, Android, linuxX64. A release also has
linuxArm64, mingwX64, macosArm64, and iOS, tvOS and watchOS with their simulators.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:fs-coroutines:$kernVersion")
}
```

This command-line tool runs `syncNow()`, your own work, under a file lock, waiting by suspending while another run
holds it.

```kotlin
import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.current
import com.fromwau.kern.fs.coroutines.awaitLock
import com.fromwau.kern.fs.div
import com.fromwau.kern.result.*
import kotlinx.coroutines.runBlocking

fun main() = runBlocking<Unit> {
    val dirs: AppDirs = BaseDirs.current()
        .flatMap { it.forApp("mytool") }
        .getOrElse { failure -> error("no place for mytool's files: $failure") }
    (dirs.state / ".sync.lock").awaitLock { syncNow() }.onError { println("not synced: $it") }
}
```

Kotlin/Native has no `suspend fun main`. It stops with `e: Entry point can not be a suspend function.` So a tool that
builds for every target enters coroutines with `runBlocking`. `runBlocking<Unit>` keeps `main` returning `Unit`.

The rest of this page covers what the module gives you, the build setup, the rules, and the tasks it is for, with
[pages](#pages) for the details of waiting and watching.

## What it gives you

- `awaitLock` and `awaitSingleInstance` wait for another holder by suspending.
- `FileWatcher(path).collect { }` tells you each time a file may have changed, every write the system tells of.
- `changes()` tells you each time a file's info changes.
- `textChanges()` answers the file's text each time it changes.
- A `watch`, which every call names, says how a change is noticed: the system's watch, a lookup on a timer for a
  network share, or a read on a timer for `/proc` and `/sys`.

## Add to your build

- Releases are published to
  [maven.frommhund.xyz](https://maven.frommhund.xyz/#/releases/com/fromwau/kern/fs-coroutines). Reading it needs no
  credentials.
- It brings `kern:fs` and kotlinx-coroutines with it, since `changes()` returns a `Flow`.
- Needs what [every kern module needs](../README.md#requirements), with JDK 22 or newer on the JVM.
- On the JVM, grant native access as [`fs`](../fs/README.md#add-to-your-build) says. A JDK that denies it watches
  through the `WatchService` instead.
- In a GraalVM Native Image, the jar carries the metadata for the C functions the watch calls, as `fs` does for its own.

## Rules

Every call is safe to make from your main thread: each moves its own blocking work off the caller, onto the
`dispatcher` you can pass. `awaitLock` and `awaitSingleInstance` follow the first seven rules below. `FileWatcher`,
`changes()` and `textChanges()` follow the last five, whatever their `watch`.

- `awaitLock` takes the lock `withLock` takes, so the two keep each other out, in one process or across processes.
- Each attempt and the release run on `dispatcher`, `Dispatchers.IO` unless you pass another. The wait between
  attempts suspends, on the caller.
- The block runs on the caller's dispatcher. It may suspend while it holds the lock, and may resume on another thread.
- The lock is released when the block returns, throws or is cancelled. What the block throws is rethrown once the lock
  is released.
- A lock that will not be released once the block returned still answers what the block returned, and goes to
  `FileLocks.onReleaseFailed` as [Locking](../fs/docs/locking.md#rules) says.
- A wait that is cancelled holds nothing, and its block never runs.
- A holder that keeps the lock past `wait` is `LockBusy`. [Locking](../fs/docs/locking.md#rules) bounds `wait`, the
  default included.
- Everything else is as [Locking](../fs/docs/locking.md) describes: lock a sibling `.lock` file and leave it in place.
- `FileWatcher(path).collect { }` answers the path's `info()` when collection starts, then again each time the file may
  have changed, for as long as you collect. Every write the system tells of is an answer, even one that leaves the
  info as it was, so the same info can come again. Each change the system tells of is answered and none are folded:
  one write can be told as several events, as on Windows and with kqueue, and so answered more than once with the same
  info. To act less often, debounce the flow.
- `changes()` answers the path's `info()` when collection starts. It answers again each time that answer changes, for
  as long as you collect. It is `FileWatcher(path, watch).metadata`.
- Errors are answers too. They never end the flow, but for `Unwatchable`: a `Watch` of a file on procfs or sysfs
  answers `Unwatchable` once and ends, since no watch could follow such a file.
- When the system will not watch, as at the inotify watch limit, or ends a watch it had begun, `changes()` and
  `textChanges()` answer `WatchRefused`, with the `SystemCause` and the errno of the call that refused, and go on, as
  Rust's `notify` answers `MaxFilesWatch` and keeps its other watches running. They ask the system again after one
  second, then twice as long each time up to thirty, and answer the file again once it watches.
- `textChanges()` reads the file on each of those answers, or on a timer under `TextWatch.Read`. It answers only when
  the read differs from its last answer.
- Lookups, reads and the system's watch run on `dispatcher`, by default `Dispatchers.IO` threads not bound by its
  limit of 64, so many watches never starve other work there. Pass `Dispatchers.Unconfined` to do that work on the
  collector's thread instead, the waits for a change too.

## Tasks

### Answer your app's own error from work under a lock

```kotlin
val pkg: Result<Pkg, PkgError> = result {
    cache.awaitLock("pkg.lock") { install(manifest).bind() }.bind(PkgError::File)
}
```

- `install` answers your `PkgError`. The inner `bind()` passes its failure on as it is and releases the lock.
- The outer `bind(PkgError::File)` wraps the lock's own `FileError` in your case.
- `cache` is a `Writer`, so the lock file stays below its root.

[Run work of several steps under a lock](../fs/docs/locking.md#run-work-of-several-steps-under-a-lock) and
[Answer your app's own error](../fs/docs/locking.md#answer-your-apps-own-error) say more.

### Wait for another instance

Use this when only one copy of a job may run, and a second one should wait its turn instead of giving up.

```kotlin
dirs.awaitSingleInstance("mirror", wait = 30.seconds) { runMirror() }.onError { failure ->
    val pid = (failure as? FileError.LockBusy)?.holderPid ?: "unknown"
    println("mirror still runs as pid $pid")
}
```

It runs the block as the one instance of `name`, as
[`singleInstance`](../fs/docs/locking.md#keep-a-second-instance-of-an-app-out) keeps it. It retries while that
answers `LockBusy`. `awaitSingleInstance(key)` does the same for a path, as `singleInstance(key)` takes it.

The block gets the `InstanceLock` it holds, so work that runs long can stop once the lock file was deleted:

```kotlin
dirs.awaitSingleInstance("mirror") { instance ->
    while (instance.check() is Result.Success) mirrorOnce()
}.onError { println("mirror not run: $it") }
```

### Wait for a holder in a test

```kotlin
@Test
fun `sync waits for the other holder`() = runTest {
    withContext(Dispatchers.Default) { lockFile.awaitLock(wait = 5.seconds) { syncNow() } }.assertSuccess()
}
```

`awaitLock` waits with `delay`. Under `runTest`, `delay` runs on virtual time, so a holder on another thread or in
another process looks busy for the whole `wait`. `Dispatchers.Default`'s `delay` takes real time.

### Pick how a change is noticed

| `watch` | notices a change by | use it for |
|---|---|---|
| `Watch.System()` | the system's watch; where the system refuses one, a `WatchRefused`, then asks again | ordinary files |
| `Watch.Poll(every)` | a lookup of the file's `info()` every `every` | NFS, SMB and FUSE mounts |
| `TextWatch.Read(every)`, for `textChanges()` only | a read of the file every `every` | `/proc` and `/sys` files |

### Watch a file

```kotlin
import com.fromwau.kern.fs.coroutines.Watch
import com.fromwau.kern.fs.coroutines.changes
import com.fromwau.kern.result.onError
import com.fromwau.kern.result.onSuccess

config.changes(Watch.System()).collect { change ->
    change.onSuccess { reload() }.onError { println("$config: $it") }
}
```

Changes close together may come as one answer, so read the file when an answer comes rather than counting answers.

### Act on every write

A write can leave a file's `info()` as it was: two writes of the same size within one second on a file system that
keeps whole seconds, such as ext2. `changes()` gives no answer for the second. `FileWatcher` answers every write the
system tells of.

```kotlin
import com.fromwau.kern.fs.coroutines.FileWatcher

FileWatcher(inbox).collect { change -> change.onSuccess { process(inbox) } }
```

- The same info can come again, as for a file opened for writing and closed unchanged. Act on the file's state, not
  on the count of answers.
- One write can be told as several events, as on Windows and with kqueue, so it can be answered more than once with
  the same info. kern folds none of them; to act less often, debounce in your code, as `debounce(100.milliseconds)`
  does.
- `FileWatcher(path).metadata` is `changes()`, and `FileWatcher(path).text(maxBytes)` is `textChanges()`.

### Reload a file when its text changes

Most of the time you do not care that a file changed. You care that its text did. `textChanges()` gives you only that.

```kotlin
import com.fromwau.kern.fs.coroutines.Watch
import com.fromwau.kern.fs.coroutines.textChanges

config.textChanges(maxBytes = 1_048_576, trusted = true, watch = Watch.System()).collect { text ->
    text.onSuccess { load(it) }.onError { println("$config: $it") }
}
```

- It reads the file with `readText(maxBytes, trusted)` each time `FileWatcher` answers.
- It answers only when the read differs from the last answer, so a `chmod` that leaves the text as it was loads
  nothing.
- It takes a `watch` as `changes()` does.

To keep a config loaded safely, see
[Reload a config when it changes](../fs/docs/reading.md#reload-a-config-when-it-changes).

Reload a config this way, with `trusted = true`. Do not read on `changes()` behind a check of your own on
`modifiedAt`. A `chmod` that fixes a refused config, or its folder, leaves `modifiedAt` as it was, so that check
misses it. `textChanges()` reads again after it and loads the text.

### Read a /proc or /sys file on a timer

```kotlin
import com.fromwau.kern.fs.coroutines.TextWatch
import com.fromwau.kern.fs.coroutines.textChanges

Path("/proc/meminfo").textChanges(maxBytes = 65_536, watch = TextWatch.Read(2.seconds)).collect { text ->
    text.onSuccess { show(parseMemInfo(it)) }.onError { println("/proc/meminfo: $it") }
}
```

- A file in `/proc` or `/sys` keeps its size, modification time and change time while its text moves, so no
  `Watch` could follow it. A `Watch` there answers `Unwatchable` once and ends. `TextWatch.Read` reads it anyway,
  every `every`.
- It answers only when the read differs from the last answer, so a counter that did not move gives none.
- So `every` is not the time between answers. To compute a rate, divide by the time you measured between two
  answers.
- Use a `Watch` for an ordinary file. It reads only when the file changed.

### Load once before the next line runs

```kotlin
runBlocking {
    val loaded = config.info()
    load(loaded)
    launch { config.changes(Watch.System()).dropWhile { it == loaded }.collect { load(it) } }
    serve()
}
```

The direct `info()` loads the config before `serve()` runs. The watcher's first answer is what `info()` answers when
it starts, so `dropWhile` skips it unless the file changed in between. Passing `Dispatchers.Unconfined` to `changes`
instead would run every wait for a change on the collector's thread, which on the JVM, Android, Apple and Windows
holds it up to a quarter second each.

### Watch a network share

```kotlin
import com.fromwau.kern.fs.coroutines.Watch
import com.fromwau.kern.fs.coroutines.changes

share.changes(Watch.Poll(5.seconds)).collect { change -> change.onSuccess { reload() } }
```

- On NFS or SMB, inotify misses a change made on another machine.
- On a FUSE mount, it misses one the file system makes behind the mount.

`Watch.Poll` answers by the same rule as the system's watch. It looks the path up every `every` without asking the
system.

## Pages

| page | what it covers |
|---|---|
| [Waiting for a lock](docs/waiting.md) | the pauses, a lock this process holds, what `awaitSingleInstance` answers |
| [Watching a file](docs/watching.md) | what counts as a change, how the system's watch and symlinks are followed, what no watch sees |
| [Every call](docs/every-call.md) | every public call, by signature |

## License

[Apache-2.0](../LICENSE).
