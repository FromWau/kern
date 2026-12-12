# Where each folder is

Where `forApp` puts each folder on each platform, the system folders searched after them, `runtime`, how the
app's folder is named, and building the roots without a factory.

Part of [`dirs`](../README.md).

## The folders

```kotlin
data class AppDirs(
    val config: Path,
    val data: Path,
    val state: Path,
    val cache: Path,
    val temp: Path,            // this run's own scratch folder
    val runtime: Path? = null, // Linux with $XDG_RUNTIME_DIR only
    val ignored: List<IgnoredVariable> = emptyList(), // BaseDirs.ignored, carried over by forApp
    val dataDirs: List<Path> = emptyList(),   // system folders to search after data, most important first
    val configDirs: List<Path> = emptyList(), // system folders to search after config, most important first
)
```

For an app named `myapp`:

| Platform | config | data | state | cache | temp |
|---|---|---|---|---|---|
| Linux | `$XDG_CONFIG_HOME/myapp`, else `~/.config/myapp` | `$XDG_DATA_HOME/myapp`, else `~/.local/share/myapp` | `$XDG_STATE_HOME/myapp`, else `~/.local/state/myapp` | `$XDG_CACHE_HOME/myapp`, else `~/.cache/myapp` | `$TMPDIR/myapp/<run id>`, else `/tmp/myapp/<run id>` |
| macOS | `~/Library/Application Support/myapp` | same as config | same as config | `~/Library/Caches/myapp` | `<system temp>/myapp/<run id>` |
| Windows | `%APPDATA%\myapp` | same as config | `%LOCALAPPDATA%\myapp` | `%LOCALAPPDATA%\myapp\cache` | `%TEMP%\myapp\<run id>` |
| Android | `filesDir/myapp` | same as config | `noBackupFilesDir/myapp` | `cacheDir/myapp` | `cacheDir/tmp/myapp/<run id>` |

- **The web.** Node.js gives the row of the system it runs on, as the JVM does, home from `os.homedir()`. WASI gives
  the Linux row from the variables its host passes in, with `$HOME` as home, since it has no account database. A
  browser page has neither, and `current()` is `UnableToResolve(Home)` there.
- **XDG on macOS.** `BaseDirsFactory(DirLayout.Xdg)` on the JVM or Node gives macOS the Linux row's config, data, state and
  cache. A command-line tool's files then sit in `~/.config`, as gh's and Neovim's do. Temp stays the system's, and
  `runtime` stays null. Windows and Android have one convention each and take no layout.
- **Roaming on Windows.** Config and data sit in the roaming `%APPDATA%`. A roaming profile carries it to every
  machine. State and cache describe one machine, so they stay in `%LOCALAPPDATA%`.
- **Variable names** match as [`kern:env`](../../env/README.md) reads them: in any case on Windows, native build and JVM
  alike, as Windows matches them, so a variable set as `Temp` is `TEMP`; exactly on every other system.
- **Home.** `AppDirs` has no `home`. Keep the `BaseDirs` for `path.expandTilde(base.home)`.
- `BaseDirs.home` is `$HOME` on Linux. Otherwise it is the account's home from the account database, which the JVM
  reads as `user.home`.
- On macOS home is the account's home folder. Home is the user profile on Windows and `filesDir` on Android.
- **Temp is per run.** `forApp` ends `temp` in a random run id, so two runs never share it. `forApp(name, runId: Uuid)`
  and `forApp(id: AppId, runId: Uuid)` take a fixed `kotlin.uuid.Uuid` instead.
- To claim and clear a run's temp, use [`fs`](../../fs/docs/run-temp.md)'s `withRunTemp` and `clearStaleTempRuns`.

### Sharp edges

- **A shared temp root.** Without `$TMPDIR`, Linux and the JVM on Linux and macOS fall back to `/tmp`. There,
  whoever runs an app first owns `/tmp/<app>`, and another user cannot create run folders under it. Set `$TMPDIR`, or
  move the root with `base.copy(tempHome = ...)`. Windows takes `%TEMP%`.
- An account home that is not an absolute path is `UnableToResolve(Home)`. One example is the `?` the JDK reports for
  an account it cannot find.

## System folders

`BaseDirs.dataDirs` and `configDirs` are where files installed for every user live, searched after `dataHome` and
`configHome`. `forApp` appends the app's folder to each, as it does to every root.

| Platform | dataDirs | configDirs |
|---|---|---|
| Linux, and macOS under `DirLayout.Xdg` | `$XDG_DATA_DIRS`, else `/usr/local/share`, `/usr/share` | `$XDG_CONFIG_DIRS`, else `/etc/xdg` |
| macOS | `/Library/Application Support` | same as data |
| Windows | `%ProgramData%`, else none | same as data |
| Android | none | none |

- The XDG lists are split at `:` and keep their order. Trailing separators are dropped from each entry, and a folder
  named twice is kept at its first place only.
- A relative entry is dropped and listed in `ignored` as `NotAbsolute`, once per entry, with the entry as its value.
  Under `strict` the first one is the error.
- An empty or whitespace-only entry, from `::` or a leading or trailing `:`, is dropped and not listed. Appending with
  `XDG_DATA_DIRS="$XDG_DATA_DIRS:/opt/x/share"` while it is unset gives `:/opt/x/share`, which is no mistake.
- A list that is blank, or leaves no absolute entry, counts as unset and gives the defaults. What it dropped is
  still listed.
- Android has no folder that apps share.

## Runtime

`runtime` is the folder for sockets and other per-session files. It is a `Path?`: only Linux gives one, and only
when `$XDG_RUNTIME_DIR` names a folder this user owns and nobody else may enter.

- `runtime` is `$XDG_RUNTIME_DIR/myapp` on Linux. Only this user may enter it, and it is emptied at logout.
- The [XDG Base Directory spec](https://specifications.freedesktop.org/basedir/latest/) requires that "the directory
  MUST be owned by the user, and they MUST be the only one having read and write access to it. Its Unix access mode
  MUST be 0700."
- The factory checks what a folder shows when it runs, not later. It takes `$XDG_RUNTIME_DIR` only when it names an
  existing folder that this user owns with access mode exactly 0700. A link is followed.
- Otherwise `runtime` is null. The variable is listed in `ignored` as `Blank` when blank, `HoldsNul` when it holds a
  NUL, `NotAbsolute` when relative, else `NotPrivateFolder`.
- On Node.js running on Linux the same check runs, through `fs.statSync`. WASI keeps no owner or mode bits, so there an
  absolute `$XDG_RUNTIME_DIR` is always `NotPrivateFolder`.
- `runtime` is also null when the variable is unset, and on every other platform. A fallback of your own has none of
  these guarantees.

## App names

`forApp` needs a folder name for your app. Pass one name to use it everywhere, or pass an `AppId` to let each
platform name the folder its own way.

`forApp(AppId(qualifier, organization, application))` names the app's folder the way each platform does.
`AppId("com", "Foo Corp", "Bar App")` is `barapp` on Linux and Android, `com.Foo-Corp.Bar-App` on macOS, and
`Foo Corp\Bar App` on Windows.

- Linux, Android and macOS under `DirLayout.Xdg` use the application alone. It is trimmed, each run of whitespace is
  removed and every letter is lowercased. Everything else stays, so `Bar-App` is `bar-app`.
- macOS joins qualifier, organization and application with `.`. First each space in the organization and the
  application turns into `-`. Case and every other character stay. An empty part is left out.
- Windows nests the application's folder inside the organization's, both as given. An empty organization is left
  out.
- A folder that comes out empty, `.`, `..`, holding `/` (or `\` on Windows), a NUL or half of a surrogate pair
  standing alone, or longer than 255 bytes in UTF-8 is `InvalidAppName`. A name of spaces is a folder name, as POSIX has it.
- An `AppId` whose application, as given, is any of these is `InvalidAppName` too, even where naming would trim or
  drop it.

## Building roots yourself

You can also build the roots without a factory.

- `BaseDirs.under(scratch)` takes a `naming` as its second argument. It is `AppNaming.Xdg` unless you pass another.
- `BaseDirs` also takes the roots by name. `runtimeHome`, `dataDirs`, `configDirs` and `ignored` are optional, and
  `naming` defaults to `AppNaming.Xdg` on every platform. `forApp` works on either as on a factory's.
- A test that moves every root of a factory's `BaseDirs` into a scratch folder must move `runtimeHome` too, since it
  comes from `$XDG_RUNTIME_DIR`, and set `dataDirs` and `configDirs`, which name the machine's `/usr/share` and
  `/etc/xdg` on Linux.
- On Windows, moving state or cache alone takes cache out of the state folder into its own.
- A test that needs no roots at all builds `AppDirs` directly. `runtime`, `dataDirs`, `configDirs` and `ignored` are
  optional.
