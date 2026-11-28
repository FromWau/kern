package com.fromwau.kern.permissions

/** Where permission dialogs show among the attached Activities; [kindOf] finds a recreated Activity's successor. */
internal class Attachments<A : Any>(private val kindOf: (A) -> Any) {
    private val lock = Any()
    private val alive = mutableListOf<A>()
    private val running = mutableSetOf<A>()
    private var showing: A? = null
    private var handedTo: Any? = null
    private var waiting: List<String>? = null

    fun attach(attachment: A): Unit = synchronized(lock) {
        alive += attachment
        if (handedTo != null && handedTo == kindOf(attachment)) {
            showing = attachment
            handedTo = null
        }
    }

    /** Whether any Activity is attached, started or not. */
    fun anyAttached(): Boolean = synchronized(lock) { alive.isNotEmpty() }

    /** The newest started Activity still alive, or null when none is. */
    fun current(): A? = synchronized(lock) { newestStarted() }

    /** Notes that [attachment] started; answers the names of the waiting dialog, which it shows now, if one waits. */
    @IgnorableReturnValue
    fun started(attachment: A): List<String>? = synchronized(lock) {
        running += attachment
        waiting.also { waiting = null }
    }

    fun stopped(attachment: A): Unit = synchronized(lock) { running -= attachment }

    /** Where the dialog asking for [names] shows; with Activities attached but none started it waits for one. */
    fun place(names: List<String>): Placement<A> = synchronized(lock) {
        val newest = newestStarted()
        when {
            newest != null -> Placement.In(newest)
            alive.isEmpty() -> Placement.Nowhere
            else -> {
                waiting = names
                Placement.Waiting
            }
        }
    }

    /** Notes that [attachment] shows the open dialog. */
    fun shows(attachment: A): Unit = synchronized(lock) { showing = attachment }

    /** Closes the open dialog when [attachment] shows it, true then; an answer arriving elsewhere belongs to none. */
    fun answered(attachment: A): Boolean = synchronized(lock) {
        if (showing != attachment) return false
        showing = null
        true
    }

    /** Notes that the open dialog was closed without an answer. */
    fun closed(): Unit = synchronized(lock) {
        showing = null
        handedTo = null
        waiting = null
    }

    /**
     * Forgets [attachment]; true when it is gone for good and leaves the open dialog without an answer: it showed that
     * dialog, or the dialog waits and no Activity is left to start. A [recreated] Activity hands the open dialog to
     * the next attached of its kind, which receives its answer, and keeps a waiting dialog waiting for it.
     */
    fun destroyed(attachment: A, recreated: Boolean): Boolean = synchronized(lock) {
        alive -= attachment
        running -= attachment
        if (waiting != null) return !recreated && alive.isEmpty()
        if (showing != attachment) return false
        showing = null
        if (recreated) handedTo = kindOf(attachment)
        !recreated
    }

    private fun newestStarted(): A? = alive.lastOrNull { it in running }
}

/** Where the next dialog shows. */
internal sealed interface Placement<out A> {
    /** In [attachment], at once. */
    data class In<A>(val attachment: A) : Placement<A>

    /** Once an attached Activity starts. */
    data object Waiting : Placement<Nothing>

    /** Nowhere, as no Activity is attached. */
    data object Nowhere : Placement<Nothing>
}
