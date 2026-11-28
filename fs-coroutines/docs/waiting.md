# Waiting for a lock

How `awaitLock` and `awaitSingleInstance` wait, and what they answer when they cannot take the lock.

Part of [`fs-coroutines`](../README.md).

## Waiting

- The pauses between attempts are those [`withLock`](../../fs/docs/locking.md#reference) makes. `waited` is their sum.
- `holderPid` names the holder as `tryLock` does.
- The lock is not reentrant. An `awaitLock` on a file this process holds waits as for any other holder. Then it is
  `LockBusy` naming this process.
- A folder, FIFO, device or socket at the lock path is `NotRegularFile`.
- On a [`Writer`](../../fs/docs/writer.md), `name` is a relative path below its root. The writer's rules keep it there.
  A name it refuses runs nothing.
- `withLock`'s block may suspend too. But `withLock` blocks the thread while it waits.

## `awaitSingleInstance`

- This process's pid is in the pid file while the block runs.
- The instance is released when the block returns, throws or is cancelled. `wait`, `waited` and cancelling work as
  for `awaitLock`.
- A holder that keeps it past `wait` is `LockBusy`. Its `holderPid` is the one `singleInstance` names. Where the lock
  names none, it is read from the pid file, once the wait is up and by suspending.
- Any other answer of `singleInstance` comes back at once. Examples are `InvalidName`, or `Refused` for a `state`
  folder that is not yours alone to write.
- A key that cannot be resolved is what `canonicalPath()` answers, at once.
- Take that lock file with `awaitSingleInstance` or `singleInstance` alone, as
  [Locking](../../fs/docs/locking.md#reference) explains.
