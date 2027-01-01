# crash-screen

The report of a crash, for a Compose Multiplatform app: what was thrown, where in the app's own code, the whole stack
trace and the app's last log lines. `CrashReport.text()` is the report as plain text, and `RecentLog` is the
[`kern:logger`](../logger/README.md) sink that keeps the log lines.

**Targets:** JVM, Android, js, wasmJs. A release also has macosArm64, iosArm64 and iosSimulatorArm64. Compose has no UI
for any other target.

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

Log lines can hold private data. `CrashApp(..., showLog = false)` leaves them out of the report.
