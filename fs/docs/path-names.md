# Path names

How a path is built, compared and resolved, down to the edge cases.

Part of [`fs`](../README.md).

- `dir / "name"` appends as written. A separator adds more than one segment, and `""` adds none.
- An absolute right side such as `"/x"` goes below `dir` rather than replacing it.
- `".."` stays a segment, so `(dir / "..").parent` is `dir`.
- kotlinx-io's `Path` drops a trailing slash, so `Path("f/")` acts on `f`: `Path("notes.txt/").delete()` removes the
  file `notes.txt` and `Path("link/")` names the link itself, where POSIX would refuse `f/` unless it is a folder.
- `dir / path` takes a `Path` by the same rule, so a walk entry's `relative` goes in as `dst / e.relative`.
- `extension` is everything after the last dot of the name: `archive.tar.gz` gives `gz`. It is null with no dot
  (`Makefile`), a trailing dot (`a.`) or only a leading one (`.bashrc`). `nameWithoutExtension` is the rest.
- `expandTilde(home)` expands `~` and `~/...`. It leaves `~bob/...` alone, so the result can still be relative.
- `path.relativeTo(base)` is the rest of `path` below `base`. `/a/b/c` relative to `/a` is `b/c`, and `base` itself
  gives `Path("")`. It compares whole names as written and resolves no link and no `..`.
- `relativeTo` is null when `path` is not under `base`, or when only one of the two is absolute. It is also null when
  the rest holds `..` (`/a/../b` relative to `/a`). `a.relativeTo(Path("."))` is null, while `./a` gives `a`.
- On Windows `relativeTo` reads `\` as `/` but compares case as written, so pass a path through `realPath()` before
  comparing it or taking `relativeTo`.
- `realPath()` looks the path up, so a missing one is `NotFound`.
- `canonicalPath()` resolves the longest part that exists, as `realPath()` does. It adds the missing rest by name,
  drops `.`, and lets each `..` take back the name before it.
- `canonicalPath()` follows a symlink whose target is missing to that target, as `realpath -m` does. So
  `current/app.toml` with `current -> release` gives `.../release/app.toml` before and after `release` is made.
- `canonicalPath()` takes a relative path from the working directory. It creates nothing. A missing rest below a
  regular file is `NotFound`.
- In `relativePathProblem()`, `a//b` and `bin/` hold an empty name (`Empty`). A `\` inside a name is `Separator` on
  Windows and part of the name elsewhere. The empty string is `BadName(0, "", Empty)`.
