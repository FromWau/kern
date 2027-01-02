# Crash Screen Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or
> superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A new module `kern:crash-screen` that catches a crash, saves it, and shows it on a Compose screen with a
restart button, on every target that has a Compose UI.

**Architecture:** Common code holds the report, its saved form, the recent log lines, the screen and the gate. Each
platform adds three things: what catches a crash, where the report is saved, and how the screen gets shown.

**Tech Stack:** Kotlin 2.5.0, Compose Multiplatform 1.12.0, Material 3 1.9.0, kotlinx-serialization-json, `kern:logger`,
`kern:result`, `kern:dirs`, `kern:fs`, `kern:host`.

**Spec:** `docs/superpowers/specs/2027-01-01-crash-screen-design.md`, read all of it, above all "Shown by a throwaway
build". Code that worked there: `handoff/crash-screen/spike`. The screen's model:
`~/Projects/kortex/example/kortex-crash-window`.

## Global Constraints

- Targets: Android (minSdk 26), jvm, iosArm64, iosSimulatorArm64, macosArm64, js, wasmJs. `gradle.properties` of the
  module sets `kern.linuxTarget=false`; the reason for every missing target stands beside the target list.
- Package `com.fromwau.kern.crash.screen`. Explicit API. Public declarations in `commonMain` only, but for the
  constructors of `CrashScreens` and the Android activity, which the system has to reach.
- kern never throws: a failure is a typed error in `Result`. Never read a cause out of an exception's text.
- Nothing may use `java.lang.management`: a packaged app does not have it.
- Test names in common tests hold only letters, digits, spaces, `-` and `_`.
- No `--` or other dash as punctuation in any text. Comments only for a why, one line.
- Commits: one short subject line, no body, no trailers.
- Only the coordinator builds. Gradle one at a time, each under `timeout`, never `--stop`. Desktop tests run under
  `xvfb-run -n <own number>`, never on the owner's screen.

## Review Focus

1. **The saved report is broken or from an older version.** The app starts normally and the file is deleted. Task 2.
2. **Two threads crash at once.** One report is saved, one screen opens, the process still ends. Task 4.
3. **The disk is full or the folder is gone when it crashes.** Desktop still shows its screen from memory, and every
   platform still calls the previous handler. Task 4, Task 5.
4. **A throwable whose `message` or `toString` throws.** The report says so in its place. Task 1.
5. **A very long trace, as of a stack overflow with causes.** The saved text is cut to 256 KiB, in the middle, and says
   so; the screen stays usable. Task 1.

## File Structure

```
crash-screen/build.gradle.kts, gradle.properties, README.md
src/commonMain/.../CrashReport.kt      the report and its text
                   RecentLog.kt        the sink with the last lines
                   CrashApp.kt         what an app says about itself
                   CrashScreenError.kt
                   ReportStore.kt      internal interface, and the saved form
                   CrashScreen.kt      the public composable
                   CrashTheme.kt       internal plain theme
                   CrashGate.kt        the gate and its state
                   CrashScreens.kt     expect class
src/androidAppleMain/  FileReportStore.kt  by kern:fs; the JVM has its own in jvmMain, by java.nio
src/androidMain/   AndroidManifest.xml, CrashActivity.kt, CrashScreens.android.kt
src/jvmMain/       CrashScreens.jvm.kt, CrashWindow.kt, Relaunch.kt
src/appleMain/     CrashScreens.apple.kt
src/webMain/       CrashScreens.web.kt, LocalStorageStore.kt
```

---

### Task 1: the module and the report

**Files:** create the module files, `CrashReport.kt`, `RecentLog.kt`, `CrashApp.kt`; modify `settings.gradle.kts`,
`gradle/libs.versions.toml`, the root `README.md` table. Tests: `commonTest/CrashReportTest.kt`, `RecentLogTest.kt`.

**Produces:**
```kotlin
public data class CrashReport(val app: String, val type: String, val message: String?, val where: String?,
    val crashedAt: Instant?, val trace: String, val recentLog: List<String>) { public fun text(): String }
public class CrashApp(public val id: AppId, public val ownPackage: String, public val name: String = id.application,
    public val recentLog: RecentLog? = null, public val showLog: Boolean = true)
public class RecentLog(lines: Int = 40) : LogSink { public fun lines(): List<String> }
internal fun CrashApp.reportOf(thrown: Throwable): CrashReport
internal expect fun Throwable.firstOwnFrame(ownPackage: String): String?   // null on Apple and web
```

- [ ] Write the tests: kortex's `CrashReportTest` and `RecentLogTest` carried over, and
  `a report whose message throws says so`, `a trace over the limit keeps its start and end`
  (`trace.encodeToByteArray().size <= 262_144`), `showLog false leaves the lines out`.
- [ ] Run `:crash-screen:jvmTest`: they fail to compile.
- [ ] Implement. `text()` has kortex's layout. `RecentLog` is thread-safe without `synchronized`, for every target.
- [ ] Run `:crash-screen:jvmTest :crash-screen:jsNodeTest checkTestNames`: green. Commit `crash-screen: the report`.

### Task 2: saving a report, and the gate's state

**Files:** `ReportStore.kt`, `CrashScreenError.kt`, `fileMain/FileReportStore.kt`, `webMain/LocalStorageStore.kt`. Tests:
`commonTest/SavedReportTest.kt`, `jvmTest/FileReportStoreTest.kt`, `webTest/LocalStorageStoreBrowserTest.kt`.

**Produces:**
```kotlin
internal interface ReportStore { fun save(report: CrashReport): Boolean; fun load(): CrashReport?; fun clear() }
internal class FileReportStore(folder: Path) : ReportStore           // file "crash.json"
internal object LocalStorageStore : ReportStore                       // key "kern.crash-screen.report"
public sealed interface CrashScreenError : IError {
    public data class NoFolder(val cause: IError) : CrashScreenError
    public data object Unsupported : CrashScreenError                 // Node.js
}
```

- [ ] Tests: `a saved report loads as it was`, `the newest report wins`, `a broken file loads as null and is deleted`,
  `a file with an unknown field still loads`, `clear leaves nothing`, `save into a missing folder makes it`.
- [ ] See them fail, implement (JSON with a `version` field; write beside the file, then rename), see them pass.
- [ ] Commit `crash-screen: a report survives the process`.

### Task 3: the screen

**Files:** `CrashScreen.kt`, `CrashTheme.kt`. Test: `jvmTest/CrashScreenTest.kt` with Compose's `runComposeUiTest`.

**Produces:** `public fun CrashScreen(report, modifier, onRestart, onClose, closeLabel, onCopy)` as in the spec, and
`internal fun CrashTheme(content)`, light and dark by `isSystemInDarkTheme()`.

- [ ] Tests: title `echo stopped because of a bug`; `Restart` is missing where `onRestart` is null; `closeLabel` is the
  label; Copy hands over `report.text()` and then reads `Copied`, or `Not copied` where it failed; the trace scrolls.
- [ ] See them fail, implement from kortex's `CrashScreen`. Buttons wrap on a narrow phone; the screen keeps clear of the
  system bars (`safeDrawingPadding`).
- [ ] Render light, dark and a 360 dp wide screen to files and look at them. Commit `crash-screen: the screen`.

### Task 4: desktop, and the public entry points

**Files:** `CrashScreens.kt`, `CrashGate.kt`, `jvmMain/*`; stubs answering `Unsupported` in the other source sets, which
tasks 5 to 7 replace. Tests: `jvmTest/RelaunchTest.kt`, `jvmTest/CrashWindowTest.kt` with a child process.

**Produces:**
```kotlin
public expect class CrashScreens { public val isCrashProcess: Boolean
    public fun install(app: CrashApp): EmptyResult<CrashScreenError> }
@Composable public fun CrashGate(content: @Composable () -> Unit)
internal object Installed { val store: ReportStore?; fun set(app: CrashApp, store: ReportStore) }
internal fun relaunchCommand(info: ProcessHandle.Info, commandLine: () -> List<String>?): List<String>?
```

- [ ] `RelaunchTest`: the command and arguments Java gives; the system's command line where Java gives none; null where
  neither does; the environment goes on without `_JPACKAGE_LAUNCHER`.
- [ ] `CrashWindowTest` starts a small app in a child JVM for a throw in composition, in an effect, in `launch`, before
  the first window, and on two threads at once. Each: the report is saved, one crash window shows, the previous handler
  ran, the process lives until a button (a test hook presses it), Restart starts a second run with the same arguments
  after the first has ended, Quit exits with 1. With an unwritable folder the window still shows.
- [ ] `CrashGate` on desktop shows a waiting report in a window of its own and provides the exception factory to `content`.
- [ ] See them fail, implement in the spec's order: first crash only, flush (1 s), save, previous handler, hide windows,
  window. `install` first waits up to 5 s for the process named in the environment.
- [ ] Commit `crash-screen: desktop`.

### Task 5: Android

**Files:** `androidMain/*`. Test: `androidDeviceTest/CrashActivityTest.kt`, and a small app in
`crash-screen/src/androidDeviceTest` or a test-only module, whichever AGP allows.

**Consumes:** `Installed`, `FileReportStore`, `CrashScreen`, `CrashTheme`.

- [ ] Tests on the emulator: a crash on the main thread and on another shows `CrashActivity`; the previous handler ran;
  Restart comes up in a new process after the old one ended, also with a previous handler that takes 4 s;
  `isCrashProcess` is true in `:crash` alone; a report the activity never showed is shown by `CrashGate`.
- [ ] See them fail, implement as in the spike: `:crash`, not exported, out of recents, edge to edge, dark mode.
- [ ] Commit `crash-screen: Android`.

### Task 6: web

**Files:** `webMain/CrashScreens.web.kt`. Test: `webTest/WebCrashBrowserTest.kt`, where the reload is a function handed in.

- [ ] Tests: an `error` and an `unhandledrejection` with an error object are saved with type, message and trace; one
  without an error object is not; `kotlin.` is taken off the type; no reload where a report is waiting; on Node.js
  `install` is `Err(Unsupported)`.
- [ ] See them fail, implement, run in Chromium and Firefox here (WebKit in CI). Commit `crash-screen: web`.

### Task 7: Apple

**Files:** `appleMain/CrashScreens.apple.kt`. Test: `macosTest/CrashHookMacosTest.kt`, which starts itself as a child.

- [ ] Tests: a plain throw and one in `launch` each leave a report and end the process with a failure; the hook that was
  there before ran.
- [ ] Implement: save, previous hook, `terminateWithUnhandledException`. Compiles here; the tests run in macOS CI.
- [ ] Commit `crash-screen: Apple`.

### Task 8: docs and the finish loop

- [ ] `crash-screen/README.md`: the start code for each platform, setup inside `CrashGate` and why, the table of what
  users see, the limits (crashes before `install`, Swift and native crashes, Android's own dialog on a second crash, a
  throw in `Application.onCreate` on new Android versions), private data and `showLog`.
- [ ] Root `README.md`, `todo.md` ticked, a line for the CI of a module without linuxX64 where one is needed.
- [ ] The whole gate on every local target, the three browsers in CI, an emulator run, then the `finish-loop` skill.
