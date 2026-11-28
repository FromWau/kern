# permissions-test

`FakePermissions` is a test [`Permissions`](../permissions/README.md) that holds the grants you give it, answers each
request as you script it, and records what was requested. A test of code that asks for a permission then shows no
dialog and does not depend on the device it runs on.

**Targets:** the same as [`kern:permissions`](../permissions/README.md).

## Quick start

```kotlin
dependencies {
    testImplementation("com.fromwau.kern:permissions-test:$kernVersion")
}
```

The code under test picks a camera screen from the user's answer. The test scripts two answers, then grants the
camera the way the user would in the settings:

```kotlin
import com.fromwau.kern.permissions.*
import com.fromwau.kern.permissions.test.FakePermissions
import com.fromwau.kern.result.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

enum class CameraScreen {
    Preview,
    AskAgain,
    OfferSettings,
}

suspend fun openCamera(permissions: Permissions): CameraScreen =
    when (val answer = permissions.request(Permission.Camera)) {
        is Result.Success -> CameraScreen.Preview
        is Result.Error -> when (answer.error) {
            NotGranted.OnlyInSettings -> CameraScreen.OfferSettings
            NotGranted.Denied, NotGranted.NoActivity -> CameraScreen.AskAgain
        }
    }

@Test
fun `the camera screen follows what the user granted`() = runTest {
    val permissions = FakePermissions(
        answers = mapOf(Permission.Camera to listOf(Err(NotGranted.Denied), Err(NotGranted.OnlyInSettings))),
    )

    assertEquals(CameraScreen.AskAgain, openCamera(permissions))
    assertEquals(CameraScreen.OfferSettings, openCamera(permissions))
    assertEquals(listOf(Permission.Camera, Permission.Camera), permissions.requested)

    permissions.grant(Permission.Camera)
    assertEquals(CameraScreen.Preview, openCamera(permissions))
}
```

The rest of this page covers the build setup and how the fake answers.

## Add to your build

```kotlin
dependencies {
    testImplementation("com.fromwau.kern:permissions-test:$kernVersion")
}
```

- KMP consumers put it in `commonTest`.
- `kern:permissions` comes along as `api`.
- `FakePermissions` is in the package `com.fromwau.kern.permissions.test`.

## How it behaves

- `granted` answers what `granted =` holds; a permission missing there is not granted.
- `request` answers from the list `answers =` scripts for that permission: each request takes the next answer, and
  the last one repeats. A granted answer is held from then on. A permission held in full answers `Granted.Fully` and
  takes no answer from its list. An unscripted one, or one scripted with an empty list, answers the grant it holds,
  or `NotGranted.Denied` when it holds none.
- `grant(permission)` and `revoke(permission)` change what the fake holds in the middle of a test, as the user does in
  the system settings. `grant` holds it in full unless you pass `Granted.Partly`.
- `grants(permission)` emits what the fake holds now, then again each time that changes: on `grant`, on `revoke`,
  and when a request takes a granted answer. A change to the same grant emits nothing.
- `requested` lists every permission `request` was called with, in order, the ones already granted too.
- `openSettings` answers `settings =`, by default a success, and `settingsRequested` counts every call, whatever it
  answered.
- Every member is safe to call from several threads at once.

## License

[Apache-2.0](../LICENSE).
