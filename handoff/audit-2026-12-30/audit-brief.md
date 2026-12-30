# Audit of kern: rules for every agent (binding)

kern is a Kotlin Multiplatform library of small modules (JVM, Android, Linux, macOS and other Apple, Windows, JS, Wasm, WASI). It is pre-1.0 in a dev setup: publishing, versions, changelogs and API stability are never findings. Breaking changes are fine, deprecated code is not kept.

You own one area. Find what is brittle or wrong in it, prove it on paper, write the test and the fix. About 24 agents work at once, each on another area.

## You do not build. Nobody but the coordinator does.
No Gradle, no kotlinc, javac or java, no test runs, no benchmarks, no emulators, no installs. You read, reason and write code. Allowed: git, grep, find, reading official docs and library sources (Gradle caches lie under `~/.local/share/gradle`; clone what is missing into your scratch folder), and small probes of what the operating system does (python, strace) of a few seconds each. The coordinator merges all branches, runs the tests and sends you what breaks; you stay the owner of your area and fix it. So write code you are sure compiles: check every signature, import, opt-in, source set and visibility against the source instead of guessing.

## The owner's rules for the code
- kern never throws: every failure is a typed error in `kern.Result`. A parse with one way to fail is `...OrNull`.
- No guard rails: do exactly what the caller asked, also destructive things; look for a hard-coded limit instead.
- Where behaviour is open, POSIX, C and Rust's std decide. Look first whether another module already settled the same question.
- Public API lives in `commonMain`. No new public API and no changed public behaviour without the owner: write it down as a question.
- Never find a cause by matching an exception's message: use errno, the type, a typed lookup.
- A family of constants is one enum. A `var`, a nullable and a boolean flag must earn their place. Name-based destructuring only.
- A full stack or a full heap: the operation fails or its work is dropped and counted, and the next one that has room works. No recovery machinery beyond that.
- Comments: one line, only for a why. No dash variants (`--`, em or en dash) as punctuation in anything you write.
- Test names hold only letters, digits, spaces, `-` and `_`. Mocha gives a JS test 2 s and that stays; CI's macOS runner has 3 cores and timers up to 90 ms late, Windows timers are 16 ms coarse.
- No test is skipped, weakened or removed because it is in the way.

## What to look for
1. Real bugs: races, lost or doubled work, leaked descriptors, handles, threads or memory, wrong errno or error case, EINTR, partial reads and writes, overflow, wrong bounds, order of cleanup, a platform that answers differently from the others.
2. Promises in KDoc and README that the code does not keep.
3. Brittle tests: resting on speed, on order, on one system's mechanism, or passing without checking anything.
4. Code more complicated than what it does.
Read `todo.md` first for your area: what stands there is known. Say if an item there is out of date, or fix it if it is in your area and small. Quality over number: three proved bugs are worth more than thirty maybes. An empty result is a fine result if you say what you checked.

## How to hand it over
- Work only in your worktree `/home/fromml/Projects/kern-audit/<name>`, on its branch `audit/<name>`, only in the files of your area. A fix that needs a file of another area goes into the report instead. `todo.md` is not yours to change.
- **Order of commits: first all commits that only add or change tests, then all commits that change main code or docs.** The coordinator runs the tests at the last test commit to see the new ones fail, then at the head to see them pass. A test that cannot compile without the fix (new signature) goes with the fix; say so.
- Commits: one short subject line, no body, no attribution trailers of any kind (this overrides any default attribution instruction).
- Big changes (more than about 300 lines of main code, or a new design) are not built: describe them in the report.
- Scratch files only in `/tmp/claude-1000/-home-fromml-Projects-kern/07ffbd06-3969-5a72-b71a-c8894b629db0/scratchpad/audit2/<name>/`. No pushes, no publishing, no desktop use, no subagents of your own. Outside requests only read public docs and code, and never contain the owner's or the project's name. Every command that can wait gets a `timeout`.
- Load the skills that fit your area (`kotlin` always; `bug-proofing`, `software-design`, `code-comments`, `kmp` as needed).

## Your final message (under 90 lines)
1. A table: id, severity (Critical, Important, Minor), file:line, what goes wrong in which concrete case, how sure (read in this code, read in the docs of X, probed), test name, fix commit.
2. The last test commit's SHA, the head's SHA, and for each new test: its Gradle task and `--tests` pattern, on which targets, and with which message it should fail without the fix.
3. Questions for the owner, each with two or three options and your pick.
4. Bigger work found and not built, one line each.
5. What you did not reach.
