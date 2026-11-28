package com.fromwau.kern.permissions

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError

/**
 * Work that [requiring] did not run, because the app does not hold every permission it needs. Nest it in your own
 * error, so the screen can say what failed and offer what can still help (see [deciding]):
 *
 * ```kotlin
 * sealed interface FeedError : ResultError {
 *     data class NotPermitted(val error: RequiringError) : FeedError
 * }
 * ```
 *
 * @property required every permission the work needs.
 * @property notGranted each permission that was not granted, with why.
 */
public data class RequiringError(
    val required: Set<Permission>,
    val notGranted: Map<Permission, NotGranted>,
) : ResultError {
    /**
     * The one reason in [notGranted] that decides what your screen offers. [NotGranted.OnlyInSettings] ranks first, as
     * no dialog can grant it, so the screen offers the settings. [NotGranted.NoActivity] comes next: asking later, once
     * an Activity is attached, may help. [NotGranted.Denied] comes last, as asking again shows the dialog again.
     *
     * ```kotlin
     * when (error.deciding) {
     *     NotGranted.OnlyInSettings -> Screen.OfferSettings
     *     NotGranted.NoActivity -> Screen.AskLater
     *     NotGranted.Denied -> Screen.AskAgain
     * }
     * ```
     *
     * [requiring] never returns an error with nothing in [notGranted]; one built by hand with nothing in it answers
     * [NotGranted.Denied].
     */
    val deciding: NotGranted
        get() = when {
            NotGranted.OnlyInSettings in notGranted.values -> NotGranted.OnlyInSettings
            NotGranted.NoActivity in notGranted.values -> NotGranted.NoActivity
            else -> NotGranted.Denied
        }
}

/**
 * Runs [work] once the app holds every one of [permissions], asking the user for each it does not hold first.
 *
 * ```kotlin
 * suspend fun loadFeeds(): Result<List<Feed>, FeedError> =
 *     permissions.requiring(Permission.Network) { feeds.load() }.flatten(FeedError::NotPermitted)
 * ```
 *
 * It skips any permission the app already holds, a partial grant included, so [Granted.Partly] counts as granted.
 * It asks for the others in the order you pass them, each once, and goes on after one is not granted, so the error
 * names every one. A grant can change before [work] uses it, so [work]'s own errors stay its own: its result is the
 * success value, untouched.
 *
 * @param work what needs the permissions. It may suspend, and a throw from it is not caught.
 * @return what [work] returned, or a [RequiringError] when any of [permissions] was not granted and [work] did not
 *   run.
 */
public suspend inline fun <T> Permissions.requiring(
    vararg permissions: Permission,
    work: () -> T,
): Result<T, RequiringError> {
    val notGranted = notGranted(permissions.toList())
    return if (notGranted.isEmpty()) Ok(work()) else Err(RequiringError(permissions.toSet(), notGranted))
}

/** Asks for each of [permissions] not held yet, and answers why each that is still not held was not granted. */
@PublishedApi
internal suspend fun Permissions.notGranted(permissions: List<Permission>): Map<Permission, NotGranted> =
    buildMap {
        for (permission in permissions.distinct()) {
            if (granted(permission) != null) continue
            val answer = request(permission)
            if (answer is Result.Error) put(permission, answer.error)
        }
    }
