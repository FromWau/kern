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

**Targets:** JVM, Android, linuxX64. It has no iOS target, as iOS asks for permissions and these rules do not.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:permissions:$kernVersion")
}
```

This desktop program asks for the camera in the terminal. The answer is remembered in the app's config folder, so the
next run asks nothing:

```kotlin
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.current
import com.fromwau.kern.permissions.*
import com.fromwau.kern.result.*
import kotlinx.coroutines.runBlocking

fun main() = runBlocking {
    val dirs = BaseDirs.current().flatMap { it.forApp("myapp") }.getOrElse {
        println("no app folders: $it")
        return@runBlocking
    }
    val permissions = SystemPermissions(
        dirs = dirs,
        ask = { permission ->
            print("Allow ${permission.id}? [y/n] ")
            if (readln() == "y") Consent.Always else Consent.Deny
        },
    )
    when (val camera = permissions.request(Permission.Camera)) {
        is Result.Success -> println("camera allowed")
        is Result.Error -> println("camera not allowed: ${camera.error}")
    }
}
```

On Android the same `request` shows Android's dialog instead: [Create one per app](#create-one-per-app) shows the
setup. The rest of this page covers the build setup, watching a grant, work that needs a permission, and handling
one not granted. The [pages](#pages) below cover the permissions, how a request behaves, and asking on the desktop.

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
- Needs what [every kern module needs](../README.md#requirements), with JDK 22 or newer on the JVM.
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
[Ask on the desktop](docs/desktop.md).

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

Declare in your manifest every Android permission you ask for ([The permissions](docs/permissions.md) names them).
Android does not grant one your manifest does not declare, and shows no dialog for it: the answer is then `Denied`
the first time and `OnlyInSettings` from then on.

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

## Pages

| page | what it covers |
|---|---|
| [The permissions](docs/permissions.md) | each `Permission`, what Android asks for it, and defining your own |
| [How a request behaves](docs/requests.md) | what `request` answers, asks in turn and shared, cancelling, on Android |
| [Ask on the desktop](docs/desktop.md) | your `ask` prompt, the remembered record, `recorded` and `forget` |

## License

[Apache-2.0](../LICENSE).
