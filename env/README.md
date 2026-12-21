# env

Read environment variables from Kotlin Multiplatform: one by name, or all of them, as the system holds them or as
text, the shape of Rust's `std::env::var_os`, `vars_os`, `var` and `vars`. Code that reads them takes a `Variables`, so
the program hands it the real environment and a test, or a program that got its variables from elsewhere, hands it a
`MapVariables`. It also names the process's [working directory](#the-working-directory).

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

`MapVariables` holds exactly the variables you give it, for a test or for variables that came from elsewhere, such as a
client's environment received over a socket:

```kotlin
import com.fromwau.kern.env.MapVariables

fun main() {
    val received = MapVariables(mapOf("LANG" to "de_AT.UTF-8"))
    println(locale(received))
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
- `Variables`, `SystemVariables`, `MapVariables`, `VariableError`, `VariablesError`, `workingDirectory` and
  `splitPaths` are in the package `com.fromwau.kern.env`. `OsString` and `Path` come from
  [`kern:path`](../path/README.md), an `api` dependency.
- Needs what [every kern module needs](../README.md#requirements).

## Breaking changes

- `variables[name]` was `String?`, decoded with `�` (U+FFFD) for what is not text. It is now a
  `Result<String, VariableError>`, as Rust's `env::var` answers: `VariableError.NotPresent` when the variable is not
  set, `VariableError.NotText(value)` when its value is not valid Unicode. `getOs(name)` is the old shape without the
  loss: the value as an `OsString`, or null.
- `all()` was `Map<String, String>`, decoded with `�`. It is now a `Result<Map<String, String>, VariablesError>`:
  `VariablesError.NotText(name, value)` for the first variable whose name or value is not valid Unicode, where Rust's
  `env::vars()` panics. `allOs()` lists every variable as `OsString`s, without the loss.
- `FakeVariables` of the removed `kern:env-test` is now `MapVariables` here, in the package `com.fromwau.kern.env`;
  `MapVariables(map)` and `MapVariables.ofOs(map)` are as they were.
- A `Variables` of your own implements `getOs` and `allOs`; `get` follows from `getOs`, and `all()` from `allOs`.
- The argument API is removed: `argumentsOs()`, `arguments()` and `ArgumentsError`. kern does no command line; reading
  the program's arguments moved to klap.

## How it behaves

- `variables.getOs(name)` is the value as the system holds it, or null when the variable is not set; a variable set to
  nothing is an empty `OsString`. `variables[name]` is the value as text, or `VariableError.NotPresent` or
  `VariableError.NotText`. In `SystemVariables` a name that is empty or holds `=` or NUL is never set.
- `MapVariables(map)` holds exactly the text it is given, an empty name and names holding `=` or NUL too, which
  `SystemVariables` never sets; a name matches exactly, whatever the host. `MapVariables()` has nothing set.
  `MapVariables.ofOs(map)` takes names and values as `OsString`s, for a value that is not valid text: `getOs` answers
  it as given, `variables[name]` as `VariableError.NotText` and `all()` as `VariablesError.NotText`.
- `allOs()` is every variable that is set, names and values as the system holds them. A name that is not valid text is
  listed too; on POSIX no `String` can ask for one whose bytes are not UTF-8. Unlike Rust's `vars_os`, it leaves out an
  entry whose name starts with `=`, such as Windows' hidden per-drive `=C:`, since no `getOs` could ask for it.
- `all()` is every variable as text, in the order `allOs()` lists them, or `VariablesError.NotText(name, value)` for the
  first whose name or value is not valid Unicode.
- `SystemVariables` reads the environment anew on every call, except on the JVM, so a variable set since the start is
  seen where the platform lets a process set one. The JVM reads the copy the JDK takes once, by its first read of the
  environment; Android reads the live one.
- Names and values keep what the system holds, so one that is not valid text survives the trip from the environment to
  a `Path` or a child process: the bytes on Linux, Android, Android native, Apple and WASI; the UTF-16 units on
  Windows, a lone surrogate included (in an `OsString` as WTF-8). A JVM on Linux reads them from `/proc/self/environ`,
  the bytes the process was started with, whatever its locale; a variable a host process set or changed before
  starting the JVM keeps the JDK's reading.
- Where the platform hands over only decoded text, a part that is not text arrives as `�` (U+FFFD) already, so
  `getOs` holds that `�` and `variables[name]` and `all()` read it as text. Those are a JVM on a system other than
  Linux, which decodes as `System.getenv` does, with its locale; Node, which decodes `process.env` as UTF-8
  (`/proc/self/environ` would not follow a change to `process.env`); and the names Apple lists from Foundation, whose
  values are still read as bytes.
- Android reads the live environment as bytes, as Linux native does, through a small JNI library env's AAR holds for
  arm64-v8a, armeabi-v7a, x86 and x86_64: it copies each entry of `environ`, or the value `getenv` finds, into a byte
  array, and never makes a Java String of it. A name or value that is not UTF-8, which only native code can set, comes
  back exactly, and a variable set since, through `Os.setenv` or native code, is seen. `android.system.Os` would not
  do: libcore hands each entry to JNI's `NewStringUTF`, which needs Modified UTF-8 and under CheckJNI (on in a
  debuggable app and on the emulator) aborts the process on anything else.
- An app that leaves the library out for its device's ABI reads through `android.system.Os` instead. There an entry
  that is not Modified UTF-8 aborts the process under CheckJNI when `allOs()`, `all()` or a read of that name reaches
  it, and reads as whatever ART's conversion makes of it otherwise; a read of another name never lists the
  environment, so it never reaches that entry. A local unit test, where `android.system.Os` is a stub, reads
  `System.getenv`. env's device tests (`./gradlew :env:atdApi30AndroidDeviceTest -PkmpDeviceTests=true`) run on an
  emulator under CheckJNI.
- Building env's Android artifact needs NDK r30 (`30.0.16248370`, the catalog's `android-ndk`) under the Android SDK.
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
  there too. Where there is no `/proc`, as on macOS and the BSDs, a JVM from JDK 22 asks `getcwd` as Apple native
  does. The JDK prints a warning on its first use unless your app runs with `--enable-native-access=ALL-UNNAMED`,
  or puts `Enable-Native-Access: ALL-UNNAMED` in an executable jar's manifest.
- A JDK before 22, one that denies native access, and every JVM on Windows answer `user.dir`, set at start and
  decoded as the JDK decodes it. Once `.` is no longer that folder, deleted or moved since the start, they answer
  `WorkingDirectoryError.Deleted`. A folder above it that may not be searched is `WorkingDirectoryError.Refused` with
  `SystemCause.Denied`, as `getcwd` answers.
- Node asks `process.cwd()`, which keeps the name it last read and reads again after `process.chdir`, so it still
  names a folder deleted after that read. Only when that name holds `�` (U+FFFD) does it read the bytes again, through
  `fs.realpathSync.native`.
- WASI answers `/`, the folder C and Rust on wasip1 read a relative path from. A browser page has no process and
  answers `WorkingDirectoryError.Unsupported`.
- Any other refusal is `WorkingDirectoryError.Refused`, with the system's cause and error number; a JVM answering
  `user.dir` is told no number for a cause other than Denied, and gives 0.
- A name that is not valid UTF-8, or UTF-16 on Windows, comes back as the bytes or units the system holds, so the
  path names the same folder. On the JVM where it answers `user.dir`, such a name loses each byte the JDK cannot
  decode.

## License

[Apache-2.0](../LICENSE).
