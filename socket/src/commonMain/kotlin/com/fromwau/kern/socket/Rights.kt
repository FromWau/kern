package com.fromwau.kern.socket

/**
 * The ancillary data of `sendmsg` and `recvmsg` that carries descriptors (`SCM_RIGHTS`), as 64-bit little-endian
 * Linux lays it out: a `cmsghdr` of a `size_t` length and two ints, the descriptors as ints, padded to 8 bytes.
 */
internal object Rights {
    private const val HEADER_BYTES = 16
    private const val LEVEL_AT = 8
    private const val TYPE_AT = 12
    private const val ALIGNMENT = 8
    private const val SOL_SOCKET = 1
    private const val SCM_RIGHTS = 1

    /** Linux's `SCM_MAX_FD`, the most descriptors one message carries. */
    const val MAX_FDS: Int = 253

    /** Room for the most descriptors a message may bring, so none is lost to a control buffer cut short. */
    val CAPACITY: Int = space(MAX_FDS)

    /** [fds] as the control buffer that sends them. */
    fun encode(fds: List<Int>): ByteArray {
        val control = ByteArray(space(fds.size))
        control.putLong(0, (HEADER_BYTES + fds.size * Int.SIZE_BYTES).toLong())
        control.putInt(LEVEL_AT, SOL_SOCKET)
        control.putInt(TYPE_AT, SCM_RIGHTS)
        fds.forEachIndexed { index, fd -> control.putInt(HEADER_BYTES + index * Int.SIZE_BYTES, fd) }
        return control
    }

    /** The descriptors in the first [length] bytes of a control buffer `recvmsg` filled. */
    fun decode(control: ByteArray, length: Int): List<Int> {
        val fds = mutableListOf<Int>()
        var at = 0
        while (at + HEADER_BYTES <= length) {
            val messageLength = control.getLong(at).toInt()
            if (messageLength < HEADER_BYTES || at + messageLength > length) break
            if (control.getInt(at + LEVEL_AT) == SOL_SOCKET && control.getInt(at + TYPE_AT) == SCM_RIGHTS) {
                for (offset in at + HEADER_BYTES until at + messageLength step Int.SIZE_BYTES) {
                    fds += control.getInt(offset)
                }
            }
            at += align(messageLength)
        }
        return fds
    }

    private fun space(fds: Int): Int = HEADER_BYTES + align(fds * Int.SIZE_BYTES)

    private fun align(bytes: Int): Int = (bytes + ALIGNMENT - 1) / ALIGNMENT * ALIGNMENT

    private fun ByteArray.putInt(at: Int, value: Int) {
        for (index in 0 until Int.SIZE_BYTES) this[at + index] = (value ushr (index * Byte.SIZE_BITS)).toByte()
    }

    private fun ByteArray.putLong(at: Int, value: Long) {
        for (index in 0 until Long.SIZE_BYTES) this[at + index] = (value ushr (index * Byte.SIZE_BITS)).toByte()
    }

    private fun ByteArray.getInt(at: Int): Int = getLong(at, Int.SIZE_BYTES).toInt()

    private fun ByteArray.getLong(at: Int, size: Int = Long.SIZE_BYTES): Long {
        var value = 0L
        for (index in size - 1 downTo 0) value = (value shl Byte.SIZE_BITS) or (this[at + index].toLong() and 0xFF)
        return value
    }
}
