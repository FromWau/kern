package com.fromwau.kern.permissions

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlinx.coroutines.flow.Flow

/**
 * Whether your app holds a [Permission], and asking the user for one it does not.
 *
 * Code that needs a grant takes a [Permissions], so the app hands it its one [SystemPermissions] and a test a fake with
 * the grants it chooses:
 *
 * ```kotlin
 * suspend fun takePhoto(permissions: Permissions): Result<Photo, CameraError> =
 *     permissions.requiring(Permission.Camera) { camera.capture() }.flatten(CameraError::NotPermitted)
 * ```
 *
 * A grant can change at any time, as the user may take it away in the system settings, so the call that uses it
 * answers last: a granted permission does not promise that the call succeeds.
 */
public interface Permissions {
    /** How much of [permission] the app holds, or null when it does not hold it. */
    public fun granted(permission: Permission): Granted?

    /**
     * How much of [permission] the app holds now, as [granted] answers it, and again each time that changes, as when
     * the user grants it in a dialog or takes it away in the system settings. Two answers in a row are never equal.
     *
     * ```kotlin
     * permissions.grants(Permission.Camera).collect { grant -> showPreview(grant != null) }
     * ```
     */
    public fun grants(permission: Permission): Flow<Granted?>

    /**
     * Asks the user for [permission] where the platform asks, and answers how much they granted. A permission the
     * app already holds in full answers at once, without asking.
     *
     * One dialog or prompt shows at a time: requests made while one is open wait for it, and each is asked in turn,
     * in the order they came. A request for a permission whose ask is open or waiting shares that ask and its
     * answer, so five downloads needing the network show one dialog. When a request's turn comes, the app may hold
     * the permission in full by then, and it answers [Granted.Fully] without asking. Cancelling a waiting request
     * takes it out of the line, unless another request shares its ask; cancelling one whose ask is open leaves the
     * ask open for the others, and the next request waits until the user answers it.
     *
     * @return [Granted.Fully] or [Granted.Partly], or the [NotGranted] reason that says what can still help.
     */
    public suspend fun request(permission: Permission): Result<Granted, NotGranted>

    /**
     * Opens the settings page for this app, where the user can grant what a dialog no longer asks for: Android's own,
     * or on the desktops the page your app gave `SystemPermissions`.
     */
    public fun openSettings(): EmptyResult<SettingsError>
}

/** How much of a permission the user granted. */
public enum class Granted {
    /** All of it. */
    Fully,

    /**
     * Part of it: [Permission.PhotosAndVideos] when the user allowed only the photos they selected (Android 14 and
     * newer), or only one of photos and videos.
     */
    Partly,
}

/**
 * Why a [Permissions.request] did not grant the permission.
 *
 * [Denied] and [OnlyInSettings] are the user's answers to the dialog. [NoActivity] is your app's state: no Activity
 * could show the dialog or take its answer.
 */
public enum class NotGranted : ResultError {
    /**
     * The user said no, and asking again shows the dialog again. It is also the answer when the dialog closed without
     * any answer: the user pressed Back, or the system interrupted it.
     *
     * On Android, a no the first time your app asks for a permission always answers this, as Android shows that
     * dialog again.
     */
    Denied,

    /**
     * The user said no, and the dialog will not come back: only the system settings can grant it now (see
     * [Permissions.openSettings]).
     *
     * Android does not say when this happens, so on Android it is the answer when Android would show the user no
     * reason for asking again and your app asked for this permission before, in this run or an earlier one, as when
     * the user denied it twice. Clearing your app's data forgets the earlier asks, as Android forgets the refusals.
     *
     * On the desktops it is the user's [Consent.Deny], which is remembered until your app's settings forget it.
     */
    OnlyInSettings,

    /**
     * No Activity could show the dialog or take the user's answer: none was attached, or the one showing it was
     * closed for good (see `SystemPermissions.attach` on Android). Ask again once one is attached, as when your app
     * comes to the foreground.
     */
    NoActivity,
}

/** Why [Permissions.openSettings] did not open the settings. */
public enum class SettingsError : ResultError {
    /** Android could not open its settings page, or your app gave the desktop `SystemPermissions` no `settings`. */
    NoSettingsPage,
}

/**
 * The permissions the platform grants this app. Create one per app, for example as a DI `single`, and hand it to the
 * code that needs a grant as a [Permissions].
 *
 * On Android you build it with a `Context`, and it checks grants and opens the settings from that alone, so a worker,
 * a service or app startup can ask [granted]. Showing a dialog needs an Activity: attach that same instance in your
 * Activity's `onCreate`.
 *
 * On the desktops (JVM, Linux, Windows and macOS) no system dialog asks the user, so you build it with your app's
 * folders and a prompt of your own that asks for a [Permission] and answers a [Consent]: allow once, always, or deny.
 * The answers always and deny are remembered in your app's config folder.
 *
 * ```kotlin
 * // androidMain Koin module
 * single { SystemPermissions(androidContext()) } bind Permissions::class
 * // jvmMain Koin module
 * single { SystemPermissions(dirs = get<AppDirs>(), ask = ::askInWindow) } bind Permissions::class
 * // MainActivity.onCreate
 * get<SystemPermissions>().attach(this)
 * ```
 */
public expect class SystemPermissions : Permissions {
    override fun granted(permission: Permission): Granted?

    override fun grants(permission: Permission): Flow<Granted?>

    override suspend fun request(permission: Permission): Result<Granted, NotGranted>

    override fun openSettings(): EmptyResult<SettingsError>
}
