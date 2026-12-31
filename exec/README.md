# exec

Run a program from Kotlin, a native Linux binary as much as a JVM app: `git log`, `ls -lah` or a whole shell line.
`exec` starts it with the argument list you give, hands you what it writes to stdout and stderr as it writes it, tells
you how it ended, and stops it or lets go of it when you decide to. Nothing is stopped behind your back: not when you
drop the child, not when this process exits.

**Targets:** JVM (Java 22 and later, on x86_64 Linux), linuxX64. Not Android, whose runtime has no foreign
function API to start a child through.

## Quick start

To run a command to its end and read what it wrote, add [`kern:exec-coroutines`](../exec-coroutines/README.md). It
brings `kern:exec` with it:

```kotlin
dependencies {
    implementation("com.fromwau.kern:exec-coroutines:$kernVersion")
}
```

`run` suspends until the command exits, so a plain `main` calls it through `runBlocking`:

```kotlin
import com.fromwau.kern.exec.Command
import com.fromwau.kern.exec.SystemStarter
import com.fromwau.kern.exec.coroutines.run
import com.fromwau.kern.result.Result
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.seconds

fun main() = runBlocking {
    when (val ls = SystemStarter.run(Command(listOf("ls", "-la")), timeout = 10.seconds)) {
        is Result.Success -> print(ls.value.stdout)
        is Result.Error -> println("ls did not finish: ${ls.error}")
    }
}
```

- `ls.value` also holds `stderr` and `exitCode`. Any exit code is a success: `grep` finding nothing exits 1.
- On the JVM, run it with `--enable-native-access=ALL-UNNAMED`, as [Platforms](#platforms) says.
- To read the output while the command still runs, use `next()` from `kern:exec` alone:
  [Running a command](#running-a-command) shows it.

The rest of this page covers the build setup, running a command and reading its events, stopping and detaching a
child, the platforms, the errors, the sharp edges and testing.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:exec:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- Everything is in the package `com.fromwau.kern.exec`.
- kern's `result` and [`path`](../path/README.md) come along as `api`. `Result` and `Path`, kern's own
  `com.fromwau.kern.path.Path`, appear in its signatures.
- kern's `text`, `env` and `host` come along at runtime: they decode the child's output, encode its arguments and
  environment, split the environment it inherits, and tell whether this JVM can start children.
- Needs what [every kern module needs](../README.md#requirements), with JDK 22 or newer on the JVM.

## Running a command

`SystemStarter.start` returns once the program runs, with a `Child`, or with the reason it did not start. Then
`next()` hands you one event at a time until there are none left:

```kotlin
import com.fromwau.kern.exec.ChildEvent
import com.fromwau.kern.exec.Command
import com.fromwau.kern.exec.SystemStarter
import com.fromwau.kern.result.Result

fun gitLog(): Int? {
    val child = when (val started = SystemStarter.start(Command(listOf("git", "log", "--oneline")))) {
        is Result.Success -> started.value
        is Result.Error -> {
            println("git did not start: ${started.error}")
            return null
        }
    }
    var code: Int? = null
    while (true) {
        when (val event = child.next() ?: break) {
            is ChildEvent.Output -> print(event.text)
            is ChildEvent.Exited -> code = event.code
            ChildEvent.OutputClosed -> {}
            is ChildEvent.Failed -> println("lost track of git: ${event.error}")
        }
    }
    return code
}
```

- The argv goes to the program exactly as given. No shell reads it, so spaces, quotes, empty strings and `*` mean
  nothing special.
- `Command.argv` is a list of `OsString`s, the shape of Rust's `std::process::Command`, so a word that is not valid
  text, such as a file name whose bytes are not UTF-8, reaches the program as its bytes. `Command(listOf("git", "log"))`
  takes text and makes each word the `OsString` it spells; pass `OsString`s, such as a `Path`'s `toOsString()` or a
  value from `SystemVariables.getOs`, to keep what is not text.
- A shell line is yours to start: `listOf("/bin/sh", "-c", line)`.
- A program name without a `/` is looked up in the `PATH` the child gets, not in this process's, as `execvp` does: an
  empty entry (`::`, or a `:` first or last) is the child's working folder, and a relative entry is taken from it.
  Without a `PATH` nothing is searched, not even the working folder (glibc's `execvp` would search `/bin:/usr/bin`). A
  name with a `/` is used as given, a relative one from the child's working folder. The `PATH` is read as bytes and
  cut as `splitPaths` from [`kern:env`](../env/README.md) cuts it, so a folder whose name is not UTF-8 is searched too.
- The search goes past a folder that does not exist or that this user may not search, and past a name there that is
  not a file it may run. When nothing later is found, one it could not search or run makes the start `NotExecutable`
  rather than `ProgramNotFound`. Any other failure to look a name up, such as a link loop, ends the search as
  `StartFailed`, and so does a name longer than 255 bytes.
- `start` returns every expected failure as an error, an empty argv too; a throw is a bug and propagates unchanged.

The rest of a `Command` is the child's environment, working folder and input:

```kotlin
import com.fromwau.kern.exec.Command
import com.fromwau.kern.exec.Environment
import com.fromwau.kern.exec.Stdin
import com.fromwau.kern.path.Path

val counted = Command(
    argv = listOf("/bin/sh", "-c", "sort | uniq -c"),
    environment = Environment.InheritWith(set = mapOf("LC_ALL" to "C")),
    workingDirectory = Path("/tmp"),
    stdin = Stdin.Bytes("b\na\nb\n".encodeToByteArray()),
)
```

| `Environment` | the child sees |
|---|---|
| `Inherit` (the default) | this process's variables |
| `InheritWith(set, unset)` | this process's variables with `set` added or replaced, then `unset` removed |
| `Exactly(variables)` | only `variables`; without a `PATH` in them, a bare program name is not found |

Names are text; values are `OsString`s, so a value that is not valid text reaches the child as its bytes.
`InheritWith(set = mapOf("LC_ALL" to "C"))` and `Exactly(mapOf(...))` also take text values and make each the
`OsString` it spells.

- Inherited variables reach the child as the bytes this process holds, names and values alike, even where they are not
  UTF-8. For a name set twice, the first counts, as `getenv` reads it.
- An inherited entry with no `=` or an empty name reaches the child as it is, in its place. A name `InheritWith` sets or
  unsets never matches it.
- `workingDirectory` null (the default) is this process's own.
- `Stdin.Empty` (the default) gives the child the end of its input at once. `Stdin.Bytes` gives it exactly those bytes,
  then the end. A child that exits without reading them all is not an error.
- `Stdin.Bytes` does not copy the array. Leave it unchanged until the child has exited.

`stdout` and `stderr` say where the child's output goes. Only `Output.Pipe`, the default, reaches `next()`:

```kotlin
import com.fromwau.kern.exec.Command
import com.fromwau.kern.exec.Output
import com.fromwau.kern.path.Path

val app = Command(listOf("firefox"), stdout = Output.Discard, stderr = Output.Discard)
val build = Command(listOf("make"), stdout = Output.File(Path("build.log")), stderr = Output.ToStdout)
```

| `Output` | the stream goes |
|---|---|
| `Pipe` (the default) | to this process, read through `next()` |
| `Discard` | to `/dev/null` |
| `Inherit` | wherever this process's own stdout or stderr goes, such as its terminal; to `/dev/null` when this process has that stream closed |
| `File(path, append = false)` | into the file, created with mode 0666 less the umask; emptied first unless `append`; a relative path from the child's working folder |
| `ToStdout` | wherever stdout goes, as `2>&1`; stderr over a piped stdout comes as `Stdout` output |

`stderr` takes an `ErrorOutput`: any `Output`, or `Output.ToStdout`. `ToStdout` is not an `Output`, so `stdout` cannot
take it.

- With neither stream piped, `OutputClosed` comes at once and `Exited` when the child ends.
- A file that cannot be opened is `OutputFileFailed` and starts nothing. The file is opened just before the start, so
  a start failing after it leaves the file there, empty, as a shell does.

## Reading events

| event | means |
|---|---|
| `Output(text, stream)` | a piece of what the child wrote to `ChildStream.Stdout` or `ChildStream.Stderr` |
| `Exited(code)` | the child ended: its exit status, or 128 plus N when signal N killed it, as a shell reports it |
| `OutputClosed` | nothing writes the child's stdout or stderr any more |
| `Failed(error)` | reading the output, writing `Stdin.Bytes` or waiting for the exit failed; the last event |

- `Output` comes in the order it was written, across both streams.
- `Output` is a slice as the system handed it over, not a line. It is decoded as UTF-8: a character split between two
  slices is held until it is whole. Bytes that are not UTF-8 become `�` (U+FFFD), one for each maximal subpart as the
  Unicode standard recommends, so the same bytes give the same text on every platform however they are split. The
  three bytes of half a surrogate pair (`ED A0 80`) are that half.
- Everything the child wrote before it ended comes before `Exited`, and before a `Failed` from waiting for it.
- `Exited` and `OutputClosed` come once each, in the order they happened. A background job the child left running
  keeps the output open past the exit, and what it writes comes between the two.
- `next()` blocks until there is an event. It returns null once `Exited` and `OutputClosed` both came, after
  `Failed`, and after `detach`.
- The output is read from the moment the child starts, whether you call `next()` or not, so the child never stalls on
  a full pipe. What you have not taken yet is kept, in order, with no limit. A child that writes much and that you
  never read takes that much memory, so `detach` from it instead.
- After `Failed` the child is not stopped. Its output is read and dropped, and the child is reaped once it ended and
  `next()` returned null, or you `detach`.

## Stop and detach

`stop` sends a signal, `Signal.Terminate` (SIGTERM) by default, and returns without waiting. The child's `Exited`
follows through `next()`: 143 for SIGTERM, 137 for SIGKILL.

```kotlin
import com.fromwau.kern.exec.Child
import com.fromwau.kern.exec.Signal
import com.fromwau.kern.result.onError

fun interrupt(child: Child) {
    child.stop(Signal.Interrupt)
        .onError { println("could not stop ${child.pid}: $it") }
}
```

- The signals are `Terminate`, `Kill`, `Interrupt`, `Hangup`, `Quit`, and `Number(n)` for any other by its Linux
  number.
- The signal goes to the child's whole process group, so `sh -c "a | b"` stops whole, and so does a background job
  the child left running after it exited.
- `Command(newSession = true)` starts the child as the leader of a session of its own, with no controlling terminal,
  as `setsid` does, so the hangup sent when your terminal closes never reaches it. `stop` still reaches its whole
  group, which a `setsid` wrapper in the argv would hide: there the group is the wrapper's alone.
- A child that already ended is not an error. Once `next()` has returned null after the last event, or after
  `detach` once the child ended, `stop` sends nothing and succeeds.
- `stop` works after `Failed` and after `detach` as before them.

`detach` stops reading the child without stopping it:

```kotlin
import com.fromwau.kern.exec.Command
import com.fromwau.kern.exec.SystemStarter
import com.fromwau.kern.result.onError
import com.fromwau.kern.result.onSuccess

fun openInBrowser(url: String) {
    SystemStarter.start(Command(listOf("xdg-open", url)))
        .onSuccess { it.detach() }
        .onError { println("cannot open $url: $it") }
}
```

- From then on `next()` returns null. `stop` still reaches the child, so with
  [`exec-coroutines`](../exec-coroutines/README.md) a wait that timed out can end in a kill:
  `withTimeoutOrNull(5.seconds) { child.awaitExit() } ?: child.stop(Signal.Kill)`.
- The child's output is still read and dropped until it closes, so the child never blocks on a full pipe.
- The child is reaped once it ended and its output closed, so it leaves no zombie behind.

## Platforms

The JVM starts children through kern's spawn helper, a small program it copies once per JVM into a sealed memfd and
starts from memory with `posix_spawn` through the JDK's foreign function API, which is why `exec` needs Java 22 or
later. The helper then becomes your program, keeping its pid, and starts it exactly as Linux native does.

- **Grant native access.** Run your app with `--enable-native-access=ALL-UNNAMED`, or put `Enable-Native-Access:
  ALL-UNNAMED` in an executable jar's manifest. Without it the JDK prints a warning the first time a child starts,
  and a JDK that denies native access (`--illegal-native-access=deny`) starts nothing: every `start` is
  `Unsupported.Platform(NativeAccessDenied)`.
- **In a GraalVM Native Image**, GraalVM 25 or newer, it works without a list of your own: the jar carries the
  metadata for the C functions `exec` calls and for its spawn helper. Pass `--enable-native-access=ALL-UNNAMED` to
  `native-image`, or the image prints the same warning on first use.
- **Only on x86_64 Linux.** A JVM on another system or CPU starts nothing: every `start` is
  `Unsupported.Platform(NotLinux)` or `Unsupported.Platform(UnsupportedCpu)`. It works on glibc and on musl
  (Alpine): the helper is one static program that needs no C library of the system's, and the constants and struct
  layouts the JVM side uses are those of x86_64 Linux, which both share. Building `exec` from source needs `musl-gcc`
  (`pacman -S musl`, `apt install musl-tools`).
- **glibc 2.27 or newer.** The helper needs `memfd_create`, which glibc has from 2.27 on (`fs` needs 2.28). On an
  older glibc every `start` is `Unsupported.Platform(OldLibc)`.
- **A cache folder only where no memfd may run.** The helper leaves no file behind. Where the system refuses an
  executable memfd (`vm.memfd_noexec = 2`), it is written instead to `kern/exec` in your cache folder (`~/.cache`, or
  `$XDG_CACHE_HOME`), readable and runnable by you alone, then opened and run from the descriptor its bytes were
  checked from. That folder, `kern` and the cache folder itself must be yours alone: owned by you, and neither
  writable nor readable by group or others (`chmod 700`).
  Where one is not, it cannot be written, another file holds the helper's name, or the folder is on a `noexec` mount,
  every `start` is `Unsupported.HelperUnusable`, whose `why` says which and whose `path` names the folder or file.
  A cache folder that cannot be found at all (no `HOME`) is `Unsupported.CacheFolderUnknown`. Deleting the file
  while the JVM runs, as a cache cleaner does, changes nothing: the JVM keeps it open.

## Breaking changes

- `Command.argv` is a `List<OsString>`, and the values of `Environment.InheritWith.set` and `Environment.Exactly`
  are `OsString`s. Code that builds a command from text compiles unchanged: `Command(listOf(...))`,
  `InheritWith(mapOf(...))` and `Exactly(mapOf(...))` take text too. Code that reads `command.argv` gets
  `OsString`s.
- `ProgramNotFound`, `NotExecutable` and `InterpreterMissing` hold the program as an `OsString`; `InvalidCommand` and
  `StartFailed` hold the argv as `List<OsString>`.

## Errors

`start` returns `Result<Child, ExecError.StartError>`: only what a start can answer, so a `when` over it lists those
cases alone. `stop` returns `Result<Unit, ExecError>`, and a `Failed` event carries an `ExecError`. Every
`StartError` is an `ExecError` too.

| `StartError` | when |
|---|---|
| `EmptyCommand` | the argv is empty |
| `InvalidCommand(argv, problem)` | the command holds what no process can be given; `problem` is a `CommandProblem` naming it: `ArgumentHoldsNul(index)`, `BadEnvironmentName(name, why)` (empty, holds `=` or NUL, or an unpaired surrogate), `EnvironmentValueHoldsNul(name)`, `WorkingDirectoryHoldsNul` or `OutputFileHoldsNul(stream)` |
| `ProgramNotFound(program)` | there is no such program, or a bare name is not in the child's `PATH` |
| `NotExecutable(program)` | the program exists but may not be run; for a bare name, nothing in `PATH` could be run and a folder there could not be searched or held something of that name this user may not run |
| `InterpreterMissing(program)` | the program exists and may be run, but the interpreter its `#!` line names, or the dynamic loader it needs, is missing |
| `WorkingDirectoryMissing(path)` | the working folder does not exist or is not a folder |
| `OutputFileFailed(path, stream, cause, errno)` | the file `Output.File` names for `stream` could not be opened |
| `Unsupported` | on the JVM alone, and one of three: `Platform(why)`, this JVM cannot start children; `CacheFolderUnknown(cause)`, the cache folder kern's spawn helper falls back to is unknown; `HelperUnusable(why, path, cause, errno)`, the helper cannot be used, `why` a `HelperProblem` (see [Platforms](#platforms)) |
| `StartFailed(argv, cause, errno)` | the system refused, such as at a process or memory limit (`NoResources`), or for a file it cannot run, such as a script with no `#!` line (`NotExecutable`; no shell runs it instead); `NameTooLong` for a bare name longer than 255 bytes, `Loop` for a link loop in a `PATH` folder |

| `ExecError` | from | when |
|---|---|---|
| `StopFailed(pid, cause, errno)` | `stop` | the system refused the signal: `InvalidInput` for an unknown number, `Denied` |
| `ReadFailed(stream, cause, errno)` | `Failed` | reading stdout or stderr failed |
| `WaitFailed(pid, cause, errno)` | `Failed` | waiting for the child to end failed: `NoChild` when this process ignores SIGCHLD |
| `StdinFailed(cause, errno)` | `Failed` | writing `Stdin.Bytes` failed for a reason other than the child closing its input |
| `TimedOut(after, stdout, stderr)` | `run` in [`exec-coroutines`](../exec-coroutines/README.md) | the command still ran at the timeout; it was stopped, and both streams hold what they had got |
| `Detached` | `awaitExit` in [`exec-coroutines`](../exec-coroutines/README.md) | no exit is left to read: the child was detached, or its events were read to the end |

`program` is the name as given in the argv, an `OsString`, and `argv` the command's own; each prints whole, what is
not text escaped (`\xFF`), so two that differ always print apart. Where the system refused a call, `cause` is kern's
`SystemCause` for it and `errno` the raw error number beside it, null only where the system gave none; each case's
KDoc lists the causes it can carry. kern holds no English text for an error: decide the words where you show it, from
the type.

## Sharp edges

- **A piped child that outlives this process dies when it writes.** Once this process exits, nothing reads the
  child's output, and its next write gets SIGPIPE, which ends most programs. `detach` does not change that. A child
  meant to outlive you writes somewhere else: `stdout = Output.Discard` or `Output.File(...)`, and the same for
  stderr.
- **The child sees pipes, not a terminal.** `ls` prints one name per line, programs drop their colours and their
  progress bars, and many C programs then write their output in blocks of a few KiB instead of line by line.
  `stdbuf -oL` in front of such a program makes it write per line again. Nothing here gives a child a terminal or lets
  you write to its input after it started.
- **Linux before 5.3 reports `Exited` late.** There the exit is waited for only once the output has closed, so a
  background job that keeps it open holds `Exited` back until it closes.
- **A signal sent to this process's group while a child starts.** Natively, one this process handles or ignores is
  dropped in the child. On the JVM the helper starts with a handled one at its default until it has its own process
  group, so such a signal in that moment, a Ctrl-C for one, can end the start before its program runs.
- **A program that ignores SIGCHLD gets `WaitFailed` instead of exit codes.** The system then reaps each child
  itself, so there is no exit code left to read. `stop` still signals the child's group and reaches a job the child
  left running in it; once that group is empty, its id may be another process's. The children still start with
  SIGCHLD, SIGPIPE and SIGXFSZ at their default.
- **A child starts with the signals the starting thread blocks still blocked**, as `exec` keeps them. A signal you
  block on a thread to take it with `sigwait` is blocked in the children you start from that thread, as under
  `execvp`. On the JVM, SIGQUIT is the one exception: every Java thread blocks it for the JVM's thread dumps, so a
  child starts with it unblocked.
- **A child leaves a zombie entry until you read it to the end or detach it.** The exited child's pid is held by an
  entry in the process table until `next()` has returned null after the last event, or you `detach`, so that `stop`
  reaches its whole group and never a process that got the same number. A child you start and then neither read to
  the end nor detach keeps that entry, and a thread, until this process exits.

## Testing

`Starter` is a `fun interface` with `SystemStarter` as the real one. Code that takes a `Starter` can be handed a
scripted one in a test:

```kotlin
import com.fromwau.kern.exec.Command
import com.fromwau.kern.exec.ExecError
import com.fromwau.kern.exec.Starter
import com.fromwau.kern.exec.SystemStarter
import com.fromwau.kern.result.Err

class Runner(private val starter: Starter = SystemStarter) {
    fun run(line: String) = starter.start(Command(listOf("/bin/sh", "-c", line)))
}

val withoutShell = Runner { command -> Err(ExecError.ProgramNotFound(command.argv.first())) }
```

[`exec-test`](../exec-test/README.md) has `FakeStarter`, a scripted `Starter` that records what was started.

## License

[Apache-2.0](../LICENSE).
