# The permissions

Part of [`permissions`](../README.md).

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

- Each has an `id`, which names it in the desktop's [record](desktop.md): `camera`, `network`,
  `notifications`, `photos-and-videos`, `sensors`, `body-sensors` and `activity-recognition`.
- A name without a prefix is in `android.permission`, such as `android.permission.CAMERA`.
- `Network` reads granted on every Android phone, without asking: GrapheneOS too, even with its Network toggle off
  for your app, so a switched-off network shows as your network call's own error. On the desktops it is asked
  through your app's prompt, like every other permission.
- Stock Android has no `OTHER_SENSORS`, so `Sensors` answers granted there.
- Android picks the names by the lower of the phone's Android version and your app's `targetSdk`, as Android itself
  does: an app that targets Android 12 asks for `READ_EXTERNAL_STORAGE` on an Android 14 phone. `Notifications` is
  the exception: Android 13 and newer give the notification permission to apps that target older versions too, and
  the user can deny it, so it follows the phone's version. For such an app Android shows that dialog itself, when
  the app creates a notification channel, and `request(Notifications)` shows no dialog: it answers `Denied` the first
  time and `OnlyInSettings` from then on, even when the user never said no.
- A name the phone's Android does not define counts as granted, since that Android never asks for it.
- From Android 16, `BodySensors` opens Health Connect's own screen rather than a dialog, and Android asks an app
  that asks for `READ_HEART_RATE` to declare an Activity that shows its privacy policy.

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
