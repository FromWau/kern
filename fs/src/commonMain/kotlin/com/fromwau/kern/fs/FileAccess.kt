package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi

/**
 * Who may reach a file: its [permissions] and the number of the [group] they speak of, null where that is not known.
 * For a kern module that makes one file in place of another.
 */
@InternalKernApi
public class FileAccess(
    public val permissions: Permissions,
    internal val group: Int? = null,
)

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
 * group, its own group and everyone else get only what both had, so no one gains a right. What cannot be set stays as
 * it is.
 */
@InternalKernApi
public fun AppendFile.giveAccess(access: FileAccess) {
    accessed()?.takeAccess(access)
}

private fun AppendFile.accessed(): AccessedFile? = (if (this is ShownAppendFile) file else this) as? AccessedFile

/** [giveAccess] of [access] to this file. */
internal fun AccessedFile.takeAccess(access: FileAccess) {
    val own = readAccess()?.group
    val hasGroup = access.group != null && (own == access.group || changeGroup(access.group))
    val asked = access.permissions.bits and RIGHTS or OWNER_READ_WRITE
    val group = asked shr GROUP_SHIFT and ONE_CLASS
    val others = asked and ONE_CLASS
    val both = group and others
    changePermissions(if (hasGroup) asked else asked and OWNER_BITS or (both shl GROUP_SHIFT) or both)
}

/** `0777`: what the owner, the group and everyone else may do. */
private const val RIGHTS = 0b111_111_111

private const val OWNER_BITS = 0b111_000_000
private const val ONE_CLASS = 0b111
private const val GROUP_SHIFT = 3
