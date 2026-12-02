# How a request behaves

Part of [`permissions`](../README.md).

- `granted(permission)` is `Granted.Fully`, `Granted.Partly`, or null when the app does not hold it. `Partly` is
  `PhotosAndVideos` when the user allowed only the photos they selected (Android 14 and newer) or only one of photos
  and videos.
- `granted` is the check. There is no status beyond it, such as "never asked": ask for what is not held with
  `request` or `requiring`, and the answer says the rest.
- `request(permission)` asks the user and answers `Ok(Granted.Fully)` or `Ok(Granted.Partly)`, or one of these
  `NotGranted` reasons. The first two are the user's answers:
  - `NotGranted.Denied`: the user said no, or closed the dialog with Back, or the dialog returned no answer. Asking
    again shows the dialog again. On Android a no the first time your app asks for a permission always answers this.
  - `NotGranted.OnlyInSettings`: the user said no, and the dialog will not come back. Offer `openSettings()`.
    Android does not say when this happens. kern answers it when Android would show the user no reason to ask again
    and your app asked for that permission before, in this run or an earlier one: after the user denied twice, for
    instance. Back on the first ask answers `Denied`, as Android shows that dialog again.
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
- `request` and `grants` are safe to call from the main thread: kern reads and writes its own file on
  `Dispatchers.IO`, or on the `dispatcher` you pass `SystemPermissions`.
- A grant can change at any time, as the user may take it away in the settings. The call that needs it answers last:
  handle its own error even after a grant.

## On Android

- Each permission has its own dialog, such as [While using the app, Only this time, Don't allow] for `Camera`.
  Tapping beside a dialog does not close it; Back does. From Android 16, `BodySensors` opens Health Connect's own
  screen instead.
- kern keeps one small file in your app's `noBackupFilesDir`, naming the permissions it showed a dialog for, which
  is how it tells a first no from a final one. It records no grants: Android alone answers those. No backup carries
  the file to another phone, where Android's own record of the refusals starts empty, and clearing your app's data
  deletes it along with Android's record.
- The newest attached Activity that is started (visible) shows the dialogs, so each Activity of an app with several
  can attach itself. When the Activity showing a dialog is closed for good, that request answers `NoActivity` and the
  next one goes on.
- While Activities are attached but none is started, a request waits, and its dialog shows once one starts: a request
  from `onCreate` or a ViewModel's init shows at `onStart`, and one made while the app is in the background shows when
  the user returns to it. When the last attached Activity is closed for good first, the request answers `NoActivity`.
- `openSettings()` opens Android's settings page for your app, and `grants` emits what the user changed there once
  they return. It answers `SettingsError.NoSettingsPage` when Android could not open it.
- When Android recreates the Activity while its dialog is open, as on a rotation, the dialog stays and the request
  answers what the user chose there.

Verified on a phone (API level 37, GrapheneOS): the dialogs, `Denied` and then `OnlyInSettings` after two denials,
`Partly` after "select photos", and asking again with `Partly` held, whose "Don't select more" answers
`Ok(Granted.Partly)`; a rotation with a dialog open, a request made in the background or in `onCreate`, the settings
page and `grants` on return, and five concurrent requests sharing one dialog. Also verified there: a permission the
manifest does not declare (`Denied`, then `OnlyInSettings`, with no dialog); a dialog open while split screen recreates
the asking Activity, whose successor gets the answer; and a dialog open while the app's process is killed, after which
the next denial is `OnlyInSettings`. kern's tests run the rules behind all of these on the host JVM.
