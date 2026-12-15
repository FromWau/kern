# Errors

What each `DirsError` means, and which roots can fail on which platform.

Part of [`dirs`](../README.md).

| `DirsError` | meaning |
|---|---|
| `UnableToResolve(kind, ignored)` | a variable or OS answer the root needs is missing |
| `InvalidAppName(name)` | the name given to `forApp`, or a folder an `AppId` makes, is not one folder name |
| `NotAbsolute(name, value)` | a factory made with `strict = true` read the environment variable `name` as `value`, which is not an absolute path |
| `NotPrivate(name, value)` | a factory made with `strict = true` read `XDG_RUNTIME_DIR` as `value`, which is not a private folder |
| `Blank(name, value)` | a factory made with `strict = true` read the environment variable `name` as `value`, which is empty or only whitespace |
| `HoldsNul(name, value)` | a factory made with `strict = true` read the environment variable `name` as `value`, which holds a NUL character |

- In `NotAbsolute`, `NotPrivate`, `Blank` and `HoldsNul`, `value` is an `OsString`, the value as the system holds it;
  printed whole, what is not text shows escaped (`\xFF`).
- In `UnableToResolve`, `kind` is a `DirKind`: `Home`, `Config`, `Cache` or `Temp`. `ignored` lists the variables
  read on the way that counted as unset, as `BaseDirs.ignored` does.
- `InvalidAppName` means empty, `.`, `..`, holding `/` (or `\` on Windows), a NUL or half of a surrogate pair standing
  alone, or longer than 255 bytes in UTF-8.
- `NotPrivate` means the value names no existing folder this user owns with access mode exactly 0700.
- To use `DirsError` beside your own errors in one `Result`, your errors implement `ResultError` too. See
  [`result`'s README](../../result/README.md#declaring-your-errors).

## Details

- `DirKind` has no `Data` or `State`. Each comes from a root that is looked up, so its failure is that root's:
  - On Linux both fall back to a folder under `Home`.
  - On macOS both share `Config`'s folder.
  - On Windows data shares `Config`'s `%APPDATA%`, and state is `%LOCALAPPDATA%`, the `Cache` root.
  - Android never fails.
- The JVM on Windows can fail with all four kinds. On Linux only `Home` can.
- Where `Home` comes from:
  - On Linux and under `DirLayout.Xdg`, from `HOME`, else the account's home (`user.home` on the JVM).
  - On the JVM on Windows and macOS's native layout, from the account's home alone.
