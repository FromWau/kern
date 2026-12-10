# Ask on the desktop

Part of [`permissions`](../README.md).

On the desktops (the JVM, Linux, Windows and macOS) the system asks for nothing, so kern asks through your `ask` and
remembers the answer. Your `ask` shows the user a prompt for the permission and returns their choice as a `Consent`:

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

- `recorded` and `forget` below exist on these targets only: use them in desktop code.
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
- `request` and `grants` read and write the record on `Dispatchers.IO`, or on the `dispatcher` you pass
  `SystemPermissions`. `granted` and `recorded` read it on the calling thread when nothing read it yet, and `forget`
  writes it there: call `forget` off your UI thread.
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

## Let the user change their answer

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
