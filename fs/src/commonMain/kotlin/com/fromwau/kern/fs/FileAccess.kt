package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi

/**
 * Who may reach a file: its [permissions] and the number of the [group] they speak of, null where that is not known.
 * For a kern module that makes one file in place of another.
 */
@InternalKernApi
public class FileAccess internal constructor(
    public val permissions: Permissions,
    internal val group: Int?,
    /** The access control list the file has beside them, on Linux and Android; null for none. */
    internal val list: AccessList? = null,
) {
    /**
     * What is known of a file that cannot be opened. It may have a list no one sees, so a file made in place of it lets
     * in its owner alone.
     */
    public constructor(permissions: Permissions) : this(permissions, group = null, unreadAccessList)
}

/** An [AppendFile] that tells and changes who may reach the file it has open, whatever its path leads to by now. */
internal interface AccessedFile {
    /** Null where it cannot be read. */
    fun readAccess(): FileAccess?

    /** Hands the file to [group], answering whether that worked. */
    fun changeGroup(group: Int): Boolean

    /** Sets the file's permission bits, or leaves them where that does not work. */
    fun changePermissions(bits: Int)
}

/**
 * Who may reach this open file, also once it was moved or deleted. Null once it is closed, where it cannot be read, and
 * on Windows, Node and WASI, where kern reads no permissions of an open file.
 */
@InternalKernApi
public fun AppendFile.access(): FileAccess? = accessed()?.readAccess()

/**
 * Lets those reach this open file who may reach one with [access], for a file [openAppendPrivately] made in place of
 * that one: it gets that group and those permissions, but for setuid, setgid and sticky. Where it cannot be given the
 * group, its own group and everyone else get only what both had, so no one gains a right. An access control list is
 * not taken over: its users and groups are strangers to this file, so the group and everyone else get only what those
 * had too, and a list this file has from its folder lets no one in further than the old file did. What cannot be set
 * stays as it is.
 */
@InternalKernApi
public fun AppendFile.giveAccess(access: FileAccess) {
    accessed()?.takeAccess(access)
}

private fun AppendFile.accessed(): AccessedFile? = (if (this is ShownAppendFile) file else this) as? AccessedFile

/** [giveAccess] of [access] to this file. */
internal fun AccessedFile.takeAccess(access: FileAccess) {
    val own = readAccess()
    val hasGroup = access.group != null && (own?.group == access.group || changeGroup(access.group))
    val asked = access.permissions.bits and RIGHTS or OWNER_READ_WRITE
    val groupBits = asked shr GROUP_SHIFT and ALL_RIGHTS
    val named = access.list?.allMay() ?: ALL_RIGHTS
    val others = asked and ALL_RIGHTS and named
    val group = (access.list?.groupMay ?: groupBits) and named and if (hasGroup) ALL_RIGHTS else others
    val everyone = if (hasGroup) others else group and others
    val groupClass = own?.list?.maskFor(access, groupBits, group, everyone) ?: group
    changePermissions(asked and OWNER_BITS or (groupClass shl GROUP_SHIFT) or everyone)
}

/**
 * The mask for this list, which a file made in place of one with [access] has from its folder: as much of [asked] as
 * gives the file's group no more than [group], and no one named here more than there, or than [group] and [everyone]
 * may both do where the old file did not name them.
 */
private fun AccessList.maskFor(
    access: FileAccess,
    asked: Int,
    group: Int,
    everyone: Int,
): Int {
    if (!isRead) return 0
    // Who is left out of this list may still be in a group it names.
    val leftOut = access.list?.allMay(except = named.keys) ?: ALL_RIGHTS
    val gained = named.entries.fold(this.group and group.inv()) { gained, (val who = key, val rights = value) ->
        val before = access.list?.may(who) ?: (group and everyone)
        gained or (rights and (before and leftOut).inv())
    }
    return asked and gained.inv()
}

/** `0777`: what the owner, the group and everyone else may do. */
private const val RIGHTS = 0b111_111_111

private const val OWNER_BITS = 0b111_000_000
private const val GROUP_SHIFT = 3
