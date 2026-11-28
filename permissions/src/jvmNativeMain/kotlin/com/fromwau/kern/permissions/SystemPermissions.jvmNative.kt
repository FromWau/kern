package com.fromwau.kern.permissions

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.stamp
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** What the user answered your app's prompt for a [Permission] on the desktop. */
public enum class Consent {
    /** Allow this once: the request is granted, nothing is remembered, and the next request asks again. */
    Once,

    /** Allow from now on: remembered, and every later request is granted without asking. */
    Always,

    /**
     * Deny from now on: remembered, and every later request answers [NotGranted.OnlyInSettings] without asking, until
     * your app calls [SystemPermissions.forget].
     */
    Deny,
}

/**
 * The desktop's permissions, which your app's own prompt asks for. The answers [Consent.Always] and [Consent.Deny] are
 * remembered in `permissions.json` in your app's config folder, `dirs.config`, as
 * `{"granted": [ids], "revoked": [ids]}` of [Permission.id]s, so a later run asks neither again. Entries for ids your
 * app does not ask about are kept as they are when the file is written again.
 *
 * ```kotlin
 * val permissions = SystemPermissions(
 *     dirs = appDirs,
 *     ask = { permission -> window.askConsent("Allow ${permission.id}?") },
 *     settings = { window.showPermissionsPage() },
 * )
 * ```
 *
 * A record that cannot be read, or is not a JSON object, counts as empty: nothing is granted and nothing is denied,
 * and the next answer remembered replaces it. A `granted` or `revoked` that is not an array counts as empty too, and
 * the rest of the record is kept. An answer that cannot be written is still the answer of the request that asked, but
 * it is not remembered, so [granted] does not change and the next request asks again.
 *
 * Several instances, in this process or in others, may share one record: each remembered answer is written over the
 * record as it is in the file then, so none drops another's. An instance reads the answers others remembered when it
 * remembers or forgets one, and before each prompt; [granted], [grants] and [recorded] answer what it read last.
 *
 * [request] and [grants] read and write the record on the `dispatcher` you pass, so both are safe to call from your UI
 * thread. [granted] and [recorded] read it on the caller's thread where nothing read it yet, and [forget] writes it
 * there.
 */
public actual class SystemPermissions internal constructor(
    dirs: AppDirs,
    ask: suspend (Permission) -> Consent,
    private val settings: (() -> Unit)?,
    asksIn: CoroutineContext,
    private val dispatcher: CoroutineDispatcher,
) : Permissions {
    /**
     * @param dirs your app's folders, as `BaseDirs.forApp` gives them.
     * @param ask shows your prompt for a permission and answers the user's choice. It runs once per prompt, one prompt
     *   at a time, with requests for the same permission sharing it. It runs on [Dispatchers.Default], not on the
     *   caller's thread, so switch to your UI thread inside it. Once started it runs to its end even when every
     *   request waiting for it was cancelled, and its answer is remembered. A [CancellationException] it throws, as
     *   from a `withTimeout` inside it, answers every request sharing that prompt [NotGranted.Denied], as a dialog
     *   closed without an answer does: nothing is remembered and the next request asks again. Any other throw from it
     *   is not caught: it is thrown from every request sharing that prompt, nothing is remembered, and the next
     *   request is asked as usual.
     * @param settings opens your app's own page for its permissions, where the user can call [forget] for one; without
     *   it [openSettings] answers [SettingsError.NoSettingsPage]. A throw from it is not caught.
     * @param dispatcher where [request] and [grants] read and write `permissions.json`; defaults to `Dispatchers.IO`.
     */
    public constructor(
        dirs: AppDirs,
        ask: suspend (Permission) -> Consent,
        settings: (() -> Unit)? = null,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(dirs, ask, settings, Dispatchers.Default, dispatcher)

    private val prompt = ask
    private val file = dirs.config / "permissions.json"
    private val lock = reentrantLock()
    private val firstRead = lazy { MutableStateFlow(ConsentRecord.read(file)) }
    private val record by firstRead
    private val asks = Asks<Permission, Result<Granted, NotGranted>>(asksIn)

    /** [Granted.Fully] when the user answered [Consent.Always] for [permission], else null. */
    actual override fun granted(permission: Permission): Granted? = record.value.consentOf(permission.id).grant()

    /**
     * The grant now, then [Granted.Fully] once [Consent.Always] is remembered and null once [forget] drops it, by this
     * instance or by another on the same record once this one reads it.
     */
    actual override fun grants(permission: Permission): Flow<Granted?> = flow {
        load()
        emitAll(record.map { it.consentOf(permission.id).grant() }.distinctUntilChanged())
    }

    /**
     * Answers from the remembered answer without asking: [Granted.Fully] for [Consent.Always], and
     * [NotGranted.OnlyInSettings] for [Consent.Deny]. With none remembered it shows your prompt, and answers
     * [Granted.Fully] for [Consent.Once] or [Consent.Always], [NotGranted.OnlyInSettings] for [Consent.Deny], and
     * [NotGranted.Denied] for a prompt that threw a [CancellationException].
     */
    actual override suspend fun request(permission: Permission): Result<Granted, NotGranted> {
        load()
        return decided(permission) ?: asks.ask(permission) {
            withContext(dispatcher) { reread() }
            decided(permission) ?: prompted(permission)
        }
    }

    /** Calls the `settings` your app gave and answers Ok, or [SettingsError.NoSettingsPage] without one. */
    actual override fun openSettings(): EmptyResult<SettingsError> {
        val open = settings ?: return Err(SettingsError.NoSettingsPage)
        open()
        return Ok(Unit)
    }

    /**
     * The remembered answer, [Consent.Always] or [Consent.Deny], for each of [permissions] that has one. A permission
     * never asked for, or only allowed [Consent.Once], is left out.
     */
    public fun recorded(vararg permissions: Permission): Map<Permission, Consent> {
        val now = record.value
        return permissions.mapNotNull { permission -> now.consentOf(permission.id)?.let { permission to it } }.toMap()
    }

    /**
     * Forgets the user's remembered answer for [permission], so the next request asks again.
     *
     * @return Ok, also when nothing was remembered for it, or the [FileError] that kept the record from being
     *   written, with the answer still remembered.
     */
    public fun forget(permission: Permission): EmptyResult<FileError.WriteFileError> = remember(permission, null)

    /** Reads the record on [dispatcher] where nothing read it yet. */
    private suspend fun load() {
        if (!firstRead.isInitialized()) withContext(dispatcher) { val _ = record }
    }

    private fun decided(permission: Permission): Result<Granted, NotGranted>? =
        record.value.consentOf(permission.id)?.answer()

    private suspend fun prompted(permission: Permission): Result<Granted, NotGranted> {
        val consent = try {
            prompt(permission)
        } catch (cancelled: CancellationException) {
            // Nothing cancels an open prompt's work, so with it still active the prompt cancelled itself.
            currentCoroutineContext().ensureActive()
            return Err(NotGranted.Denied)
        }
        return answer(permission, consent)
    }

    private suspend fun answer(
        permission: Permission,
        consent: Consent,
    ): Result<Granted, NotGranted> {
        // A record that cannot be written leaves the answer to this request alone.
        if (consent != Consent.Once) {
            val _ = withContext(dispatcher) { remember(permission, consent) }
        }
        return consent.answer()
    }

    private fun reread() {
        lock.withLock { record.value = ConsentRecord.read(file) }
    }

    private fun remember(
        permission: Permission,
        consent: Consent?,
    ): EmptyResult<FileError.WriteFileError> = lock.withLock { writeOver(permission, consent, tries = 1) }

    /** Writes [consent] for [permission] over the record in the file, again while another writer changes it first. */
    private tailrec fun writeOver(
        permission: Permission,
        consent: Consent?,
        tries: Int,
    ): EmptyResult<FileError.WriteFileError> {
        val stamp = file.stamp().getOrNull()
        val now = ConsentRecord.readOrNull(file)
        val after = (now ?: ConsentRecord.empty).with(permission.id, consent)
        // A record that cannot be read is replaced, so a forget of it is written too.
        val written = if (after == now) Ok(Unit) else file.writeText(after.toJson(), unchangedSince = stamp).map {}
        if (written is Result.Error && written.error is FileError.ChangedSince && tries < WRITE_TRIES) {
            return writeOver(permission, consent, tries + 1)
        }
        if (written is Result.Success) record.value = after
        return written
    }

    private companion object {
        const val WRITE_TRIES = 5
    }
}

private fun Consent?.grant(): Granted? = if (this == Consent.Always) Granted.Fully else null

private fun Consent.answer(): Result<Granted, NotGranted> =
    if (this == Consent.Deny) Err(NotGranted.OnlyInSettings) else Ok(Granted.Fully)
