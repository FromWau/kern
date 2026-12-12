# Watching a file

What `changes()`, `FileWatcher` and `textChanges()` answer, how each `watch` notices a change, and what no
watch can see.

Part of [`fs-coroutines`](../README.md).

## `changes()`

- An answer differs when it is another `FileInfo`, an error where there was info or the reverse, or another error.
- A deleted file is one `NotFound`. A file made there again is info once more.
- The `info()` answer includes `changedAt`, so a `chmod`, or a write that put the old modification time back, is a
  change.
- A change to a watched folder's mode or owner gives no answer here, and `FileWatcher` answers the same info again.
  Another file written in the folder gives none in either.
- Under `Watch.Poll` a write that leaves the size and times as they were is not seen, since only a lookup tells.
- To reload a file when its content changes, use `textChanges()`. It reads the file on each answer and answers only
  when the text differs, as
  [Reload a file when its text changes](../README.md#reload-a-file-when-its-text-changes) shows.
- A `Watch` or `TextWatch` made with a duration that is not positive makes the flow answer
  `FileError.NotPositive(path, duration)` once and end.
- A path on procfs or sysfs is `Unwatchable`, a missing one too, judged by the nearest of it and its folders that
  exists: by `statfs` natively and the file store's type on the JVM and Android.

How it watches:

- It waits for the system to say the file or its folder changed. Then it looks the path up.
- With inotify the file itself is watched too, so a write through a hard link in another folder is seen.
  With inotify, a watched path that is a folder answers when an entry in it is made, removed or renamed.
- A missing folder, one behind links that go round, or one deleted or moved away while watched, is waited for through
  a watch on the nearest folder above it that is there.
- A folder on the way replaced by another at its path, as `mv top top.old; mv new top` does, is found as it happens
  with inotify and within a quarter second elsewhere, and the watch moves to the new one.
- The system's watch is inotify on Linux, kqueue on Apple, `ReadDirectoryChangesW` on Windows, and a `WatchService` on
  Android and other JVMs.
- On the JVM on Linux it is inotify too, reached through FFM. The JDK then prints its warning about a restricted
  method once, unless your app grants native access with `--enable-native-access=ALL-UNNAMED`, or
  `Enable-Native-Access: ALL-UNNAMED` in an executable jar's manifest. A JDK that refuses the call gets the
  `WatchService`.
- A `WatchService` never tells of a folder's own change, so there the path and each watched folder are looked up at
  least every quarter second.
- When the system dropped events because too many came at once, it looks at once and sets the watch again, since a
  folder may have moved away unseen.
- Stopping the collection releases what it watched with.

Under `Watch.System` it answers `WatchRefused` and goes on, as Rust's `notify` answers `MaxFilesWatch` and keeps its
other watches running, when:

- the system refused to watch a folder or the file, or to open an inotify instance, as at the inotify watch limit
- the system ended a watch it had begun, with no reason given: `cause` is `Other` and `errno` null
- a root the path is under is missing, such as a drive not plugged in: `cause` is `NotFound`
- it runs on the JVM on macOS, whose `WatchService` itself polls at a pace you cannot set: `cause` is `Unsupported`.

`cause` is the `SystemCause` of the call that refused and `errno` its number: the C library's errno on Linux and
Apple, the Win32 error on Windows, null on a `WatchService`. Linux's limit on inotify watches is `NoResources`, although
`inotify_add_watch` sets `ENOSPC` (28) for it.

After a refusal it asks the system again one second later, then twice as long after each refusal, up to thirty seconds;
`Watch.System(retryAfter, retryAtMost)` sets both. Nothing looks at the file between two tries.

- The same refusal again is no answer; another one is.
- Once a watch is granted, the file's `info()` is answered again, even when it is what it was, and watching goes on.
- A granted watch that wakes for anything but a refusal starts the wait over at one second.
- Where the system will never watch, as `Unsupported`, it keeps asking every thirty seconds; use `Watch.Poll` there.

Symlinks:

- A symlink is watched in the folder of every link in its chain. It is also watched in the folder of the file the
  chain ends at. This goes up to the 40 links Linux follows, so an edit of a target in another folder is an answer.
- Each folder is watched once, however the chain spells it.
- On Linux, every watch in the process shares one inotify instance, so watching thousands of folders holds one of the
  user's instances (often 128 at most) rather than one each. Elsewhere each collector has a system watch of its own.
- The chain is found again after each answer, so any link in it pointed elsewhere moves the watch. A folder it no
  longer passes through is no longer watched.
- When the system refuses any of the folders, it answers `WatchRefused` and asks again, as above.
- A link to a folder on the way, such as `app/current -> releases/v1`, is followed too. The watched folders' real paths
  are checked after each change.
- With inotify, on Linux natively and on the JVM, each folder above is watched for the name on the way down: above
  the path as you spell it, above where each link leads, and above every link on the way, one inside another link's
  target included. So a link or folder on the way that moves is told as it happens. An idle watch then
  looks again only every five seconds, for what no event tells, as a mount. Elsewhere the real paths are also checked
  each quarter second. A folder above that inotify refuses, as one this user may not read or one past the watch limit,
  is refused as any watched folder is: `WatchRefused`, and it asks again.
- So pointing that link at `releases/v2` moves the watch there. You get an answer when the file's `info()` differs.

## Sharp edges of `changes()`

- Windows has no `changedAt`, so a file replaced by one of the same size and modification time gives no answer from
  `changes()` there. `FileWatcher` answers it.
- No watch sees a write by a process that keeps the file mapped into memory until it unmaps it, nor a change made on
  another machine, or below a FUSE or overlay mount.
- A `WatchService`, on Android, on a JVM on Windows, and on a JVM on Linux that refuses native access, misses a write
  through a hard link, a write through a memory map, and a file opened for writing and closed unchanged.
- Windows refuses to rename a folder above a watched one while the watch is open, as it does for any program
  watching it.
- Inotify watches a file itself only when you may read it, so watching a file you cannot read answers
  `WatchRefused(Denied)`, and it asks again.
- The folders beyond the link's own are verified only on Linux, native and on the JVM.
- Following a link to a folder on the way is verified on Linux, native and on the JVM.

## `textChanges()`

- A read differs when it is other text, an error where there was text or the reverse, or another error.
- Errors compare as `FileError` compares, so two that differ only in their exception are one.
- A `Refused` holds the `FileInfo` it found, so a file that changes while it is refused is refused again.
- A deleted file is one `NotFound`. Its text comes again once it is back, also when it is the text it had.

## `textChanges()` under `TextWatch.Read`

- It reads when collection starts, then `every` after each read ends and you have handled its answer, if it gave
  one, so a slow read or a slow collector stretches the gap.
- The reads run on `dispatcher`, as under any watch, so on the collector's thread only when you pass
  `Dispatchers.Unconfined` or a dispatcher of that thread.
- The wait between reads is a `delay`, so under `runTest` it passes on virtual time once you pass
  `dispatcher = Dispatchers.Unconfined` or a test dispatcher. Otherwise the reads and lookups run on real IO threads.
- A procfs or sysfs file reports size 0 and is read to its end, so `maxBytes` bounds what it gives.
