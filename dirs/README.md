# dirs

Every platform keeps an app's config, data, state, cache and temp files in places of its own. `dirs` knows those
places on each of its targets and hands them to you as `Path`s. Ask `BaseDirs.current()` for them once
at startup and pass the `AppDirs` down. Reading, writing and locking files under them is [`fs`](../fs/README.md).

**Targets:** JVM, Android, linuxX64, js, wasmJs and wasmWasi. A release also has
linuxArm64, mingwX64, macosArm64, and iOS, tvOS and watchOS with their simulators.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:dirs:$kernVersion")
}
```

This program prints where `myapp` keeps its config and cache on the machine it runs on.

```kotlin
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.current
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.onError
import com.fromwau.kern.result.onSuccess

fun main() {
    BaseDirs.current()
        .flatMap { it.forApp("myapp") }
        .onSuccess { dirs -> println("config: ${dirs.config}, cache: ${dirs.cache}") }
        .onError { println("no folders for myapp: $it") }
}
```

`BaseDirs.current()` is there on every target but Android. An app with an Android target
[makes a factory per platform](#make-a-factory-per-platform).

The rest of this page covers the build setup, the rules, and the tasks an app meets, with
[pages](#pages) for where each folder is, the variables read and the errors.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:dirs:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- kern's `result` and [`path`](../path/README.md) come along as `api`. `Result`, `ResultError` and `Path` appear in
  its signatures.
- `Path` is kern's own `com.fromwau.kern.path.Path`, holding the bytes the system gave. Every variable is read as the
  system holds it, through `SystemVariables.getOs` from [`kern:env`](../env/README.md), so a folder named in `HOME`,
  `XDG_*`, `TMPDIR` or a Windows variable becomes a `Path` with no text step: a name whose bytes are not UTF-8 (on
  Windows, a lone surrogate) still names that folder. A variable's name is a `String`; its value, in `ignored` and in
  the errors, is an `OsString`, which prints whole, what is not text escaped (`\xFF`).
- [`env`](../env/README.md) comes along as `api` too: `BaseDirs.fromXdg` takes a `Variables`.
- Needs what [every kern module needs](../README.md#requirements).

## Breaking changes

- `BaseDirs.fromXdg` takes a `Variables` (`MapVariables(map)` from `kern:env`, in a test or for variables received
  from elsewhere) instead of a `Map<String, String>`.
- `IgnoredVariable.value` and the `value` of `DirsError.NotAbsolute`, `NotPrivate`, `Blank` and `HoldsNul` are
  `OsString`s, the value as the system holds it, no longer a `String` decoded with `�` (U+FFFD). Build one with
  `OsString("...")` in a test; `toStringOrNull()` gives its text.

## Rules

- `BaseDirs.current()` gives this platform's roots on every target but Android. `forApp(name)` turns them into an
  `AppDirs` with the app's folders.
- `current` and `toError` are extensions. Each takes an import of its own unless you import
  `com.fromwau.kern.dirs.*`. `BaseDirs.under` and `BaseDirs.fromXdg` come with `BaseDirs`.
- An app with an Android target makes a `BaseDirsFactory` in platform code and passes it to common code. So does an
  app that wants `DirLayout.Xdg` on macOS.
- `forApp` draws a new run id for `temp` on every call. Resolve `AppDirs` once and keep it.
- Nothing is created. `create()` and `forApp()` only compute paths. Android's own directory getters are the
  exception: they create the app's sandbox directories when missing.
- A variable that is blank, holds a NUL or is not an absolute path counts as unset. It is listed in `ignored`, as
  `Blank`, `HoldsNul` or `NotAbsolute`. An unset variable is not listed. With `strict = true` a listed one is an error
  instead.
- `runtime` is null unless `$XDG_RUNTIME_DIR` names a private folder on Linux.
- On the web, Node.js gives the roots of the system it runs on, as the JVM does. WASI reads Linux's rules from the
  variables its host passes in. A browser page has no environment and no home, so `current()` there is
  `UnableToResolve(Home)`.
- `dataDirs` and `configDirs` are the system folders to search after `data` and `config`. They are empty on Android.
- Where a lock goes is in [Locking](../fs/docs/locking.md#reference).

## Tasks

### Find your app's folders

Most apps need one line at startup.

```kotlin
import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.DirsError
import com.fromwau.kern.dirs.current
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap

val dirs: Result<AppDirs, DirsError> = BaseDirs.current().flatMap { it.forApp("myapp") }
```

- `BaseDirs.current()` gives what `BaseDirsFactory()` gives on each platform.
- `BaseDirs.current(strict = true)` gives what `BaseDirsFactory(strict = true)` gives.
- It does not exist on Android. So the `commonMain` of a project with an Android target does not see it.

### Make a factory per platform

On Android the factory needs a `Context`, and on macOS you can pick `DirLayout.Xdg`. An app that needs either builds
the factory in platform code and hands it to common code.

```kotlin
import com.fromwau.kern.dirs.*
import com.fromwau.kern.result.*

// androidMain: Android's directories belong to the app, so the factory needs a Context
val factory = BaseDirsFactory(context)

// jvmMain: a command-line tool may ask for the XDG layout on macOS
val factory = BaseDirsFactory(DirLayout.Xdg)

// every other target
val factory = BaseDirsFactory()

// jsMain or wasmJsMain under Node.js: the XDG layout on macOS, as on the JVM
val factory = BaseDirsFactory(DirLayout.Xdg)

// JVM, Linux, Node and WASI: a relative XDG_CONFIG_HOME=cfg is an error
val factory = BaseDirsFactory(strict = true)

// jvmMain: the XDG layout on macOS, and a relative XDG_CONFIG_HOME=cfg an error
val factory = BaseDirsFactory(DirLayout.Xdg, strict = true)

// common code
val dirs: Result<AppDirs, DirsError> = factory.create().flatMap { it.forApp("myapp") }
```

`BaseDirsFactory` is an `expect class` that declares no constructor. So `BaseDirsFactory()` in `commonMain` does not
compile. Put each line in its target's own source set.

### Find files installed for every user

A package can install defaults for every user, such as `/usr/share/myapp/defaults.toml`. Look in the user's folder
first, then in each system folder in order.

```kotlin
import com.fromwau.kern.fs.exists
import com.fromwau.kern.path.Path

val dirs = BaseDirs.current().flatMap { it.forApp("myapp") }.getOrElse { error("no folders for myapp: $it") }
val defaults = (listOf(dirs.config) + dirs.configDirs)
    .map { Path(it, "defaults.toml") }
    .firstOrNull { it.exists() }
```

`exists()` is [`fs`](../fs/README.md)'s, which reads and writes the files in these folders.

To look in a shared folder that is not the app's own, such as the `applications` folders desktop entries live in,
start from `BaseDirs` instead: `(listOf(base.dataHome) + base.dataDirs).map { Path(it, "applications") }`.

### Report a variable it ignored

To tell the user which variables were ignored, read `ignored`:

```kotlin
factory.create().onSuccess { base ->
    base.ignored.forEach { println("ignored ${it.name}=${it.value}: ${it.reason}") }
}
```

`forApp` copies the list into `AppDirs.ignored`. Code handed only the `AppDirs` can report it too.

### Refuse a relative variable

Pass `strict = true` to make an ignored variable an error.

```kotlin
val base = BaseDirsFactory(strict = true).create().getOrElse { failure ->
    if (failure is DirsError.NotAbsolute) error("${failure.name}=${failure.value} is not an absolute path")
    error("no folders for this app: $failure")
}
```

`strict` also fails on a blank variable, as `Blank`. On Linux it fails on an `XDG_RUNTIME_DIR` that names a missing
or non-private folder, as `NotPrivate`.

An app that never uses `runtime` can skip `XDG_RUNTIME_DIR`. With `toError()` it refuses what `strict` refuses,
except anything about `XDG_RUNTIME_DIR`, whether blank, relative, missing or not private:

```kotlin
import com.fromwau.kern.dirs.BaseDirsFactory
import com.fromwau.kern.dirs.toError
import com.fromwau.kern.result.getOrElse

val base = BaseDirsFactory().create().getOrElse { error("no folders for this app: $it") }
val refused = base.ignored.firstOrNull { it.name != "XDG_RUNTIME_DIR" }?.toError()
if (refused != null) error("no folders for this app: $refused")
```

### Tell the user what to fix

When a root is missing, the error names its kind. Map the kind to advice.

```kotlin
fun fixFor(kind: DirKind): String = when (kind) {
    DirKind.Home -> "set USERPROFILE to your home folder"
    DirKind.Config -> "set APPDATA"
    DirKind.Cache -> "set LOCALAPPDATA"
    DirKind.Temp -> "set TEMP"
}
```

That is the advice for an app on Windows. `UnableToResolve(kind, ignored)` also carries the variables ignored on
the way. So `APPDATA=roaming` on Windows explains a missing `Config`.

### Move a root

```kotlin
val dirs = base.copy(stateHome = override).forApp("myapp")
```

`BaseDirs` holds one root per kind: `home`, `configHome`, `dataHome`, `stateHome`, `cacheHome`, `tempHome` and
`runtimeHome`. On Windows, state and cache share `%LOCALAPPDATA%`. Move both to keep them together.

### Use scratch folders in a test

A test should not touch your real folders. Point every root at a scratch folder, or build `AppDirs` by hand.

```kotlin
import com.fromwau.kern.path.Path

val dirs: AppDirs = BaseDirs.under(scratch).forApp("myapp").getOrElse { error("not one folder name: $it") }

val fixed = AppDirs(
    config = Path(scratch, "config"),
    data = Path(scratch, "data"),
    state = Path(scratch, "state"),
    cache = Path(scratch, "cache"),
    temp = Path(scratch, "tmp", "run"),
)
```

`BaseDirs.under(scratch)` puts every root in a folder of its own below `scratch`: `home`, `config`, `data`, `state`,
`cache`, `tmp`, and `run` as `runtimeHome`. `dataDirs` and `configDirs` are empty. None still points at a real
folder. It creates nothing.

### Test your app's startup

To test how your app reacts to the environment, pass the variables yourself, as a `MapVariables` from
[`kern:env`](../env/README.md), which `dirs` already brings along.

```kotlin
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.env.MapVariables
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class StartupTest {
    @Test
    fun `a relative XDG_CONFIG_HOME is reported and the config stays under HOME`() {
        val env = mapOf("HOME" to "/home/test", "XDG_CONFIG_HOME" to "cfg")

        val dirs = BaseDirs.fromXdg(MapVariables(env), accountHome = null)
            .flatMap { it.forApp("myapp") }
            .getOrElse { error("no folders for myapp: $it") }

        assertEquals(Path("/home/test/.config/myapp"), dirs.config)
        assertEquals(listOf("XDG_CONFIG_HOME"), dirs.ignored.map { it.name })
    }
}
```

- `BaseDirs.fromXdg(variables, accountHome, strict)` resolves the roots the Linux factory gives. It reads the
  `Variables` you pass instead of this process's, on every target: `MapVariables(map)` for text, or
  `MapVariables.ofOs(map)` for a value that is not valid text.
- `strict = true` refuses what a strict factory refuses.
- `accountHome` stands in for the account's home. It is taken when `HOME` is unset, blank or relative. Pass
  `BaseDirs.accountHome()`, the account's own home that `current()` falls back to, to resolve your variables as
  `current()` resolves the real environment; pass a path or null to decide it yourself, as a test does.
- macOS under `DirLayout.Xdg` takes the same home and XDG roots. It keeps the system's temp folder and has no
  `runtime`.

#### Sharp edges

- `fromXdg` follows Linux's layout. Its defaults (`/tmp`, `/usr/local/share`, `/usr/share`, `/etc/xdg`) are POSIX
  paths, meaningful on a POSIX host. On Windows, pass values with a drive or a share: there `/home/test` is not
  absolute, so `HOME` counts as unset and, with no `accountHome`, there is no home.
- `fromXdg` reads the file system only to check that the folder `XDG_RUNTIME_DIR` names is private. A test that sets
  no `XDG_RUNTIME_DIR` touches nothing.
- On the JVM on macOS and on Windows, that folder counts as not private.

## Pages

| page | what it covers |
|---|---|
| [Where each folder is](docs/folders.md) | each folder on each platform, system folders, `runtime`, app names, building roots yourself |
| [Environment variables](docs/environment-variables.md) | each variable the factories read, and what unset, blank, relative or `strict` does |
| [Errors](docs/errors.md) | each `DirsError`, and which roots can fail where |

## License

[Apache-2.0](../LICENSE).
