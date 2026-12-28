# While a request is handled

Your handler runs while the rest of the program keeps going. These are the rules for what can happen meanwhile.

Part of [`process`](../README.md).

**A second request ends the process at once**, as it would without kern: natively and on Node by its own signal, on
the JVM and on Windows with its own code. This holds whether your handler is still running or the
process is already exiting.

- So `SIGTERM` and then `SIGHUP` ends the process by `SIGHUP`, which a shell shows as 129, and exits 129 on the JVM.
- A user whose first Ctrl-C hangs can press it again.
- Nothing else runs then: no rest of your handler, no `finally` blocks, no shutdown hooks and no `atexit` handlers.
- So in your cleanup, delete partial files first.

**Bound a slow handler yourself.** kern has no timeout of its own. Docker and systemd do not send a second request
when the handler takes too long. After their own stop timeout they send `SIGKILL`, which ends the process without
warning. Give your drain a deadline shorter than theirs.

**Do not call `exitProcess` in the handler.** For a code of your own, return it from `exitOnShutdownRequest`.

- Natively, when `main` has returned or is exiting, that call blocks forever. The C library's exit already under way
  holds the lock it needs.
- On the JVM, an `exitProcess` in the handler while `main` is exiting at the same time leaves `main`'s code.

**Main may return or exit while the handler runs.** On the JVM and Linux the process then still waits for the
handler. It then ends as the handler decides, with your `exitCode` or by the request, whether `main` returned or a
thread called `exitProcess`. On the JVM this holds when `main` throws too, after its stack trace is printed. Natively a
throw escaping `main` ends the process as Kotlin/Native does, at once.

- Natively, `atexit` handlers you registered before calling `onShutdownRequest` do not run in that case, nor when the
  process ends by the request's signal. Those registered after it run before the wait. C stdio's buffered output is
  flushed either way.
- On the JVM such an exit starts your shutdown hooks at once, alongside the handler. JVM hooks always run concurrently.
  A hook still running when the handler finishes is cut off.

**A main thread reading standard input**, as `readlnOrNull()` does, keeps a native program from exiting after your
handler returns. It waits until that read returns, because the C library's exit waits for that stream. A second
request ends it at once.
