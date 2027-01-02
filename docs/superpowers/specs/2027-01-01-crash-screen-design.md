# kern:crash-screen, design

Status: approved by the owner on 2027-01-01, after an independent check. Research: `handoff/crashlytics/research.md`.
"Owner" marks what the owner decided, "call" what this design fills in. Brought in line with the code the same day.

## Intent

When an app crashes, its user sees a screen with the crash log and a restart button, where today the app just
disappears (owner). One Compose screen for every app; first users are echo and Enigma (Android, iOS, desktop, neither
handles a crash today) and kortex, whose Linux-only `kortex-crash-window` is the model.

## Goals

- `CrashScreen` is a public composable, so kortex shows it in a window of its own (owner).
- A ready-made wrapper for normal apps: a line at start, and the crash is caught, saved and shown (owner).
- The report is saved before anything is shown, so a screen that cannot be shown now is shown at the next start.
- Crash reporters keep working: the handler that was there before is still called.

## Not goals

- Sending reports anywhere. That is `logger-sentry`, and Crashlytics later.
- Crashes before `install`, and crashes outside Kotlin: Swift, signals, native code, a process killed by the system.
  No hook sees them.
- Keeping an app running after a crash.

It would be a failure if the screen hid a crash from a crash reporter, or if an app crashed and restarted in a loop
without the user pressing a button.

## Approaches

Where it lives: **one module in kern** (owner, over two modules or a library of its own). kern gets its first Compose
module; only apps that add it get Compose.

How Android shows it: an **Activity in a process of its own**, `:crash`. A Fragment or a composable in the running app
lives in what just crashed.

How desktop shows it: **a window in the same process**, as kortex does (call). A second process for the screen would
survive more, but a packaged app carries no `java` command to start one with a different main. Where the window fails,
the saved report is shown at the next start.

## What an app writes

```kotlin
// 1. Before any other setup: Android's Application.onCreate, main() on desktop, the top of MainViewController() on iOS.
val crashScreens = CrashScreens(this)            // the Context on Android; CrashScreens() elsewhere
if (crashScreens.isCrashProcess) return          // Android only: this process just shows the screen, skip the setup
crashScreens.install(CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo"))
    .onError { error -> log.w(error) { "no crash screen" } }

// 2. Around the app: a saved report comes first, then the app.
CrashGate { App() }                                          // Android, iOS and web
application { CrashGate { Window(::exitApplication) { App() } } }   // desktop: around the windows, not inside one

// 3. Optional: the last log lines in the report, passed as CrashApp(..., recentLog = recentLog).
val recentLog = RecentLog()
Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(recentLog, SinkConfig(level = LogLevel.DEBUG))) }
```

Setup that runs inside `CrashGate`, such as starting Koin, runs only after a saved report was shown. So an app that
crashes in its setup still shows its report at the next start, where setup before the gate would crash again first. The
README recommends it, for iOS above all, where the gate is the only way to the screen.

## API (commonMain)

```kotlin
public data class CrashReport(app, type, message?, where?, crashedAt?, trace, recentLog) { public fun text(): String }

@Composable
public fun CrashScreen(
    report: CrashReport,
    modifier: Modifier = Modifier,
    onRestart: (() -> Unit)? = null,             // no button where null
    onClose: (() -> Unit)? = null,
    closeLabel: String = "Quit",
    onCopy: (suspend (String) -> Boolean)? = null, // null copies to the system's clipboard; kortex passes its own
)

public class CrashApp(
    id: AppId,                                   // kern:dirs: names the folder of the saved report
    ownPackage: String,
    name: String = id.application,               // what the screen calls the app
    recentLog: RecentLog? = null,
    showLog: Boolean = true,
)

public fun CrashApp.reportOf(thrown: Throwable): CrashReport   // for an app that shows CrashScreen itself

public expect class CrashScreens {               // Android's takes a Context, as BaseDirsFactory does
    public val isCrashProcess: Boolean           // false everywhere but in Android's :crash process
    public fun install(app: CrashApp): EmptyResult<CrashScreenError>
}

@Composable
public fun CrashGate(content: @Composable () -> Unit)

public class RecentLog(lines: Int = 40) : LogSink
```

- `CrashScreen` draws in the `MaterialTheme` around it. The wrapper uses a plain theme of its own, light and dark, as
  the app's may be what crashed.
- Errors are typed (`CrashScreenError`, for example no place to save a report). Nothing throws. Where `install` fails,
  nothing is installed.
- A second `install` replaces the first. `CrashGate` without an `install` shows `content`.
- `showLog = false` leaves the log lines out of the report altogether, for apps other people use. The default shows
  everything (proposed to the owner, no objection).
- Labels are English in the first version (call).
- `reportOf` is public because kortex shows the screen in a window of its own and needs the report for it. It does not
  flush the logger; the caller does.
- `crashedAt` is an `Instant`, taken once when the crash is caught, before the log is flushed. The public `reportOf`
  takes the time of its call, as it does not know when the app caught the crash. The text and the screen show it as a
  `LogFormat.TEXT` line does, in the local zone, looked up once per process. It is null where the clock could not be
  read or the saved time is broken, and its line is then left out.
- A report takes at most 256 KiB as text, and every part is cut, not only the trace: a message or a log line can be of
  any length. Each cut says what is missing.
- `CrashScreenError` is a `ResultError`: `NoFolder(cause)` or `Unsupported`.

## What the user sees

```
echo stopped because of a bug

IllegalStateException: no track selected
at com.fromwau.echo.player.Queue.next(Queue.kt:42)
on 2027-01-01T23:10:04.512+01:00
+--------------------------------------------+
| the trace, then the last log lines,        |
| scrollable and selectable                  |
+--------------------------------------------+
[ Restart ]  [ Copy report ]  [ Quit ]
```

| | When | Buttons |
|---|---|---|
| Android, app visible | at once, in `:crash` | Restart, Copy, Quit |
| Android, app not visible, or a crash outside the main process | at the next start, by `CrashGate` | Continue, Copy |
| Desktop | at once, in a new window | Restart, Copy, Quit |
| Web | at once: the page loads again and `CrashGate` shows the report | Restart, Copy |
| iOS and native macOS | at the next start, by `CrashGate` | Continue, Copy |

## What happens at a crash

1. Flush the logger, for at most a second (call).
2. Build the report and save it: one file, the newest crash wins, but on web the first one that waits stays. It goes to
   app-private storage without backup on Android (`noBackupFilesDir/kern-crash-screen`, as `:crash` does not know the
   app's id), Application Support on Apple, the state directory of `kern:dirs` on desktop. The desktop saves
   by `java.nio`, as `kern:fs` has no files on the JVM on Windows; Android and Apple save by `kern:fs`. Where the report
   cannot be built, as on a full heap, a bare one with the app's name and the crash's type takes its place. The bare one
   is also saved where the full one does not fit. A screen that opens at once still shows the full one, but the next
   start, or the web page that loads again, shows only the app and the type.
3. Show it, by platform:
   - **Android:** start the activity, which reads the file, then call the previous handler. That one ends the process
     and lets Crashlytics or Sentry record the crash. Restart starts the app's launch intent and finishes the activity.
     `:crash` is left to Android: ending it could take the screen of a new crash with it. The activity opens only for a
     crash in the app's main process, as it takes over the app's task. Another process only saves the report. A screen
     the user left closes, and `CrashGate` shows its report at the next start.
   - **Desktop:** call the previous handler, which gets two seconds and then goes on behind the window. Hide the app's
     windows and open the crash window. Hide, not close: Compose's `application()` ends the process once its last window
     is gone. Restart starts the app's own command again and exits with 0; where the command is unknown there is no
     Restart button. Quit exits with 1.
   - **Apple:** call the previous hook, then `terminateWithUnhandledException`. A hook that only returns would keep the
     app running after a throw in a coroutine, which ends it without a hook.
   - **Web (JS and Wasm):** save the report in `localStorage` and load the page again, where `CrashGate` shows it before
     the app. The key carries the app's id, as all apps of one origin share the storage. Restart then starts the app in
     that fresh page. Drawing over the crashed page would rest on a Compose that may be what broke. Where a report is
     still waiting to be shown, a new crash is not saved, since it is often a consequence of the first, and the page is
     not loaded again. So an app that crashes in its setup cannot loop. A mark in `sessionStorage` allows one reload
     until the user dismissed the report, for an app that clears `localStorage` in its setup. One that clears both can
     still loop.
4. The file is deleted once the user pressed Restart, Continue or Quit, or closed the window, not before. Where Restart
   cannot start the app, the report stays.

**Compose's own error dialog (desktop).** By default Compose shows a dialog of its own for a throw in a window and then
asks that window to close, which can end the process under the crash window. `CrashGate` provides
`LocalWindowExceptionHandlerFactory` instead, which is why it goes around the windows.

**Restart waits for the old process (Android and desktop).** The new process gets the old one's id, and the app starts
once that one is gone, or after five seconds (call). On Android the old process is ended then, which cuts off a crash
reporter that needs longer: the user pressed Restart, and an app started in the dying process would be lost.
Without the wait the app could meet a lock the old one still holds, as echo's control lockfile, or on Android be started
in the process that is about to end.

On web a crash is an `error` or `unhandledrejection` event of the page that carries an error object. Uncaught throws of
coroutines arrive there too (`reportError`, kotlinx.coroutines 1.11.0). The report takes its type, message and trace
from that object, or from the Kotlin exception behind it, causes included. An unhandled rejection with a
`CancellationException` or an `AbortError` is no crash, as a cancelled coroutine is none in Kotlin.

A throw on any thread that nothing caught counts as a crash, on desktop too, where the JVM would only end that thread
(call: the same rule as Android's, so no bug stays hidden).

A crash inside `:crash` or in the crash window is not caught again: the system's default applies, and no second screen
opens. Nothing restarts without a button, so there is no loop.

A crash while `CrashGate` shows a saved report deletes that report and saves nothing, on every platform. Then the
previous handler is called as always, with no second screen and no reload. Otherwise a report whose drawing throws would
stop every start.

## Constraints

- Targets: every one Compose Multiplatform 1.12.0 publishes its UI for: Android (minSdk 26), JVM, iosArm64,
  iosSimulatorArm64, macosArm64, js, wasmJs (owner: web is in). The reason goes beside the target list: linuxX64,
  linuxArm64, mingwX64, tvOS, watchOS and wasmWasi have no Compose UI to draw the screen with. Linux and Windows desktop
  apps are covered by the JVM target.
- A program on Node.js cannot load the module, as Compose's Skia ends it at start. Where the module loads without a
  page, as in a web worker, `install` answers a typed `Unsupported`, as kern's other modules do.
- Compose Multiplatform 1.12.0 and Material 3 1.9.0, kortex's versions (call). echo (1.11.1) and Enigma (1.10.0) get
  raised to that Compose.
- kern's rules: explicit API, no throwing, public API in `commonMain`, `checkTestNames`.
- `where`, the first frame of the app's own code, is null on Apple and the web, whose traces have no structured
  frames.

## Shown by a throwaway build (2027-01-01)

Code in `handoff/crash-screen/spike`. Run on Android 11 and 16 (emulator), a packaged and a plain Java desktop app on
Linux, and JS and Wasm in Chromium and Firefox. Not run: Apple, Windows, WebKit.

**Android**
- The activity in `:crash` shows in 10 of 10 first crashes, on the main thread and on another, without any wait, also
  with a previous handler that takes 4 seconds.
- Restart has to wait for the old process. Without that the app was started in the dying process and died with it.
- A second crash within Android's crash interval (1 minute on Android 11, 2 on 16) brings the system's "keeps stopping"
  dialog, once, over the screen. It comes from the previous handler, which crash reporters need, so it stays.
- A throw in `Application.onCreate` shows at once on Android 11. Android 16 blocks that start, as it does for an app
  that is not visible. An app whose `onCreate` throws every time therefore never shows its report there: a limit, in the
  README, with the advice to set up inside `CrashGate`.

**Desktop**
- With Compose's own exception dialog in place the process ended under the crash window; with the factory replaced the
  window stayed, for a throw in composition, in an effect, in a coroutine and in the first composition.
- Restart works for the packaged app and for `java -cp`, each with its own arguments:
  - the command is `ProcessHandle.current().info()`. Java gives no arguments where the command line is long, as with a
    Gradle class path; on Linux `/proc/self/cmdline` has them. Where neither does, there is no Restart button.
  - `_JPACKAGE_LAUNCHER` must be taken out of the new process's environment, or a packaged app does not start.
  - a packaged app has no `java.management`, so nothing may use `ManagementFactory`.
- A throw in the crash window reached the handler again and looped, so the handler takes the first crash only.

**Web**
- All six kinds of throw (main, timer, first composition, later composition, effect, `launch`) arrive once, as an
  `Error` with type, message and trace, from JS and from Wasm. Some come as `error`, some as `unhandledrejection`.
- The type is `IllegalStateException` or `kotlin.IllegalStateException`, by the way it came.

## Tests

- Common: the report's text, the saved file read back (also a broken one), the gate's choice, the screen's buttons.
- Android on the emulator: a real crash in a small test app, the screen, Restart, the previous handler called.
- JVM: a child process that crashes, its saved report, its exit status.
- JVM: a throw in a Compose window shows no dialog of Compose's, and the process lives until a button is pressed.
- Web, in Chromium, Firefox and WebKit: a throw is saved, the loaded page shows it, a crash in setup does not loop.
- Apple, in CI: a child process ends through the hook and leaves a report, for a plain throw and for one in `launch`.

## Left to the builder

File format, package layout, how the recent lines are kept, the exact layout and spacing, names of internal types.

## Afterwards, outside kern

echo and Enigma add it; kortex replaces its own copies. Those are items of their repositories.
