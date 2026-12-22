# Path names

How a path reaches the system and how it is resolved, down to the edge cases.

Part of [`fs`](../README.md).

- A path is kern's own `Path`. How it is built, joined, split and compared, `/`, `extensionOrNull()` and
  `relativeToOrNull()` included, is in [`kern:path`'s rules](../../path/README.md#rules).
- An absolute right side such as `"/x"` replaces `dir` in `dir / "/x"`, as Rust's `PathBuf::push` does. Check a name
  from outside with `relativePathProblem()` before joining it.
- A trailing separator names a folder, as POSIX reads it. kern applies that rule itself, so it holds on Windows too.
  A read, a write or a `delete()` of `Path("notes.txt/")` where `notes.txt` is a regular file, or a link to one, is
  `NotFound` and leaves the file alone.
- `openAppend()` and `tryLock()` of such a path, or of a missing one, fail with `SystemCause.IsADirectory`. They make
  neither a file nor a folder. Where the path cannot be looked up, that is the error: `Inaccessible` with `Denied` or
  `Loop`.
- `expandTilde(home)` expands `~` and `~/...`. It leaves `~bob/...` alone, so the result can still be relative.
- `realPath()` looks the path up, so a missing one is `NotFound`.
- A `..` after a link is the folder above the link's target, as Linux takes it, in `realPath()` and `canonicalPath()`
  alike. Windows and WASI take `link/..` away by name in their own calls, and kern does not.
- `canonicalPath()` resolves the longest part that exists, as `realPath()` does. It adds the missing rest by name,
  drops `.`, and lets each `..` take back the name before it.
- `canonicalPath()` follows a symlink whose target is missing to that target, as `realpath -m` does. So
  `current/app.toml` with `current -> release` gives `.../release/app.toml` before and after `release` is made.
- `canonicalPath()` takes a relative path from the working directory. It creates nothing. A missing rest below a
  regular file is `NotFound`.
- Compare a path with `startsWith` or take `relativeToOrNull` only after `realPath()`: both read the names as
  written, so a link or a `..` on the way is not resolved.
- In `relativePathProblem()`, `a//b` and `bin/` hold an empty name (`Empty`). A `\` inside a name is `Separator` on
  Windows and part of the name elsewhere. The empty string is `BadName(0, "", Empty)`. On Windows a drive at the start,
  `c:x`, is `Absolute`, and one after it, `sub/c:y`, is `BadName(1, "c:y", DriveRelative)`.
