# crash-screen

The report of a crash, for a Compose Multiplatform app: what was thrown, where in the app's own code, the whole stack
trace and the app's last log lines. `CrashReport.text()` is the report as plain text, and `RecentLog` is the
[`kern:logger`](../logger/README.md) sink that keeps the log lines.

**Targets:** JVM, Android, js, wasmJs. A release also has macosArm64, iosArm64 and iosSimulatorArm64. Compose has no UI
for any other target.

**Not on Node.js:** a js or wasmJs program on Node.js cannot load this module. Compose draws with Skia, which loads only
in a browser and ends a program on Node.js as it starts, your own tests there included. Where the module does load but
there is no page to show a report on, as in a web worker, `install` answers `Unsupported`.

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
- Needs what [every kern module needs](../README.md#requirements), with JDK 22 or newer on the JVM.

## Keep the last log lines

```kotlin
val recentLog = RecentLog(lines = 40)
Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(recentLog, SinkConfig(level = LogLevel.DEBUG))) }
    .onError { error -> Log.tag("App").w(error) { "no log lines for a crash report" } }

val app = CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo", recentLog = recentLog)
```

A report takes at most 256 KiB as text. Of a larger one you get the start of the message, the start of the trace with
its last cause, and the newest log lines, and each cut says what is missing.

Log lines can hold private data. `CrashApp(..., showLog = false)` leaves them out of the report.
