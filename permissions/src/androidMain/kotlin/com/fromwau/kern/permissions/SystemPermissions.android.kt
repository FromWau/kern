package com.fromwau.kern.permissions

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import java.io.File

/**
 * Answers from [context] alone, and needs an Activity only to show a dialog: see [attach].
 *
 * It keeps one small file in your app's `noBackupFilesDir`, naming the permissions it showed a dialog for, so that a
 * no answers [NotGranted.Denied] the first time and [NotGranted.OnlyInSettings] once Android will not ask again. It
 * holds no grants: Android alone answers those. No backup carries the file to another phone, and clearing your app's
 * data deletes it.
 *
 * The file is read and written on [dispatcher], never on the thread that called.
 *
 * @param context any Context of your app, such as Koin's `androidContext()`; only its application Context is kept.
 * @param dispatcher where the file of permissions asked for before is read and written; defaults to `Dispatchers.IO`.
 */
public actual class SystemPermissions(
    context: Context,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Permissions {
    // Null only while the Application itself is still being created.
    private val app: Context = context.applicationContext ?: context
    private val attachments = Attachments<Attached> { it.activity.javaClass }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val android = AndroidPermissions(
        deviceSdk = Build.VERSION.SDK_INT,
        targetSdk = app.applicationInfo.targetSdkVersion,
        holds = app::holds,
        defines = app::defines,
        hasActivity = attachments::anyAttached,
        show = ::show,
        // No backup carries it to another phone, where Android's own record of the refusals starts empty.
        askedBefore = AskedBeforeFile { File(app.noBackupFilesDir, ASKED_FILE) },
        asksIn = Dispatchers.Default,
        dispatcher = dispatcher,
    )

    /**
     * Shows the permission dialogs of later requests in [activity], until it is destroyed. Call it from your
     * Activity's `onCreate`, before it starts, with the one instance your app created:
     *
     * ```kotlin
     * class MainActivity : ComponentActivity() {
     *     override fun onCreate(savedInstanceState: Bundle?) {
     *         super.onCreate(savedInstanceState)
     *         get<SystemPermissions>().attach(this)
     *         setContent { App() }
     *     }
     * }
     * ```
     *
     * It works the same from Compose and from Views. The newest attached Activity that is started (visible) shows the
     * dialogs, so each Activity of an app with several can attach itself. While Activities are attached but none is
     * started, a request waits and its dialog shows once one starts: a request from `onCreate` or a ViewModel's init
     * shows at `onStart`, and one made while the app is in the background shows when the user returns to it. When the
     * Activity showing a dialog, or the last one a waiting request could show in, is closed for good, that request
     * answers [NotGranted.NoActivity] and the next request goes on. While no Activity is attached, [granted] and
     * [openSettings] work as usual, and [request] answers a permission held in full with [Granted.Fully] and any
     * other with [NotGranted.NoActivity].
     *
     * When Android recreates the Activity while its dialog is open, as on a rotation, the request waits for the next
     * Activity of the same class attached and answers what the user chose there.
     */
    public fun attach(activity: ComponentActivity) {
        lateinit var attachment: Attached
        // One key for every Activity, so a recreated Activity's registry hands it the answer of the dialog still open.
        val launcher = activity.activityResultRegistry.register(
            RESULT_KEY,
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { answers ->
            val denied = answers.filterValues { !it }.keys
            // No answers at all: the dialog was interrupted, not denied, so it can be shown again.
            val mayAskAgain = answers.isEmpty() || denied.any(activity::shouldShowRequestPermissionRationale)
            // A registry restored after the process died may deliver the answer of a dialog no request waits for.
            if (attachments.answered(attachment)) android.answered(DialogAnswer.Answered(mayAskAgain))
        }
        attachment = Attached(activity, launcher)
        attachments.attach(attachment)
        activity.lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        android.started()
                        attachments.started(attachment)?.let { launch(attachment, it) }
                    }
                    Lifecycle.Event.ON_STOP -> attachments.stopped(attachment)
                    Lifecycle.Event.ON_DESTROY -> {
                        launcher.unregister()
                        // Gone for good, the Activity's dialog answer is lost with it; a recreated one hands it on.
                        if (attachments.destroyed(attachment, recreated = activity.isChangingConfigurations)) {
                            closedUnanswered()
                        }
                    }
                    else -> Unit
                }
            },
        )
    }

    actual override fun granted(permission: Permission): Granted? = android.granted(permission)

    /**
     * The grant now, then again when it changed, read each time an attached Activity starts and each time a dialog
     * closes. A grant the user changes in the system settings shows when they return to your app.
     */
    actual override fun grants(permission: Permission): Flow<Granted?> = android.grants(permission)

    actual override suspend fun request(permission: Permission): Result<Granted, NotGranted> =
        android.request(permission)

    actual override fun openSettings(): EmptyResult<SettingsError> {
        val from: Context = attachments.current()?.activity ?: app
        val page = Uri.fromParts("package", from.packageName, null)
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, page)
        if (from !is ComponentActivity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            from.startActivity(intent)
            Ok(Unit)
        } catch (_: ActivityNotFoundException) {
            Err(SettingsError.NoSettingsPage)
        }
    }

    private fun show(names: List<String>) {
        main.post {
            when (val placement = attachments.place(names)) {
                is Placement.In -> launch(placement.attachment, names)
                Placement.Waiting -> Unit
                Placement.Nowhere -> closedUnanswered()
            }
        }
    }

    private fun launch(attachment: Attached, names: List<String>) {
        val shown = try {
            attachment.launcher.launch(names.toTypedArray())
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
        if (shown) {
            attachments.shows(attachment)
            android.launched()
        } else {
            closedUnanswered()
        }
    }

    private fun closedUnanswered() {
        attachments.closed()
        android.answered(DialogAnswer.NoActivity)
    }

    private class Attached(val activity: ComponentActivity, val launcher: ActivityResultLauncher<Array<String>>)

    private companion object {
        const val RESULT_KEY = "com.fromwau.kern.permissions"
        const val ASKED_FILE = "com.fromwau.kern.permissions.asked"
    }
}

/** Whether this app holds [name], counting one the system does not define as held, as Android asks nothing for it. */
private fun Context.holds(name: String): Boolean =
    checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED || !defines(name)

private fun Context.defines(name: String): Boolean = try {
    packageManager.getPermissionInfo(name, 0)
    true
} catch (_: PackageManager.NameNotFoundException) {
    false
}
