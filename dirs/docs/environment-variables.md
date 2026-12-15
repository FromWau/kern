# Environment variables

These are the variables the factories read. Linux in the table means both the linuxX64 target and the JVM on Linux;
macOS and Windows mean the JVM on them. Android reads none.

Part of [`dirs`](../README.md).

| variable | read on | unset | blank | relative | not a private folder | under `strict = true` |
|---|---|---|---|---|---|---|
| `HOME` | Linux; macOS under `DirLayout.Xdg` | the account's home, else `UnableToResolve(Home)` | as unset, and listed in `ignored` as `Blank` | as unset, and listed in `ignored` as `NotAbsolute` | does not apply | blank: `Blank`; relative: `NotAbsolute` |
| `TMPDIR` | Linux; the JVM on macOS | `/tmp` | as unset, and listed as `Blank` | as unset, and listed as `NotAbsolute` | does not apply | blank: `Blank`; relative: `NotAbsolute` |
| `XDG_CONFIG_HOME`, `XDG_DATA_HOME`, `XDG_STATE_HOME`, `XDG_CACHE_HOME` | Linux; macOS under `DirLayout.Xdg` | `~/.config`, `~/.local/share`, `~/.local/state`, `~/.cache` | as unset, and listed as `Blank` | as unset, and listed as `NotAbsolute` | does not apply | blank: `Blank`; relative: `NotAbsolute` |
| `XDG_DATA_DIRS`, `XDG_CONFIG_DIRS` | Linux; macOS under `DirLayout.Xdg` | `/usr/local/share:/usr/share`, `/etc/xdg` | as unset, and listed as `Blank` | each relative entry dropped, and listed as `NotAbsolute` with the entry as its value; none left: as unset | does not apply | blank: `Blank`; relative entry: `NotAbsolute` |
| `XDG_RUNTIME_DIR` | Linux | `runtime` is null | as unset, and listed as `Blank` | as unset, and listed as `NotAbsolute` | `runtime` is null, and listed as `NotPrivateFolder` | blank: `Blank`; relative: `NotAbsolute`; missing or not private: `NotPrivate` |
| `APPDATA` | Windows | `UnableToResolve(Config)` | as unset, and listed as `Blank` | as unset, and listed as `NotAbsolute` | does not apply | blank: `Blank`; relative: `NotAbsolute` |
| `LOCALAPPDATA` | Windows | `UnableToResolve(Cache)` | as unset, and listed as `Blank` | as unset, and listed as `NotAbsolute` | does not apply | blank: `Blank`; relative: `NotAbsolute` |
| `TEMP` | Windows | `UnableToResolve(Temp)` | as unset, and listed as `Blank` | as unset, and listed as `NotAbsolute` | does not apply | blank: `Blank`; relative: `NotAbsolute` |
| `ProgramData` | Windows | no system folders | as unset, and listed as `Blank` | as unset, and listed as `NotAbsolute` | does not apply | blank: `Blank`; relative: `NotAbsolute` |

- Trailing separators are dropped, so `HOME=/home/me/` gives the same roots as `/home/me`.
- Values are read as the system holds them (`SystemVariables.getOs`), so a folder whose name is not valid text is that
  folder byte for byte. A list such as `XDG_DATA_DIRS` is cut at each `:` byte. A value is blank when it is text that is
  empty or only whitespace; one that is not text never is.
- `BaseDirs.ignored` holds each listed variable as an `IgnoredVariable(name, value, reason)`, in the order read, its
  value an `OsString`.
- On Linux the variables are read in this order: `HOME`, `TMPDIR`, `XDG_CONFIG_HOME`, `XDG_DATA_HOME`,
  `XDG_STATE_HOME`, `XDG_CACHE_HOME`, `XDG_RUNTIME_DIR`, `XDG_DATA_DIRS`, `XDG_CONFIG_DIRS`.
- `strict = true` is taken by the JVM and Linux factories.
- A value holding a NUL character, which no path can hold, counts as unset and is listed as `HoldsNul`, as is a list
  entry holding one. Only the `Variables` given to `BaseDirs.fromXdg` can hold one; a real environment cannot.
- Under `strict`, the first variable that would be listed in `ignored` is the error. That is `Blank(name, value)`,
  `HoldsNul(name, value)` or `NotAbsolute(name, value)`, also when it is why a root is missing. For `XDG_RUNTIME_DIR`
  it can also be `NotPrivate(name, value)`.

## Details

- The JVM on Windows takes home from `user.home` alone.
- A `HOME` that is unset, blank or relative is replaced by the account's home. With no account home, nothing after
  `HOME` is read.
- So under `strict` a blank or relative `HOME` is `Blank("HOME", value)` or `NotAbsolute("HOME", value)`. An unset
  one with no account home is `UnableToResolve(Home)`, even when a later variable is relative.
