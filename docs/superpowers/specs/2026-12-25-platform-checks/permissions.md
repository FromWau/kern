# Module check: `permissions` and `permissions-test`

State read on 2026-12-25 from `dev`. Nothing in the kern tree was changed and no Gradle was run. "Run here" means a
probe on this Arch machine. Nothing about Apple or Windows could be run here.

Grounding tags: **[2, run]** two sources and run here; **[2]** two sources, not runnable here; **[1]** one source;
**[open]** not settled, needs the named check.

## Earlier decisions that bind this

- Owner, 176 Q3 A: a target is left out only where nothing in the module can work there; the rest answers `Unsupported`.
- Owner, 176 Q6: "all gaps on all platform"; `permissions` on iOS, tvOS, watchOS and the web is its step 7. WASI is
  named in the same item as missing.
- `~/.claude/skills/kmp/references/default-targets.md`: "Never enable a target by sharing an `actual` that would lie
  there ... iOS asks the user, so iOS needs an actual of its own".
- `docs/superpowers/specs/2026-12-12-fs-web-design.md:107` put `permissions` on the web out of that design's scope, as
  "its own item later". No spec or decision about the module itself exists beyond its KDoc and docs.

## 1. Targets

`permissions-test` is common code only (`FakePermissions`: coroutines, stdlib atomics), so it can have every target
that `permissions` has, with no source change. Its verdict on each row is that of `permissions`, apart from its runtime,
which has no platform part. The table is for `permissions`.

| Target | Today | Possible | Verdict |
|---|---|---|---|
| jvm, Linux | works: the app's own prompt, answer kept in `permissions.json` | same | done |
| jvm, macOS | built. Asks, but cannot remember: the record's write answers `Unsupported(NotLinux)`, so `Always` acts as `Once` and `Deny` is asked again | remember, once `fs` works there | **gap**, closed by 176 step 3 (`fs` on the JVM off Linux); then only the test filter goes |
| jvm, Windows | same as macOS | same | **gap**, same step |
| android | works: Android's dialog | same | done. Its tests on the emulator run the common ones only; the dialog rules are host tests |
| linuxX64, linuxArm64 | works | same | done |
| mingwX64 | works | same | done, see "Windows" below |
| macosArm64 | works by the app's prompt alone; answers `Granted.Fully` though macOS may have said no | ask macOS for camera, photos and notifications | **gap at run time**, see "macOS" |
| iosArm64, iosSimulatorArm64 | not built (`kern.iosTargets=false`) | all seven permissions, one by one below | **gap** |
| tvosArm64, tvosSimulatorArm64 | not built | camera (tvOS 17+), photos, notifications, network; rest `Unsupported` | **gap** |
| watchosArm64, watchosSimulatorArm64, watchosDeviceArm64 | not built | notifications, heart rate, activity, sensors, network; camera and photos `Unsupported` | **gap** |
| js, wasmJs in a browser | not built | camera, notifications, sensors, network; rest `Unsupported` | **gap** |
| js, wasmJs on Node.js | not built | exactly the desktop rules: own prompt, record through `fs` | **gap** |
| wasmWasi | not built | exactly the desktop rules: a WASI program has a terminal to ask in and a pre-opened folder to remember in | **gap** |

No target is left out.

### Dependencies

Nothing blocks. `result`, `dirs`, `fs`, `path`, `fs-test`, `result-test` and `test-support` already build web and WASI,
and tvOS and watchOS for `dirs`, `fs` and `fs-test` came with 176 step 1 (compiled, not yet run in the macOS CI). The Apple
device code needs none of `dirs` or `fs`, since iOS keeps the answer itself. atomicfu 0.33.0, coroutines 1.11.0 and
serialization-json 1.13.0 all have a `wasm-wasi` klib in the local Gradle cache.

## 2. What each permission is on each platform

### Apple

Which class exists where was read from the Kotlin/Native 2.5.0 klibs with `klib dump-metadata`, and from the
availability lists in Apple's documentation. The two agree. **[2]**

| kern | iOS | tvOS | watchOS | Info.plist key |
|---|---|---|---|---|
| `Camera` | `AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)`, `requestAccessForMediaType` | same, from tvOS 17 | none: `AVCaptureDevice` is not in the binding, `Unsupported` | `NSCameraUsageDescription` |
| `PhotosAndVideos` | `PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelReadWrite)`, `requestAuthorizationForAccessLevel` | same | no Photos framework, `Unsupported` | `NSPhotoLibraryUsageDescription` |
| `Notifications` | `UNUserNotificationCenter.getNotificationSettingsWithCompletionHandler`, `requestAuthorizationWithOptions` | same | same | none |
| `ActivityRecognition` | `CMMotionActivityManager.authorizationStatus()`; no request call exists, so `queryActivityStartingFromDate` brings the dialog | no CoreMotion, `Unsupported` | as iOS | `NSMotionUsageDescription` |
| `BodySensors` | HealthKit: `requestAuthorizationToShareTypes(null, {HeartRate})` after `isHealthDataAvailable()` | no HealthKit, `Unsupported` | as iOS | `NSHealthShareUsageDescription`, and the HealthKit entitlement |
| `Sensors` | `CMMotionManager` asks nothing: granted | no CoreMotion, `Unsupported` | granted | none |
| `Network` | reads granted, no dialog | granted | granted | none |

- `Sensors`: Apple's page for `NSMotionUsageDescription` lists `CMSensorRecorder`, `CMPedometer`,
  `CMMotionActivityManager` and `CMMovementDisorderManager`, not `CMMotionManager`, and that class's page asks for no key.
  That no dialog ever shows is inferred from these two pages. **[2]**
- `Network`: the precedent is kern's own on Android: `INTERNET` reads granted even with GrapheneOS's toggle off, and the
  network call's own error tells. iOS's per-app mobile data switch and the local network prompt
  (`NSLocalNetworkUsageDescription`) are treated the same way.

**A missing key ends the app.** Apple says so for camera ("raises an exception"), motion ("your app will crash") and
health ("your app will crash"), and Apple's general page says a missing purpose string "might cause your app to crash".
Kotlin cannot catch it. kern never throws, so before each ask kern reads
`NSBundle.mainBundle.objectForInfoDictionaryKey(key)` and answers a typed error when it is missing or blank. **[2]**
Not settled: Apple's page for the photos key lists iOS and macOS, not tvOS. Treat the key as needed there too; check on
the tvOS simulator. **[open]**

**A process without a bundle crashes on notifications.** `currentNotificationCenter()` throws
"bundleProxyForCurrentProcess is nil" in a bare executable (several Apple forum threads, a cacao issue; I read them
through a search summary, not page by page). A Kotlin test binary is a bare executable: the Gradle plugin starts it with
`simctl spawn`. So kern checks `NSBundle.mainBundle.bundleIdentifier` first. **[1 plus source of the plugin]**

**The states.**

| Apple's state | kern's answer | why |
|---|---|---|
| not determined | null; `request` shows the dialog | |
| authorized | `Fully` | |
| denied | `OnlyInSettings`, also for the very first no | the dialog never returns: Apple says the system "doesn't prompt again" for protected resources, and later notification requests "don't prompt the person" |
| restricted (parental controls, a managed phone) | `OnlyInSettings` | no dialog can help. moko-permissions reads it as granted, which is wrong by Apple's own description |
| photos `limited` | `Partly` | the case `Partly` was made for. moko throws on it |
| notifications `provisional` | `Partly` | delivered quietly only; kern itself never asks for provisional |
| notifications `ephemeral` (App Clip) | `Fully` | |

`Denied` therefore hardly occurs on Apple. A second request with `Partly` held cannot reopen the photo dialog, so it
answers `Ok(Partly)` at once; `presentLimitedLibraryPicker` needs a view controller and stays the app's call. The docs
sentence "one held in part asks again" becomes Android's alone.

**The heart rate answer is hidden.** Apple: "your app doesn't know whether someone granted or denied permission to read
data from HealthKit". `authorizationStatusForType` is about writing only. kern can know "never asked" and "was asked"
(`getRequestStatusForAuthorization`), no more. See owner question 2. **[2, two Apple pages]**

**`openSettings`**: iOS and tvOS open `UIApplicationOpenSettingsURLString` on the main thread. watchOS has no settings
link: `openSystemURL` is for calls and messages, so `NoSettingsPage`. An app extension has no `UIApplication` to use:
`NoSettingsPage` too (tell by the bundle path ending in `.appex`).

**`grants`** reads again after each dialog and on `UIApplicationDidBecomeActiveNotification`, on watchOS
`WKApplicationDidBecomeActiveNotification` (watchOS 7, below Kotlin's minimum of 8). Developers report that iOS kills an
app whose privacy switch is changed while it is in the background, so for camera and photos the app usually restarts.
Forum posts only, no Apple page found. **[1]**

**32-bit watch**: on `watchosArm64` the status enums are `Int` and options `UInt`, on the others `Long` and `ULong`, so
shared watch and iOS code compares with the named constants and never writes a literal.

**tvOS 15 and 16**: Kotlin 2.5.0's minimum is tvOS 15 and `AVCaptureDevice` came in 17. The compiler refers to the class
by its symbol (`ObjCDataGenerator.genClassRef`), so an app that uses it may fail to start on tvOS 15 or 16. I could not
confirm whether that link is weak. Look the class up with `NSClassFromString` first, and check by linking on a Mac. **[open]**

### The App Store shapes the API

The App Store rejects an upload whose code refers to a protected API without its key (ITMS-90683; Apple's page "Requesting
access to protected resources" quotes it: "Your app's code references one or more APIs that access sensitive user data").
A single `when (permission)` over all seven would refer to camera, photos, motion and health in every app that uses kern,
so an app that only posts notifications would need four texts it has no use for, and would carry HealthKit.

moko-permissions splits into one artifact per permission, and Flutter's permission_handler compiles each out unless
switched on. kern does not need more modules: Kotlin/Native's optimized build drops code nobody reaches, and links only the
Apple frameworks that generated code uses (`DCEPhase` and `DependenciesTracker` in the 2.5.0 compiler source). So the app
names what it asks for, as it does in the Android manifest: **[2 for the rule, the dropping is read from source; prove it
with `nm` on a release framework in the macOS job]**

```kotlin
// iosMain
single { SystemPermissions(AppleAccess.Camera, AppleAccess.Notifications) } bind Permissions::class
```

- `AppleAccess` is an interface with one object per kern permission: the `Permission`, its key, `status()` and `ask()`.
  An app implements it for a permission of its own, such as `Contacts`, which `androidNames` cannot express for Apple.
- A permission not named answers the same typed error as a missing key.

### Two new `NotGranted` answers

- `Unsupported`: this platform has no such thing (heart rate on tvOS, photos on watchOS, no camera in this computer).
- `NotDeclared`: your app did not declare it: not named, no Info.plist key, no bundle, no HealthKit entitlement.

Android's undeclared permission keeps its documented answer (`Denied`, then `OnlyInSettings`); it could move to
`NotDeclared` later, since `PackageInfo.requestedPermissions` tells. `RequiringError.deciding` ranks `Unsupported`,
`NotDeclared`, `OnlyInSettings`, `NoActivity`, `Denied`. Every exhaustive `when` over `NotGranted` breaks, which is
fine before 1.0.

### Browser

Support from MDN's compatibility data; the Firefox 162 and Playwright Chromium rows were run here, headless.

| kern | read | ask | engines |
|---|---|---|---|
| `Camera` | `permissions.query({name:'camera'})` | `getUserMedia({video:true})`, then stop every track | query: Chrome 64, Firefox 132, Safari 16. **[2, run]** except Safari |
| `Notifications` | `permissions.query({name:'notifications'})` | `Notification.requestPermission()` | Chrome, Firefox, Safari 16.4; on iPhones since iOS 16.4, partial **[2, run]** except Safari |
| `Sensors` | `query('accelerometer')` in Chrome only; Firefox throws `TypeError` | `DeviceMotionEvent.requestPermission()` where that function exists: Safari on iOS 14.5, Chrome 152; elsewhere granted | **[2, run]** except Safari |
| `Network` | granted | none | |
| `PhotosAndVideos`, `BodySensors`, `ActivityRecognition` | none | none: `Unsupported`. Photos come through a file picker, which asks nothing | |

- `Permissions.request()` was never shipped (behind a flag in Chrome only), so each ask is the feature's own call.
- Answer after an ask: success is `Ok(Fully)` even when the query still says `prompt` (seen in Chromium: an allow for
  this time only, like `Consent.Once`). Failure: query says `denied` gives `OnlyInSettings`; still `prompt` gives
  `Denied`. `NotFoundError` (no camera, seen in both) gives `Unsupported`.
- Do not read `Notification.permission`: headless Chromium said `denied` there while the query said `prompt`.
- Browsers want a click for a notification request. Without one, Firefox and headless Chromium answered `default` at
  once and showed nothing, so kern answers `Denied`, and the docs say to call `request` from a click handler. The `Asks`
  queue runs its work on another dispatch; whether a click still counts after that must be tested in WebKit. **[open]**
- A page not on HTTPS or localhost has no `mediaDevices`: `Unsupported`.
- `grants` follows `PermissionStatus.onchange`. `openSettings` answers `NoSettingsPage`: no page may open browser settings.

### Node.js and WASI

The desktop actual works as it is: `dirs`, `fs` (read, `stamp`, write with `unchangedSince`, tested in common) and the
prompt. Node has no `navigator.permissions` and no `Notification` (run here, Node 26). The one missing piece is
`Dispatchers.IO`, which JS, Wasm and WASI do not have: use an internal expect, as `terminal-coroutines` does.

JS and wasmJs are one artifact for Node and browsers, so their `SystemPermissions` picks by kern `host`'s `isNode()`:

```kotlin
SystemPermissions(node = { NodePrompt(dirs, ask, settings) })   // a page never calls the lambda
```

A page has no home folder, so `BaseDirs.current()` fails there, which is why `dirs` cannot be a plain argument. Without
`node`, Node.js answers `Unsupported`.

### macOS: today's answer is wrong for a macOS app

macOS asks for camera (10.14), photos (10.14) and notifications (10.14) itself. **[2]** Today `request(Camera)` answers
`Granted.Fully` from kern's record even after the user said no in macOS's dialog or switched it off in System Settings,
and the user is asked twice. `docs/desktop.md` admits half of it ("macOS itself may still ask the first time"). The
bindings have `AVCaptureDevice`, `PHPhotoLibrary` and `UNUserNotificationCenter` for `macosArm64`, so the iOS code works.
They have no `CMMotionActivityManager` and no HealthKit.

It must not replace the prompt for everyone: a command-line program has no bundle, and macOS judges the terminal that
started it. The list settles it without a question: macOS takes `system = listOf(AppleAccess.Camera)` beside `ask`; what is
listed goes to macOS, the rest to the app's prompt. An empty list is today's behaviour.

A JVM app on macOS has the same problem. Reaching Objective-C from the JVM needs FFM code kern has nowhere yet, with a
block for each completion. That is a separate, later item, after 176 step 3.

### Windows and Linux: today's answer stands

- Windows: Microsoft's support page: desktop apps share one switch, which "can't be changed at an individual desktop app
  level", and they "might still be able to access the camera or microphone even when these settings are turned off". So
  Windows does not ask per app, and the app's prompt is right. The call's own error covers the switch.
- That is changing: a Microsoft post of 23 September 2026 has per-app camera, microphone and location controls in the
  Insider Experimental channel, where "newly installed apps will ask the first time". No date for everybody. Revisit when
  it ships. `AppCapability.CheckAccess` is the API to try, but its page does not say it works for unpackaged programs.
- Linux: a Flatpak app gets the camera through `org.freedesktop.portal.Camera`. Not a missing target; a possible later item.

## 3. How each part is built

| Step | Files and source sets | Mirrors | Lines (code + tests) |
|---|---|---|---|
| New answers and `suspend granted` | `Permissions.kt`, `Requiring.kt`, `FakePermissions.kt`, docs | | 60 + 60 |
| Prompt rules to all but Android, Apple devices | rename `jvmNativeMain` to `promptMain`; `linuxMain`, `mingwMain`, `macosMain`, `jvmMain`, `webMain`, `wasmWasiMain` depend on it, no longer `nativeMain`. `Dispatchers.IO` behind an expect | `withoutContextMain` in `dirs` | 80 + 40 |
| Apple devices | `appleMain`: `AppleAccess`, `ApplePermissions` (rules, with the system calls passed in). `appleDeviceMain`: `SystemPermissions`, settings, foreground. CoreMotion and HealthKit in a set for iOS and watchOS, camera and photos in one for iOS, tvOS and macOS | `AndroidPermissions`, whose system calls are constructor parameters | 380 + 350 |
| macOS asks macOS | `macosMain`: the prompt with the `system` list in front | | 60 + 60 |
| Browser | `webMain`: `BrowserPermissions`, a `js(...)` call for each row above | `Node.kt` in `host`, `BaseDirsFactory.web.kt` | 220 + 200 |
| `permissions-test` | build file only, the same targets | | 10 |

Build: delete `kern.iosTargets=false` from both `gradle.properties`. No other module sets it, so the switch goes from
`kern-module.gradle.kts` too. Add `kernWebTargets()` and `appleDeviceSourceSet()`. No cinterop is needed, so Linux still
compiles the Apple klibs. Correct the README target lines (both modules, and the root README's list).

`Asks` is common already and stays the one queue on every platform.

## 4. How CI tests it

No dialog needs a tap for most of it, because the rules get the system calls passed in, as Android's do.

| What | Job and runner | How |
|---|---|---|
| Apple rules: each state, the key check, sharing, order | `ios`, `tvos`, `watchos`, `macos-arm64`, on `macos-26` | fakes in `appleTest`; run in the existing `...SimulatorArm64Test` tasks |
| Real calls do not crash | same | the test binary has no bundle, so every real `request` must answer `NotDeclared`: a true test of the guards |
| Real grants | new step in `ios` | a small `.app`: a Kotlin executable and a hand-written Info.plist, then `simctl install`, `simctl privacy <device> grant photos <id>`, `simctl launch --console`. No Xcode project |
| Device targets | same jobs | linked only, 176 Q1 A |
| Prompt rules on Node and WASI | `node-*`, `wasmtime-*`, all three OSes | `SystemPermissionsJvmNativeTest` (424 lines) moves to `promptTest` as it is |
| Browser | `browsers-x64`, each engine | plain run gives the `prompt` state in all; grants differ by engine, below |
| JVM off Linux | `jvm` in macOS and Windows | after `fs`: drop the `LinuxOnlyJvmTest` filter |

- `simctl privacy` knows photos, photos-add, motion, microphone, contacts, location and others, but **not camera, not
  notifications, not health** (node-simctl's list, written from Apple's help text; confirm with
  `xcrun simctl help privacy`). Those three keep their real dialog untested in CI. **[1]** Whether it works on tvOS and
  watchOS simulators is not known. **[open]**
- Kotlin's Playwright DSL has `launchArgs` and `browserDataDir`, but no way to call `grantPermissions` (read in the 2.5.0
  plugin source). What works without it, run here:
  - Chromium: `--use-fake-ui-for-media-stream --use-fake-device-for-media-stream` lets the camera ask succeed.
  - Firefox (the stock one, not Playwright's): preferences `permissions.default.desktop-notification=1`,
    `permissions.default.camera=1` and `media.navigator.streams.fake=true` in the profile give `granted` for both.
    Playwright may write a preferences file of its own into the profile, so check this in the job.
  - WebKit: no switch found; only the `prompt` state and the fakes.
  - With plain Playwright, `grantPermissions` and `clearPermissions` worked in Chromium: `granted`, then `prompt`. A test
    script beside the Kotlin runner could use it, but is not needed at first.
- Tests to move: `AsksTest` uses `newSingleThreadContext` in one test, which JS lacks: that test goes to `threadedTest`
  (`kernThreadedTest()` exists). `DesktopReadmeSnippets` uses `runBlocking`: same.

## 5. Questions for the owner

1. **`granted(permission)` answers at once today. A browser's camera state, and Apple's notification state, only come
   back later.** kern's desktop rule "answers what it read last" is no precedent for the first call: there it reads the
   file on the spot, which a browser cannot do, so the first answer would be "not held" for a permission that is held.
   - A (recommended): `granted` becomes `suspend`, on every platform. Always true; `grants` still serves a screen.
     Callers outside a coroutine must change.
   - B: it stays as it is, and answers null until the first read is back.
2. **Heart rate on iPhone and Apple Watch: Apple never tells the app whether the user said yes.** What does
   `request(BodySensors)` answer once the user closed Apple's sheet?
   - A (recommended): a third `Granted` value, `Undisclosed`: "asked, the system hides the answer". Code that goes on
     when something is granted goes on, and an empty reading tells the rest.
   - B: `Granted.Fully`, with a note in the docs. Simple, but says yes after a no.

## 6. Order of work

1. `NotGranted.Unsupported` and `NotDeclared`, `deciding`, the fake, docs. Small.
2. Question 1's answer, if A. Small.
3. `promptMain`, then wasmWasi for both modules, tests moved. Small. Closes WASI.
4. js and wasmJs: Node.js by the prompt; a page answers `Unsupported` for all but `Network` for now. Small.
5. The browser: camera, notifications, sensors. Medium.
6. Apple rules, `AppleAccess`, iOS and tvOS and watchOS on, with camera, photos, notifications, sensors, network. Large.
7. `ActivityRecognition`, then `BodySensors` after question 2. Small.
8. macOS asks macOS for what the app lists. Small.
9. The `.app` test with `simctl privacy`. Small to medium.
10. After 176 step 3: JVM on macOS and Windows runs all tests. Small.

Total: large, about 800 lines of code and 700 of tests; `permissions-test` alone is a few lines.

## Sources

- Apple documentation, read as its JSON pages on developer.apple.com: `AVCaptureDevice`, `PHPhotoLibrary`,
  `PHAuthorizationStatus.limited`, `CMMotionActivityManager`, `CMMotionManager`, `HKHealthStore`, "Authorizing access to
  health data", "Asking permission to use notifications", "Requesting access to protected resources", the Info.plist keys,
  `openSettingsURLString`, `openSystemURL`.
- Kotlin 2.5.0: the platform klibs, `konan.properties`, `ObjCDataGenerator.kt`, `CodeGenerator.kt`, `TopLevelPhases.kt`,
  `DependenciesTracker.kt`, and the Gradle plugin's sources.
- MDN browser-compat-data; node-simctl 8.2.3 `privacy.ts`; source of moko-permissions and flutter-permission-handler.
- Microsoft: support page on camera permissions; tech community post 4559374; `AppCapability` reference.
- xdg-desktop-portal: `org.freedesktop.portal.Camera`.

Clean-up: the probe servers and headless browsers have ended, and the downloaded Chromium and the clones are deleted.
