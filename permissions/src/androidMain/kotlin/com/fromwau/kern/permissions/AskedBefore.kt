package com.fromwau.kern.permissions

import java.io.File
import java.io.IOException

/** Which permissions this app showed a dialog for before, kept across its runs. */
internal interface AskedBefore {
    fun asked(permission: Permission): Boolean

    fun record(permission: Permission)
}

/** Keeps the ids of the permissions asked for, one per line, in [file]. */
internal class AskedBeforeFile(file: () -> File) : AskedBefore {
    private val file by lazy(file)

    // A file that cannot be read counts as never asked, so a refusal reads Denied rather than OnlyInSettings.
    override fun asked(permission: Permission): Boolean = permission.id in ids()

    // A failed write is dropped: this answer stands, and a later final no reads Denied instead of OnlyInSettings.
    override fun record(permission: Permission) {
        if (asked(permission)) return
        try {
            file.appendText("${permission.id}\n")
        } catch (_: IOException) {
        }
    }

    private fun ids(): Set<String> = try {
        file.readLines().toSet()
    } catch (_: IOException) {
        emptySet()
    }
}
