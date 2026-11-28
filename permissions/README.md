# permissions

Some things an app may only do once the user allows it: take a photo, post a notification, read the user's photos.
`permissions` tells you whether your app holds such a grant, and asks the user for one it does not hold. Android shows
its dialog; on the desktop your app shows its own prompt. A permission not granted comes back as a typed error, not a
throw. Common code asks the same way on every target.

```kotlin
import com.fromwau.kern.permissions.*
import com.fromwau.kern.result.*

suspend fun takePhoto(permissions: Permissions): Result<Photo, CameraError> =
    permissions.requiring(Permission.Camera) { camera.capture() }.flatten(CameraError::NotPermitted)
```

**Targets:** JVM, Android, linuxX64, and Windows and macOS when [built for them](../README.md#modules). It has no iOS
target, as iOS asks for permissions and these rules do not.

## Add to your build

```kotlin
repositories {
    google()
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:permissions:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- kern's `result` and kotlinx-coroutines-core come along as `api`. On Android `androidx.activity` does too, and on
  every other target kern's [`dirs`](../dirs/README.md) and [`fs`](../fs/README.md).
- Everything is in the package `com.fromwau.kern.permissions`.
- Needs what [every kern module needs](../README.md#requirements).
- For tests, [`permissions-test`](../permissions-test/README.md) has `FakePermissions`.

## Create one per app

Platform code creates the `SystemPermissions`, and common code takes a `Permissions`. Create one for the whole app,
as with Koin:

```kotlin
import com.fromwau.kern.permissions.*

// androidMain: your application's context
val permissionsModule = module {
    single { SystemPermissions(androidContext()) } bind Permissions::class
}

// jvmMain and nativeMain: your app's folders, and the prompt that asks the user
val permissionsModule = module {
    single {
        SystemPermissions(
            dirs = get<AppDirs>(),
            ask = { permission -> get<PermissionPrompt>().show(permission) },
            settings = { get<Navigator>().open(Screen.Permissions) },
        )
    } bind Permissions::class
}
```

On the desktop, `dirs` is your app's `AppDirs` from kern [`dirs`](../dirs/README.md#find-your-apps-folders):
`BaseDirs.current().flatMap { it.forApp("myapp") }`. `ask` and the optional `settings` are yours: see
[Ask on the desktop](#ask-on-the-desktop).

On Android, attach that same instance to your Activity in `onCreate`. Android shows its dialogs in it, from Compose
and from Views alike:

```kotlin
import com.fromwau.kern.permissions.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        get<SystemPermissions>().attach(this)
        setContent { App() }
    }
}
```

- `granted` answers from the context, so it works anywhere: in a worker, in a service, at app start with no Activity.
- `request` needs an attached Activity to show its dialog. A permission held in full answers at once, without one.
- `openSettings` works from the context too.

Declare in your manifest every Android permission you ask for (the table below names them). Android does not grant
one your manifest does not declare, and shows no dialog for it: the answer is then `OnlyInSettings` (unverified on a
device).

## The permissions

| permission | Android version | Android asks for |
|---|---|---|
| `Camera` | every | `CAMERA` |
| `Network` | every | `INTERNET` |
| `Notifications` | 13 and newer | `POST_NOTIFICATIONS`; granted below 13 |
| `PhotosAndVideos` | 14 and newer | `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO` and `READ_MEDIA_VISUAL_USER_SELECTED` |
| | 13 | `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO` |
| | 12 and older | `READ_EXTERNAL_STORAGE` |
| `Sensors` | every | `android.permission.OTHER_SENSORS`, GrapheneOS's own |
| `BodySensors` | 16 and newer | `android.permission.health.READ_HEART_RATE` |
| | 15 and older | `BODY_SENSORS` |
| `ActivityRecognition` | 10 and newer | `ACTIVITY_RECOGNITION`; granted below 10 |

- Each has an `id`, which names it in the desktop's [record](#ask-on-the-desktop): `camera`, `network`,
  `notifications`, `photos-and-videos`, `sensors`, `body-sensors` and `activity-recognition`.
- A name without a prefix is in `android.permission`, such as `android.permission.CAMERA`.
- Stock Android grants `INTERNET` to every app that declares it. GrapheneOS lets the user take it away.
- Stock Android has no `OTHER_SENSORS`, so `Sensors` answers granted there.
- Android picks the names by the lower of the phone's Android version and your app's `targetSdk`, as Android itself
  does: an app that targets Android 12 asks for `READ_EXTERNAL_STORAGE` on an Android 14 phone. `Notifications` is
  the exception: Android 13 and newer give the notification permission to apps that target older versions too, and
  the user can deny it, so it follows the phone's version. Android shows that dialog itself for such an app and asks
  only once, so a no there answers `OnlyInSettings` (unverified on a device).
- A name the phone's Android does not define counts as granted, since that Android never asks for it.
- From Android 16, Android asks an app that asks for `READ_HEART_RATE` to declare an Activity that shows its privacy
  policy, as Health Connect does.

Define your own in common code by giving it an `id` and naming the Android permissions it stands for:

```kotlin
import com.fromwau.kern.permissions.*

data object Contacts : Permission {
    override val id = "com.example.contacts"

    override fun androidNames(sdk: Int): List<String> = listOf("android.permission.READ_CONTACTS")
}
```

- Prefix the id with your app's name, so it never meets one of kern's.
- Keep the id once your app has shipped: a new id is a permission the user never answered.
- A permission of your own is held in full or not at all: only `PhotosAndVideos` knows `Granted.Partly`.

## How it behaves

- `granted(permission)` is `Granted.Fully`, `Granted.Partly`, or null when the app does not hold it. `Partly` is
  `PhotosAndVideos` when the user allowed only the photos they selected (Android 14 and newer) or only one of photos
  and videos.
- `granted` is the check. There is no status beyond it, such as "never asked": ask for what is not held with
  `request` or `requiring`, and the answer says the rest.
- `request(permission)` asks the user and answers `Ok(Granted.Fully)` or `Ok(Granted.Partly)`, or one of these
  `NotGranted` reasons. The first two are the user's answers:
  - `NotGranted.Denied`: the user said no, or the dialog returned no answer. Asking again shows the dialog again.
  - `NotGranted.OnlyInSettings`: the user said no, and the dialog will not come back. Offer `openSettings()`.
    Android does not say when this happens, so it is a best guess: it is the answer whenever Android would show the
    user no reason to ask again. Dismissing the dialog on the first ask may read as `OnlyInSettings` too (unverified
    on a device).
  - `NotGranted.NoActivity`: no Activity could show the dialog or take its answer: none is attached, or the one
    showing it was closed for good. Ask again once one is attached. Only Android answers it.
- A permission held in full answers at once, without asking. One held in part asks again, so the user can select
  more photos.
- One ask is shown at a time, Android's dialog and your desktop prompt alike. Requests for other permissions made
  meanwhile wait, and each is asked in turn, in the order they came.
- A request for a permission whose ask is open or waiting shares that ask, and gets the same answer. Five downloads
  that each need `Network` show one dialog.
- A waiting request reads the grant again when its turn comes. One held in full by then answers `Ok(Granted.Fully)`
  without asking.
- Cancelling a waiting request takes it out of the line. Cancelling one that shares an ask leaves the ask for the
  others. Cancelling one whose dialog is open leaves the dialog open, and the next request waits until the user
  answers it.
- A grant can change at any time, as the user may take it away in the settings. The call that needs it answers last:
  handle its own error even after a grant.

### On Android

- The newest attached Activity that is started (visible) shows the dialogs, so each Activity of an app with several
  can attach itself. When the Activity showing a dialog is closed for good, that request answers `NoActivity` and the
  next one goes on.
- While Activities are attached but none is started, a request waits, and its dialog shows once one starts: a request
  from `onCreate` or a ViewModel's init shows at `onStart`, and one made while the app is in the background shows when
  the user returns to it (unverified on a device). When the last attached Activity is closed for good first, the
  request answers `NoActivity`.
- `openSettings()` opens Android's settings page for your app. It answers `SettingsError.NoSettingsPage` when Android
  could not open it.

What only a phone can show is unverified on a device so far: the dialogs themselves, `OnlyInSettings` after the user
denied twice, `Partly` after "select photos", whether GrapheneOS shows a dialog for `Network` and `Sensors`, and a
request whose Activity is recreated while its dialog is open, which waits for the next attached Activity of the same
class and answers what the user chose there. kern's tests run the rules behind these on the host JVM.

## Ask on the desktop

On the JVM, Linux, Windows and macOS the system asks for nothing, so kern asks through your `ask` and remembers the
answer. Your `ask` shows the user a prompt for the permission and returns their choice as a `Consent`:

| `Consent` | the request answers | remembered |
|---|---|---|
| `Once` | `Ok(Granted.Fully)` | no: the work runs this once, and the next request asks again |
| `Always` | `Ok(Granted.Fully)` | as granted: `granted` answers `Granted.Fully`, and nothing is asked again |
| `Deny` | `Err(NotGranted.OnlyInSettings)` | as revoked: later requests answer the same, without asking |

```kotlin
import com.fromwau.kern.permissions.*

class PermissionPrompt(private val dialogs: Dialogs) {
    suspend fun show(permission: Permission): Consent = when (dialogs.choose(titleFor(permission))) {
        Choice.JustThisTime -> Consent.Once
        Choice.Allow -> Consent.Always
        Choice.DontAllow -> Consent.Deny
    }
}
```

- `Consent`, and `recorded` and `forget` below, exist on these targets only: use them in desktop code.
- `granted` answers from the record alone: a permission allowed `Once` is still not held.
- The record is `permissions.json` in your app's config folder (`dirs.config`), as
  `{ "granted": ["camera"], "revoked": ["network"] }`. It holds ids, so it survives a new version of your app.
- An id the file holds that your app no longer knows is kept as it is when kern rewrites the file, and so is any
  other field of the file.
- A record kern cannot read, or one that is not a JSON object, counts as empty, so each permission is asked again.
  The next answer kern remembers replaces it. A `granted` or `revoked` that is not an array counts as empty too, and
  the rest of the record is kept.
- Several `SystemPermissions` on one config folder, in one process or in several, keep each other's answers: kern
  writes each answer over the record as it is in the file then. Each reads the others' answers again when it
  remembers or forgets one, and before each prompt. `granted`, `grants` and `recorded` answer what it read last.
- When kern cannot write the record, the request still answers the user's choice, and nothing is remembered:
  `granted` stays null, `grants` emits nothing, and the next request asks again, as after `Once`.
- Your `ask` runs once per prompt, one prompt at a time, on `Dispatchers.Default` rather than the thread that made the
  request: switch to your UI thread inside it. When every request sharing a prompt is cancelled, a prompt already
  showing runs to its end, and an `Always` or `Deny` there is remembered. A prompt not shown yet is dropped.
- A `CancellationException` your `ask` throws, as from a `withTimeout` inside it, answers every request sharing that
  prompt `NotGranted.Denied`, as a dialog closed without an answer does on Android. Nothing is remembered, and the next
  request asks again.
- Any other throw from your `ask` is not caught. Every request sharing that prompt throws it, nothing is remembered,
  and the next request is asked as usual. A throw from your `settings` is not caught either.
- On macOS, macOS itself may still ask the first time the app uses the camera, and that call answers last.

### Let the user change their answer

`openSettings()` calls your `settings` and answers `Ok`. Without one it answers `SettingsError.NoSettingsPage`. Point
it at a screen of your own that shows what the user chose and lets them take it back:

```kotlin
import com.fromwau.kern.permissions.*
import com.fromwau.kern.result.*

val choices: Map<Permission, Consent> = permissions.recorded(Permission.Camera, Permission.Network, Contacts)
// for example {Camera=Always, Network=Deny}: Contacts has no record

permissions.forget(Permission.Network).onError { failure -> screen.show("could not reset: $failure") }
```

- `recorded` answers `Always` or `Deny` for each permission you name that has a record, and leaves out the others.
  `Once` is never recorded.
- `forget` drops a permission's record, granted or revoked. The next request asks again. Without it, an answer
  `Always` or `Deny` stands for good.
- `forget` answers `Ok`, also for a permission with no record. When kern cannot write the record it answers `fs`'s
  `FileError.WriteFileError`, and the record stays as it was.
- `recorded` and `forget` are on the desktop's `SystemPermissions`, not on `Permissions`.

## Watch a grant

`grants(permission)` is a `Flow<Granted?>`: what `granted` answers now, then again each time it changes. A screen
that offered the settings follows it to see the grant arrive when the user comes back:

```kotlin
import com.fromwau.kern.permissions.*

permissions.grants(Permission.Camera).collect { granted ->
    screen.value = if (granted == null) CameraScreen.OfferSettings else CameraScreen.Preview
}
```

- It emits only when the grant differs from the one before.
- On Android it reads the grant again each time an attached Activity starts and each time a dialog closes. A grant
  changed in the settings shows when the user returns to your app.
- On the desktop it emits `Granted.Fully` when the user answers `Always`, and null when `forget` drops that answer,
  also when another `SystemPermissions` on the same record did either, once this one reads it. `Once` and `Deny`
  leave the permission not held, so they emit nothing.

## Work that needs a permission

`requiring` runs your work once every permission it names is granted, asking for each missing one first. Nest its
`RequiringError` in your own error, beside the errors of the work itself:

```kotlin
import com.fromwau.kern.permissions.*
import com.fromwau.kern.result.*

sealed interface FeedError : ResultError {
    data class NotPermitted(val error: RequiringError) : FeedError
    data class Network(val error: HttpError) : FeedError
}

suspend fun loadFeeds(): Result<List<Feed>, FeedError> = result {
    permissions
        .requiring(Permission.Network) { api.fetch().bind(FeedError::Network) }
        .bind(FeedError::NotPermitted)
}
```

- Without a `result` block, map the work's error inside and flatten outside. When the work already returns your own
  error, as `takePhoto` above does, the `flatten` alone is enough:

  ```kotlin
  permissions
      .requiring(Permission.Network) { api.fetch().mapError(FeedError::Network) }
      .flatten(FeedError::NotPermitted)
  ```
- Name the case `NotPermitted`, not `Permission`: inside the error's body, `Permission` would then mean the case and
  hide kern's `Permission`.
- `requiring` skips any permission the app already holds, a partial grant included. It asks for the others in the
  order you named them, each once.
- Every missing permission is asked for, even after one is not granted, so the error is complete.
- When any is not granted, the work does not run. The `RequiringError` names every permission the work needed
  (`required`) and why each missing one was not granted (`notGranted`).
- The work's own errors stay its own: a grant can change before the work uses it, and the work's call answers last.

### A permission the work can do without

Ask for it with `request` before `requiring`, and let the work use what it got:

```kotlin
import com.fromwau.kern.permissions.*
import com.fromwau.kern.result.*

suspend fun startWorkout(permissions: Permissions): Result<Workout, WorkoutError> {
    val autoPause = permissions.request(Permission.ActivityRecognition).isSuccess()
    return permissions
        .requiring(Permission.BodySensors) { tracker.start(autoPause) }
        .flatten(WorkoutError::NotPermitted)
}
```

A no to the optional permission leaves the workout running, without its feature.

### Ask in order

When a permission may only be asked once another is granted, chain two `requiring` calls with `flatMap`. The second
asks only after the first was granted:

```kotlin
import com.fromwau.kern.permissions.*
import com.fromwau.kern.result.*

data object Location : Permission {
    override val id = "com.example.location"

    override fun androidNames(sdk: Int): List<String> = listOf("android.permission.ACCESS_FINE_LOCATION")
}

data object BackgroundLocation : Permission {
    override val id = "com.example.background-location"

    override fun androidNames(sdk: Int): List<String> = listOf("android.permission.ACCESS_BACKGROUND_LOCATION")
}

suspend fun trackInBackground(permissions: Permissions): Result<Unit, TrackError> =
    permissions
        .requiring(Location) {}
        .flatMap { permissions.requiring(BackgroundLocation) { tracker.startInBackground() } }
        .flatten(TrackError::NotPermitted)
```

One `requiring(Location, BackgroundLocation)` would ask for both even when the first is not granted.

## Handle a permission not granted

`RequiringError.deciding` is the one reason that decides what your screen shows. It ranks `OnlyInSettings` first,
since no dialog can grant it now, then `NoActivity`, which may work once an Activity is attached, then `Denied`,
which asks again:

```kotlin
import com.fromwau.kern.permissions.*
import com.fromwau.kern.result.*

fun feedScreen(failure: FeedError): FeedScreen = when (failure) {
    is FeedError.NotPermitted -> when (failure.error.deciding) {
        NotGranted.OnlyInSettings -> FeedScreen.OfferSettings
        NotGranted.NoActivity -> FeedScreen.TryLater
        NotGranted.Denied -> FeedScreen.AskAgain
    }
    is FeedError.Network -> FeedScreen.Offline
}
```

Your screen can then say "unable to load feeds", and for `OfferSettings` call `permissions.openSettings()`.

## License

[Apache-2.0](../LICENSE).
