**Verdict: A, not S.** All of `sift` works on JVM and native after workarounds. One native hang contradicts the docs, and the default queues lose most of a burst.

## 1. What I built
Workspace: `/tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/cli`. 4 logger-test tests pass on each target.

```kotlin
class Scanner(logger: Logger = Log) {              // the library part
    private val walk = logger.tag("sift.walk")
    private val read = logger.tag("sift.read")
}
fun personFormat(ansi: Boolean) = LogFormat { e -> // colours itself, custom formats never are
    styleOf(e.level)("sift: ${e.message}${fields(e)}".escapeControls()).render(ansi) }
Log.configure { LoggerConfig(listOfNotNull(
    ConfiguredSink(StderrSink(format = personFormat(terminal.errAnsi), drop = DropPolicy.Wait(1.seconds)),
        SinkConfig(options.level, tags = options.only)),
    file?.let { ConfiguredSink(FileSink(Path(it), name = FILE, onFailure = SinkFailure.Drop(),
        drop = DropPolicy.Wait(10.seconds)), SinkConfig(LogLevel.VERBOSE)) })) }
log.w(error) { error.words() }                     // words for the person, typed error in the file
// end: close the file sink (5 s), then Log.close(300 ms), then exit
```
I kept my own flag parser and tried klap in a small second program.

## 2. Friction, most important first
1. **A stuck terminal hangs a native process forever.**
   - shutdown.md says "A sink that hangs keeps no program alive. The process ends when `main` returns or at `exitProcess`".
   - With stderr a full pipe nobody reads, `Log.close(300.milliseconds)` returned after 555 ms with `TimedOut(pending=4454)`. The process then never ended: killed after 12 s with `return`, `exitProcess` and `exit`. Sift itself was killed after 60 s.
   - After SIGTERM it hung 15 s, until a second SIGTERM. The JVM exits fine, and so does native with a hanging `LogSink` of my own.
   - Main waits on a futex while a worker sits in `write(2)`. I infer C `exit` waiting for the stdio lock.
   - It also hangs with `kern:terminal` alone, so the cause is probably there. My workaround is `platform.posix._exit`.
2. **Defaults lose most of a burst.** 100,000 INFO lines from 8 threads with a default `FileSink`:
   - Native: `Lost(count=58512)`. JVM: `Lost(count=87347)`.
   - Default `StderrSink`: 86,512 and 89,629 lost.
   - It is reported loudly, but the README never tells a CLI to choose `DropPolicy.Wait`. With it, the file held all 100,000.
3. **An unwritable log file cannot give one clear line.** The library always prints its own:
   `kern.logger: sink "log file" failed: Dropped(error=WriteFailed(path=/proc/nope, cause=NotFound, exception=No such file or directory, at=null))`
   It cannot be reworded or turned off, and `FileSink` has no "open now" call. I probe the file with kotlinx-io first. A failure midway (`ulimit -f`) still prints that line.
4. **Custom formats are never coloured.** Short coloured lines need `kern:terminal`, `errAnsi` and `render(ansi)`. On the JVM stderr is coloured only with `FORCE_COLOR` (documented).
5. **Log lines overtake or trail other stderr output.** With klap on native, its `error:` came before all queued log lines in 8 of 8 runs (JVM: correct order, 8 of 8). Exit codes and the file were right. By reading the docs, `Log.flush()` before returning to klap should fix it; I did not test that.
6. **I guessed `log.child("walk")`:** `Unresolved reference 'child' on receiver of type 'TaggedLogger'`. The README advises taking a `TaggedLogger`, but a part with two tags needs a `Logger`.
7. **Missing dependency:** the test snippets import `runTest`, but no logger page names `kotlinx-coroutines-test`: `Unresolved reference 'runTest'`.
8. **Missing import:** `Unresolved reference 'Rolling'`. It is `com.fromwau.kern.logger.file.Rolling`, which no page shows.

## 3. What felt good
- Per-sink level and `tags` made `-q`, `-v`, `-vv` and `--log-only` one line each.
- Typed errors go straight into an entry.
- Two processes on one file: 100,000 of 100,000 lines, none torn, also while both rolled it.
- 16 threads logging during close: no gaps, and everything logged before the close was in the file.
- `head -1`, SIGINT and SIGTERM: complete files. Native ends by the signal in about 64 ms; the JVM gives 130 in about 115 ms.
- A file name with a line break and escape codes could not fake an entry.
- `TestSink` worked first time.

## 4. Traps
- **Unconfigured means stdout.** `Log.tag("x").i { }` in a library prints to standard output at INFO, which pollutes `tool | sort` in a host that never configured the logger.
- **`log.i { error("bad") }`** prints a stack trace straight to stderr, plus a `kern.logger` entry, plus the placeholder. `-q` does not stop the direct one.
- **`atexit` or shutdown hook after `Log.close()`:** the line is silently lost unless the hook closes again. Documented.
- **No close at all:** 36 (native) and 97 (JVM) of 2,000 lines came out. Documented.
- **U+202E** (right-to-left override) passes unescaped to terminal and file; C1, NEL and U+2028 are escaped.
- **`--log-only a..b=debug`** gives `Invalid(name=stderr, reason=a tag needs a name in each part between dots, was "a..b")`: a string reason, not a typed case.

## 5. Measurements
Interleaved runs, medians of wall time, output to `/dev/null`. The machine was busy (load 7 to 17), so trust differences, not digits. Native is the release build.

| start and end (25 runs) | native | JVM |
|---|---|---|
| println | 2.9 ms | 82 ms |
| logger, stderr | 6.2 ms | 295 ms |
| plus `FileSink` | 7.3 ms | 483 ms |

| 100,000 files (7 runs) | native | JVM |
|---|---|---|
| no logger | 741 ms | 716 ms |
| default | 646 ms (noise) | 939 ms |
| `-vv` | 1254 ms | 1066 ms |
| `--log-file` | 1590 ms | 1377 ms |
| `-vv --log-file` | 1831 ms | 1481 ms |

A call no sink takes costs 27 ns on native (88 ns with a field) and 1 to 2.6 ns on the JVM. No message was built.

## 6. Doc fixes
- shutdown.md: the "keeps no program alive" sentence is wrong for console sinks on native.
- README, Console sinks: "A batch tool that logs faster than the terminal or disk takes should pass `drop = DropPolicy.Wait(...)`; the default drops entries past 10,000 waiting."
- README: "A library should take a `Logger`. Until the app configures it, `Log` writes INFO to standard output."
- README: "Call `Log.flush()` before other code writes to standard error."
- shutdown.md: mention `handleWriteSignals()`. Only platforms.md says a closed pipe kills a native process.
- shutdown.md: a CLI recipe that closes the file sink first, then the console briefly.
- logger-test: name `kotlinx-coroutines-test`. logger-file: show the `Rolling` import.

## 7. Scores
**Tier A.** Discoverability 7, docs 8 (thorough, but CLI advice is spread over four pages), naming 9, safety 7, overall 8.

## 8. Why not S
1. **Must for S:** a native process ends after `close()` even with a blocked console. Before: `Log.close(); exit(0)` hangs. After: it exits, for example by writing without the stdio lock.
2. **Must for S:** no silent trap for batch tools. Before: `FileSink(path)` loses 58 to 87% of a burst. After: files wait by default, or the README's file recipe says `drop = DropPolicy.Wait(10.seconds)`.
3. **Must for S:** the app words the logger's own failures. After: `LoggerConfig(sinks, onReport = { report -> ... })`, or `FileSink.open(path): Result<FileSink, FileError>`.
4. **Nice-to-have:** coloured short lines. After: `StderrSink(format = LogFormat.SHORT)`, or a format that returns `Styled`.
5. **Nice-to-have:** a CLI page with this whole setup.
6. **Nice-to-have:** `log.child("walk")`.
7. **Nice-to-have:** escape bidi controls.

My processes have ended and the test data is deleted.
