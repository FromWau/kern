# kern:crash-screen, design

Status: draft of 2027-01-01, waiting for the owner's approval. Research: `handoff/crashlytics/research.md`.
"Owner" marks what the owner decided, "call" what this design fills in.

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
- Crashes outside Kotlin: Swift, signals, native code, a process killed by the system. No hook sees them.
- Keeping an app running after a crash.
- Web, in the first version (call). The screen would work there and no app needs it yet; a `todo.md` item.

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
// Android, in Application.onCreate, before any other setup. Elsewhere CrashScreens() at the start of main.
val crashScreens = CrashScreens(this)
if (crashScreens.isCrashProcess) return          // this process only shows the screen: skip the app's setup
crashScreens.install(CrashApp(name = "echo", ownPackage = "com.fromwau.echo"))

// The root of the app, on every platform: a saved report comes first, then the app.
CrashGate { App() }

// Optional: the last log lines in the report.
val recentLog = RecentLog()
Log.add(recentLog)                               // and CrashApp(..., recentLog = recentLog)
```

## API (commonMain)

```kotlin
public data class CrashReport(app, type, message?, where?, trace, recentLog) { public fun text(): String }

@Composable
public fun CrashScreen(
    report: CrashReport,
    modifier: Modifier = Modifier,
    onRestart: (() -> Unit)? = null,             // no button where null
    onClose: (() -> Unit)? = null,
    closeLabel: String = "Quit",
    onCopy: (suspend (String) -> Boolean)? = null, // null copies through Compose's clipboard; kortex passes its own
)

public class CrashApp(name: String, ownPackage: String, recentLog: RecentLog? = null, showLog: Boolean = true)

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

## What the user sees

```
echo stopped because of a bug

IllegalStateException: no track selected
at com.fromwau.echo.player.Queue.next(Queue.kt:42)
+--------------------------------------------+
| the trace, then the last log lines,        |
| scrollable and selectable                  |
+--------------------------------------------+
[ Restart ]  [ Copy report ]  [ Quit ]
```

| | When | Buttons |
|---|---|---|
| Android, app visible | at once, in `:crash` | Restart, Copy, Quit |
| Android, app not visible | at the next start, by `CrashGate` | Continue, Copy |
| Desktop | at once, in a new window | Restart, Copy, Quit |
| iOS and native macOS | at the next start, by `CrashGate` | Continue, Copy |

## What happens at a crash

1. Flush the logger, for at most a second (call).
2. Build the report and save it: one file, the newest crash wins. It goes to app-private storage without backup on
   Android (`noBackupFilesDir`), Application Support on Apple, the state directory of `kern:dirs` on desktop.
3. Show it, by platform:
   - **Android:** start the activity, which reads the file, then call the previous handler. That one ends the process
     and lets Crashlytics or Sentry record the crash. Restart starts the app's launch intent and ends `:crash`.
   - **Desktop:** call the previous handler, close the app's windows, open the crash window. Restart starts the app's
     own command again and exits with 0; where the command is unknown there is no Restart button. Quit exits with 1.
   - **Apple:** call the previous hook; the process ends as it would have.
4. The file is deleted once the user pressed a button or closed the screen, not before.

A throw on any thread that nothing caught counts as a crash, on desktop too, where the JVM would only end that thread
(call: the same rule as Android's, so no bug stays hidden).

A crash inside `:crash`, in the crash window or in `CrashGate` is not caught again: the system's default applies, and no
second screen opens. Nothing restarts without a button, so there is no loop.

## Constraints

- Targets: Android (minSdk 26), JVM, iosArm64, iosSimulatorArm64, macosArm64: what Compose Multiplatform 1.12.0
  publishes, less web.
- Compose Multiplatform 1.12.0, kortex's version (call). echo (1.11.1) and Enigma (1.10.0) get raised to it.
- kern's rules: explicit API, no throwing, public API in `commonMain`, `checkTestNames`.
- `where`, the first frame of the app's own code, is null on Apple, whose traces have no structured frames.

## Shown first, before the rest is built

Two things rest on reading and not on a run. A throwaway build answers them on the emulator and here:

1. Android: does the system's own crash dialog cover the screen, and does the activity start in time on API 30 and newer?
2. Desktop: can a Gradle run and a packaged app each start themselves again? Java may not know its own arguments.

## Tests

- Common: the report's text, the saved file read back (also a broken one), the gate's choice, the screen's buttons.
- Android on the emulator: a real crash in a small test app, the screen, Restart, the previous handler called.
- JVM: a child process that crashes, its saved report, its exit status.
- Apple, in CI: a child process that ends through the hook and leaves a report.

## Left to the builder

File format, package layout, how the recent lines are kept, the exact layout and spacing, names of internal types.

## Afterwards, outside kern

echo and Enigma add it; kortex replaces its own copies. Those are items of their repositories.
