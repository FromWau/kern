# env

Read environment variables from Kotlin Multiplatform: one by name, or all of them. Code that reads them takes a
`Variables`, so the program hands it the real environment and a test hands it a fake from
[`env-test`](../env-test/README.md).

```kotlin
import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.env.Variables

fun locale(variables: Variables): String? = variables["LC_ALL"] ?: variables["LANG"]

val shown = locale(SystemVariables)
val everything: Map<String, String> = SystemVariables.all()
```

**Targets:** every target kern builds: JVM, Android, linuxX64, linuxArm64, mingwX64, the four androidNative
targets, macOS, iOS, tvOS, watchOS, js, wasmJs and wasmWasi.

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
- `Variables` and `SystemVariables` are in the package `com.fromwau.kern.env`.
- Needs what [every kern module needs](../README.md#requirements). It depends on nothing else.

## How it behaves

- `variables[name]` is the value, or null when the variable is not set. A variable set to nothing is `""`. In
  `SystemVariables` a name that is empty or holds `=` or NUL is never set.
- `all()` is every variable that is set, by name.
- Nothing here fails: a variable is set or it is not, so there is no `Result` to handle.
- `SystemVariables` reads the environment anew on every call, except on the JVM, so a variable set since the start is
  seen where the platform lets a process set one. The JVM reads the copy the JDK takes once, by its first read of the
  environment; Android reads the live one. On macOS, iOS, tvOS and watchOS `all()` takes its names from Foundation's
  list, which Apple describes as the environment the process was launched with, and reads each value live: it may lack a
  variable set since, which `variables[name]` sees. This is not tested: kern has no Apple machine to run on.
- Values are text, read as UTF-8. A value whose bytes are not UTF-8 reads with `�` (U+FFFD) in place of each bad
  sequence, except on Android, where it reads as Android's JNI decodes it. kern's tests run the Android implementation
  only on the host JVM, where `android.system.Os` is a stub and it reads `System.getenv` instead: the `Os` path is not
  tested, since kern has no device to run on. A JVM on Linux reads names and values from the bytes the process was
  started with, so its locale does not matter (a variable a host process set or changed before starting the JVM keeps
  the JDK's reading), and leaves out a name that is not UTF-8 as Linux native does; a JVM on another system decodes as
  `System.getenv` does, with its locale. A child that [`kern:exec`](../exec/README.md) starts with `Environment.Inherit`
  still gets the original bytes.
- Names match exactly as stored on every platform, Windows included, although Windows itself ignores case:
  `variables["PATH"]` is null when Windows stores the name as `Path`. mingw reads the variables as Unicode, so a name or
  value outside the ANSI code page reads correctly. Node on Windows reads each value through `process.env`, which
  matches any case, so of two names that differ only in case both read the value Windows finds first.
- On Linux, Android, Android native and Apple `SystemVariables` reads the environment without a lock, as `getenv` does:
  do not run it while another thread changes the environment with `setenv`, `putenv`, `unsetenv` or Android's
  `Os.setenv`.
- Node reads `process.env` and WASI what its host passed. A browser page has no environment: there nothing is set and
  `all()` is empty.

## License

[Apache-2.0](../LICENSE).
