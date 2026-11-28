package com.fromwau.kern.permissions

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlin.coroutines.CoroutineContext

/** How a permission dialog closed. */
internal sealed interface DialogAnswer {
    /** The user answered; [mayAskAgain] when the dialog may come back for the names the user denied. */
    data class Answered(val mayAskAgain: Boolean) : DialogAnswer

    /** No Activity showed it or took its answer. */
    data object NoActivity : DialogAnswer
}

/**
 * Android's rules for granting and asking, given the system calls they rest on: which manifest names the app [holds],
 * which the system [defines], whether an Activity is attached ([hasActivity]), and how to [show] the dialog, with each
 * dialog's request run in [asksIn].
 */
internal class AndroidPermissions(
    private val deviceSdk: Int,
    private val targetSdk: Int,
    private val holds: (String) -> Boolean,
    private val defines: (String) -> Boolean,
    private val hasActivity: () -> Boolean,
    private val show: (List<String>) -> Unit,
    asksIn: CoroutineContext,
) {
    private val asks = Asks<Permission, Result<Granted, NotGranted>>(asksIn)
    private val dialogs = Dialogs<DialogAnswer>()
    // Counts the moments a grant may have changed; grants reads the grant again at each one.
    private val rereads = MutableStateFlow(0L)

    fun granted(permission: Permission): Granted? = grantOf(permission, sdkFor(permission), holds)

    /** The grant now, then again when it changed, read after each attached Activity started and each closed dialog. */
    fun grants(permission: Permission): Flow<Granted?> = rereads
        .map { granted(permission) }
        .distinctUntilChanged()

    /** Notes that an attached Activity started, as when the user returns from changing a grant in the settings. */
    fun started() {
        rereads.update { it + 1 }
    }

    suspend fun request(permission: Permission): Result<Granted, NotGranted> {
        if (granted(permission) == Granted.Fully) return Ok(Granted.Fully)
        if (!hasActivity()) return Err(NotGranted.NoActivity)
        return asks.ask(permission) { askInTurn(permission) }
    }

    private suspend fun askInTurn(permission: Permission): Result<Granted, NotGranted> {
        if (granted(permission) == Granted.Fully) return Ok(Granted.Fully)
        val asked = permission.androidNames(sdkFor(permission)).filter(defines)
        return when (val answer = dialogs.show { show(asked) }) {
            DialogAnswer.NoActivity -> Err(NotGranted.NoActivity)
            is DialogAnswer.Answered -> granted(permission)?.let(::Ok)
                ?: Err(if (answer.mayAskAgain) NotGranted.Denied else NotGranted.OnlyInSettings)
        }
    }

    // Android asks by the app's target version, but gives an app targeting an older one the notification permission
    // too.
    private fun sdkFor(permission: Permission): Int =
        if (permission == Permission.Notifications) deviceSdk else minOf(deviceSdk, targetSdk)

    /** Answers the request whose dialog is open, and reads every watched grant again. */
    fun answered(answer: DialogAnswer) {
        dialogs.close(answer)
        rereads.update { it + 1 }
    }
}
