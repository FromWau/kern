# crash-screen

An app that crashes just disappears. With `crash-screen` its user sees what happened instead: the error, where in your
code it was thrown, when that was, the whole stack trace and your last log lines, with buttons to copy the report and to
start the app again. It works in any Compose Multiplatform app, on Android, the desktop, iOS and the web.

```
echo stopped because of a bug

java.lang.IllegalStateException: no track selected
at com.fromwau.echo.player.Queue.next(Queue.kt:42)
on 2027-01-01T23:10:04.512+01:00
+--------------------------------------------+
| the report, to scroll and select           |
+--------------------------------------------+
[ Restart ]  [ Copy report ]  [ Quit ]
```

The report stays on the device. To send crashes somewhere, add a crash reporter: it
[keeps working](#with-a-crash-reporter) beside this.

**Targets:** JVM, Android, js, wasmJs. A release also has macosArm64, iosArm64 and iosSimulatorArm64. Compose has no UI
for any other target.

## Quick start

It takes two steps: `install` before any other setup, and `CrashGate` around your UI. `install` catches crashes.
`CrashGate` shows a report that could not be shown when the app crashed, and then your app.

Describe your app once, in common code:

```kotlin
import com.fromwau.kern.crash.screen.CrashApp
import com.fromwau.kern.crash.screen.CrashScreens
import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.logger.Log
import com.fromwau.kern.result.onError

val echo = CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo")

fun installCrashScreen(crashScreens: CrashScreens) {
    crashScreens.install(echo)
        .onError { error -> Log.tag("App").w(error) { "no crash screen" } }
}
```

`ownPackage` is the package all of your code is under. The report uses it to name the line of the trace to start reading
at: the first one in your code or in a library you added, but not in kern, klap or kortex. Where the exception itself
has no such line, its causes are searched. `CrashApp(..., name = "Echo")` changes what the screen calls your app.

Then start it on each platform. `App()` is your own UI.

### Android

```kotlin
class EchoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val crashScreens = CrashScreens(this)
        if (crashScreens.isCrashProcess) return
        installCrashScreen(crashScreens)
        // The rest of your setup.
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { CrashGate { App() } }
    }
}
```

The screen runs in a process of its own, `:crash`, and Android creates your `Application` there too. Return where
`isCrashProcess` is true, so that setup that crashes cannot take the crash screen with it. The activity comes with the
library's manifest.

### Desktop

```kotlin
fun main() {
    installCrashScreen(CrashScreens())
    application {
        CrashGate {
            Window(onCloseRequest = ::exitApplication) { App() }
        }
    }
}
```

Put `CrashGate` around the windows, not inside one. There it also turns off the error dialog Compose shows for a throw
in a window, which would end the process under the crash window.

A throw that nothing caught counts as a crash on every thread. Without this library the JVM would only end that thread
and your app would go on.

### iOS

```kotlin
fun MainViewController(): UIViewController {
    installCrashScreen(CrashScreens())
    return ComposeUIViewController { CrashGate { App() } }
}
```

### Web

```kotlin
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    installCrashScreen(CrashScreens())
    ComposeViewport { CrashGate { App() } }
}
```

Every error that nothing caught counts as a crash, one from a script you only include as well, such as an analytics one.
Without this library the page would just go on.

## What your user sees

| | When | Buttons |
|---|---|---|
| Android, app on the screen | at once | Restart, Copy report, Quit |
| Android, app in the background, or a crash outside its main process | at the next start | Continue, Copy report |
| Desktop | at once, in a window of its own, with the app's windows hidden | Restart, Copy report, Quit |
| Web | at once: the page loads again and shows the report before your app | Restart, Copy report |
| iOS and native macOS | at the next start | Continue, Copy report |

- A report is saved before anything is shown. If the screen cannot open, or the user leaves it on Android without
  pressing a button, `CrashGate` shows it at the next start.
- Nothing starts again until the user presses a button. Only the web page loads again by itself, once.
- The report is deleted when the user presses Restart, Continue or Quit, or closes the window. On Android, going back
  deletes it only where it was shown at once. From the screen with Continue it leaves the app, and the report shows
  again.
- `CrashGate` shows a waiting report whenever it is composed anew, not only at a start. After a crash outside the main
  process of an Android app that can be a rotation: the report then takes the place of the running app until Continue.
- Where Restart cannot start the app, the report stays for the next start.
- One report is kept. A newer crash replaces it, except on the web, where the first one stays until it was seen.
- On the web, a promise that was rejected because it was cancelled is no crash. Only errors count, so a rejection with a
  plain text is none either.

## Do your setup inside the gate

If setup that runs before `CrashGate` crashes, it crashes again at the next start, before the report can be shown.
On iOS the next start is the only chance to show it. So let as much setup as you can run inside the gate. On Android,
iOS and the web:

```kotlin
private val services by lazy { startServices() }   // yours: opens the database, logs in

@Composable
fun EchoUi() = CrashGate { App(services) }         // startServices() runs here, after the report was seen
```

On the desktop `CrashGate` stays around the windows, as [above](#desktop), and the window holds `App(services)`.

`lazy` keeps it to one run where Android creates your activity again.

## Keep the last log lines

`RecentLog` is a [`kern:logger`](../logger/README.md) sink that keeps the newest entries in memory for the report. Add
it to your logger and pass it to `CrashApp`:

```kotlin
val recentLog = RecentLog(lines = 40)

val echo = CrashApp(
    id = AppId("com", "fromwau", "echo"),
    ownPackage = "com.fromwau.echo",
    recentLog = recentLog,
)

fun setUpLog() {
    Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(recentLog, SinkConfig(level = LogLevel.DEBUG))) }
        .onError { error -> Log.tag("App").w(error) { "no log lines for a crash report" } }
}
```

**Log lines can hold private data**, and a user may paste the report into a public place. `showLog = false` leaves them
out of every report. The message of an exception can hold private data too, and it is always shown.

A report takes at most 256 KiB as text. Of a larger one you get the start of the message, the start of the trace with
its last cause or its end, and the newest log lines. Each cut says what is missing.

Where there is no room to save even that, only your app's name, the type of the crash and its time are saved. The next
start, or the web page that loads again, then shows just those.

The time is when the app crashed, also where the report is shown much later. It reads as in a log line: local time with
its offset from UTC. The zone is the device's where the report is shown, looked up once while your app runs, so a change
of the zone counts from the next start on. Where no time is known, as with no memory left to read the clock, the line is
left out.

## With a crash reporter

Whatever handled crashes before `install` is still called, after the report was saved. A reporter you set up later works
as well, if it calls the handler it found.

- **Android:** the old process gets five seconds to end after the user pressed Restart. Then it is ended, along with a
  reporter that is still sending.
- **Desktop:** the reporter gets two seconds, then the crash window opens. It goes on behind the window until the user
  is done.
- **Web:** the page loads again right after the reporter was told, which can cut off a request it has just started.

## Show the report in your own window

An app that catches its crashes itself can use the two parts alone, without `install`. `reportOf` makes the report and
`CrashScreen` draws it, in the `MaterialTheme` around it:

```kotlin
fun showCrash(thrown: Throwable) {
    val _ = Log.flush(1.seconds)   // or the last log lines can be missing
    val report = echo.reportOf(thrown)

    application {
        Window(onCloseRequest = ::exitApplication, title = "Echo stopped") {
            MaterialTheme {
                CrashScreen(report, onClose = ::exitApplication)
            }
        }
    }
}
```

- Each of `onRestart` and `onClose` adds its button, and there is none where you leave it out. `closeLabel` names the
  closing one, `Quit` by default.
- `onCopy` replaces how the report is copied. It gets the text and returns whether that worked.
- `report.crashedAt` is when `reportOf` was called. If you flush first as above, that is up to a second after the crash;
  `report.copy(crashedAt = ...)` sets your own time.
- `report.text()` is the whole report as plain text, to save or send yourself.
- For a `MaterialTheme` of your own, add Material 3 to your build. It comes along at runtime only.

## What does not work

**Crashes it does not see**

- Crashes before `install`.
- Crashes outside Kotlin: Swift and Objective-C, native code, signals, and a process the system ends, as for memory.
- On the web, errors of scripts from another origin, which the browser hides from the page.

**Everywhere**

- If the app crashes while `CrashGate` shows a report, that report is deleted and the new crash is not saved. Otherwise
  a report that cannot be drawn would stop every start.
- The report names the line to start reading at on the JVM and Android only. Elsewhere look for it in the trace.
- The screen is in English.

**Android**

- After a second crash within a minute or two, Android shows its own "keeps stopping" dialog over the screen.
- If `Application.onCreate` throws, newer Android versions do not let the screen open: it does on Android 11, and not on
  Android 16. An app that always throws there never shows its report, so move that setup
  [inside the gate](#do-your-setup-inside-the-gate).
- If another process of your app crashes while the crash screen is open, its report replaces the saved one, and the
  button the user presses deletes it unseen.
- In a minified app the trace has the shortened names, and the line of your own code can be missing.
- To save a report when the memory is full, each process that calls `install` keeps 2 MB and 1/64 of its heap limit
  back, 10 MB of 512. It counts toward the limit, and a heap dump shows it as one large `byte[]`.
- With the memory full to the last bytes, Android's own code can crash before any handler runs, seen on Android 11. Then
  there is no report.

**Desktop**

- Restart runs the command your app was started with, and there is no Restart button where that is not known. On Windows
  it is known only for a packaged app that was started without arguments, and on macOS it is not known where one of the
  arguments is empty.
- On X11, a copied report is gone once the user presses Quit or Restart, unless a clipboard manager runs.
- Without a display there is no window. The app ends with status 1, and a saved report waits for the next start.
  On a slow disk that end can come up to 15 seconds later, so that the report is still saved.

**Web**

- Where the browser refuses `localStorage`, as it can in a private window, no crash is shown. `install` cannot tell.
- If your app clears `localStorage` when it starts, a report that was not shown yet is lost. If it clears
  `sessionStorage` as well and then crashes, the page loads again without end.
- All tabs of your app share one report. While it waits, a crash in another tab is not saved.
- Copy report works only on a page served over HTTPS or from localhost. Elsewhere the button says `Not copied`, and the
  text can still be selected.
- In a web worker `install` answers `CrashScreenError.Unsupported`, as there is no page.

**Node.js**

- A js or wasmJs program on Node.js cannot load this module, and your own tests there cannot either. Compose draws with
  Skia, which loads only in a browser and ends the program as it starts.

## Add to your build

```kotlin
repositories {
    google()
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:crash-screen:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- `logger`, `dirs`, `result` and Compose's `runtime` and `ui` come along as `api`.
- Needs what [every kern module needs](../README.md#requirements).
