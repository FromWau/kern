package com.fromwau.kern.socket

/** What `epoll_ctl` is asked to do, by its values in Linux's `<sys/epoll.h>`, the same on every architecture. */
internal enum class EpollControl(val code: Int) {
    ADD(1),
    DEL(2),
    MOD(3),
}

/**
 * The `epoll_event` bits the poller asks for and reads back, by their values in Linux's `<sys/epoll.h>`, the same on
 * every architecture: one table for the native poller and the JVM's FFM one, so the two cannot react differently.
 */
internal enum class EpollFlag(val bit: Int) {
    IN(0x1),
    OUT(0x4),
    ERR(0x8),
    HUP(0x10),
    RDHUP(0x2000),
    ONESHOT(1 shl 30),
    ;

    /** Whether [events] holds this flag's bit. */
    fun isIn(events: Int): Boolean = events and bit != 0
}

/** The bits that arm a descriptor one-shot for what this event asks, the peer's hang-up counting as readable. */
internal fun PollEvent.wantedBits(): Int {
    val reading = if (readable) EpollFlag.IN.bit or EpollFlag.RDHUP.bit else 0
    val writing = if (writable) EpollFlag.OUT.bit else 0
    return reading or writing or EpollFlag.ONESHOT.bit
}

/** What [events] of the descriptor numbered [id] say: an error or a hang-up wakes its reader and its writer. */
internal fun pollEvent(
    id: Long,
    events: Int,
): PollEvent {
    val failed = EpollFlag.ERR.isIn(events) || EpollFlag.HUP.isIn(events)
    return PollEvent(
        id = id,
        readable = failed || EpollFlag.IN.isIn(events) || EpollFlag.RDHUP.isIn(events),
        writable = failed || EpollFlag.OUT.isIn(events),
    )
}
