# Handoff files

Temporary, for the next agent. Start with the section "Handoff: `logger`" in [`todo.md`](../todo.md). Delete this folder
once it has served its purpose; nothing in the build uses it.

- `ledger.md`: the log of every step, decision and ruling so far, newest at the end. It names commits, CI runs and agents
  of the first machine.
- `reports/`: the four reports of the second blind QA round (`qa2-*`), the review that found the hang on a full heap,
  and the last report of the agent that fixed it. They are claims of agents: check one before you act on it.
- `probes/`: sources only, run on their own and not with kern's build. Paths in them (`/tmp/...`, the Maven folder
  `qa-logger2/repo`) are of the first machine: publish kern to a local Maven folder and change them.
  - `Leak.java`: HotSpot skipping `finally` on a full heap, a lock of our own against a monitor.
  - `node-stuck-pipe`: plain Node writing to a pipe nobody reads: `python3 run.py a.js`.
  - `probe-fields`, `probe-builder`: the two forms of `fields`, their price, and `"a" to b` in a builder.
  - `probe-hang`: a native program ending with a stuck console. `contend-old`, `contend-new`: the speed of the native
    queue lock.
  - `cli`, `app`, `service`, `migration`: what the QA testers built. `service/t` and `migration/*.sh` start and kill
    programs: read them before running.
- `bin/capped`: runs a command with a memory limit. `bin/foldrun.sh`: from the `fs` work on names that differ in case.
