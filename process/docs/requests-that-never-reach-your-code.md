# Requests that never reach your code

Some signals never reach your handler. Check these when a stop does nothing.

Part of [`process`](../README.md).

**A request ignored at startup stays ignored.**

- `nohup app` starts it with `SIGHUP` ignored, so the program keeps running when the terminal closes.
- A shell script's `app &` starts it with `SIGINT` ignored.
- Those stay ignored. The other requests are still handled.

A test harness that starts your program with `&` from a non-interactive shell therefore cannot reach it with Ctrl-C's
`SIGINT`. Send `SIGTERM` instead. Running the program under `script` or another pty from such a backgrounded job does
not reset it.

**Signals that are not requests:**

- `SIGKILL` and `SIGSTOP` cannot be caught on any platform, so `kill -9` ends the process without running anything.
- `SIGQUIT` (Ctrl-\\) is not a shutdown request. Natively it ends the process, with a core dump where the core size
  limit allows one; the JVM prints a thread dump and keeps running.
- Natively, a write to a closed pipe ends the process by `SIGPIPE` (a shell shows 141) and runs no handler. To act on
  it instead, see [Writes to a closed pipe](../README.md#writes-to-a-closed-pipe).
