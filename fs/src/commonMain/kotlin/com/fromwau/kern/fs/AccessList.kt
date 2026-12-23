package com.fromwau.kern.fs

/**
 * Who may reach a file beside its owner, by the access control list it has in Linux: its own [group] and each user and
 * group [named] in it, each with the rights it is given and has as far as [mask] lets it. The group bits of the file's
 * mode are that mask, not what its group may do. With [isRead] false the file has a list that could not be read.
 */
internal class AccessList(
    val group: Int,
    val named: Map<Named, Int>,
    private val mask: Int = ALL_RIGHTS,
    val isRead: Boolean = true,
) {
    /** The user, or the group, with the number [id]. */
    data class Named(val isGroup: Boolean, val id: Int)

    /** What the file's own group may do. */
    val groupMay: Int get() = group and mask

    /** What everyone in [named] [except] these may do, nothing where that is not known. */
    fun allMay(except: Set<Named> = emptySet()): Int =
        if (isRead) (named - except).values.fold(ALL_RIGHTS) { all, rights -> all and rights and mask } else 0

    /** What [who] may do; null where the list does not name them. */
    fun may(who: Named): Int? = named[who]?.and(mask)
}

/** The attribute that holds a file's access control list. */
internal const val ACCESS_LIST_ATTRIBUTE = "system.posix_acl_access"

/** A list that is there and could not be read or made out. */
internal val unreadAccessList: AccessList get() = AccessList(group = 0, named = emptyMap(), isRead = false)

/**
 * The access control list Linux keeps as [bytes]: a version, then a tag, the rights and an id for each entry, the
 * lowest byte first.
 */
internal fun accessListOf(bytes: ByteArray): AccessList {
    val isWhole = bytes.size >= HEADER_BYTES && (bytes.size - HEADER_BYTES) % ENTRY_BYTES == 0
    if (!isWhole || bytes.number(at = 0, size = 4) != VERSION) return unreadAccessList
    var group = 0
    var mask = ALL_RIGHTS
    val named = mutableMapOf<AccessList.Named, Int>()
    for (start in HEADER_BYTES until bytes.size step ENTRY_BYTES) {
        val rights = bytes.number(start + 2, size = 2) and ALL_RIGHTS
        val id = bytes.number(start + 4, size = 4)
        when (bytes.number(start, size = 2)) {
            GROUP_TAG -> group = rights
            MASK_TAG -> mask = rights
            NAMED_USER_TAG -> named[AccessList.Named(isGroup = false, id)] = rights
            NAMED_GROUP_TAG -> named[AccessList.Named(isGroup = true, id)] = rights
        }
    }
    return AccessList(group, named, mask)
}

private fun ByteArray.number(
    at: Int,
    size: Int,
): Int = (size - 1 downTo 0).fold(0) { number, offset -> number shl 8 or (this[at + offset].toInt() and 0xff) }

private const val VERSION = 2
private const val HEADER_BYTES = 4
private const val ENTRY_BYTES = 8

private const val NAMED_USER_TAG = 0x02
private const val GROUP_TAG = 0x04
private const val NAMED_GROUP_TAG = 0x08
private const val MASK_TAG = 0x10

/** To read, write and run. */
internal const val ALL_RIGHTS = 0b111
