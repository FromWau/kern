# env

Read environment variables from Kotlin Multiplatform: one by name, or all of them, as the system holds them or as
text, the shape of Rust's `std::env::var_os`, `vars_os` and `var`. Code that reads them takes a `Variables`, so the
program hands it the real environment and a test hands it a fake from [`env-test`](../env-test/README.md). It also
names the process's [working directory](#the-working-directory) and reads the program's [arguments](#the-arguments)
outside `main`.

**Targets:** JVM, Android, linuxX64, js, wasmJs and wasmWasi.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:env:$kernVersion")
}
```

```kotlin
import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.env.Variables
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.getOrNull

fun locale(variables: Variables): String? = variables["LC_ALL"].getOrNull() ?: variables["LANG"].getOrNull()

fun main() {
    println("locale: ${locale(SystemVariables) ?: "not set"}")
    // A folder from the environment becomes a Path with no text step, so a name that is not UTF-8 still names it.
    val home: Path? = SystemVariables.getOs("HOME")?.let(::Path)
    println("home: $home")
    val everything: Map<OsString, OsString> = SystemVariables.allOs()
    println("${everything.size} variables are set")
}
```

The rest of this page covers the build setup and how the variables are read on each platform.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:env:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- `Variables`, `SystemVariables`, `VariableError`, `workingDirectory`, `argumentsOs`, `arguments` and `splitPaths` are in
  the package `com.fromwau.kern.env`. `OsString` and `Path` come from [`kern:path`](../path/README.md), an `api`
  dependency.
- Needs what [every kern module needs](../README.md#requirements).

## Breaking changes

- `variables[name]` was `String?`, decoded with `�` (U+FFFD) for what is not text. It is now a
  `Result<String, VariableError>`, as Rust's `env::var` answers: `VariableError.NotPresent` when the variable is not
  set, `VariableError.NotText(value)` when its value is not valid Unicode. `getOs(name)` is the old shape without the
  loss: the value as an `OsString`, or null.
- `all()` is gone; `allOs()` lists every variable as `OsString`s. Rust's `env::vars()` panics on a variable that is not
  text, and kern never throws: read `allOs()` and turn each name or value into text with `toStringOrNull()` where you
  need it.
- A `Variables` of your own implements `getOs` and `allOs`; `get` follows from `getOs`.
- `arguments()` no longer decodes a word with `�`: a word that is not text is `ArgumentsError.NotText(index, word)`.
  `argumentsOs()` gives every word as an `OsString`.

## How it behaves

- `variables.getOs(name)` is the value as the system holds it, or null when the variable is not set; a variable set to
  nothing is an empty `OsString`. `variables[name]` is the value as text, or `VariableError.NotPresent` or
  `VariableError.NotText`. In `SystemVariables` a name that is empty or holds `=` or NUL is never set.
- `allOs()` is every variable that is set, names and values as the system holds them. A name that is not valid text is
  listed too; on POSIX no `String` can ask for one whose bytes are not UTF-8. Unlike Rust's `vars_os`, it leaves out an
  entry whose name is empty, such as Windows' hidden per-drive `=C:`, since no `getOs` could ask for it.
- `variables[name]` and `arguments()` add no lossy decoding of their own. Where the platform hands over only decoded
  text (below), a part that is not text is already `�` and reads as text.
- `SystemVariables` reads the environment anew on every call, except on the JVM, so a variable set since the start is
  seen where the platform lets a process set one. The JVM reads the copy the JDK takes once, by its first read of the
  environment; Android reads the live one.
- Names and values keep what the system holds, so one that is not valid text survives the trip from the environment to
  a `Path` or a child process: the bytes on Linux, Android native, Apple and WASI; the UTF-16 units on Windows, a lone
  surrogate included (in an `OsString` as WTF-8). A JVM on Linux reads them from `/proc/self/environ`, the bytes the
  process was started with, whatever its locale; a variable a host process set or changed before starting the JVM
  keeps the JDK's reading.
- Where the platform hands over only decoded text, a part that is not text arrives as `�` (U+FFFD) already, so
  `getOs` holds that `�`: a JVM on a system other than Linux, which decodes as `System.getenv` does, with its locale;
  Android, which reads `android.system.Os` as Android's JNI decodes it, since no Android API gives the bytes of the
  live environment; Node, which decodes `process.env` as UTF-8 (`/proc/self/environ` would not follow a change to
  `process.env`); and the names Apple lists from Foundation, whose values are still read as bytes. kern's tests run the
  Android implementation only on the host JVM, where `android.system.Os` is a stub and it reads `System.getenv`
  instead: the `Os` path is not tested, since kern has no device to run on.
- On a Windows host a name matches in any case, in a native (mingwX64) build, on the JVM and on Node alike, as
  `GetEnvironmentVariableW`, Rust's `env::var`, the JDK's `System.getenv(name)` and Node's `process.env` match it:
  `variables["PATH"]` reads the variable Windows stores as `Path`. Case is compared as Windows compares it, each UTF-16
  unit by its one-to-one uppercase without a locale, so `ß` is not `SS`. Of two stored names that match, the first
  `allOs()` lists counts, and `allOs()` keeps each name as stored. On every other host a name matches exactly, as POSIX
  has it.
- On Linux, Android and Apple systems `SystemVariables` reads the environment without a lock, as `getenv` does: do not
  run it while another thread changes the environment with `setenv`, `putenv`, `unsetenv` or Android's `Os.setenv`.
- `splitPaths(value)` cuts a list of paths such as `PATH` as Rust's `env::split_paths` does: at each `:`, or on Windows
  at each `;` outside double quotes, which are dropped. An empty entry stays, as an empty `Path`.

## The working directory

`workingDirectory()` names the folder a relative path is read from, as Rust's `std::env::current_dir` does. It returns
a `Result` of kern's own [`Path`](../path/README.md), holding the bytes the system gave, or on Windows its UTF-16
units:

```kotlin
import com.fromwau.kern.env.workingDirectory
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.getOrElse

val folder: Path = workingDirectory().getOrElse { Path(".") }
```

- Linux, Android native and Apple ask `getcwd` on every call. A folder deleted since the process moved into it is
  `WorkingDirectoryError.Deleted`. Windows asks `GetCurrentDirectoryW`, and keeps a process's working directory from
  being deleted.
- The JVM and Android read `/proc/self/cwd` on every call, so a deleted folder is `WorkingDirectoryError.Deleted`
  there too. Where there is no `/proc`, as on macOS, Windows and the BSDs, the JVM answers `user.dir`, set at start
  and decoded as the JDK decodes it.
- Node asks `process.cwd()`, which keeps the name it last read and reads again after `process.chdir`, so it still
  names a folder deleted after that read. Only when that name holds `�` (U+FFFD) does it read the bytes again, through
  `fs.realpathSync.native`.
- WASI answers `/`, the folder C and Rust on wasip1 read a relative path from. A browser page has no process and
  answers `WorkingDirectoryError.Unsupported`.
- Any other refusal is `WorkingDirectoryError.Refused`, with the system's cause and error number.
- A name that is not valid UTF-8, or UTF-16 on Windows, comes back as the bytes or units the system holds, so the
  path names the same folder. On the JVM where it answers `user.dir`, such a name loses each byte the JDK cannot
  decode.

## The arguments

`argumentsOs()` reads the program's arguments without its own name, the words Kotlin hands `main(args)`, as the system
holds them, as Rust's `std::env::args_os().skip(1)` does, from anywhere. `arguments()` reads them as text, as Rust's
`std::env::args().skip(1)` does: a word that is not valid Unicode is `ArgumentsError.NotText`, naming its index and the
word. Its use is the targets where Kotlin leaves `main(args)` empty: wasmJs
and WASI always, and JS unless the build passes them with `nodejs { passCliArgumentsToMainFunction() }`.

```kotlin
import com.fromwau.kern.env.arguments
import com.fromwau.kern.result.getOrElse

fun main(args: Array<String>) {
    val words = args.toList().ifEmpty { arguments().getOrElse { emptyList() } }
}
```

- Linux and Android native read `/proc/self/cmdline`. Apple asks Foundation's `NSProcessInfo.arguments`, which
  decodes them itself. Windows splits the Unicode `GetCommandLineW` with `CommandLineToArgvW`.
- Node answers `process.argv` without Node's path and the script's, on JS and wasmJs. WASI answers `args_get`
  without its first word, the program's name. Kotlin's own Node.js loader for WASI passes Node's whole `process.argv`
  as the WASI arguments, so under it the script's path comes first.
- The JVM and Android hand the arguments to `main` alone, and a browser page has none: both answer
  `ArgumentsError.Unsupported`. Any other refusal is `ArgumentsError.Refused`, with the system's cause and error
  number.
- A word that is not valid text keeps the bytes on Linux, Android native and WASI, and the UTF-16 units on Windows, a
  lone surrogate included. Node and Apple hand over only decoded text, so there such a word arrives with one `�`
  (U+FFFD) for each bad sequence already: Node decodes `process.argv` as UTF-8, and Foundation decodes
  `NSProcessInfo.arguments` itself, as the C `argv` behind it (`_NSGetArgv`) is in the macOS bindings only.

## License

[Apache-2.0](../LICENSE).
