# env

Read environment variables from Kotlin Multiplatform: one by name, or all of them. Code that reads them takes a
`Variables`, so the program hands it the real environment and a test hands it a fake from
[`env-test`](../env-test/README.md). It also names the process's [working directory](#the-working-directory) and
reads the program's [arguments](#the-arguments) outside `main`.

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

fun locale(variables: Variables): String? = variables["LC_ALL"] ?: variables["LANG"]

fun main() {
    println("locale: ${locale(SystemVariables) ?: "not set"}")
    val everything: Map<String, String> = SystemVariables.all()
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
- `Variables`, `SystemVariables`, `workingDirectory` and `arguments` are in the package `com.fromwau.kern.env`.
- Needs what [every kern module needs](../README.md#requirements).

## How it behaves

- `variables[name]` is the value, or null when the variable is not set. A variable set to nothing is `""`. In
  `SystemVariables` a name that is empty or holds `=` or NUL is never set.
- `all()` is every variable that is set, by name.
- Reading a variable never fails: it is set or it is not, so there is no `Result` to handle.
- `SystemVariables` reads the environment anew on every call, except on the JVM, so a variable set since the start is
  seen where the platform lets a process set one. The JVM reads the copy the JDK takes once, by its first read of the
  environment; Android reads the live one.
- Values are text, read as UTF-8. A value whose bytes are not UTF-8 reads with `�` (U+FFFD) in place of each bad
  sequence, except on Android, where it reads as Android's JNI decodes it. kern's tests run the Android implementation
  only on the host JVM, where `android.system.Os` is a stub and it reads `System.getenv` instead: the `Os` path is not
  tested, since kern has no device to run on. A JVM on Linux reads names and values from the bytes the process was
  started with, so its locale does not matter (a variable a host process set or changed before starting the JVM keeps
  the JDK's reading), and leaves out a name that is not UTF-8 as Linux native does; a JVM on another system decodes as
  `System.getenv` does, with its locale. A child that [`kern:exec`](../exec/README.md) starts with `Environment.Inherit`
  still gets the original bytes.
- On a Windows host a name matches in any case, in a native (mingwX64) build, on the JVM and on Node alike, as
  `GetEnvironmentVariableW`, Rust's `env::var`, the JDK's `System.getenv(name)` and Node's `process.env` match it:
  `variables["PATH"]` reads the variable Windows stores as `Path`. Case is compared as Windows compares it, each UTF-16
  unit by its one-to-one uppercase without a locale, so `ß` is not `SS`. Of two stored names that match, the first
  `all()` lists counts, and `all()` keeps each name as stored. On every other host a name matches exactly, as POSIX
  has it.
- On Linux, Android and Apple systems `SystemVariables` reads the environment without a lock, as `getenv` does: do not run it while
  another thread changes the environment with `setenv`, `putenv`, `unsetenv` or Android's `Os.setenv`.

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

`arguments()` reads the program's arguments without its own name, the words Kotlin hands `main(args)`, as Rust's
`std::env::args().skip(1)` does, from anywhere. Its use is the targets where Kotlin leaves `main(args)` empty: wasmJs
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
- A word that is not valid UTF-8, or UTF-16 on Windows, reads with one `�` (U+FFFD) for each bad sequence, a lone
  surrogate on Windows included, except on Apple, where Foundation decodes it.

## License

[Apache-2.0](../LICENSE).
