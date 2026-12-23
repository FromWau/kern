package com.fromwau.kern.permissions.test

import com.fromwau.kern.permissions.Granted
import com.fromwau.kern.permissions.NotGranted
import com.fromwau.kern.permissions.Permission
import com.fromwau.kern.permissions.Permissions
import com.fromwau.kern.permissions.SettingsError
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

/**
 * [Permissions] whose grants and answers a test chooses, for a test of code that asks for a permission. It shows no
 * dialog and records each request.
 *
 * ```kotlin
 * val permissions = FakePermissions(
 *     answers = mapOf(Permission.Camera to listOf(Err(NotGranted.Denied), Ok(Granted.Fully))),
 * )
 *
 * assertEquals(Screen.AskAgain, cameraScreen(permissions))
 * assertEquals(Screen.Preview, cameraScreen(permissions))
 * assertEquals(listOf(Permission.Camera, Permission.Camera), permissions.requested)
 * ```
 *
 * Every member is safe to call from several threads at once.
 *
 * @param granted what the app holds from the start; a permission missing here is not granted.
 * @param answers what [request] answers for a permission while it is not held in full: each request takes the next
 *   answer in its list, and the last one repeats. A granted answer is held from then on. A request of a permission
 *   held in full answers [Granted.Fully] and takes no answer from the list. A permission missing here, or scripted
 *   with an empty list, answers the grant it holds, or [NotGranted.Denied] when it holds none.
 * @param settings what [openSettings] answers, every time.
 */
@OptIn(ExperimentalAtomicApi::class)
public class FakePermissions(
    granted: Map<Permission, Granted> = emptyMap(),
    answers: Map<Permission, List<Result<Granted, NotGranted>>> = emptyMap(),
    private val settings: EmptyResult<SettingsError> = Ok(Unit),
) : Permissions {
    private val answers = answers.mapValues { (val list = value) -> list.toList() }
    private val state = MutableStateFlow(
        State(grants = granted.toMap(), answersTaken = emptyMap(), requested = emptyList()),
    )
    private val settingsCalls = AtomicInt(0)

    /** Every permission [request] was called with, in the order of the calls, the ones already granted too. */
    public val requested: List<Permission> get() = state.value.requested

    /** How often [openSettings] was called, whether or not it opened the settings. */
    public val settingsRequested: Int get() = settingsCalls.load()

    override fun granted(permission: Permission): Granted? = state.value.grants[permission]

    /** The grant now, then again after each [grant], [revoke] or granted answer that changes it. */
    override fun grants(permission: Permission): Flow<Granted?> = state
        .map { it.grants[permission] }
        .distinctUntilChanged()

    /**
     * Makes the app hold [permission] from now on, as when the user grants it in the system settings. It replaces any
     * grant held, and a later [request] of a permission granted in full answers [Granted.Fully].
     *
     * @param how how much of it the app holds.
     */
    public fun grant(
        permission: Permission,
        how: Granted = Granted.Fully,
    ) {
        state.update { it.copy(grants = it.grants + (permission to how)) }
    }

    /**
     * Takes [permission] away, as when the user revokes it in the system settings. A later [request] answers the next
     * scripted answer, or [NotGranted.Denied] when none is scripted. Revoking a permission not held changes nothing.
     */
    public fun revoke(permission: Permission) {
        state.update { it.copy(grants = it.grants - permission) }
    }

    override suspend fun request(permission: Permission): Result<Granted, NotGranted> {
        // Recording the request and its answer in one swap keeps [requested] in the order the answers were taken.
        while (true) {
            val before = state.value
            (val answer, val after) = before.answer(permission)
            if (state.compareAndSet(before, after.copy(requested = before.requested + permission))) return answer
        }
    }

    override fun openSettings(): EmptyResult<SettingsError> {
        val _ = settingsCalls.incrementAndFetch()
        return settings
    }

    private fun State.answer(permission: Permission): Answered {
        val held = grants[permission]
        if (held == Granted.Fully) return Answered(Ok(Granted.Fully), this)
        val script = answers[permission].orEmpty()
        if (script.isEmpty()) return Answered(held?.let(::Ok) ?: Err(NotGranted.Denied), this)
        val taken = answersTaken[permission] ?: 0
        val answer = script[minOf(taken, script.lastIndex)]
        val grantsAfter = if (answer is Result.Success) grants + (permission to answer.value) else grants
        return Answered(answer, copy(grants = grantsAfter, answersTaken = answersTaken + (permission to (taken + 1))))
    }

    private data class State(
        val grants: Map<Permission, Granted>,
        val answersTaken: Map<Permission, Int>,
        val requested: List<Permission>,
    )

    /** A request's answer and the state after taking it. */
    private data class Answered(val answer: Result<Granted, NotGranted>, val after: State)
}
