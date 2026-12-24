package com.fromwau.kern.logger

/** The sink as JavaScript sees it, with the one field that is read and written as such. */
internal external interface PlainFields {
    var lostWithoutRoom: Int?
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun InstalledSink.addWithoutRoom() {
    val fields = unsafeCast<PlainFields>()
    fields.lostWithoutRoom = (fields.lostWithoutRoom ?: 0) + 1
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun InstalledSink.addedWithoutRoom(): Int = unsafeCast<PlainFields>().lostWithoutRoom ?: 0
